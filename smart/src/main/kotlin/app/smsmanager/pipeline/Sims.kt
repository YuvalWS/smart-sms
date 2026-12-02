package app.smsmanager.pipeline

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

/** Translation between SIM slots (0/1, what the user sees) and Android's subscription ids. */
@SuppressLint("MissingPermission") // every call is behind canReadPhoneState(), which lint cannot follow
object Sims {
    fun slotOf(context: Context, subscriptionId: Int): Int? {
        if (subscriptionId < 0 || !canReadPhoneState(context)) return null
        return runCatching {
            context.getSystemService(SubscriptionManager::class.java)
                ?.getActiveSubscriptionInfo(subscriptionId)?.simSlotIndex
        }.getOrNull()
    }

    /**
     * The subscription to send from. A chosen [slot] that cannot be resolved returns null, so that nothing leaves
     * from the wrong SIM. With no slot: the system default for SMS, else the first active SIM.
     */
    fun subscriptionFor(context: Context, slot: Int?): Int? {
        val default = SubscriptionManager.getDefaultSmsSubscriptionId()
            .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        if (!canReadPhoneState(context)) return default.takeIf { slot == null }
        return runCatching {
            val manager = context.getSystemService(SubscriptionManager::class.java) ?: return@runCatching null
            if (slot != null) {
                manager.getActiveSubscriptionInfoForSimSlotIndex(slot)?.subscriptionId
            } else {
                default ?: manager.activeSubscriptionInfoList?.firstOrNull()?.subscriptionId
            }
        }.getOrNull()
    }

    private fun canReadPhoneState(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
}
