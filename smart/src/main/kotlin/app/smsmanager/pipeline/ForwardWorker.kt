package app.smsmanager.pipeline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.smsmanager.Logx
import app.smsmanager.R
import app.smsmanager.SmartGraph
import app.smsmanager.data.ForwardLog
import app.smsmanager.data.LogStatus
import app.smsmanager.engine.forward.DeliveryOutcome
import app.smsmanager.engine.forward.RetryPolicy
import app.smsmanager.engine.model.ForwardTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Delivers one forwarding log row. Webhooks retry with backoff; an SMS is never sent twice automatically. */
class ForwardWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val graph = SmartGraph.get(applicationContext)
        val row = graph.db.forwardLog().get(inputData.getLong(LOG_ID, -1)) ?: return@withContext Result.success()
        if (row.status != LogStatus.QUEUED && row.status != LogStatus.SENDING) return@withContext Result.success()
        val payload = row.payload
        when (val target = row.targetId?.let(graph.repo::target)) {
            null -> finish(graph, row, LogStatus.FAILED, error = "The target was deleted")
            is ForwardTarget.Webhook -> webhook(graph, row, target, payload.orEmpty())
            is ForwardTarget.Sms -> sms(graph, row, target, payload.orEmpty())
        }
    }

    private fun webhook(graph: SmartGraph, row: ForwardLog, target: ForwardTarget.Webhook, payload: String): Result {
        val attempt = row.attempt + 1
        val delivery = WebhookSender(graph.secrets).post(target, payload)
        val why = delivery.error?.let { " ($it)" } ?: ""
        Logx.i("Forward ${row.id}: webhook ${delivery.outcome} http=${delivery.httpCode} attempt=$attempt$why")
        val status = when (delivery.outcome) {
            DeliveryOutcome.SUCCESS -> LogStatus.SENT
            DeliveryOutcome.PERMANENT_FAILURE -> LogStatus.FAILED
            DeliveryOutcome.RETRY ->
                if (runAttemptCount + 1 >= RetryPolicy.MAX_ATTEMPTS) LogStatus.FAILED else LogStatus.QUEUED
        }
        finish(graph, row, status, attempt, delivery.httpCode, delivery.error)
        return if (status == LogStatus.QUEUED) Result.retry() else Result.success()
    }

    private fun sms(graph: SmartGraph, row: ForwardLog, target: ForwardTarget.Sms, payload: String): Result {
        if (row.status == LogStatus.SENDING) {
            return finish(graph, row, LogStatus.FAILED, error = "Interrupted while sending; it may have been sent")
        }
        val attempt = row.attempt + 1
        // Marked before sending, so a restarted worker cannot send a second copy.
        finish(graph, row, LogStatus.SENDING, attempt)
        val error = SmsDispatch.send(applicationContext, target.number, target.simSlot, payload, row.id)
        Logx.i("Forward ${row.id}: SMS ${if (error == null) "handed to the radio" else "failed"}")
        if (error != null) finish(graph, row.copy(status = LogStatus.SENDING), LogStatus.FAILED, attempt, null, error)
        return Result.success()
    }

    private fun finish(
        graph: SmartGraph,
        row: ForwardLog,
        status: LogStatus,
        attempt: Int = row.attempt,
        httpCode: Int? = null,
        error: String? = null,
    ): Result {
        graph.db.forwardLog().transition(
            row.id, listOf(LogStatus.QUEUED, LogStatus.SENDING), status, attempt, httpCode, error,
            System.currentTimeMillis(),
        )
        return Result.success()
    }

    /** Only used before Android 12, where expedited work runs as a foreground service. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL, applicationContext.getString(R.string.sm_channel_forwarding), NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.sm_ic_forward)
            .setContentTitle(applicationContext.getString(R.string.sm_forwarding))
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val LOG_ID = "logId"
        private const val CHANNEL = "sm_forwarding"
        private const val NOTIFICATION_ID = 7301
        private const val BACKOFF_SECONDS = 30L

        fun enqueue(context: Context, logId: Long, needsNetwork: Boolean) {
            val request = OneTimeWorkRequestBuilder<ForwardWorker>()
                .setInputData(workDataOf(LOG_ID to logId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            if (needsNetwork) {
                request.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            }
            WorkManager.getInstance(context)
                .enqueueUniqueWork("sm-forward-$logId", ExistingWorkPolicy.REPLACE, request.build())
        }
    }
}
