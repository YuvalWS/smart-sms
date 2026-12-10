package app.smsmanager.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.smsmanager.Logx
import app.smsmanager.SmartGraph
import app.smsmanager.data.ForwardLog
import app.smsmanager.data.LogStatus
import app.smsmanager.data.ShadowLog
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Condition
import app.smsmanager.engine.model.Field
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.Op
import app.smsmanager.engine.model.RuleList
import app.smsmanager.pipeline.ForwardWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
private fun <T> LogList(title: String, nav: Nav, empty: String, rows: List<T>, key: (T) -> Long, row: @Composable (T) -> Unit) {
    SmScaffold(title, onBack = nav::back, scroll = false) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Hint("Entries are kept for 30 days.") }
            if (rows.isEmpty()) item { Text(empty) }
            items(rows, key = key) { row(it) }
        }
    }
}

@Composable
private fun LogCard(onClick: () -> Unit, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

@Composable
fun ForwardingLogScreen(graph: SmartGraph, nav: Nav) {
    val rows by remember { graph.db.forwardLog().watch() }.collectAsState(emptyList())
    LogList("Forwarding log", nav, "Nothing forwarded yet.", rows, ForwardLog::id) { ForwardRow(graph, it) }
}

@Composable
private fun ForwardRow(graph: SmartGraph, row: ForwardLog) {
    var open by rememberSaveable(row.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    LogCard(onClick = { open = !open }) {
        Hint(formatTime(row.createdAt))
        Text(
            if (row.targetName.isEmpty()) row.sender else "${row.sender} → ${row.targetName}",
            style = MaterialTheme.typography.titleSmall,
        )
        val bad = row.status == LogStatus.FAILED || row.status == LogStatus.DENIED
        Text(
            row.status.name.replace('_', ' ') + (row.httpCode?.let { " · HTTP $it" } ?: "") +
                if (row.attempt > 1) " · attempt ${row.attempt}" else "",
            color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        Hint("Rule: ${row.ruleName}")
        row.error?.let { Hint(it) }
        if (row.payload != null) {
            if (open) {
                Text(row.payload, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            } else {
                Hint("Tap to show what was sent")
            }
        }
        if (row.status == LogStatus.FAILED && row.targetId != null) {
            TextButton(
                onClick = {
                    scope.launch(Dispatchers.IO) {
                        val webhook = graph.repo.target(row.targetId) is ForwardTarget.Webhook
                        val reset = graph.db.forwardLog().transition(
                            row.id, listOf(LogStatus.FAILED), LogStatus.QUEUED, 0, null, null,
                            System.currentTimeMillis(),
                        )
                        if (reset > 0) ForwardWorker.enqueue(context, row.id, webhook)
                    }
                },
            ) { Text("Retry") }
        }
    }
}

@Composable
fun SpamLogScreen(graph: SmartGraph, nav: Nav) {
    val rows by remember { graph.db.shadowLog().watch() }.collectAsState(emptyList())
    LogList("Activity log", nav, "No messages seen yet.", rows, ShadowLog::id) { SpamRow(graph, nav, it) }
}

@Composable
private fun SpamRow(graph: SmartGraph, nav: Nav, row: ShadowLog) {
    var open by rememberSaveable(row.id) { mutableStateOf(false) }
    LogCard(onClick = { open = !open }) {
        Hint(formatTime(row.createdAt))
        Text(row.sender, style = MaterialTheme.typography.titleSmall)
        Text(
            verdictText(row.action, row.layer, applied = row.mode == "DEFAULT"),
            color = if (row.action == Action.ALLOW.name) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Hint(row.reason + if (row.mode == "SHADOW") " · shadow mode: logged only" else "")
        if (row.forwardNote.isNotEmpty()) Hint(row.forwardNote)
        Text(row.body, maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        if (open) {
            // Every shortcut opens the editor prefilled; nothing is saved silently.
            val sender = Condition(Field.SENDER, Op.EQUALS, graph.engine().normalizer.normalize(row.sender))
            fun edit(list: RuleList, action: Action, name: String) =
                nav.go(Screen.RuleEdit(newRule(list, action, sender, name = "$name ${row.sender}"), isNew = true))
            Row {
                TextButton(onClick = { nav.go(Screen.Tester(row.sender, row.body, row.simSlot)) }) { Text("Test") }
                TextButton(onClick = { edit(RuleList.FORWARD, Action.FORWARD, "Forward") }) { Text("Forward") }
                TextButton(onClick = { edit(RuleList.SPAM, Action.MUTE, "Mute") }) { Text("Mute") }
                TextButton(onClick = { edit(RuleList.SPAM, Action.BLOCK, "Block") }) { Text("Block") }
            }
        }
    }
}

/** The diagnostics file (see Logx): no message text, so it is safe to share when reporting a problem. */
@Composable
fun DiagnosticsScreen(nav: Nav) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(Logx.read()) }
    SmScaffold("Diagnostics", onBack = nav::back, scroll = false) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Hint("What the app did and any errors or crashes, newest at the bottom. It holds no message text or numbers.")
            Row {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "SMS Manager diagnostics")
                        .putExtra(Intent.EXTRA_TEXT, text.takeLast(SHARE_LIMIT))
                    context.startActivity(Intent.createChooser(send, "Share diagnostics"))
                }) { Text("Share") }
                TextButton(onClick = { text = Logx.read() }) { Text("Refresh") }
                TextButton(onClick = { Logx.clear(); text = "" }) { Text("Clear") }
            }
            val lines = remember(text) { text.lines().filter { it.isNotEmpty() }.reversed() }
            LazyColumn(Modifier.fillMaxSize(), reverseLayout = true) {
                items(lines.size) { i ->
                    val line = lines[i]
                    Text(
                        line,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (Regex("^\\S+ \\S+ [EF] ").containsMatchIn(line)) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private const val SHARE_LIMIT = 100_000
