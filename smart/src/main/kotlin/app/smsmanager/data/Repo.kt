package app.smsmanager.data

import app.smsmanager.Logx
import app.smsmanager.engine.Defaults
import app.smsmanager.engine.forward.ForwardHistory
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.Rule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Rules and targets as engine objects. All non-Flow calls block: use them off the main thread. */
class Repo(private val db: SmartDb, private val settings: SettingsRepo, private val secrets: SecretStore) {
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun seedIfNeeded() {
        if (settings.seeded) return
        db.rules().insertIfMissing(Defaults.seedRules().map(::toRow))
        settings.seeded = true
    }

    /**
     * A stored rule that cannot be read would silently drop a deny rule, so this throws instead and nothing is
     * forwarded until it is fixed.
     */
    fun rules(): List<Rule> {
        seedIfNeeded()
        return db.rules().all().map { json.decodeFromString<Rule>(it.json) }
    }

    fun watchRules(): Flow<List<Rule>> = db.rules().watch().map { rows -> rows.mapNotNull { decode<Rule>(it.json) } }

    fun saveRules(vararg rules: Rule) = db.rules().upsert(*rules.map(::toRow).toTypedArray())

    fun deleteRule(id: String) = db.rules().delete(id)

    fun targets(): List<ForwardTarget> = db.targets().all().mapNotNull { decode<ForwardTarget>(it.json) }

    fun watchTargets(): Flow<List<ForwardTarget>> =
        db.targets().watch().map { rows -> rows.mapNotNull { decode<ForwardTarget>(it.json) } }

    fun target(id: String): ForwardTarget? = db.targets().get(id)?.let { decode<ForwardTarget>(it.json) }

    fun saveTarget(target: ForwardTarget) =
        db.targets().upsert(TargetRow(target.id, target.name, json.encodeToString<ForwardTarget>(target)))

    fun deleteTarget(id: String) {
        db.targets().delete(id)
        secrets.removeAll(secretPrefix(id))
    }

    val history: ForwardHistory = object : ForwardHistory {
        override fun countSince(targetId: String, since: Long) = db.forwardLog().countSince(targetId, since)
        override fun wasBodyForwardedSince(bodyHash: String, since: Long) =
            db.forwardLog().countBodySince(bodyHash, since) > 0
    }

    private fun toRow(rule: Rule) = RuleRow(rule.id, rule.list.name, rule.priority, json.encodeToString(rule))

    private inline fun <reified T> decode(text: String): T? =
        runCatching { json.decodeFromString<T>(text) }
            .onFailure { Logx.e("Unreadable stored ${T::class.simpleName}: ${it.javaClass.simpleName}") }
            .getOrNull()

    companion object {
        fun secretPrefix(targetId: String) = "target/$targetId/"
    }
}
