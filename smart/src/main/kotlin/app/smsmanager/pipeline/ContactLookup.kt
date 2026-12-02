package app.smsmanager.pipeline

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import app.smsmanager.Logx

/** Read-only questions about a sender. Without the permission, or on any error, the answer is "no". */
class ContactLookup(private val context: Context) {

    fun contactName(address: String): String? {
        if (address.any(Char::isLetter) || !granted(Manifest.permission.READ_CONTACTS)) return null
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.onFailure { Logx.e("Contact lookup failed", it) }.getOrNull()
    }

    /** Has the user ever sent an SMS to this sender, or in a thread where this sender wrote? */
    fun hasOutgoing(addresses: List<String>): Boolean {
        if (!granted(Manifest.permission.READ_SMS) || addresses.isEmpty()) return false
        return runCatching {
            val threads = mutableSetOf<Long>()
            val marks = addresses.joinToString(",") { "?" }
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.TYPE),
                "${Telephony.Sms.ADDRESS} IN ($marks)",
                addresses.toTypedArray(),
                null,
            )?.use {
                while (it.moveToNext()) {
                    if (it.getInt(1) == Telephony.Sms.MESSAGE_TYPE_SENT) return@runCatching true
                    threads += it.getLong(0)
                }
            }
            threads.isNotEmpty() && anySentIn(threads)
        }.onFailure { Logx.e("Reply lookup failed", it) }.getOrDefault(false)
    }

    private fun anySentIn(threads: Set<Long>): Boolean = context.contentResolver.query(
        Telephony.Sms.CONTENT_URI,
        arrayOf(Telephony.Sms.THREAD_ID),
        "${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_SENT} AND " +
            "${Telephony.Sms.THREAD_ID} IN (${threads.joinToString(",")})",
        null,
        null,
    )?.use { it.moveToFirst() } ?: false

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
