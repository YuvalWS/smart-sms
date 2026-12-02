package app.smsmanager.engine.forward

import app.smsmanager.engine.match.RuleEvaluator
import app.smsmanager.engine.match.RuleResult
import app.smsmanager.engine.match.SenderNormalizer
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.IncomingMessage
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.model.Verdict
import java.security.MessageDigest

/** What was forwarded recently. Backed by the forwarding log on the phone. */
interface ForwardHistory {
    /** Deliveries to this target created at or after [since] (queued, sent or failed; not skipped ones). */
    fun countSince(targetId: String, since: Long): Int

    fun wasBodyForwardedSince(bodyHash: String, since: Long): Boolean

    object Empty : ForwardHistory {
        override fun countSince(targetId: String, since: Long) = 0
        override fun wasBodyForwardedSince(bodyHash: String, since: Long) = false
    }
}

class RateLimiter(private val limit: Int, private val windowMs: Long = HOUR_MS) {
    fun allows(targetId: String, now: Long, history: ForwardHistory): Boolean =
        history.countSince(targetId, now - windowMs) < limit

    companion object {
        const val HOUR_MS = 3_600_000L
        const val DEFAULT_PER_HOUR = 30
    }
}

/** Stops two phones (or a webhook that texts back) from forwarding to each other forever. */
class LoopGuard(private val normalizer: SenderNormalizer) {
    fun check(msg: IncomingMessage, targets: List<ForwardTarget>, history: ForwardHistory, now: Long): String? {
        val smsTargets = targets.filterIsInstance<ForwardTarget.Sms>()
        smsTargets.firstOrNull { normalizer.normalize(it.number).equals(msg.senderNormalized, ignoreCase = true) }
            ?.let { return "Sender is the SMS target \"${it.name}\"" }
        val prefixes = (smsTargets.map { it.template } + ForwardTarget.DEFAULT_SMS_TEMPLATE)
            .map { it.substringBefore("{{") }
            .filter { it.trim().length >= MIN_PREFIX }
        if (prefixes.any { msg.body.startsWith(it) }) return "Body starts like a message we forward"
        if (history.wasBodyForwardedSince(bodyHash(msg.body), now - REPEAT_WINDOW_MS)) {
            return "The same text was forwarded in the last 10 minutes"
        }
        return null
    }

    companion object {
        const val REPEAT_WINDOW_MS = 600_000L
        private const val MIN_PREFIX = 3

        fun bodyHash(body: String): String =
            MessageDigest.getInstance("SHA-256").digest(body.trim().toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}

enum class PlanStatus { SEND, RATE_LIMITED, LOOP, SKIPPED_BLOCKED }

/** [payload] is the rendered webhook JSON or SMS text. */
data class PlannedForward(
    val rule: Rule,
    val target: ForwardTarget,
    val status: PlanStatus,
    val reason: String?,
    val payload: String,
)

/**
 * [deniedBy] set means nothing may be forwarded. [matchedRules] are the forwarding rules that matched, even when
 * denied, so the log and the tester can say what was stopped.
 */
data class ForwardPlan(
    val deniedBy: Rule?,
    val deniedReason: String?,
    val matchedRules: List<Rule>,
    val forwards: List<PlannedForward>,
    val denyEvaluations: List<RuleResult>,
    val forwardEvaluations: List<RuleResult>,
)

class ForwardPlanner(
    private val evaluator: RuleEvaluator,
    private val loopGuard: LoopGuard,
    private val rateLimiter: RateLimiter,
) {
    fun plan(
        msg: IncomingMessage,
        verdict: Verdict,
        rules: List<Rule>,
        targets: List<ForwardTarget>,
        history: ForwardHistory,
        now: Long,
    ): ForwardPlan {
        val denyEvaluations = evaluator.ordered(rules) { it.list == RuleList.FORWARD_DENY }
            .map { evaluator.evaluate(it, msg) }
        val forwardEvaluations = evaluator.ordered(rules) { it.list == RuleList.FORWARD && it.action == Action.FORWARD }
            .map { evaluator.evaluate(it, msg) }
        val matched = forwardEvaluations.filter { it.matched }

        // The deny list fails closed: a deny rule that cannot be evaluated stops forwarding too.
        val denial = denyEvaluations.firstOrNull { it.matched }
            ?: denyEvaluations.firstOrNull { it.errors.any { e -> e.startsWith("Invalid regex") } }
        if (denial != null) {
            val why = if (denial.matched) {
                "Denied by \"${denial.rule.name}\""
            } else {
                "Denied: deny rule \"${denial.rule.name}\" is broken"
            }
            return ForwardPlan(denial.rule, why, matched.map { it.rule }, emptyList(), denyEvaluations, forwardEvaluations)
        }

        val loop = if (matched.isEmpty()) null else loopGuard.check(msg, targets, history, now)
        val byId = targets.associateBy { it.id }
        val planned = mutableMapOf<String, PlannedForward>()
        for (result in matched) {
            val rule = result.rule
            val skipped = verdict.action == Action.BLOCK && !rule.forwardHidden
            for (target in rule.targetIds.mapNotNull(byId::get)) {
                val previous = planned[target.id]
                // One delivery per target; a rule that may send beats an earlier one that had to skip.
                if (previous != null && (previous.status != PlanStatus.SKIPPED_BLOCKED || skipped)) continue
                val (status, reason) = when {
                    skipped -> PlanStatus.SKIPPED_BLOCKED to "Message is blocked as spam"
                    loop != null -> PlanStatus.LOOP to loop
                    !rateLimiter.allows(target.id, now, history) -> PlanStatus.RATE_LIMITED to "Hourly limit reached"
                    else -> PlanStatus.SEND to null
                }
                planned[target.id] = PlannedForward(rule, target, status, reason, render(target, msg, result))
            }
        }
        return ForwardPlan(null, null, matched.map { it.rule }, planned.values.toList(), denyEvaluations, forwardEvaluations)
    }

    private fun render(target: ForwardTarget, msg: IncomingMessage, result: RuleResult): String {
        val ctx = TemplateContext(msg, result.rule.name, result.captures)
        return when (target) {
            is ForwardTarget.Webhook -> Template.renderJson(target.bodyTemplate, ctx)
            is ForwardTarget.Sms -> Template.renderText(target.template, ctx)
        }
    }
}
