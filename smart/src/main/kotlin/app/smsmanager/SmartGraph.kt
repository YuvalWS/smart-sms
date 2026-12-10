package app.smsmanager

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Telephony
import app.smsmanager.data.Repo
import app.smsmanager.data.SecretStore
import app.smsmanager.data.SettingsRepo
import app.smsmanager.data.SmartDb
import app.smsmanager.data.SpamFolder
import app.smsmanager.engine.Engine
import app.smsmanager.pipeline.ContactLookup
import app.smsmanager.pipeline.MessagePipeline

/**
 * Our object graph. It hangs off the process, not off an Application subclass, so Fossify's `App` stays untouched.
 */
class SmartGraph private constructor(val context: Context) {
    val db = SmartDb.open(context)
    val settings = SettingsRepo(context)
    val secrets = SecretStore(context)
    val repo = Repo(db, settings, secrets)
    val contacts = ContactLookup(context)
    val pipeline = MessagePipeline(this)

    /** Set by the inbox so that hiding or restoring a conversation reloads it. */
    @Volatile var onThreadsChanged: (() -> Unit)? = null
    val spamFolder = SpamFolder(db) { onThreadsChanged?.invoke() }

    /** Built per use so that changed settings apply at once. */
    fun engine() = Engine(settings.engineSettings())

    companion object {
        @SuppressLint("StaticFieldLeak") // holds the application context only
        @Volatile private var instance: SmartGraph? = null

        fun get(context: Context): SmartGraph = instance ?: synchronized(this) {
            instance ?: SmartGraph(context.applicationContext).also { instance = it }
        }

        fun isDefaultSmsApp(context: Context): Boolean =
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
    }
}
