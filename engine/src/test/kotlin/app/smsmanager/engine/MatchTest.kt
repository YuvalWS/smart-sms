package app.smsmanager.engine

import app.smsmanager.engine.match.ConditionMatcher
import app.smsmanager.engine.match.RuleEvaluator
import app.smsmanager.engine.match.SenderNormalizer
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.MatchMode
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.model.SenderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderNormalizerTest {
    private val n = SenderNormalizer("+972")

    @Test
    fun `local, international and 00 forms are the same number`() {
        listOf("0501234567", "+972-50-123-4567", "00972501234567", "(050) 123 4567", "‏+972501234567").forEach {
            assertEquals(it, "+972501234567", n.normalize(it))
            assertEquals(it, SenderKind.NUMBER, n.kind(it))
        }
    }

    @Test
    fun `text sender ids are alphanumeric and upper-cased`() {
        listOf("DHL", "IsraelPost", "בנק הפועלים").forEach { assertEquals(SenderKind.ALPHANUMERIC, n.kind(it)) }
        assertEquals("ISRAELPOST", n.normalize("  IsraelPost "))
    }

    @Test
    fun `short codes keep their digits`() {
        assertEquals(SenderKind.SHORT_CODE, n.kind("3011"))
        assertEquals(SenderKind.SHORT_CODE, n.kind("*6900"))
        assertEquals("3011", n.normalize("3011"))
        assertEquals("*6900", n.normalize("*6900"))
    }

    @Test
    fun `default country comes from the SIM country`() {
        assertEquals("+44", SenderNormalizer.dialCodeForCountry("GB"))
        assertEquals("+972", SenderNormalizer.dialCodeForCountry(null))
        assertEquals("+447700900123", SenderNormalizer("+44").normalize("07700 900123"))
    }
}

class RuleEvaluatorTest {
    private val engine = Engine()
    private val evaluator = RuleEvaluator(engine.normalizer)
    private val matcher = ConditionMatcher(engine.normalizer)

    private fun msg(from: String = "+972501234567", text: String = "hello", sim: Int? = 0, known: Boolean = false) =
        engine.message(from, text, NOW, simSlot = sim, isKnownContact = known)

    private fun matches(c: Condition, from: String = "+972501234567", text: String = "hello", sim: Int? = 0) =
        matcher.evaluate(c, msg(from, text, sim)).matched

    @Test
    fun `sender equals compares normalized numbers`() {
        assertTrue(matches(sender("050-123-4567")))
        assertTrue(matches(sender("dhl"), from = "DHL"))
        assertFalse(matches(sender("0501234568")))
    }

    @Test
    fun `sender operators`() {
        assertTrue(matches(sender("050", Op.STARTS_WITH)))
        assertTrue(matches(sender("4567", Op.ENDS_WITH)))
        assertTrue(matches(sender("israel", Op.CONTAINS), from = "IsraelPost"))
        assertTrue(matches(sender("(?i)^(dhl|israelpost|aliexpress)$", Op.REGEX), from = "AliExpress"))
        assertTrue(matches(sender("^\\+97250", Op.REGEX), from = "0501234567")) // normalized form
        assertTrue(matches(sender("^050", Op.REGEX), from = "0501234567")) // raw form
        assertTrue(matches(sender("DHL\n 0501234567 \n", Op.ANY_OF)))
        assertFalse(matches(sender("DHL\nUPS", Op.ANY_OF)))
    }

    @Test
    fun `body operators are case-insensitive and Hebrew-safe`() {
        assertTrue(matches(body("HELL")))
        assertTrue(matches(body("הלוואה\nהימורים", Op.ANY_OF), text = "קבל הלוואה עכשיו"))
        assertTrue(matches(body("שלום", Op.STARTS_WITH), text = "שלום לך"))
        assertTrue(matches(body("first.*second", Op.REGEX), text = "FIRST\nSECOND"))
        assertTrue(matches(body(" Hello ", Op.EQUALS)))
    }

    @Test
    fun `sender kind, contact and sim fields`() {
        assertTrue(matches(Condition(Field.SENDER_KIND, Op.EQUALS, "alphanumeric"), from = "DHL"))
        assertTrue(matches(Condition(Field.CONTACT, Op.EQUALS, "UNKNOWN")))
        assertTrue(matches(Condition(Field.SIM, Op.EQUALS, "1"), sim = 1))
        assertFalse(matches(Condition(Field.SIM, Op.EQUALS, "1"), sim = 0))
    }

    @Test
    fun `negate inverts, but never turns an unusable condition into a match`() {
        assertTrue(matches(body("bye", negate = true)))
        assertFalse(matches(body("(", Op.REGEX, negate = true)))
        assertFalse(matches(body("", negate = true)))
        assertFalse(matches(Condition(Field.SIM, Op.EQUALS, "0", negate = true), sim = null))
        assertNotNull(matcher.evaluate(body("(", Op.REGEX), msg()).error)
        assertNull(ConditionMatcher.validate(body("ok")))
    }

    @Test
    fun `ALL and ANY, and a rule without conditions never matches`() {
        val all = rule("a", RuleList.SPAM, Action.MUTE, body("hello"), body("bye"))
        assertFalse(evaluator.evaluate(all, msg()).matched)
        assertTrue(evaluator.evaluate(all.copy(match = MatchMode.ANY), msg()).matched)
        val empty = rule("e", RuleList.SPAM, Action.MUTE)
        assertFalse(evaluator.evaluate(empty, msg()).matched)
        assertFalse(evaluator.evaluate(empty.copy(match = MatchMode.ANY), msg()).matched)
    }

    @Test
    fun `the first matching body regex exposes indexed and named groups`() {
        val r = rule(
            "t", RuleList.FORWARD, Action.FORWARD,
            body("nomatch", Op.REGEX, negate = true),
            body("tracking (?<num>[A-Z]{2}\\d+)", Op.REGEX),
        )
        val result = evaluator.evaluate(r, msg(text = "Your tracking RR123456 arrived"))
        assertTrue(result.matched)
        assertEquals("RR123456", result.captures.indexed[1])
        assertEquals("RR123456", result.captures.named["num"])
    }
}
