package app.smsmanager.engine

import app.smsmanager.engine.forward.DeliveryOutcome
import app.smsmanager.engine.forward.ForwardHistory
import app.smsmanager.engine.forward.ForwardPlan
import app.smsmanager.engine.forward.LoopGuard
import app.smsmanager.engine.forward.PlanStatus
import app.smsmanager.engine.forward.RetryPolicy
import app.smsmanager.engine.forward.StrictJson
import app.smsmanager.engine.forward.Template
import app.smsmanager.engine.forward.TemplateContext
import app.smsmanager.engine.forward.WebhookSigner
import app.smsmanager.engine.forward.WebhookUrlPolicy
import app.smsmanager.engine.match.Captures
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardPlannerTest {
    private val engine = Engine()
    private val deliveries = forward("deliveries", sender("(?i)^(dhl|israelpost|aliexpress)$", Op.REGEX))

    private fun plan(
        rules: List<Rule>,
        from: String = "DHL",
        text: String = "parcel RR123 is waiting",
        targets: List<ForwardTarget> = listOf(HOOK, PHONE),
        history: ForwardHistory = ForwardHistory.Empty,
    ): ForwardPlan = engine.decide(engine.message(from, text, NOW), rules, targets, history, NOW).forward

    @Test
    fun `a matching rule sends to its target`() {
        val p = plan(listOf(deliveries))
        assertNull(p.deniedBy)
        assertEquals(listOf(PlanStatus.SEND), p.forwards.map { it.status })
        assertEquals("DHL", Json.parseToJsonElement(p.forwards[0].payload).jsonObject["sender"]!!.jsonPrimitive.content)
    }

    @Test
    fun `nothing is forwarded without a rule`() {
        assertTrue(plan(emptyList()).forwards.isEmpty())
        assertTrue(plan(Defaults.seedRules()).forwards.isEmpty())
    }

    @Test
    fun `a deny-list hit beats a matching forward rule`() {
        listOf("הסיסמה שלך שונתה", "Your bank statement", "password reset", "כרטיס אשראי חדש").forEach { text ->
            val p = plan(Defaults.seedRules() + deliveries, text = text)
            assertNotNull(text, p.deniedBy)
            assertEquals(text, listOf("deliveries"), p.matchedRules.map { it.id })
            assertTrue(text, p.forwards.isEmpty())
        }
    }

    @Test
    fun `sign-in codes are denied, parcel pickup codes are not`() {
        listOf("Your verification code is 123456", "123456 is your OTP", "קוד האימות שלך 5512").forEach {
            assertNotNull(it, plan(Defaults.seedRules() + deliveries, text = it).deniedBy)
        }
        listOf("קוד איסוף לחבילה: 4821", "Your pickup code is 4821, locker 7").forEach {
            assertNull(it, plan(Defaults.seedRules() + deliveries, text = it).deniedBy)
        }
    }

    @Test
    fun `a deny rule that cannot be evaluated stops forwarding`() {
        val broken = rule("broken", RuleList.FORWARD_DENY, Action.DENY, body("(", Op.REGEX))
        val p = plan(listOf(broken, deliveries))
        assertEquals("broken", p.deniedBy?.id)
        assertTrue(p.forwards.isEmpty())
    }

    @Test
    fun `blocked spam is not forwarded unless the rule says so`() {
        val block = rule("block", RuleList.SPAM, Action.BLOCK, sender("DHL"))
        assertEquals(PlanStatus.SKIPPED_BLOCKED, plan(listOf(block, deliveries)).forwards.single().status)
        val hidden = plan(listOf(block, deliveries.copy(forwardHidden = true)))
        assertEquals(PlanStatus.SEND, hidden.forwards.single().status)
    }

    @Test
    fun `muted messages are still forwarded`() {
        val mute = rule("mute", RuleList.SPAM, Action.MUTE, sender("DHL"))
        assertEquals(PlanStatus.SEND, plan(listOf(mute, deliveries)).forwards.single().status)
    }

    @Test
    fun `loop guard stops messages from an SMS target`() {
        val any = forward("any", body("parcel"), targets = listOf("phone"))
        val p = plan(listOf(any), from = "+972527654321")
        assertEquals(PlanStatus.LOOP, p.forwards.single().status)
    }

    @Test
    fun `loop guard stops our own prefix and repeated text`() {
        val any = forward("any", body("parcel"))
        assertEquals(PlanStatus.LOOP, plan(listOf(any), from = "+15550001111", text = "FWD DHL: parcel").forwards[0].status)
        val seen = FakeHistory(hashes = setOf(LoopGuard.bodyHash("parcel again")))
        assertEquals(PlanStatus.LOOP, plan(listOf(any), text = "parcel again", history = seen).forwards[0].status)
    }

    @Test
    fun `all matching rules fire, once per target`() {
        val a = forward("a", body("parcel"), targets = listOf("hook"))
        val b = forward("b", sender("DHL"), targets = listOf("hook", "phone"))
        val p = plan(listOf(a, b))
        assertEquals(listOf("hook", "phone"), p.forwards.map { it.target.id })
        assertEquals(listOf("a", "b"), p.forwards.map { it.rule.id })
    }

    @Test
    fun `a rule that may send wins over one that skipped the same target`() {
        val block = rule("block", RuleList.SPAM, Action.BLOCK, sender("DHL"))
        val p = plan(listOf(block, forward("a", body("parcel")), forward("b", sender("DHL")).copy(forwardHidden = true)))
        assertEquals("b", p.forwards.single().rule.id)
        assertEquals(PlanStatus.SEND, p.forwards.single().status)
    }

    @Test
    fun `rate limit is per target`() {
        val a = forward("a", body("parcel"), targets = listOf("hook", "phone"))
        val p = plan(listOf(a), history = FakeHistory(counts = mapOf("hook" to 30, "phone" to 29)))
        assertEquals(listOf(PlanStatus.RATE_LIMITED, PlanStatus.SEND), p.forwards.map { it.status })
    }

    @Test
    fun `SMS payload uses the template`() {
        val p = plan(listOf(forward("a", body("parcel"), targets = listOf("phone"))))
        assertEquals("FWD DHL: parcel RR123 is waiting", p.forwards.single().payload)
    }
}

