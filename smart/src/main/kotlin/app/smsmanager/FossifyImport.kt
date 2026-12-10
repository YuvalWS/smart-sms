package app.smsmanager

import android.content.Context
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.match.ConditionMatcher
import java.util.UUID

/**
 * Fossify's own blocked keywords and "block unknown numbers" dropped messages before they were saved. This turns
 * them into rules that only hide or mute, once. Numbers in Android's blocked list are still dropped by Android
 * itself before any app sees them.
 */
object FossifyImport {
    fun importOnce(context: Context, blockedKeywords: Collection<String>, blockUnknownNumbers: Boolean) {
        runCatching {
            val graph = SmartGraph.get(context)
            if (graph.settings.fossifyBlockersImported) return
            val keywords = blockedKeywords.map(String::trim).filter(String::isNotEmpty)
            val rules = buildList {
                if (keywords.isNotEmpty()) {
                    add(rule("Imported blocked words", Condition(Field.BODY, Op.ANY_OF, keywords.joinToString("\n")), Action.BLOCK, 1000))
                }
                if (blockUnknownNumbers) {
                    add(
                        rule(
                            "Imported: unknown senders (was \"block unknown numbers\")",
                            Condition(Field.CONTACT, Op.EQUALS, ConditionMatcher.CONTACT_UNKNOWN),
                            Action.MUTE,
                            1001,
                        ),
                    )
                }
            }
            if (rules.isNotEmpty()) graph.repo.saveRules(*rules.toTypedArray())
            graph.settings.fossifyBlockersImported = true
            Logx.i("Imported ${rules.size} rule(s) from Fossify's blockers")
        }.onFailure { Logx.e("Importing Fossify's blockers failed", it) }
    }

    private fun rule(name: String, condition: Condition, action: Action, priority: Int) = Rule(
        id = UUID.randomUUID().toString(),
        name = name,
        list = RuleList.SPAM,
        priority = priority,
        conditions = listOf(condition),
        action = action,
    )
}
