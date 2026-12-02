package app.smsmanager.engine.spam

object OtpDetector {
    private const val MAX_LENGTH = 160
    private val CODE = Regex("(?<!\\d)\\d{4,8}(?!\\d)")
    private val KEYWORD = Regex("code|otp|verification|password|קוד|אימות|סיסמה", RegexOption.IGNORE_CASE)
    private val URL = Regex("https?://|www\\.|\\b[a-z0-9-]+\\.[a-z]{2,}/", RegexOption.IGNORE_CASE)

    /** A short message that is nothing but a one-time code: has a code and an OTP keyword, and no link. */
    fun isPureOtp(body: String): Boolean =
        body.length < MAX_LENGTH && !URL.containsMatchIn(body) && extractCode(body) != null

    /** The code to offer in a "Copy code" action, or null when the message does not look like it carries one. */
    fun extractCode(body: String): String? {
        val keyword = KEYWORD.find(body) ?: return null
        val codes = CODE.findAll(body).toList()
        // Prefer the first code after the keyword ("order 2024: your code is 8812").
        return (codes.firstOrNull { it.range.first > keyword.range.first } ?: codes.firstOrNull())?.value
    }
}
