package app.smsmanager

import android.util.Log

/** `adb logcat -s SmsManager:*`. Log ids, counts and statuses only: never bodies, numbers or secrets. */
object Logx {
    private const val TAG = "SmsManager"

    fun i(message: String) {
        Log.i(TAG, message)
    }

    fun w(message: String) {
        Log.w(TAG, message)
    }

    /** Pass [error] only when its message cannot contain message text or secrets. */
    fun e(message: String, error: Throwable? = null) {
        Log.e(TAG, if (error == null) message else "$message (${error.javaClass.simpleName})")
    }
}
