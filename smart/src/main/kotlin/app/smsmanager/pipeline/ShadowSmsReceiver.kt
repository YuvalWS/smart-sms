package app.smsmanager.pipeline

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import app.smsmanager.Logx
import app.smsmanager.SmartGraph
import java.util.concurrent.Executors

/**
 * Shadow mode: another app is the default and saves and notifies the message; we only read it, run the rules and
 * forward. Does nothing when we are the default, so a message is never handled twice.
 */
class ShadowSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (SmartGraph.isDefaultSmsApp(context)) return
        val pending = goAsync()
        val app = context.applicationContext
        worker.execute {
            try {
                val sms = read(app, intent) ?: return@execute
                val decision = SmartGraph.get(app).pipeline.process(sms, Mode.SHADOW)
                Logx.i(
                    "SMS processed: " + decision.spam.verdict.let { "${it.action} (layer ${it.layer}, rule ${it.ruleId ?: "-"}), " } +
                    "${decision.forward.forwards.size} forward(s)" +
                        if (decision.forward.deniedBy != null) ", denied" else "",
                )
            } catch (e: Exception) {
                Logx.e("Processing an SMS failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /** Joins the parts of a multipart message the same way Fossify's SmsReceiver does. */
    private fun read(context: Context, intent: Intent): RawSms? {
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (parts.isNullOrEmpty()) return null
        val address = parts.last().originatingAddress.orEmpty()
        if (address.isBlank()) return null
        val body = buildString { parts.forEach { append(it.messageBody.orEmpty()) } }
        val subscriptionId = intent.getIntExtra("subscription", -1)
        return RawSms(address, body, Sims.slotOf(context, subscriptionId), System.currentTimeMillis())
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
