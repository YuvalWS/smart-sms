package app.smsmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.smsmanager.SmartGraph
import app.smsmanager.data.ThreadState
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.RuleList
import app.smsmanager.engine.model.Verdict
import app.smsmanager.pipeline.Sims
import app.smsmanager.pipeline.SmsStore
import app.smsmanager.pipeline.StoredSms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens the rule editor prefilled with "sender equals <normalized sender>". Nothing is saved until the user does. */
private fun editSenderRule(graph: SmartGraph, nav: Nav, sender: String, list: RuleList, action: Action, name: String) {
    val condition = Condition(Field.SENDER, Op.EQUALS, graph.engine().normalizer.normalize(sender))
    nav.go(Screen.RuleEdit(newRule(list, action, condition, name = "$name $sender"), isNew = true))
}

@Composable
fun SpamFolderScreen(graph: SmartGraph, nav: Nav) {
    val rows by remember { graph.db.threads().watchHidden() }.collectAsState(emptyList())
    SmScaffold("Spam folder", onBack = nav::back, scroll = false) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Hint(
                    "Conversations a block rule hid. Nothing here is deleted. A new message that is not blocked " +
                        "brings a conversation back to the inbox.",
                )
            }
            if (rows.isEmpty()) item { Text("The spam folder is empty.") }
            items(rows, key = ThreadState::threadId) { SpamFolderRow(graph, nav, it) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpamFolderRow(graph: SmartGraph, nav: Nav, row: ThreadState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun restore() = scope.launch(Dispatchers.IO) { graph.spamFolder.restore(row.threadId) }
    SectionCard {
        Hint(formatTime(row.updatedAt))
        Text(row.sender.ifEmpty { "Conversation ${row.threadId}" }, style = MaterialTheme.typography.titleSmall)
        Text(row.reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (row.snippet.isNotEmpty()) Text(row.snippet, maxLines = 3, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { SmsStore.openThread(context, row.threadId) }) { Text("Open") }
            TextButton(onClick = { restore() }) { Text("Restore") }
            TextButton(onClick = {
                restore()
                editSenderRule(graph, nav, row.sender, RuleList.ALLOW, Action.ALLOW, "Allow")
            }) { Text("Not spam…") }
            TextButton(onClick = { nav.go(Screen.Tester(row.sender, row.snippet)) }) { Text("Test") }
        }
    }
}

/** What the thread menu's "Spam & forwarding…" opens. */
@Composable
fun ThreadActionsScreen(graph: SmartGraph, nav: Nav, screen: Screen.ThreadActions) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var last by remember { mutableStateOf<StoredSms?>(null) }
    var state by remember { mutableStateOf<ThreadState?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var reloads by remember { mutableIntStateOf(0) }
    LaunchedEffect(screen.threadId, reloads) {
        withContext(Dispatchers.IO) {
            last = SmsStore.lastIncoming(context, screen.threadId)
            state = graph.spamFolder.state(screen.threadId)
        }
        loaded = true
    }

    SmScaffold("Spam & forwarding", onBack = nav::back) {
        if (!loaded) {
            CircularProgressIndicator()
            return@SmScaffold
        }
        val sms = last
        val sender = sms?.address ?: state?.sender.orEmpty()
        if (sender.isEmpty()) {
            Text("This conversation has no received messages, so there is nothing to make a rule from.")
            return@SmScaffold
        }
        SectionCard(sender) {
            if (state?.hidden == true) {
                Text("In the spam folder: ${state?.reason}", color = MaterialTheme.colorScheme.error)
                Button(onClick = {
                    scope.launch(Dispatchers.IO) { graph.spamFolder.restore(screen.threadId); reloads++ }
                }) { Text("Restore to inbox") }
            } else {
                Hint("In the inbox.")
                OutlinedButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        graph.spamFolder.hide(screen.threadId, sender, "Hidden by you", sms?.body.orEmpty())
                        reloads++
                    }
                }) { Text("Move to spam folder now") }
            }
        }
        SectionCard("Rules for this sender") {
            Hint("Each opens the rule editor filled in; nothing is saved until you press Save.")
            TextButton(onClick = { editSenderRule(graph, nav, sender, RuleList.SPAM, Action.BLOCK, "Block") }) {
                Text("Block sender (hide future messages)")
            }
            TextButton(onClick = { editSenderRule(graph, nav, sender, RuleList.SPAM, Action.MUTE, "Mute") }) {
                Text("Mute sender (no sound or pop-up)")
            }
            TextButton(onClick = { editSenderRule(graph, nav, sender, RuleList.ALLOW, Action.ALLOW, "Allow") }) {
                Text("Always allow sender")
            }
            TextButton(onClick = { editSenderRule(graph, nav, sender, RuleList.FORWARD, Action.FORWARD, "Forward") }) {
                Text("Forward messages from this sender")
            }
            TextButton(onClick = {
                editSenderRule(graph, nav, sender, RuleList.FORWARD_DENY, Action.DENY, "Never forward")
            }) { Text("Never forward this sender") }
        }
        if (sms != null) {
            SectionCard("Last message") {
                Text(sms.body, maxLines = 4, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = {
                    nav.go(Screen.Tester(sms.address, sms.body, Sims.slotOf(context, sms.subscriptionId)))
                }) { Text("Test rules on this message") }
            }
        }
    }
}

