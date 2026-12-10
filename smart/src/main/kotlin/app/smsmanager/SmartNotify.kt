package app.smsmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object SmartNotify {
    private const val MUTED_CHANNEL = "muted_messages"

    /** Messages a "mute" rule matched: listed in the shade, but no sound, vibration or pop-up. Returns its id. */
    fun mutedChannel(context: Context): String {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(MUTED_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(MUTED_CHANNEL, "Muted messages", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Messages that a mute rule matched"
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }
        return MUTED_CHANNEL
    }
}
