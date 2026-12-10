package app.smsmanager.data

import android.content.Context
import android.telephony.TelephonyManager
import androidx.core.content.edit
import app.smsmanager.engine.EngineSettings
import app.smsmanager.engine.forward.RateLimiter
import app.smsmanager.engine.match.SenderNormalizer
import app.smsmanager.engine.spam.SpamSettings

class SettingsRepo(private val context: Context) {
    private val prefs = context.getSharedPreferences("smsmanager", Context.MODE_PRIVATE)

    var countryCode: String
        get() = prefs.getString(COUNTRY, null) ?: simCountryCode()
        set(value) = prefs.edit { putString(COUNTRY, value.trim().ifEmpty { null }) }

    var allowKnownContacts: Boolean
        get() = prefs.getBoolean(ALLOW_CONTACTS, true)
        set(value) = prefs.edit { putBoolean(ALLOW_CONTACTS, value) }

    var allowRepliedThreads: Boolean
        get() = prefs.getBoolean(ALLOW_REPLIED, true)
        set(value) = prefs.edit { putBoolean(ALLOW_REPLIED, value) }

    var rateLimitPerHour: Int
        get() = prefs.getInt(RATE_LIMIT, RateLimiter.DEFAULT_PER_HOUR)
        set(value) = prefs.edit { putInt(RATE_LIMIT, value.coerceAtLeast(0)) }

    var seeded: Boolean
        get() = prefs.getBoolean(SEEDED, false)
        set(value) = prefs.edit { putBoolean(SEEDED, value) }

    /** Fossify's own blocked keywords / "block unknown" were turned into rules (Phase 2, once). */
    var fossifyBlockersImported: Boolean
        get() = prefs.getBoolean(FOSSIFY_IMPORTED, false)
        set(value) = prefs.edit { putBoolean(FOSSIFY_IMPORTED, value) }

    fun engineSettings() = EngineSettings(
        countryCode = countryCode,
        spam = SpamSettings(allowKnownContacts, allowRepliedThreads),
        rateLimitPerHour = rateLimitPerHour,
    )

    private fun simCountryCode(): String = SenderNormalizer.dialCodeForCountry(
        context.getSystemService(TelephonyManager::class.java)?.simCountryIso,
    )

    private companion object {
        const val COUNTRY = "country_code"
        const val ALLOW_CONTACTS = "allow_known_contacts"
        const val ALLOW_REPLIED = "allow_replied_threads"
        const val RATE_LIMIT = "rate_limit_per_hour"
        const val SEEDED = "defaults_seeded"
        const val FOSSIFY_IMPORTED = "fossify_blockers_imported"
    }
}
