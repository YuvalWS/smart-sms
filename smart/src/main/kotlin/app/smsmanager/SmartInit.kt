package app.smsmanager

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

/**
 * Runs before any other component of the app, with no edit to upstream's Application class: starts the diagnostics
 * log and records crashes there (then lets the system's handler crash the app as usual).
 */
class SmartInit : ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context ?: return true
        Logx.init(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { Logx.crash(thread, error) }
            previous?.uncaughtException(thread, error)
        }
        return true
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}
