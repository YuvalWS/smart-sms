package app.smsmanager.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.smsmanager.Logx
import app.smsmanager.SmartGraph
import app.smsmanager.pipeline.Mode
import app.smsmanager.pipeline.RawSms
import java.util.concurrent.Executors

/**
 * Debug builds only.
 *
 *   adb shell am broadcast -n app.smsmanager.debug/app.smsmanager.debug.DebugReceiver \
 *     -a app.smsmanager.DEBUG_INJECT --es sender DHL --es body "'Parcel RR123 is waiting'" [--ei sim 0]
 *   adb shell am broadcast -n app.smsmanager.debug/app.smsmanager.debug.DebugReceiver -a app.smsmanager.DEBUG_DUMP
 *
 * DEBUG_INJECT runs a fake message through the shadow pipeline. Nothing is written to the SMS store, but a matching
 * forwarding rule really forwards. Results go to `adb logcat -s SmsManager:*` (never the body or the sender).
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        worker.execute {
            try {
                val graph = SmartGraph.get(app)
                when (intent.action) {
                    INJECT -> inject(graph, intent)
                    DUMP -> dump(graph)
                    else -> Logx.w("Unknown debug action")
                }
            } catch (e: Exception) {
                Logx.e("Debug action failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun inject(graph: SmartGraph, intent: Intent) {
        val sender = intent.getStringExtra("sender")
        val body = intent.getStringExtra("body")
        if (sender.isNullOrBlank() || body == null) {
            Logx.w("DEBUG_INJECT needs --es sender and --es body")
            return
        }
        val sim = intent.getIntExtra("sim", -1).takeIf { it >= 0 }
        val d = graph.pipeline.process(RawSms(sender, body, sim, System.currentTimeMillis()), Mode.SHADOW)
        val v = d.spam.verdict
        Logx.i("inject: verdict=${v.action} layer=${v.layer} rule=${v.ruleId}")
        d.forward.deniedBy?.let { Logx.i("inject: forwarding denied by rule ${it.id}") }
        Logx.i("inject: matched forward rules: ${d.forward.matchedRules.map { it.id }}")
        d.forward.forwards.forEach { Logx.i("inject: target ${it.target.id} -> ${it.status}") }
    }

    private fun dump(graph: SmartGraph) {
        val rules = graph.repo.rules()
        Logx.i("dump: rules " + rules.groupingBy { it.list }.eachCount() + ", targets ${graph.repo.targets().size}")
        graph.db.forwardLog().latest(10).forEach {
            Logx.i("dump: forward ${it.id} ${it.status} target=${it.targetId} attempt=${it.attempt} http=${it.httpCode}")
        }
        graph.db.shadowLog().latest(5).forEach {
            Logx.i("dump: shadow ${it.id} ${it.action} layer=${it.layer} rule=${it.ruleId}")
        }
    }

    private companion object {
        const val INJECT = "app.smsmanager.DEBUG_INJECT"
        const val DUMP = "app.smsmanager.DEBUG_DUMP"
        val worker = Executors.newSingleThreadExecutor()
    }
}
