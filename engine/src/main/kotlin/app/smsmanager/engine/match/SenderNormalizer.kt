package app.smsmanager.engine.match

import app.smsmanager.engine.model.SenderKind

/** Sender addresses without libphonenumber: good enough to compare "050-123-4567" with "+972501234567". */
class SenderNormalizer(defaultCountryCode: String = DEFAULT_COUNTRY_CODE) {
    val countryCode: String = "+" + defaultCountryCode.filter(Char::isDigit).ifEmpty { "972" }

    fun kind(raw: String): SenderKind {
        if (raw.any(Char::isLetter)) return SenderKind.ALPHANUMERIC
        return if (raw.count(Char::isDigit) <= SHORT_CODE_MAX_DIGITS) SenderKind.SHORT_CODE else SenderKind.NUMBER
    }

    fun normalize(raw: String): String {
        val trimmed = raw.replace(INVISIBLE, "").trim()
        return when (kind(trimmed)) {
            SenderKind.ALPHANUMERIC -> trimmed.uppercase()
            SenderKind.SHORT_CODE -> trimmed.replace(SEPARATORS, "")
            SenderKind.NUMBER -> {
                val s = trimmed.replace(SEPARATORS, "")
                when {
                    s.startsWith("00") -> "+" + s.drop(2)
                    s.startsWith("0") -> countryCode + s.drop(1)
                    else -> s
                }
            }
        }
    }

    companion object {
        const val DEFAULT_COUNTRY_CODE = "+972"
        private const val SHORT_CODE_MAX_DIGITS = 6
        private val SEPARATORS = Regex("[\\s\\-().]")

        // Bidi marks that Hebrew keyboards and some carriers slip into addresses.
        private val INVISIBLE = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")

        private val DIAL_CODES = mapOf(
            "il" to "+972", "us" to "+1", "ca" to "+1", "gb" to "+44", "de" to "+49", "fr" to "+33",
            "it" to "+39", "es" to "+34", "nl" to "+31", "be" to "+32", "ch" to "+41", "at" to "+43",
            "pt" to "+351", "gr" to "+30", "cy" to "+357", "ro" to "+40", "pl" to "+48", "ru" to "+7",
            "ua" to "+380", "tr" to "+90", "in" to "+91", "au" to "+61", "br" to "+55", "za" to "+27",
        )

        fun dialCodeForCountry(iso: String?): String =
            DIAL_CODES[iso.orEmpty().lowercase()] ?: DEFAULT_COUNTRY_CODE
    }
}
