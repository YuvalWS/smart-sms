package app.smsmanager.pipeline

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import app.smsmanager.SmartGraph
import app.smsmanager.data.LogStatus
import java.util.concurrent.Executors

/**
 * Sends a forwarded SMS. While another app is the default, Android itself records the sent message in the thread.
 */
object SmsDispatch {
    private const val MAX_PARTS = 3

    /** Hands the message to the radio. Returns an error, or null; [SmsSentReceiver] reports the real result. */
    fun send(context: Context, number: String, simSlot: Int?, text: String, logId: Long): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return "The send SMS permission is not granted"
        }
        val subscription = Sims.subscriptionFor(context, simSlot)
        if (subscription == null && simSlot != null) return "SIM ${simSlot + 1} is not available"
        return runCatching {
            val manager = smsManager(context, subscription)
            val parts = ArrayList(manager.divideMessage(text).take(MAX_PARTS))
            val sent = ArrayList(parts.indices.map { sentIntent(context, logId, it, parts.size) })
            manager.sendMultipartTextMessage(PhoneNumberUtils.stripSeparators(number), null, parts, sent, null)
        }.exceptionOrNull()?.let { "Sending failed: ${it.javaClass.simpleName}" }
    }

    @Suppress("DEPRECATION")
    private fun smsManager(context: Context, subscription: Int?): SmsManager =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(SmsManager::class.java)
            if (subscription == null) manager else manager.createForSubscriptionId(subscription)
        } else if (subscription == null) {
            SmsManager.getDefault()
        } else {
            SmsManager.getSmsManagerForSubscriptionId(subscription)
        }

    private fun sentIntent(context: Context, logId: Long, part: Int, parts: Int): PendingIntent {
        val intent = Intent(context, SmsSentReceiver::class.java)
            .setData(Uri.parse("smsmanager://sent/$logId/$part"))
            .putExtra(SmsSentReceiver.LOG_ID, logId)
            .putExtra(SmsSentReceiver.LAST, part == parts - 1)
        return PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(LOG_ID, -1)
        val last = intent.getBooleanExtra(LAST, false)
        val code = resultCode
        val pending = goAsync()
        val app = context.applicationContext
        worker.execute {
            try {
                val log = SmartGraph.get(app).db.forwardLog()
                val row = log.get(id) ?: return@execute
                val now = System.currentTimeMillis()
                if (code != Activity.RESULT_OK) {
                    log.transition(
                        id, listOf(LogStatus.SENDING, LogStatus.SENT), LogStatus.FAILED, row.attempt, null,
                        "The network refused the SMS (code $code)", now,
                    )
                } else if (last) {
                    log.transition(id, listOf(LogStatus.SENDING), LogStatus.SENT, row.attempt, null, null, now)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val LOG_ID = "logId"
        const val LAST = "last"
        private val worker = Executors.newSingleThreadExecutor()
    }
}
