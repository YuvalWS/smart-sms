@file:OptIn(ExperimentalMaterial3Api::class)

package app.smsmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.smsmanager.SmartGraph
import app.smsmanager.engine.match.ConditionMatcher
import app.smsmanager.engine.match.RuleEvaluator
import app.smsmanager.engine.match.RuleResult
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.MatchMode
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.Rule
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.spam.SpamClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private enum class RuleTab(val title: String, val list: RuleList, val help: String) {
    ALLOW("Allow", RuleList.ALLOW, "Checked first. A match is never treated as spam."),
    SENDERS("Senders", RuleList.SPAM, "Spam rules that look only at the sender, SIM or contact."),
    WORDS("Words & regex", RuleList.SPAM, "Spam rules that look at the message text."),
    FORWARD("Forward", RuleList.FORWARD, "Every matching rule forwards to its targets."),
    DENY("Never forward", RuleList.FORWARD_DENY, "A match stops all forwarding. No forwarding rule overrides it."),
    AI("AI exclude", RuleList.AI_EXCLUDE, "Messages never sent to AI. AI filtering is not built yet.");

    fun holds(rule: Rule) = rule.list == list && when (this) {
        SENDERS -> !SpamClassifier.isContentRule(rule)
        WORDS -> SpamClassifier.isContentRule(rule)
        else -> true
    }

    fun newRule(priority: Int): Rule {
        val condition = when (this) {
            WORDS -> Condition(Field.BODY, Op.CONTAINS, "")
            DENY -> Condition(Field.BODY, Op.REGEX, "")
            else -> Condition(Field.SENDER, Op.EQUALS, "")
        }
        val action = when (list) {
            RuleList.SPAM -> Action.MUTE
            RuleList.FORWARD -> Action.FORWARD
            RuleList.FORWARD_DENY -> Action.DENY
            else -> Action.ALLOW
        }
        return newRule(list, action, condition, priority)
    }
}

fun newRule(list: RuleList, action: Action, condition: Condition, priority: Int = 1000, name: String = "") =
    Rule(UUID.randomUUID().toString(), name, list, priority = priority, conditions = listOf(condition), action = action)

private fun Field.label() = when (this) {
    Field.SENDER -> "Sender"
    Field.BODY -> "Message text"
    Field.SENDER_KIND -> "Sender kind"
    Field.CONTACT -> "Contact"
    Field.SIM -> "SIM"
}

private fun Op.label() = when (this) {
    Op.EQUALS -> "equals"
    Op.STARTS_WITH -> "starts with"
    Op.ENDS_WITH -> "ends with"
    Op.CONTAINS -> "contains"
    Op.REGEX -> "matches regex"
    Op.ANY_OF -> "is any of (one per line)"
}

/** For the fields with a fixed set of values: value to label. */
private fun Field.choices(): List<Pair<String, String>>? = when (this) {
    Field.SENDER_KIND -> listOf("NUMBER" to "Phone number", "SHORT_CODE" to "Short code", "ALPHANUMERIC" to "Text ID")
    Field.CONTACT -> listOf("UNKNOWN" to "Not in contacts", "KNOWN" to "In contacts")
    Field.SIM -> listOf("0" to "SIM 1", "1" to "SIM 2")
    else -> null
}

fun Condition.describe(): String {
    val shown = field.choices()?.firstOrNull { it.first == value }?.second ?: value.replace("\n", ", ")
    val operator = if (field.choices() != null) "is" else op.label().substringBefore(" (")
    return "${field.label()} ${if (negate) "NOT " else ""}$operator $shown"
}

