package app.smsmanager.engine

import app.smsmanager.engine.forward.ForwardHistory
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.MatchMode
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList

const val NOW = 1_800_000_000_000L

fun sender(value: String, op: Op = Op.EQUALS, negate: Boolean = false) = Condition(Field.SENDER, op, value, negate)

fun body(value: String, op: Op = Op.CONTAINS, negate: Boolean = false) = Condition(Field.BODY, op, value, negate)

fun rule(
    id: String,
    list: RuleList,
    action: Action,
    vararg conditions: Condition,
    priority: Int = 0,
    match: MatchMode = MatchMode.ALL,
    targets: List<String> = emptyList(),
    forwardHidden: Boolean = false,
    enabled: Boolean = true,
) = Rule(id, id, list, enabled, priority, match, conditions.toList(), action, targets, forwardHidden)

fun forward(id: String, vararg conditions: app.smsmanager.engine.model.Condition, targets: List<String> = listOf("hook")) =
    rule(id, RuleList.FORWARD, Action.FORWARD, *conditions, targets = targets)

val HOOK = ForwardTarget.Webhook("hook", "Hook", "https://example.test/hook")
val PHONE = ForwardTarget.Sms("phone", "Second phone", "052-765-4321")

class FakeHistory(
    private val counts: Map<String, Int> = emptyMap(),
    private val hashes: Set<String> = emptySet(),
) : ForwardHistory {
    override fun countSince(targetId: String, since: Long) = counts[targetId] ?: 0
    override fun wasBodyForwardedSince(bodyHash: String, since: Long) = bodyHash in hashes
}
