package app.smsmanager.engine.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class SenderKind { NUMBER, SHORT_CODE, ALPHANUMERIC }

data class IncomingMessage(
    val senderRaw: String,
    val senderNormalized: String,
    val senderKind: SenderKind,
    val isKnownContact: Boolean = false,
    val hasOutgoingInThread: Boolean = false,
    val body: String,
    val simSlot: Int? = null,
    val timestamp: Long,
    val providerId: Long? = null,
    val threadId: Long? = null,
    val contactName: String? = null,
)

enum class RuleList { ALLOW, SPAM, AI_EXCLUDE, FORWARD_DENY, FORWARD }

enum class MatchMode { ALL, ANY }

enum class Action { ALLOW, MUTE, BLOCK, FORWARD, DENY }

enum class Field { SENDER, BODY, SENDER_KIND, CONTACT, SIM }

enum class Op { EQUALS, STARTS_WITH, ENDS_WITH, CONTAINS, REGEX, ANY_OF }

@Serializable
data class Condition(val field: Field, val op: Op, val value: String, val negate: Boolean = false)

@Serializable
data class Rule(
    val id: String,
    val name: String,
    val list: RuleList,
    val enabled: Boolean = true,
    val priority: Int = 0,
    val match: MatchMode = MatchMode.ALL,
    val conditions: List<Condition> = emptyList(),
    val action: Action,
    val targetIds: List<String> = emptyList(),
    val forwardHidden: Boolean = false,
)

@Serializable
sealed interface ForwardTarget {
    val id: String
    val name: String

    @Serializable
    @SerialName("webhook")
    data class Webhook(
        override val id: String,
        override val name: String,
        val url: String,
        /** A value of the form `secret:<key>` is read from the encrypted secret store at send time. */
        val headers: Map<String, String> = emptyMap(),
        val hmacSecretRef: String? = null,
        val bodyTemplate: String = DEFAULT_WEBHOOK_TEMPLATE,
        val allowLan: Boolean = false,
    ) : ForwardTarget

    @Serializable
    @SerialName("sms")
    data class Sms(
        override val id: String,
        override val name: String,
        val number: String,
        val simSlot: Int? = null,
        val template: String = DEFAULT_SMS_TEMPLATE,
    ) : ForwardTarget

    companion object {
        const val SECRET_PREFIX = "secret:"
        const val DEFAULT_SMS_TEMPLATE = "FWD {{sender}}: {{body}}"
        const val DEFAULT_WEBHOOK_TEMPLATE =
            "{\"sender\":\"{{sender}}\",\"senderKind\":\"{{senderKind}}\",\"body\":\"{{body}}\"," +
                "\"receivedAt\":\"{{timestampIso}}\",\"sim\":{{sim}},\"rule\":\"{{rule}}\",\"match\":{{matchJson}}}"
    }
}

/** Layer 0 = allow, 1 = sender, 2 = content, 3 = AI, [LAYER_DEFAULT] = nothing decided. */
data class Verdict(val action: Action, val layer: Int, val ruleId: String?, val reason: String) {
    companion object {
        const val LAYER_DEFAULT = -1
    }
}
