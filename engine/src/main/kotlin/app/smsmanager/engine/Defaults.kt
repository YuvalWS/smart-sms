package app.smsmanager.engine

import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList

object Defaults {
    const val SENSITIVE_PATTERN = "(?i)(bank|בנק|password|סיסמה|reset|איפוס|gov\\.il|כרטיס אשראי)"

    /** Sign-in codes from services the first pattern does not name. Parcel pickup codes do not match. */
    const val SIGN_IN_CODE_PATTERN =
        "(?i)(verification code|security code|login code|sign[- ]?in code|one[- ]?time|\\bOTP\\b|\\b2FA\\b|" +
            "קוד אימות|קוד האימות|קוד כניסה|קוד הכניסה|קוד חד.?פעמי)"

    /** Seeded once on first run. The user may edit or remove them; no forwarding rules are ever seeded. */
    fun seedRules(): List<Rule> = listOf(
        deny("seed-deny-sensitive", "Banks, passwords, government", SENSITIVE_PATTERN, 0),
        deny("seed-deny-codes", "Sign-in and verification codes", SIGN_IN_CODE_PATTERN, 1),
    )

    private fun deny(id: String, name: String, pattern: String, priority: Int) = Rule(
        id = id,
        name = name,
        list = RuleList.FORWARD_DENY,
        priority = priority,
        conditions = listOf(Condition(Field.BODY, Op.REGEX, pattern)),
        action = Action.DENY,
    )
}
