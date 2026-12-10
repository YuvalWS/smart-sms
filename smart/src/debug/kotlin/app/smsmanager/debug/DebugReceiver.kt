package app.smsmanager.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SubscriptionManager
import android.util.Base64
import app.smsmanager.Logx
import app.smsmanager.SmartGraph
import app.smsmanager.data.Repo
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import app.smsmanager.pipeline.Mode
import app.smsmanager.pipeline.RawSms
import java.util.UUID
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
 *
 *   adb shell am broadcast -n app.smsmanager.debug/app.smsmanager.debug.DebugReceiver \
 *     -a app.smsmanager.DEBUG_DELIVER --es sender DHL --es body "'Your code is 123456'" [--ei sim 1]
 *
 * DEBUG_DELIVER (only while this is the default SMS app) builds the network's PDUs for the message and hands them to
 * Fossify's real SmsReceiver, as if the phone network delivered it: it is **saved in the SMS store** (delete it in
 * the app afterwards if you want), the rules run, it notifies, hides or mutes, and forwarding rules forward.
 * The carrier side (which SIM really received it, delivery reports) is not covered: send a real SMS for that.
 *
 *   adb shell am broadcast -n app.smsmanager.debug/app.smsmanager.debug.DebugReceiver -a app.smsmanager.DEBUG_ADD_RULE \
 *     --es name "'[test] loans'" --es list SPAM --es action BLOCK --es field BODY --es op CONTAINS --es value loan
 *
 * DEBUG_ADD_RULE saves one rule with one condition (enum names as in the engine's model). Names starting with
 * "[test]" are removed again by DEBUG_CLEAR_TEST_RULES. For a FORWARD rule add --es target <target id>.
 *
 *   ... -a app.smsmanager.DEBUG_ADD_WEBHOOK --es name "'[test] PC'" --es url http://127.0.0.1:8787/sms --es secret <s>
 *
 * DEBUG_ADD_WEBHOOK saves a webhook target (local addresses allowed; the secret goes to the encrypted store) and
 * logs its id. Test receiver: tools/webhook_receiver.py.
 *
 * Text with Hebrew (or anything adb's command line mangles): pass --es body64 <base64 of the UTF-8 text> instead of
 * --es body, to DEBUG_DELIVER or DEBUG_INJECT.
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
                    DELIVER -> deliver(app, intent)
                    ADD_RULE -> addRule(graph, intent)
                    ADD_WEBHOOK -> addWebhook(graph, intent)
                    CLEAR_TEST_RULES -> graph.repo.rules().filter { it.name.startsWith("[test]") }
                        .forEach { graph.repo.deleteRule(it.id); Logx.i("removed test rule ${it.id}") }
                        .also {
                            graph.repo.targets().filter { it.name.startsWith("[test]") }
                                .forEach { graph.repo.deleteTarget(it.id); Logx.i("removed test target ${it.id}") }
                        }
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
        val body = bodyOf(intent)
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

    private fun deliver(context: Context, intent: Intent) {
        val sender = intent.getStringExtra("sender")
        val body = bodyOf(intent)
        if (sender.isNullOrBlank() || body == null) {
            Logx.w("DEBUG_DELIVER needs --es sender and --es body")
            return
        }
        if (!SmartGraph.isDefaultSmsApp(context)) {
            Logx.w("DEBUG_DELIVER only works while SMS Manager is the default SMS app; use DEBUG_INJECT in shadow mode")
            return
        }
        val pdus = FakePdu.deliver(sender, body)
        val sim = intent.getIntExtra("sim", -1)
        val subId = subscriptionFor(context, sim)
        // Explicit, with our own action: the real SMS_DELIVER action may only be sent by the system. Fossify's
        // receiver reads the PDUs and does not look at the action.
        val fake = Intent(DELIVER_PDUS)
            .setClassName(context.packageName, "org.fossify.messages.receivers.SmsReceiver")
            .putExtra("pdus", pdus.toTypedArray<Any>())
            .putExtra("format", "3gpp")
            .putExtra("subscription", subId)
            .putExtra("android.telephony.extra.SUBSCRIPTION_INDEX", subId)
        context.sendBroadcast(fake)
        Logx.i("deliver: handed ${pdus.size} part(s) to SmsReceiver, subscription $subId")
    }

    private fun bodyOf(intent: Intent): String? = intent.getStringExtra("body64")
        ?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }
        ?: intent.getStringExtra("body")

    private fun addWebhook(graph: SmartGraph, intent: Intent) {
        val url = intent.getStringExtra("url")
        if (url.isNullOrBlank()) {
            Logx.w("DEBUG_ADD_WEBHOOK needs --es url")
            return
        }
        val id = UUID.randomUUID().toString()
        val secretRef = intent.getStringExtra("secret")?.takeIf { it.isNotBlank() }?.let { secret ->
            val key = Repo.secretPrefix(id) + "hmac"
            graph.secrets.set(key, secret)
            ForwardTarget.SECRET_PREFIX + key
        }
        graph.repo.saveTarget(
            ForwardTarget.Webhook(
                id = id,
                name = intent.getStringExtra("name") ?: "[test] webhook",
                url = url,
                hmacSecretRef = secretRef,
                allowLan = intent.getBooleanExtra("lan", true),
            ),
        )
        Logx.i("added webhook target $id (signed=${secretRef != null})")
    }

    private fun addRule(graph: SmartGraph, intent: Intent) {
        val rule = Rule(
            id = UUID.randomUUID().toString(),
            name = intent.getStringExtra("name") ?: "[test] rule",
            list = RuleList.valueOf(intent.getStringExtra("list") ?: "SPAM"),
            priority = intent.getIntExtra("priority", 0),
            conditions = listOf(
                Condition(
                    Field.valueOf(intent.getStringExtra("field") ?: "BODY"),
                    Op.valueOf(intent.getStringExtra("op") ?: "CONTAINS"),
                    intent.getStringExtra("value").orEmpty(),
                ),
            ),
            action = Action.valueOf(intent.getStringExtra("action") ?: "BLOCK"),
            targetIds = listOfNotNull(intent.getStringExtra("target")),
        )
        graph.repo.saveRules(rule)
        Logx.i("added rule ${rule.id}: ${rule.list} ${rule.action}")
    }

    private fun subscriptionFor(context: Context, slot: Int): Int {
        if (slot >= 0) {
            runCatching {
                context.getSystemService(SubscriptionManager::class.java)
                    ?.getActiveSubscriptionInfoForSimSlotIndex(slot)?.subscriptionId
            }.getOrNull()?.let { return it }
        }
        return SubscriptionManager.getDefaultSmsSubscriptionId()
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
        const val DELIVER = "app.smsmanager.DEBUG_DELIVER"
        const val ADD_RULE = "app.smsmanager.DEBUG_ADD_RULE"
        const val ADD_WEBHOOK = "app.smsmanager.DEBUG_ADD_WEBHOOK"
        const val CLEAR_TEST_RULES = "app.smsmanager.DEBUG_CLEAR_TEST_RULES"
        const val DELIVER_PDUS = "app.smsmanager.DEBUG_DELIVER_PDUS"
        val worker = Executors.newSingleThreadExecutor()
    }
}
