package app.smsmanager.pipeline

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import app.smsmanager.Logx

data class StoredSms(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val date: Long,
    val subscriptionId: Int,
)

/** Read-only access to the SMS store, plus links into Fossify's screens. Never writes or deletes. */
object SmsStore {
    private val COLUMNS = arrayOf(
        Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
        Telephony.Sms.DATE, Telephony.Sms.SUBSCRIPTION_ID,
    )

    /** The newest received SMS, newest first. Blocks. */
    fun recentIncoming(context: Context, limit: Int): List<StoredSms> =
        query(context, "${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_INBOX}", null, limit)

    /** The newest received SMS in one conversation, or null. Blocks. */
    fun lastIncoming(context: Context, threadId: Long): StoredSms? = query(
        context,
        "${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_INBOX} AND ${Telephony.Sms.THREAD_ID} = ?",
        arrayOf(threadId.toString()),
        1,
    ).firstOrNull()

    private fun query(context: Context, selection: String, args: Array<String>?, limit: Int): List<StoredSms> =
        runCatching {
            val rows = mutableListOf<StoredSms>()
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI, COLUMNS, selection, args, "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                while (rows.size < limit && c.moveToNext()) {
                    rows += StoredSms(
                        id = c.getLong(0),
                        threadId = c.getLong(1),
                        address = c.getString(2).orEmpty(),
                        body = c.getString(3).orEmpty(),
                        date = c.getLong(4),
                        subscriptionId = if (c.isNull(5)) -1 else c.getInt(5),
                    )
                }
            }
            rows
        }.onFailure { Logx.e("Reading the SMS store failed", it) }.getOrDefault(emptyList())

    /** Fossify's conversation screen (same app, so it is addressed by class name: :smart cannot see :app). */
    fun openThread(context: Context, threadId: Long) {
        context.startActivity(
            Intent().setClassName(context.packageName, "org.fossify.messages.activities.ThreadActivity")
                .putExtra("thread_id", threadId),
        )
    }

    fun openInbox(context: Context) {
        context.startActivity(
            Intent().setClassName(context.packageName, "org.fossify.messages.activities.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }
}