@Composable
fun RulesScreen(graph: SmartGraph, nav: Nav) {
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tab = RuleTab.entries[tabIndex]
    val all by remember { graph.repo.watchRules() }.collectAsState(emptyList())
    val rules = all.filter(tab::holds).sortedWith(compareBy({ it.priority }, { it.name }, { it.id }))
    val scope = rememberCoroutineScope()
    fun save(vararg changed: Rule) {
        scope.launch(Dispatchers.IO) { graph.repo.saveRules(*changed) }
    }
    fun move(from: Int, to: Int) {
        val order = rules.toMutableList().apply { add(to, removeAt(from)) }
        save(*order.mapIndexed { i, r -> r.copy(priority = i) }.toTypedArray())
    }

    SmScaffold(
        "Rules",
        onBack = nav::back,
        scroll = false,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { nav.go(Screen.RuleEdit(tab.newRule((rules.maxOfOrNull { it.priority } ?: -1) + 1), true)) },
            ) { Icon(Icons.Filled.Add, "Add rule") }
        },
    ) {
        PrimaryScrollableTabRow(selectedTabIndex = tabIndex, edgePadding = 8.dp) {
            RuleTab.entries.forEach {
                Tab(selected = it == tab, onClick = { tabIndex = it.ordinal }, text = { Text(it.title) })
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Hint(tab.help) }
            if (rules.isEmpty()) item { Text("No rules yet.") }
            itemsIndexed(rules, key = { _, r -> r.id }) { index, rule ->
                Card(Modifier.fillMaxWidth().clickable { nav.go(Screen.RuleEdit(rule, false)) }) {
                    Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(rule.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Switch(rule.enabled, { save(rule.copy(enabled = it)) })
                        }
                        val joiner = if (rule.match == MatchMode.ALL) " and " else " or "
                        Hint(rule.conditions.joinToString(joiner) { it.describe() })
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(rule.action.name, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            IconButton(onClick = { move(index, index - 1) }, enabled = index > 0) {
                                Icon(Icons.Filled.KeyboardArrowUp, "Move up")
                            }
                            IconButton(onClick = { move(index, index + 1) }, enabled = index < rules.lastIndex) {
                                Icon(Icons.Filled.KeyboardArrowDown, "Move down")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConditionEditor(condition: Condition, removable: Boolean, onChange: (Condition) -> Unit, onRemove: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dropdown("Field", Field.entries, condition.field, { it.label() }, Modifier.weight(1f)) { field ->
                if (field != condition.field) {
                    val first = field.choices()?.first()?.first
                    val keep = field.choices() == null && condition.field.choices() == null
                    onChange(
                        condition.copy(
                            field = field,
                            op = if (first != null) Op.EQUALS else condition.op,
                            value = first ?: if (keep) condition.value else "",
                        ),
                    )
                }
            }
            if (removable) IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, "Remove condition") }
        }
        val choices = condition.field.choices()
        if (choices != null) {
            Dropdown("Is", choices, choices.firstOrNull { it.first == condition.value } ?: choices.first(), { it.second }) {
                onChange(condition.copy(value = it.first))
            }
        } else {
            Dropdown("Operator", Op.entries, condition.op, { it.label() }) { onChange(condition.copy(op = it)) }
            OutlinedTextField(
                value = condition.value,
                onValueChange = { onChange(condition.copy(value = it)) },
                label = { Text("Value") },
                singleLine = condition.op != Op.ANY_OF,
                modifier = Modifier.fillMaxWidth(),
            )
            if (condition.value.isNotEmpty()) ConditionMatcher.validate(condition)?.let { ErrorText(it) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(condition.negate, { onChange(condition.copy(negate = it)) })
            Text("Negate (NOT)")
        }
    }
}

@Composable
fun RuleEditorScreen(graph: SmartGraph, nav: Nav, screen: Screen.RuleEdit) {
    val original = screen.rule
    var name by remember { mutableStateOf(original.name) }
    var enabled by remember { mutableStateOf(original.enabled) }
    var match by remember { mutableStateOf(original.match) }
    var action by remember { mutableStateOf(original.action) }
    var forwardHidden by remember { mutableStateOf(original.forwardHidden) }
    val conditions = remember { mutableStateListOf<Condition>().apply { addAll(original.conditions) } }
    val targetIds = remember { mutableStateListOf<String>().apply { addAll(original.targetIds) } }
    val targets by remember { graph.repo.watchTargets() }.collectAsState(emptyList())
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val draft = original.copy(
        name = name.trim(), enabled = enabled, match = match, action = action, forwardHidden = forwardHidden,
        conditions = conditions.toList(), targetIds = targetIds.toList(),
    )
    val problem = when {
        draft.name.isEmpty() -> "Give the rule a name"
        draft.conditions.isEmpty() -> "Add a condition"
        draft.conditions.any { ConditionMatcher.validate(it) != null } -> "Fix the conditions"
        draft.list == RuleList.FORWARD && targets.none { it.id in draft.targetIds } -> "Choose a target"
        else -> null
    }

    SmScaffold(if (screen.isNew) "New rule" else "Edit rule", onBack = nav::back) {
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SwitchRow("Enabled", enabled) { enabled = it }
        if (original.list == RuleList.SPAM) {
            Chips(listOf(Action.MUTE, Action.BLOCK), action, { if (it == Action.MUTE) "Mute" else "Block (hide)" }) {
                action = it
            }
        }
        if (conditions.size > 1) {
            Chips(MatchMode.entries, match, { if (it == MatchMode.ALL) "All conditions" else "Any condition" }) { match = it }
        }
        conditions.forEachIndexed { index, condition ->
            ConditionEditor(
                condition,
                removable = conditions.size > 1,
                onChange = { conditions[index] = it },
                onRemove = { conditions.removeAt(index) },
            )
        }
        TextButton(onClick = { conditions.add(Condition(Field.BODY, Op.CONTAINS, "")) }) { Text("Add condition") }

        if (original.list == RuleList.FORWARD) {
            SectionCard("Forward to") {
                if (targets.isEmpty()) Hint("No targets yet.")
                targets.forEach { target ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(target.id in targetIds, { on -> if (on) targetIds.add(target.id) else targetIds.remove(target.id) })
                        Text(target.name)
                    }
                }
                SwitchRow("Also forward messages blocked as spam", forwardHidden) { forwardHidden = it }
                if (targets.isEmpty()) {
                    TextButton(onClick = { nav.go(Screen.Targets) }) { Text("Create a target (save the rule afterwards)") }
                }
            }
        }

        TestSample(graph, draft)

        if (problem != null) Hint(problem)
        Button(
            // Leave only after the write: leaving cancels this screen's scope.
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { graph.repo.saveRules(draft) }
                    nav.back()
                }
            },
            enabled = problem == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save") }
        if (!screen.isNew) {
            OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) { Text("Delete rule") }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Delete rule?",
            "\"${original.name}\" is removed. Messages are not affected.",
            "Delete",
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    withContext(Dispatchers.IO) { graph.repo.deleteRule(original.id) }
                    nav.back()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun TestSample(graph: SmartGraph, draft: Rule) {
    var sender by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    SectionCard("Test against a sample") {
        OutlinedTextField(sender, { sender = it }, label = { Text("Sender") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Message") }, modifier = Modifier.fillMaxWidth())
        if (sender.isNotEmpty() || body.isNotEmpty()) {
            val engine = remember { graph.engine() }
            val result = RuleEvaluator(engine.normalizer).evaluate(draft, engine.message(sender, body, 0, simSlot = 0))
            Text(if (result.matched) "✓ Matches" else "✗ Does not match", style = MaterialTheme.typography.titleSmall)
            RuleResultDetails(result)
        }
    }
}

@Composable
fun RuleResultDetails(result: RuleResult) {
    result.conditions.forEach {
        Hint("${if (it.matched) "✓" else "✗"} ${it.condition.describe()}" + (it.error?.let { e -> " ($e)" } ?: ""))
    }
    result.captures.indexed.drop(1).forEachIndexed { i, value -> Hint("match.${i + 1} = $value") }
    result.captures.named.forEach { (name, value) -> Hint("match.$name = $value") }
}
