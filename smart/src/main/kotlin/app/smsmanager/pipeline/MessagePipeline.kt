package app.smsmanager.pipeline

import app.smsmanager.SmartGraph
import app.smsmanager.data.ForwardLog
import app.smsmanager.data.LogStatus
import app.smsmanager.data.MessageVerdict
import app.smsmanager.data.ShadowLog
import app.smsmanager.engine.Decision
import app.smsmanager.engine.forward.LoopGuard
import app.smsmanager.engine.forward.PlanStatus
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.IncomingMessage

enum class Mode { SHADOW, DEFAULT }

data class RawSms(
    val sender: String,
    val body: String,
    val simSlot: Int?,
    val timestamp: Long,
    val providerId: Long? = null,
    val threadId: Long? = null,
)

class MessagePipeline(private val graph: SmartGraph) {

    /** Classifies one message, records the result and queues its forwards. Blocks: call off the main thread. */
    @Synchronized // so that two messages arriving together cannot both slip under the rate limit or loop guard
    fun process(sms: RawSms, mode: Mode): Decision {
        val engine = graph.engine()
        val name = graph.contacts.contactName(sms.sender)
        val addresses = listOf(sms.sender, engine.normalizer.normalize(sms.sender)).distinct()
        val message = engine.message(
            sender = sms.sender,
            body = sms.body,
            timestamp = sms.timestamp,
            simSlot = sms.simSlot,
            isKnownContact = name != null,
            hasOutgoingInThread = graph.contacts.hasOutgoing(addresses),
            contactName = name,
        ).copy(providerId = sms.providerId, threadId = sms.threadId)

        val now = System.currentTimeMillis()
        val repo = graph.repo
        val decision = engine.decide(message, repo.rules(), repo.targets(), repo.history, now)

        recordVerdict(message, decision, mode, now)
        recordAndQueue(message, decision, now)

        graph.db.shadowLog().prune(now - RETENTION_MS)
        graph.db.forwardLog().prune(now - RETENTION_MS)
        return decision
    }

    private fun recordVerdict(message: IncomingMessage, decision: Decision, mode: Mode, now: Long) {
        val v = decision.spam.verdict
        // The activity log: every message, in both modes.
        graph.db.shadowLog().insert(
            ShadowLog(
                createdAt = now,
                sender = message.senderRaw,
                body = message.body,
                simSlot = message.simSlot,
                action = v.action.name,
                layer = v.layer,
                ruleId = v.ruleId,
                reason = v.reason,
                mode = mode.name,
                forwardNote = forwardNote(decision),
            ),
        )
        if (mode == Mode.SHADOW) return
        val providerId = message.providerId ?: return
        graph.db.verdicts().upsert(
            MessageVerdict(
                providerId, isMms = false, message.threadId ?: 0, v.action.name, v.layer, v.ruleId, v.reason,
                aiConfidence = null, userOverride = "NONE", createdAt = now,
            ),
        )
        message.threadId?.let { graph.spamFolder.onVerdict(it, v, message.senderRaw, message.body, now) }
    }

    private fun forwardNote(decision: Decision): String {
        val plan = decision.forward
        return when {
            plan.deniedBy != null && plan.matchedRules.isNotEmpty() -> "Not forwarded: ${plan.deniedReason}"
            plan.forwards.isEmpty() -> ""
            else -> "Forward: " + plan.forwards.joinToString { f ->
                f.target.name + when (f.status) {
                    PlanStatus.SEND -> ""
                    PlanStatus.RATE_LIMITED -> " (rate limited)"
                    PlanStatus.LOOP -> " (skipped: repeated text)"
                    PlanStatus.SKIPPED_BLOCKED -> " (skipped: spam)"
                }
            }
        }
    }

    private fun recordAndQueue(message: IncomingMessage, decision: Decision, now: Long) {
        val plan = decision.forward
        val log = graph.db.forwardLog()
        val base = ForwardLog(
            createdAt = now, updatedAt = now, sender = message.senderRaw, ruleName = "",
            targetId = null, targetName = "", status = LogStatus.QUEUED,
        )
        if (plan.deniedBy != null) {
            // Only worth a line when something would otherwise have been forwarded. No payload is kept.
            if (plan.matchedRules.isNotEmpty()) {
                log.insert(
                    base.copy(
                        ruleName = plan.matchedRules.joinToString { it.name },
                        status = LogStatus.DENIED,
                        error = plan.deniedReason,
                    ),
                )
            }
            return
        }
        for (forward in plan.forwards) {
            val send = forward.status == PlanStatus.SEND
            val id = log.insert(
                base.copy(
                    ruleName = forward.rule.name,
                    targetId = forward.target.id,
                    targetName = forward.target.name,
                    status = when (forward.status) {
                        PlanStatus.SEND -> LogStatus.QUEUED
                        PlanStatus.RATE_LIMITED -> LogStatus.RATE_LIMITED
                        PlanStatus.LOOP -> LogStatus.LOOP
                        PlanStatus.SKIPPED_BLOCKED -> LogStatus.SKIPPED
                    },
                    error = forward.reason,
                    payload = forward.payload,
                    bodyHash = if (send) LoopGuard.bodyHash(message.body) else null,
                ),
            )
            if (send) ForwardWorker.enqueue(graph.context, id, forward.target is ForwardTarget.Webhook)
        }
    }

    private companion object {
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }
}
