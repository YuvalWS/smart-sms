package app.smsmanager.engine.forward

import app.smsmanager.engine.match.Captures
import app.smsmanager.engine.model.IncomingMessage
import java.time.Instant

data class TemplateContext(val message: IncomingMessage, val ruleName: String, val captures: Captures = Captures.NONE)

/** `{{placeholder}}` templates. Substitution is a single pass, so text from a message is never re-expanded. */
object Template {
    private val PLACEHOLDER = Regex("\\{\\{\\s*([A-Za-z0-9_.]+)\\s*\\}\\}")
    private val SIMPLE = setOf(
        "sender", "senderKind", "body", "timestamp", "timestampIso", "sim", "rule", "contactName", "matchJson",
    )

    fun unknownPlaceholders(template: String): List<String> =
        PLACEHOLDER.findAll(template).map { it.groupValues[1] }
            .filter { it !in SIMPLE && !(it.startsWith("match.") && it.length > "match.".length) }
            .distinct().toList()

    fun renderText(template: String, ctx: TemplateContext): String =
        PLACEHOLDER.replace(template) { value(it.groupValues[1], ctx) ?: "" }

    /**
     * Renders into JSON. Inside a string literal values are escaped. Outside one, `matchJson` is inserted as is,
     * numbers stay numbers, a missing value becomes `null` and any other text is inserted as a quoted string, so
     * a message body can never add fields to the payload.
     */
    fun renderJson(template: String, ctx: TemplateContext): String {
        val out = StringBuilder()
        var last = 0
        var inString = false
        for (m in PLACEHOLDER.findAll(template)) {
            val literal = template.substring(last, m.range.first)
            inString = scanStringState(literal, inString)
            out.append(literal)
            val name = m.groupValues[1]
            val v = value(name, ctx)
            out.append(
                when {
                    inString -> StrictJson.escape(v.orEmpty())
                    v == null -> "null"
                    name == "matchJson" -> v
                    StrictJson.isNumber(v) -> v
                    else -> StrictJson.quote(v)
                },
            )
            last = m.range.last + 1
        }
        out.append(template, last, template.length)
        return out.toString()
    }

    private fun scanStringState(literal: String, start: Boolean): Boolean {
        var inString = start
        var i = 0
        while (i < literal.length) {
            when {
                inString && literal[i] == '\\' -> i++
                literal[i] == '"' -> inString = !inString
            }
            i++
        }
        return inString
    }

    private fun value(name: String, ctx: TemplateContext): String? {
        val msg = ctx.message
        return when (name) {
            "sender" -> msg.senderRaw
            "senderKind" -> msg.senderKind.name
            "body" -> msg.body
            "timestamp" -> msg.timestamp.toString()
            "timestampIso" -> Instant.ofEpochMilli(msg.timestamp).toString()
            "sim" -> msg.simSlot?.toString()
            "rule" -> ctx.ruleName
            "contactName" -> msg.contactName
            "matchJson" -> matchJson(ctx.captures)
            else -> {
                val key = name.removePrefix("match.")
                if (key == name) return null
                val index = key.toIntOrNull()
                if (index != null) ctx.captures.indexed.getOrNull(index) else ctx.captures.named[key]
            }
        }
    }

    private fun matchJson(c: Captures): String {
        val entries = c.indexed.mapIndexed { i, v -> i.toString() to v } + c.named.map { it.key to it.value }
        return entries.joinToString(",", "{", "}") { (k, v) -> StrictJson.quote(k) + ":" + StrictJson.quote(v) }
    }

    /** Problems that would stop a webhook template from being sent; empty when it is fine. */
    fun validateJsonTemplate(template: String): List<String> {
        val problems = unknownPlaceholders(template).map { "Unknown placeholder {{$it}}" }.toMutableList()
        if (!StrictJson.isValid(renderJson(template, SAMPLE))) problems += "The rendered template is not valid JSON"
        return problems
    }

    private val SAMPLE = TemplateContext(
        IncomingMessage(
            senderRaw = "DHL",
            senderNormalized = "DHL",
            senderKind = app.smsmanager.engine.model.SenderKind.ALPHANUMERIC,
            body = "Sample \"quoted\" body\nsecond line \\ end",
            simSlot = 0,
            timestamp = 0L,
        ),
        ruleName = "Sample \"rule\"",
        captures = Captures(listOf("a\"b"), mapOf("code" to "x\ny")),
    )
}
