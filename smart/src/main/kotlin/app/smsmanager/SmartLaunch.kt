package app.smsmanager

import android.app.Activity
import android.content.Intent
import app.smsmanager.ui.HomeActivity

/** The one hook in Fossify's launcher path. */
object SmartLaunch {
    /**
     * While another app is the default SMS app, opens SMS Manager Home instead of Fossify's inbox (which would
     * ask to become the default). Returns true when it did, and then finishes [activity].
     */
    fun openHomeIfNotDefault(activity: Activity): Boolean {
        if (SmartGraph.isDefaultSmsApp(activity)) return false
        activity.startActivity(Intent(activity, HomeActivity::class.java))
        activity.finish()
        return true
    }
}
