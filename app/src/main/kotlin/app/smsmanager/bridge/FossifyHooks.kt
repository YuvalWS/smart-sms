package app.smsmanager.bridge

import android.content.Context
import android.view.Menu
import android.view.MenuItem
import app.smsmanager.FossifyImport
import app.smsmanager.SmartHooks
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.extensions.config
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.models.Conversation

/**
 * The app-side half of SMS Manager's hooks: the few places that need Fossify's own types. Upstream files call
 * only into this object (and [SmartHooks]), one line each, so upstream merges stay easy. See docs/FORK.md.
 */
object FossifyHooks {
    private const val MENU_SMS_MANAGER = 0x534D0001
    private const val MENU_THREAD_RULES = 0x534D0002

    /** The inbox without the conversations in the Spam folder. Blocks: call off the main thread. */
    fun visible(context: Context, conversations: List<Conversation>): ArrayList<Conversation> {
        val hidden = SmartHooks.hiddenThreadIds(context)
        return ArrayList(if (hidden.isEmpty()) conversations else conversations.filterNot { it.threadId in hidden })
    }

    /** Main screen: adds "SMS Manager" to the menu and reloads the inbox when conversations are hidden/restored. */
    fun setupMainMenu(context: Context, menu: Menu) {
        menu.add(Menu.NONE, MENU_SMS_MANAGER, Menu.NONE, "SMS Manager: spam & forwarding")
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        val app = context.applicationContext
        SmartHooks.setOnThreadsChanged(app) { refreshConversations() }
        importFossifyBlockers(app)
    }

    fun onMainMenuItem(context: Context, item: MenuItem): Boolean {
        if (item.itemId != MENU_SMS_MANAGER) return false
        SmartHooks.openHome(context)
        return true
    }

    fun setupThreadMenu(menu: Menu) {
        if (menu.findItem(MENU_THREAD_RULES) != null) return
        menu.add(Menu.NONE, MENU_THREAD_RULES, Menu.NONE, "Spam & forwarding…")
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
    }

    fun onThreadMenuItem(context: Context, item: MenuItem, threadId: Long): Boolean {
        if (item.itemId != MENU_THREAD_RULES) return false
        SmartHooks.openThreadActions(context, threadId)
        return true
    }

    /** Fossify's blocked keywords and "block unknown numbers" dropped messages; they become rules instead. */
    fun importFossifyBlockers(context: Context) {
        ensureBackgroundThread {
            FossifyImport.importOnce(context, context.config.blockedKeywords, context.baseConfig.blockUnknownNumbers)
        }
    }
}