class TemplateTest {
    private val engine = Engine()

    private fun ctx(text: String, captures: Captures = Captures.NONE, sim: Int? = null) =
        TemplateContext(engine.message("DHL", text, 0L, simSlot = sim), "r", captures)

    @Test
    fun `default webhook template escapes Hebrew, quotes and newlines`() {
        val text = "חבילה \"דחופה\"\nשורה שנייה \\ סוף"
        val json = Template.renderJson(ForwardTarget.DEFAULT_WEBHOOK_TEMPLATE, ctx(text))
        assertTrue(json, StrictJson.isValid(json))
        val o = Json.parseToJsonElement(json).jsonObject
        assertEquals(text, o["body"]!!.jsonPrimitive.content)
        assertEquals("null", o["sim"]!!.toString())
        assertEquals("1970-01-01T00:00:00Z", o["receivedAt"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an unquoted capture cannot inject JSON fields`() {
        val c = Captures(listOf("x", "1, \"admin\": true"))
        val json = Template.renderJson("{\"amount\": {{match.1}}}", ctx("b", c))
        assertEquals(setOf("amount"), Json.parseToJsonElement(json).jsonObject.keys)
        assertEquals("{\"amount\": 42}", Template.renderJson("{\"amount\": {{match.1}}}", ctx("b", Captures(listOf("x", "42")))))
    }

    @Test
    fun `message text containing placeholders is not expanded`() {
        assertEquals("{{sender}}", Template.renderText("{{body}}", ctx("{{sender}}")))
    }

    @Test
    fun `templates are validated`() {
        assertTrue(Template.validateJsonTemplate(ForwardTarget.DEFAULT_WEBHOOK_TEMPLATE).isEmpty())
        assertFalse(Template.validateJsonTemplate("{\"a\": ").isEmpty())
        assertFalse(Template.validateJsonTemplate("{\"a\": \"{{nope}}\"}").isEmpty())
        assertTrue(Template.validateJsonTemplate("{\"code\":\"{{match.code}}\",\"sim\":{{sim}}}").isEmpty())
    }

    @Test
    fun `strict json`() {
        assertTrue(StrictJson.isValid(" {\"a\":[1,-2.5e3,true,null,\"\\u05d0\"],\"b\":{}} "))
        listOf("{a:1}", "{\"a\":abc}", "{\"a\":1,}", "\"x", "{} {}", "{\"a\":\"\n\"}").forEach {
            assertFalse(it, StrictJson.isValid(it))
        }
    }
}

class WebhookTest {
    @Test
    fun `https only, except opted-in local addresses`() {
        assertNull(WebhookUrlPolicy.problem("https://example.com/h", allowLan = false))
        assertNull(WebhookUrlPolicy.problem("http://192.168.1.10:8123/api/webhook/x", allowLan = true))
        assertNull(WebhookUrlPolicy.problem("http://homeassistant.local:8123/x", allowLan = true))
        assertNull(WebhookUrlPolicy.problem("http://[fd12::1]/x", allowLan = true))
        assertNotNull(WebhookUrlPolicy.problem("http://192.168.1.10/x", allowLan = false))
        listOf(
            "http://example.com/x", "http://172.32.0.1/", "http://192.168.1.10.evil.com/", "http://8.8.8.8/",
            "http://192.168.1.1@evil.com/", "ftp://x", "nonsense",
        ).forEach { assertNotNull(it, WebhookUrlPolicy.problem(it, allowLan = true)) }
    }

    @Test
    fun `signature covers the timestamp and body`() {
        // Computed independently: HMAC-SHA256("key", "1700000000.{}")
        assertEquals(
            "sha256=" + hmac("key", "1700000000.{}"),
            WebhookSigner.signature("key", 1_700_000_000, "{}"),
        )
    }

    private fun hmac(key: String, data: String): String {
        val block = key.toByteArray().copyOf(64)
        val sha = { b: ByteArray -> java.security.MessageDigest.getInstance("SHA-256").digest(b) }
        val inner = sha(ByteArray(64) { (block[it].toInt() xor 0x36).toByte() } + data.toByteArray())
        return sha(ByteArray(64) { (block[it].toInt() xor 0x5c).toByte() } + inner).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `retry policy`() {
        assertEquals(DeliveryOutcome.SUCCESS, RetryPolicy.forHttp(204))
        listOf(400, 401, 404, 302).forEach { assertEquals(DeliveryOutcome.PERMANENT_FAILURE, RetryPolicy.forHttp(it)) }
        listOf(408, 429, 500, 503).forEach { assertEquals(DeliveryOutcome.RETRY, RetryPolicy.forHttp(it)) }
    }

    @Test
    fun `rules and targets survive JSON storage`() {
        val r = forward("a", body("x", Op.REGEX))
        assertEquals(r, Json.decodeFromString<Rule>(Json.encodeToString(r)))
        listOf<ForwardTarget>(HOOK, PHONE).forEach {
            assertEquals(it, Json.decodeFromString<ForwardTarget>(Json.encodeToString<ForwardTarget>(it)))
        }
    }
}
