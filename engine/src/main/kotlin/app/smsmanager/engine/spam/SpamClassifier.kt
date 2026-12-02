package app.smsmanager.engine.spam

import app.smsmanager.engine.match.RuleEvaluator
import app.smsmanager.engine.match.RuleResult
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.IncomingMessage
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.model.Verdict

data class SpamSettings(val allowKnownContacts: Boolean = true, val allowRepliedThreads: Boolean = true)

/** [evaluations] holds every rule that was looked at, in order, for the tester. */
data class SpamResult(val verdict: Verdict, val evaluations: List<RuleResult>)

/** Layers 0–2: allow, sender, content. The first decisive match wins. */
class SpamClassifier(private val evaluator: RuleEvaluator, private val settings: SpamSettings = SpamSettings()) {

    fun classify(msg: IncomingMessage, rules: List<Rule>): SpamResult {
        val seen = mutableListOf<RuleResult>()

        fun firstMatch(candidates: List<Rule>): Rule? {
            for (rule in candidates) {
                val result = evaluator.evaluate(rule, msg)
                seen += result
                if (result.matched) return rule
            }
            return null
        }

        fun done(action: Action, layer: Int, ruleId: String?, reason: String) =
            SpamResult(Verdict(action, layer, ruleId, reason), seen)

        firstMatch(evaluator.ordered(rules) { it.list == RuleList.ALLOW })
            ?.let { return done(Action.ALLOW, 0, it.id, "Allow rule: ${it.name}") }
        if (settings.allowKnownContacts && msg.isKnownContact) return done(Action.ALLOW, 0, null, "Known contact")
        if (settings.allowRepliedThreads && msg.hasOutgoingInThread) {
            return done(Action.ALLOW, 0, null, "You replied in this thread before")
        }

        val spam = evaluator.ordered(rules) {
            it.list == RuleList.SPAM && (it.action == Action.MUTE || it.action == Action.BLOCK)
        }
        val (content, sender) = spam.partition(::isContentRule)
        firstMatch(sender)?.let { return done(it.action, 1, it.id, "Sender rule: ${it.name}") }
        firstMatch(content)?.let { return done(it.action, 2, it.id, "Content rule: ${it.name}") }

        return done(Action.ALLOW, Verdict.LAYER_DEFAULT, null, "No rule matched")
    }

    companion object {
        /** A spam rule belongs to layer 2 when it looks at the body, otherwise to layer 1. */
        fun isContentRule(rule: Rule) = rule.conditions.any { it.field == Field.BODY }
    }
}
