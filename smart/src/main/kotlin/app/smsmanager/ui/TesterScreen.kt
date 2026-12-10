package app.smsmanager.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import app.smsmanager.SmartGraph
import app.smsmanager.engine.Decision
import app.smsmanager.engine.forward.PlanStatus
import app.smsmanager.engine.match.RuleResult
import app.smsmanager.engine.model.Action
import app.smsmanager.engine.model.Verdict
import app.smsmanager.engine.spam.OtpDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [applied]: the verdict was carried out (default SMS app), not only predicted (tester, shadow mode). */
fun verdictText(action: String, layer: Int, applied: Boolean = false): String {
    val what = when (action) {
        Action.BLOCK.name -> if (applied) "Hidden" else "Would hide"
        Action.MUTE.name -> if (applied) "Muted" else "Would mute"
        else -> "Allowed"
    }
    return if (layer == Verdict.LAYER_DEFAULT) what else "$what (layer $layer)"
}

private data class Run(val decision: Decision, val oneTimeCode: Boolean)

@Composable
fun TesterScreen(graph: SmartGraph, nav: Nav, screen: Screen.Tester) {
    var sender by rememberSaveable { mutableStateOf(screen.sender) }
    var body by rememberSaveable { mutableStateOf(screen.body) }
    var sim by rememberSaveable { mutableStateOf(screen.sim ?: 0) }
    var contact by rememberSaveable { mutableStateOf(false) }
    var replied by rememberSaveable { mutableStateOf(false) }
    var run by remember { mutableStateOf<Run?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    SmScaffold("Tester", onBack = nav::back) {
        OutlinedTextField(sender, { sender = it; run = null }, label = { Text("Sender") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it; run = null }, label = { Text("Message") }, modifier = Modifier.fillMaxWidth())
        Chips(listOf(0, 1), sim, { "SIM ${it + 1}" }) { sim = it; run = null }
        SwitchRow("Sender is a known contact", contact) { contact = it; run = null }
        SwitchRow("Pretend I replied before", replied) { replied = it; run = null }
        Button(
            onClick = {
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching {
                            val engine = graph.engine()
                            val now = System.currentTimeMillis()
                            val message = engine.message(
                                sender.trim(), body, now, simSlot = sim,
                                isKnownContact = contact, hasOutgoingInThread = replied,
                            )
                            Run(
                                engine.decide(message, graph.repo.rules(), graph.repo.targets(), graph.repo.history, now),
                                OtpDetector.isPureOtp(body),
                            )
                        }
                    }
                    run = outcome.getOrNull()
                    failure = outcome.exceptionOrNull()?.let { "Could not run the rules: ${it.javaClass.simpleName}" }
                }
            },
            enabled = sender.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Run (nothing is sent)") }
        failure?.let { ErrorText(it) }
        run?.let { Results(it) }
    }
}

@Composable
private fun Results(run: Run) {
    val spam = run.decision.spam
    SectionCard("Spam") {
        Text(verdictText(spam.verdict.action.name, spam.verdict.layer), style = MaterialTheme.typography.titleSmall)
        Text(spam.verdict.reason)
        if (run.oneTimeCode) Hint("Looks like a one-time code.")
        Evaluations(spam.evaluations)
    }
    val plan = run.decision.forward
    SectionCard("Forwarding") {
        if (plan.deniedBy != null) {
            Text(plan.deniedReason.orEmpty(), color = MaterialTheme.colorScheme.error)
            if (plan.matchedRules.isNotEmpty()) Hint("Stopped: ${plan.matchedRules.joinToString { it.name }}")
        } else if (plan.forwards.isEmpty()) {
            Text("Nothing would be forwarded.")
        }
        plan.forwards.forEach {
            val status = if (it.status == PlanStatus.SEND) "Would send" else "Skipped: ${it.reason}"
            Text("${it.target.name}: $status", style = MaterialTheme.typography.titleSmall)
            Hint("Rule: ${it.rule.name}")
            Text(it.payload, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Text("Deny rules", style = MaterialTheme.typography.labelLarge)
        Evaluations(plan.denyEvaluations)
        Text("Forwarding rules", style = MaterialTheme.typography.labelLarge)
        Evaluations(plan.forwardEvaluations)
    }
}

@Composable
private fun Evaluations(results: List<RuleResult>) {
    if (results.isEmpty()) Hint("No rules checked.")
    results.forEach {
        Text("${if (it.matched) "✓" else "✗"} ${it.rule.name}", style = MaterialTheme.typography.bodyMedium)
        if (!it.matched || it.captures.indexed.size > 1) RuleResultDetails(it)
    }
}
