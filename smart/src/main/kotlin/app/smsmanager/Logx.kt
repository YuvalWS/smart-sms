package app.smsmanager

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * `adb logcat -s SmsManager:*`, and the same lines in a small file the app can show and share (Diagnostics), so a
 * problem on a phone without adb can still be debugged. Log ids, counts and statuses only: never bodies, numbers or
 * secrets. Crashes are recorded with their stack trace.
 */
object Logx {
    private const val TAG = "SmsManager"
    private const val MAX_BYTES = 256 * 1024

    @Volatile private var file: File? = null
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** Called once per process from [SmartInit]. */
    fun init(context: Context) {
        file = File(context.filesDir, "diagnostics.log")
        val app = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        write("I", "process start: ${context.packageName} $app, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}")
    }

    fun i(message: String) {
        Log.i(TAG, message)
        write("I", message)
    }

    fun w(message: String) {
        Log.w(TAG, message)
        write("W", message)
    }

    /**
     * [error] is logged as its class names and stack frames only: an exception's message can quote message text,
     * so it is left out.
     */
    fun e(message: String, error: Throwable? = null) {
        val line = if (error == null) message else "$message (${error.javaClass.simpleName})"
        Log.e(TAG, line)
        write("E", if (error == null) line else line + "\n" + frames(error))
    }

    private fun frames(error: Throwable): String = buildString {
        var t: Throwable? = error
        var depth = 0
        while (t != null && depth < 4) {
            if (depth > 0) append("  caused by ${t.javaClass.name}\n")
            t.stackTrace.take(12).forEach { append("    at $it\n") }
            t = t.cause
            depth++
        }
    }.trimEnd()

    /** An uncaught exception: the full stack trace, since it is needed to find the bug. */
    fun crash(thread: Thread, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        write("F", "CRASH in thread ${thread.name}\n$trace")
    }

    /** The current log, oldest first (previous file included). */
    fun read(): String {
        val current = file ?: return ""
        val old = File(current.path + ".1")
        return buildString {
            if (old.exists()) append(old.readText())
            if (current.exists()) append(current.readText())
        }
    }

    fun clear() {
        val current = file ?: return
        synchronized(this) {
            File(current.path + ".1").delete()
            current.delete()
        }
    }

    private fun write(level: String, message: String) {
        val current = file ?: return
        runCatching {
            synchronized(this) {
                if (current.length() > MAX_BYTES) current.renameTo(File(current.path + ".1"))
                current.appendText("${time.format(Date())} $level $message\n")
            }
        }
    }
}
