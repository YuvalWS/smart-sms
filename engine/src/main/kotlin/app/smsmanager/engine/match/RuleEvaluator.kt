package app.smsmanager.engine.match

import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.IncomingMessage
import app.smsmanager.engine.model.MatchMode
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.SenderKind

/** Capture groups of a `BODY REGEX` condition; index 0 is the whole match. */
data class Captures(val indexed: List<String> = emptyList(), val named: Map<String, String> = emptyMap()) {
    companion object {
        val NONE = Captures()
    }
}

/** [error] is set when the condition could not be evaluated; it then counts as not matched, negated or not. */
data class ConditionResult(
    val condition: Condition,
    val matched: Boolean,
    val error: String? = null,
    val captures: Captures? = null,
)

data class RuleResult(val rule: Rule, val matched: Boolean, val conditions: List<ConditionResult>, val captures: Captures) {
    val errors: List<String> get() = conditions.mapNotNull { it.error }
}

class ConditionMatcher(private val normalizer: SenderNormalizer) {

    fun evaluate(c: Condition, msg: IncomingMessage): ConditionResult {
        validate(c)?.let { return ConditionResult(c, matched = false, error = it) }
        if (c.field == Field.SIM && msg.simSlot == null) {
            return ConditionResult(c, matched = false, error = "SIM of this message is unknown")
        }
        var captures: Captures? = null
        val raw = when (c.field) {
            Field.SENDER -> matchSender(c, msg)
            Field.BODY -> if (c.op == Op.REGEX) {
                captures = findCaptures(bodyRegex(c.value), msg.body)
                captures != null
            } else {
                matchText(c.op, c.value, msg.body)
            }
            Field.SENDER_KIND -> msg.senderKind.name.equals(c.value.trim(), ignoreCase = true)
            Field.CONTACT -> msg.isKnownContact == c.value.trim().equals(CONTACT_KNOWN, ignoreCase = true)
            Field.SIM -> msg.simSlot == c.value.trim().toInt()
        }
        val matched = raw != c.negate
        return ConditionResult(c, matched, captures = captures.takeIf { matched && !c.negate })
    }

    private fun matchSender(c: Condition, msg: IncomingMessage): Boolean {
        val candidates = listOf(msg.senderRaw.trim(), msg.senderNormalized).distinct()
        return when (c.op) {
            Op.EQUALS -> senderEquals(c.value, msg)
            Op.ANY_OF -> lines(c.value).any { senderEquals(it, msg) }
            Op.REGEX -> {
                val regex = Regex(c.value, RegexOption.IGNORE_CASE)
                candidates.any { regex.containsMatchIn(it) }
            }
            Op.STARTS_WITH, Op.ENDS_WITH, Op.CONTAINS -> {
                val values = buildList {
                    val v = c.value.trim()
                    add(v)
                    // "050" should also match "+97250…".
                    if (c.op == Op.STARTS_WITH && msg.senderKind == SenderKind.NUMBER &&
                        v.startsWith("0") && !v.startsWith("00")
                    ) {
                        add(normalizer.countryCode + v.drop(1).filter(Char::isDigit))
                    }
                }
                values.any { v -> candidates.any { matchText(c.op, v, it) } }
            }
        }
    }

    private fun senderEquals(value: String, msg: IncomingMessage): Boolean {
        val v = value.trim()
        return v.equals(msg.senderRaw.trim(), ignoreCase = true) ||
            normalizer.normalize(v).equals(msg.senderNormalized, ignoreCase = true)
    }

    private fun matchText(op: Op, value: String, text: String): Boolean = when (op) {
        Op.EQUALS -> text.trim().equals(value.trim(), ignoreCase = true)
        Op.STARTS_WITH -> text.trimStart().startsWith(value, ignoreCase = true)
        Op.ENDS_WITH -> text.trimEnd().endsWith(value, ignoreCase = true)
        Op.CONTAINS -> text.contains(value, ignoreCase = true)
        Op.ANY_OF -> lines(value).any { text.contains(it, ignoreCase = true) }
        Op.REGEX -> bodyRegex(value).containsMatchIn(text)
    }

    private fun findCaptures(regex: Regex, text: String): Captures? {
        val match = regex.find(text) ?: return null
        val named = NAMED_GROUP.findAll(regex.pattern).mapNotNull { g ->
            val name = g.groupValues[1]
            runCatching { (match.groups as MatchNamedGroupCollection)[name]?.value }.getOrNull()?.let { name to it }
        }.toMap()
        return Captures(match.groupValues, named)
    }

    companion object {
        const val CONTACT_KNOWN = "KNOWN"
        const val CONTACT_UNKNOWN = "UNKNOWN"
        private val NAMED_GROUP = Regex("\\(\\?<([a-zA-Z][a-zA-Z0-9]*)>")

        fun bodyRegex(pattern: String) = Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        private fun lines(value: String) = value.lines().map(String::trim).filter(String::isNotEmpty)

        /** Why this condition can never be evaluated, or null when it is fine. The rule editor refuses to save errors. */
        fun validate(c: Condition): String? {
            if (c.value.isBlank()) return "Value is empty"
            if (c.op == Op.REGEX && (c.field == Field.SENDER || c.field == Field.BODY)) {
                return runCatching { Regex(c.value) }.exceptionOrNull()
                    ?.let { "Invalid regex: ${it.message?.lineSequence()?.firstOrNull()}" }
            }
            return when (c.field) {
                Field.SENDER_KIND -> if (SenderKind.entries.none { it.name.equals(c.value.trim(), true) }) {
                    "Sender kind must be NUMBER, SHORT_CODE or ALPHANUMERIC"
                } else {
                    null
                }
                Field.CONTACT -> if (c.value.trim().uppercase() !in setOf(CONTACT_KNOWN, CONTACT_UNKNOWN)) {
                    "Contact must be KNOWN or UNKNOWN"
                } else {
                    null
                }
                Field.SIM -> if (c.value.trim().toIntOrNull() == null) "SIM must be 0 or 1" else null
                else -> null
            }
        }
    }
}

class RuleEvaluator(normalizer: SenderNormalizer) {
    private val matcher = ConditionMatcher(normalizer)

    /** Evaluates the rule's conditions regardless of [Rule.enabled]; callers filter disabled rules. */
    fun evaluate(rule: Rule, msg: IncomingMessage): RuleResult {
        val results = rule.conditions.map { matcher.evaluate(it, msg) }
        val matched = results.isNotEmpty() && when (rule.match) {
            MatchMode.ALL -> results.all { it.matched }
            MatchMode.ANY -> results.any { it.matched }
        }
        val captures = if (matched) results.firstNotNullOfOrNull { it.captures } else null
        return RuleResult(rule, matched, results, captures ?: Captures.NONE)
    }

    /** Enabled rules of one list, in evaluation order. */
    fun ordered(rules: List<Rule>, filter: (Rule) -> Boolean): List<Rule> =
        rules.filter { it.enabled && filter(it) }.sortedWith(compareBy({ it.priority }, { it.name }, { it.id }))
}
