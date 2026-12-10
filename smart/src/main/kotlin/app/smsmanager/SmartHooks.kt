package app.smsmanager

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.spam.OtpDetector
import app.smsmanager.pipeline.CopyCodeReceiver
import app.smsmanager.pipeline.Mode
import app.smsmanager.pipeline.RawSms
import app.smsmanager.pipeline.Sims
import app.smsmanager.ui.HomeActivity

/**
 * What Fossify's code calls while SMS Manager is the default SMS app. Every call is safe: on any error it answers
 * as if SMS Manager did not exist (show the message, alert normally).
 */
object SmartHooks {
    enum class Alert { NORMAL, SILENT, NONE }

    /** [code] is a one-time code to offer in a "Copy code" notification action, if the message carries one. */
    data class Delivery(val alert: Alert, val code: String?)

    /**
     * Runs the rules on an SMS that Fossify has already saved to the SMS store. Blocks: call off the main thread.
     */
    fun onSmsSaved(
        context: Context,
        sender: String,
        body: String,
        subscriptionId: Int,
        providerId: Long,
        threadId: Long,
        receivedAt: Long,
    ): Delivery {
        val code = runCatching { OtpDetector.extractCode(body) }.getOrNull()
        return runCatching {
            val app = context.applicationContext
            val sms = RawSms(sender, body, Sims.slotOf(app, subscriptionId), receivedAt, providerId, threadId)
            val decision = SmartGraph.get(app).pipeline.process(sms, Mode.DEFAULT)
            Logx.i(
                "SMS processed: " + decision.spam.verdict.let { "${it.action} (layer ${it.layer}, rule ${it.ruleId ?: "-"}), " } +
                    "${decision.forward.forwards.size} forward(s)" +
                    if (decision.forward.deniedBy != null) ", denied" else "",
            )
            val alert = when (decision.spam.verdict.action) {
                Action.MUTE -> Alert.SILENT
                Action.BLOCK -> Alert.NONE
                else -> Alert.NORMAL
            }
            Delivery(alert, code)
        }.onFailure { Logx.e("Rules failed on an incoming SMS; showing it normally", it) }
            .getOrDefault(Delivery(Alert.NORMAL, code))
    }

    /** Conversations to leave out of the inbox. Blocks: call off the main thread. */
    fun hiddenThreadIds(context: Context): Set<Long> =
        runCatching { SmartGraph.get(context).spamFolder.hiddenThreadIds() }
            .onFailure { Logx.e("Reading hidden conversations failed", it) }
            .getOrDefault(emptySet())

    /** Called by the inbox so that hiding or restoring a conversation in SMS Manager reloads it. */
    fun setOnThreadsChanged(context: Context, listener: () -> Unit) {
        SmartGraph.get(context).onThreadsChanged = listener
    }

    fun copyCodeAction(context: Context, code: String, requestCode: Int): NotificationCompat.Action {
        val intent = Intent(context, CopyCodeReceiver::class.java).putExtra(CopyCodeReceiver.EXTRA_CODE, code)
        val pending = PendingIntent.getBroadcast(
            context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(R.drawable.sm_ic_copy, "Copy $code", pending).build()
    }

    fun openHome(context: Context) {
        context.startActivity(Intent(context, HomeActivity::class.java))
    }

    /** Spam and forwarding actions for one conversation. */
    fun openThreadActions(context: Context, threadId: Long) {
        context.startActivity(Intent(context, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_THREAD_ID, threadId))
    }
}
