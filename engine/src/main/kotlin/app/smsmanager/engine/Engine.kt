package app.smsmanager.engine

import app.smsmanager.engine.forward.ForwardHistory
import app.smsmanager.engine.forward.ForwardPlan
import app.smsmanager.engine.forward.ForwardPlanner
import app.smsmanager.engine.forward.LoopGuard
import app.smsmanager.engine.forward.RateLimiter
import app.smsmanager.engine.match.RuleEvaluator
import app.smsmanager.engine.match.SenderNormalizer
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.IncomingMessage
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.spam.SpamClassifier
import app.smsmanager.engine.spam.SpamResult
import app.smsmanager.engine.spam.SpamSettings

data class EngineSettings(
    val countryCode: String = SenderNormalizer.DEFAULT_COUNTRY_CODE,
    val spam: SpamSettings = SpamSettings(),
    val rateLimitPerHour: Int = RateLimiter.DEFAULT_PER_HOUR,
)

data class Decision(val spam: SpamResult, val forward: ForwardPlan)

/** The whole deterministic pipeline; the receiver, the tester and the debug hook all go through here. */
class Engine(settings: EngineSettings = EngineSettings()) {
    val normalizer = SenderNormalizer(settings.countryCode)
    private val evaluator = RuleEvaluator(normalizer)
    private val classifier = SpamClassifier(evaluator, settings.spam)
    private val planner = ForwardPlanner(evaluator, LoopGuard(normalizer), RateLimiter(settings.rateLimitPerHour))

    fun message(
        sender: String,
        body: String,
        timestamp: Long,
        simSlot: Int? = null,
        isKnownContact: Boolean = false,
        hasOutgoingInThread: Boolean = false,
        contactName: String? = null,
    ) = IncomingMessage(
        senderRaw = sender,
        senderNormalized = normalizer.normalize(sender),
        senderKind = normalizer.kind(sender),
        isKnownContact = isKnownContact,
        hasOutgoingInThread = hasOutgoingInThread,
        body = body,
        simSlot = simSlot,
        timestamp = timestamp,
        contactName = contactName,
    )

    /** Spam layers only, no forwarding: for checking messages that already arrived. */
    fun classify(msg: IncomingMessage, rules: List<Rule>): SpamResult = classifier.classify(msg, rules)

    fun decide(
        msg: IncomingMessage,
        rules: List<Rule>,
        targets: List<ForwardTarget>,
        history: ForwardHistory,
        now: Long,
    ): Decision {
        val spam = classifier.classify(msg, rules)
        return Decision(spam, planner.plan(msg, spam.verdict, rules, targets, history, now))
    }
}