private class PastResult(val sms: StoredSms, val verdict: Verdict)

/**
 * Runs the spam rules over messages that already arrived. Read-only until "Hide" is pressed; never forwards.
 * Per conversation, only its newest received message counts (like a new message would).
 */
@Composable
fun PastCheckScreen(graph: SmartGraph, nav: Nav) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<PastResult>?>(null) }
    var applied by remember { mutableStateOf<Int?>(null) }

    fun run() = scope.launch {
        running = true
        applied = null
        results = withContext(Dispatchers.IO) {
            val engine = graph.engine()
            val rules = graph.repo.rules()
            val outgoing = mutableMapOf<String, Boolean>()
            val names = mutableMapOf<String, String?>()
            SmsStore.recentIncoming(context, PAST_LIMIT)
                .distinctBy { it.threadId }
                .map { sms ->
                    val name = names.getOrPut(sms.address) { graph.contacts.contactName(sms.address) }
                    val replied = outgoing.getOrPut(sms.address) {
                        graph.contacts.hasOutgoing(listOf(sms.address, engine.normalizer.normalize(sms.address)).distinct())
                    }
                    val msg = engine.message(
                        sender = sms.address,
                        body = sms.body,
                        timestamp = sms.date,
                        simSlot = Sims.slotOf(context, sms.subscriptionId),
                        isKnownContact = name != null,
                        hasOutgoingInThread = replied,
                        contactName = name,
                    )
                    PastResult(sms, engine.classify(msg, rules).verdict)
                }
                .filter { it.verdict.action == Action.BLOCK || it.verdict.action == Action.MUTE }
        }
        running = false
    }

    SmScaffold("Check past messages", onBack = nav::back) {
        Hint(
            "Runs your spam rules on the newest message of each conversation among the last $PAST_LIMIT received. " +
                "Nothing is forwarded. Conversations you restored yourself are left alone.",
        )
        Button(onClick = { run() }, enabled = !running) { Text(if (results == null) "Check" else "Check again") }
        if (running) CircularProgressIndicator()
        val found = results ?: return@SmScaffold
        val toHide = found.filter { it.verdict.action == Action.BLOCK }
        Text("${toHide.size} conversation(s) would be hidden, ${found.size - toHide.size} muted.")
        applied?.let { Text("Moved $it conversation(s) to the spam folder.", color = MaterialTheme.colorScheme.primary) }
        if (toHide.isNotEmpty() && applied == null) {
            Button(onClick = {
                scope.launch {
                    applied = withContext(Dispatchers.IO) {
                        toHide.count { r ->
                            if (graph.spamFolder.state(r.sms.threadId)?.restoredByUser == true) return@count false
                            graph.spamFolder.hide(r.sms.threadId, r.sms.address, r.verdict.reason, r.sms.body)
                            true
                        }
                    }
                }
            }) { Text("Hide these ${toHide.size} conversation(s)") }
        }
        Hint("Muted conversations only change how new messages alert, so there is nothing to apply for them.")
        found.forEach { r ->
            SectionCard {
                Hint(formatTime(r.sms.date))
                Text(r.sms.address, style = MaterialTheme.typography.titleSmall)
                Text(
                    verdictText(r.verdict.action.name, r.verdict.layer),
                    color = MaterialTheme.colorScheme.error,
                )
                Hint(r.verdict.reason)
                Text(r.sms.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { SmsStore.openThread(context, r.sms.threadId) }) { Text("Open") }
            }
        }
    }
}

private const val PAST_LIMIT = 300
