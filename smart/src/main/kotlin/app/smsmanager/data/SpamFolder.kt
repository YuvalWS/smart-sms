package app.smsmanager.data

import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Verdict

/**
 * Hiding and restoring conversations. Only our own tables change: nothing is ever removed from the SMS store.
 * All calls block: use them off the main thread. [onChanged] lets the inbox reload.
 */
class SpamFolder(private val db: SmartDb, private val onChanged: () -> Unit) {

    fun hiddenThreadIds(): Set<Long> = db.threads().hiddenIds().toSet()

    /** Called for every incoming message while we are the default app, after its verdict is stored. */
    fun onVerdict(threadId: Long, verdict: Verdict, sender: String, body: String, now: Long) {
        val current = db.threads().get(threadId)
        if (verdict.action == Action.BLOCK) {
            db.threads().upsert(
                ThreadState(threadId, hidden = true, updatedAt = now, sender, verdict.reason, snippet(body)),
            )
        } else if (current?.hidden == true) {
            // A message that is not blocked brings the conversation back to the inbox.
            db.threads().upsert(current.copy(hidden = false, updatedAt = now))
        } else {
            return
        }
        onChanged()
    }

    fun hide(threadId: Long, sender: String, reason: String, body: String, now: Long = System.currentTimeMillis()) {
        db.threads().upsert(ThreadState(threadId, hidden = true, updatedAt = now, sender, reason, snippet(body)))
        onChanged()
    }

    fun restore(threadId: Long, now: Long = System.currentTimeMillis()) {
        val current = db.threads().get(threadId) ?: ThreadState(threadId, hidden = false, updatedAt = now)
        db.threads().upsert(current.copy(hidden = false, updatedAt = now, restoredByUser = true))
        db.verdicts().overrideThread(threadId, "RESTORED")
        onChanged()
    }

    fun state(threadId: Long): ThreadState? = db.threads().get(threadId)

    private fun snippet(body: String) = body.take(SNIPPET_LENGTH)

    private companion object {
        const val SNIPPET_LENGTH = 300
    }
}
