package app.smsmanager.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.smsmanager.SmartGraph
import app.smsmanager.data.ForwardLog
import app.smsmanager.data.LogStatus
import app.smsmanager.data.Repo
import app.smsmanager.engine.forward.DeliveryOutcome
import app.smsmanager.engine.forward.Template
import app.smsmanager.engine.forward.TemplateContext
import app.smsmanager.engine.forward.WebhookUrlPolicy
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.pipeline.ForwardWorker
import app.smsmanager.pipeline.WebhookSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val TEST_SENDER = "SMSMANAGER"
private const val TEST_BODY = "SMS Manager test message"
private val HEADER_NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")

private fun sample(graph: SmartGraph) =
    TemplateContext(graph.engine().message(TEST_SENDER, TEST_BODY, System.currentTimeMillis()), "Test")

@Composable
fun TargetsScreen(graph: SmartGraph, nav: Nav) {
    val targets by remember { graph.repo.watchTargets() }.collectAsState(emptyList())
    SmScaffold("Forwarding targets", onBack = nav::back) {
        if (targets.isEmpty()) Text("No targets yet.")
        targets.forEach { target ->
            SectionCard(target.name, onClick = { nav.go(Screen.TargetEdit(target, false)) }) {
                Hint(
                    when (target) {
                        is ForwardTarget.Webhook -> "Webhook · ${target.url.substringBefore('?').take(60)}"
                        is ForwardTarget.Sms -> "SMS · ${target.number}"
                    },
                )
            }
        }
        Button(
            onClick = { nav.go(Screen.TargetEdit(ForwardTarget.Webhook(UUID.randomUUID().toString(), "", ""), true)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Add webhook") }
        Button(
            onClick = { nav.go(Screen.TargetEdit(ForwardTarget.Sms(UUID.randomUUID().toString(), "", ""), true)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Add phone number") }
    }
}

@Composable
fun TargetEditorScreen(graph: SmartGraph, nav: Nav, screen: Screen.TargetEdit) {
    when (val target = screen.target) {
        is ForwardTarget.Webhook -> WebhookEditor(graph, nav, target, screen.isNew)
        is ForwardTarget.Sms -> SmsEditor(graph, nav, target, screen.isNew)
    }
}

/** [ref] points at the stored secret value; [value] is a newly typed one (blank keeps the stored value). */
private data class HeaderDraft(val name: String, val ref: String?, val value: String = "")

@Composable
private fun WebhookEditor(graph: SmartGraph, nav: Nav, original: ForwardTarget.Webhook, isNew: Boolean) {
    var name by remember { mutableStateOf(original.name) }
    var url by remember { mutableStateOf(original.url) }
    var allowLan by remember { mutableStateOf(original.allowLan) }
    var template by remember { mutableStateOf(original.bodyTemplate) }
    var hmacRef by remember { mutableStateOf(original.hmacSecretRef) }
    var hmacNew by remember { mutableStateOf("") }
    val headers = remember {
        mutableStateListOf<HeaderDraft>().apply { addAll(original.headers.map { HeaderDraft(it.key, it.value) }) }
    }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val urlProblem = url.trim().takeIf { it.isNotEmpty() }?.let { WebhookUrlPolicy.problem(it, allowLan) }
    val templateProblems = Template.validateJsonTemplate(template)
    val headerProblem = when {
        headers.any { !HEADER_NAME.matches(it.name) } -> "Header names use letters, digits and dashes"
        headers.map { it.name.lowercase() }.distinct().size != headers.size -> "A header name is repeated"
        headers.any { it.ref == null && it.value.isBlank() } -> "Every header needs a value"
        headers.any { h -> h.value.any { it == '\n' || it < ' ' || it > '~' } } -> "Header values must be plain ASCII"
        else -> null
    }
    val problem = when {
        name.isBlank() -> "Give the target a name"
        url.isBlank() -> "Enter the webhook URL"
        else -> urlProblem ?: headerProblem ?: templateProblems.firstOrNull()
    }

    fun store(): ForwardTarget.Webhook {
        val prefix = Repo.secretPrefix(original.id)
        val savedHeaders = headers.associate { header ->
            val ref = if (header.value.isNotBlank()) {
                val key = "${prefix}header/${UUID.randomUUID()}"
                graph.secrets.set(key, header.value.trim())
                ForwardTarget.SECRET_PREFIX + key
            } else {
                header.ref.orEmpty()
            }
            header.name to ref
        }
        val signing = if (hmacNew.isNotBlank()) {
            val key = "${prefix}hmac"
            graph.secrets.set(key, hmacNew.trim())
            ForwardTarget.SECRET_PREFIX + key
        } else {
            hmacRef
        }
        val saved = original.copy(
            name = name.trim(), url = url.trim(), allowLan = allowLan, bodyTemplate = template,
            headers = savedHeaders, hmacSecretRef = signing,
        )
        graph.repo.saveTarget(saved)
        val used = (savedHeaders.values + listOfNotNull(signing)).map { it.removePrefix(ForwardTarget.SECRET_PREFIX) }
        graph.secrets.removeAll(prefix, keep = used.toSet())
        return saved
    }

    /** After saving, forget the typed secrets and point the drafts at the stored ones. */
    fun adopt(saved: ForwardTarget.Webhook) {
        headers.clear()
        headers.addAll(saved.headers.map { HeaderDraft(it.key, it.value) })
        hmacRef = saved.hmacSecretRef
        hmacNew = ""
    }

    SmScaffold(if (isNew) "New webhook" else "Webhook", onBack = nav::back) {
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            url, { url = it },
            label = { Text("URL") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        if (urlProblem != null) ErrorText(urlProblem)
        SwitchRow("Allow local network", allowLan, "Permits plain http to private addresses and *.local") { allowLan = it }
        OutlinedTextField(
            hmacNew, { hmacNew = it },
            label = { Text(if (hmacRef != null) "Signing secret (saved; type to replace)" else "Signing secret (optional)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (hmacRef != null) TextButton(onClick = { hmacRef = null }) { Text("Remove the saved signing secret") }
        SectionCard("Headers") {
            Hint("Values are stored encrypted and never shown again.")
            headers.forEachIndexed { index, header ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        header.name, { headers[index] = header.copy(name = it.trim()) },
                        label = { Text("Header name") }, singleLine = true, modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { headers.removeAt(index) }) { Icon(Icons.Filled.Delete, "Remove header") }
                }
                OutlinedTextField(
                    header.value, { headers[index] = header.copy(value = it) },
                    label = { Text(if (header.ref != null) "Value (saved; type to replace)" else "Value") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            TextButton(onClick = { headers.add(HeaderDraft("", null)) }) { Text("Add header") }
        }
        OutlinedTextField(template, { template = it }, label = { Text("JSON body") }, modifier = Modifier.fillMaxWidth())
        Hint(
            "Placeholders: {{sender}} {{senderKind}} {{body}} {{timestamp}} {{timestampIso}} {{sim}} {{rule}} " +
                "{{contactName}} {{match.1}} {{match.name}} {{matchJson}}",
        )
        templateProblems.forEach { ErrorText(it) }
        TextButton(onClick = { template = ForwardTarget.DEFAULT_WEBHOOK_TEMPLATE }) { Text("Reset body to default") }

        if (problem != null) Hint(problem)
        Button(
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { store() }
                    nav.back()
                }
            },
            enabled = problem == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save") }
        OutlinedButton(
            onClick = {
                result = "Sending…"
                scope.launch {
                    val (saved, delivery) = withContext(Dispatchers.IO) {
                        val saved = store()
                        val payload = Template.renderJson(saved.bodyTemplate, sample(graph))
                        saved to WebhookSender(graph.secrets).post(saved, payload)
                    }
                    adopt(saved)
                    result = if (delivery.outcome == DeliveryOutcome.SUCCESS) {
                        "Delivered (HTTP ${delivery.httpCode})"
                    } else {
                        "Failed: ${delivery.error}"
                    }
                }
            },
            enabled = problem == null && result != "Sending…",
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save and send a test") }
        result?.let { Text(it) }
        if (!isNew) DeleteTarget(graph, nav, original)
    }
}

@Composable
private fun SmsEditor(graph: SmartGraph, nav: Nav, original: ForwardTarget.Sms, isNew: Boolean) {
    var name by remember { mutableStateOf(original.name) }
    var number by remember { mutableStateOf(original.number) }
    var sim by remember { mutableStateOf(original.simSlot) }
    var template by remember { mutableStateOf(original.template) }
    var result by remember { mutableStateOf<String?>(null) }
    var confirmTest by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext

    val unknown = Template.unknownPlaceholders(template)
    val problem = when {
        name.isBlank() -> "Give the target a name"
        !Regex("\\+?[0-9 ()-]+").matches(number.trim()) || number.count(Char::isDigit) < 3 -> "Enter a phone number"
        template.isBlank() -> "The message template is empty"
        unknown.isNotEmpty() -> "Unknown placeholder {{${unknown.first()}}}"
        else -> null
    }
    fun draft() = original.copy(name = name.trim(), number = number.trim(), simSlot = sim, template = template)

    SmScaffold(if (isNew) "New phone number" else "Phone number", onBack = nav::back) {
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            number, { number = it },
            label = { Text("Number") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )
        Hint("Send from")
        Chips(listOf(null, 0, 1), sim, { if (it == null) "Default SIM" else "SIM ${it + 1}" }) { sim = it }
        OutlinedTextField(template, { template = it }, label = { Text("Message") }, modifier = Modifier.fillMaxWidth())
        Hint("Long messages are cut after 3 SMS parts. Messages from this number are never forwarded back.")
        if (problem != null) Hint(problem)
        Button(
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { graph.repo.saveTarget(draft()) }
                    nav.back()
                }
            },
            enabled = problem == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save") }
        OutlinedButton(onClick = { confirmTest = true }, enabled = problem == null, modifier = Modifier.fillMaxWidth()) {
            Text("Save and send a test SMS")
        }
        result?.let { Text(it) }
        if (!isNew) DeleteTarget(graph, nav, original)
    }
    if (confirmTest) {
        ConfirmDialog(
            "Send a test SMS?",
            "A real SMS is sent from your phone to ${number.trim()}. Your carrier may charge for it.",
            "Send",
            onConfirm = {
                confirmTest = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val saved = draft()
                        graph.repo.saveTarget(saved)
                        val now = System.currentTimeMillis()
                        val id = graph.db.forwardLog().insert(
                            ForwardLog(
                                createdAt = now, updatedAt = now, sender = TEST_SENDER, ruleName = "Test",
                                targetId = saved.id, targetName = saved.name, status = LogStatus.QUEUED,
                                payload = Template.renderText(saved.template, sample(graph)),
                            ),
                        )
                        ForwardWorker.enqueue(context, id, needsNetwork = false)
                    }
                    result = "Queued. The forwarding log shows the result."
                }
            },
            onDismiss = { confirmTest = false },
        )
    }
}

@Composable
private fun DeleteTarget(graph: SmartGraph, nav: Nav, target: ForwardTarget) {
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    TextButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Delete target") }
    if (confirm) {
        ConfirmDialog(
            "Delete target?",
            "\"${target.name}\" and its saved secrets are removed. Rules that point to it stop forwarding there.",
            "Delete",
            onConfirm = {
                confirm = false
                scope.launch {
                    withContext(Dispatchers.IO) { graph.repo.deleteTarget(target.id) }
                    nav.back()
                }
            },
            onDismiss = { confirm = false },
        )
    }
}
