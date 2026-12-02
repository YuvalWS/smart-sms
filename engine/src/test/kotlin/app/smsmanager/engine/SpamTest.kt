package app.smsmanager.engine

import app.smsmanager.engine.forward.ForwardHistory
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.model.Verdict
import app.smsmanager.engine.spam.OtpDetector
import app.smsmanager.engine.spam.SpamSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpamClassifierTest {
    private val muteSender = rule("mute-sender", RuleList.SPAM, Action.MUTE, sender("PROMO"))
    private val blockLoans = rule("block-loans", RuleList.SPAM, Action.BLOCK, body("loan"))
    private val allowPromo = rule("allow", RuleList.ALLOW, Action.ALLOW, sender("PROMO"))

    private fun verdict(
        rules: List<Rule>,
        from: String = "PROMO",
        text: String = "cheap loan",
        known: Boolean = false,
        replied: Boolean = false,
        settings: SpamSettings = SpamSettings(),
    ): Verdict {
        val engine = Engine(EngineSettings(spam = settings))
        val msg = engine.message(from, text, NOW, isKnownContact = known, hasOutgoingInThread = replied)
        return engine.decide(msg, rules, emptyList(), ForwardHistory.Empty, NOW).spam.verdict
    }

    @Test
    fun `L0 allow rules win over spam rules`() {
        val v = verdict(listOf(muteSender, blockLoans, allowPromo))
        assertEquals(Action.ALLOW, v.action)
        assertEquals(0, v.layer)
        assertEquals("allow", v.ruleId)
    }

    @Test
    fun `L0 known contacts and replied threads are allowed unless switched off`() {
        assertEquals(0, verdict(listOf(blockLoans), known = true).layer)
        assertEquals(0, verdict(listOf(blockLoans), replied = true).layer)
        val off = SpamSettings(allowKnownContacts = false, allowRepliedThreads = false)
        assertEquals(Action.BLOCK, verdict(listOf(blockLoans), known = true, replied = true, settings = off).action)
    }

    @Test
    fun `L1 sender rules are checked before L2 content rules, whatever their priority`() {
        val v = verdict(listOf(blockLoans.copy(priority = -5), muteSender.copy(priority = 9)))
        assertEquals(Action.MUTE, v.action)
        assertEquals(1, v.layer)
    }

    @Test
    fun `L2 content rules`() {
        val v = verdict(listOf(muteSender, blockLoans), from = "OTHER")
        assertEquals(Action.BLOCK, v.action)
        assertEquals(2, v.layer)
        assertEquals("block-loans", v.ruleId)
    }

    @Test
    fun `priority orders rules within a layer and disabled rules are ignored`() {
        val first = rule("first", RuleList.SPAM, Action.BLOCK, sender("PROMO"), priority = 1)
        val second = muteSender.copy(priority = 2)
        assertEquals("first", verdict(listOf(second, first)).ruleId)
        assertEquals("mute-sender", verdict(listOf(second, first.copy(enabled = false))).ruleId)
    }

    @Test
    fun `default is allow`() {
        val v = verdict(listOf(muteSender, blockLoans), from = "DHL", text = "parcel")
        assertEquals(Action.ALLOW, v.action)
        assertEquals(Verdict.LAYER_DEFAULT, v.layer)
    }
}

class OtpDetectorTest {
    @Test
    fun `pure OTP messages in English and Hebrew`() {
        assertTrue(OtpDetector.isPureOtp("Your verification code is 849201"))
        assertTrue(OtpDetector.isPureOtp("קוד האימות שלך: 4821"))
    }

    @Test
    fun `a link, no keyword, no code or a long text is not a pure OTP`() {
        assertFalse(OtpDetector.isPureOtp("code 1234 https://x.co/a"))
        assertFalse(OtpDetector.isPureOtp("You owe 1234"))
        assertFalse(OtpDetector.isPureOtp("Use the code at the door"))
        assertFalse(OtpDetector.isPureOtp("code 1234 " + "x".repeat(200)))
    }

    @Test
    fun `extracts the code after the keyword`() {
        assertEquals("8812", OtpDetector.extractCode("Order 2024: your code is 8812"))
        assertNull(OtpDetector.extractCode("Order 2024 shipped"))
    }
}
