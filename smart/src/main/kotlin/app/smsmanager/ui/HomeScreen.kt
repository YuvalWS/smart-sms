package app.smsmanager.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.content.ContextCompat
import app.smsmanager.SmartGraph
import app.smsmanager.engine.model.RuleList

private data class Need(val permission: String, val why: String)

private fun needs(): List<Need> = buildList {
    add(Need(Manifest.permission.RECEIVE_SMS, "Receive SMS: required, nothing works without it"))
    add(Need(Manifest.permission.READ_SMS, "Read SMS: to know which threads you replied in"))
    add(Need(Manifest.permission.READ_CONTACTS, "Contacts: so known contacts are always allowed"))
    add(Need(Manifest.permission.SEND_SMS, "Send SMS: only for SMS forwarding targets"))
    add(Need(Manifest.permission.READ_PHONE_STATE, "Phone state: to tell your two SIMs apart"))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Need(Manifest.permission.POST_NOTIFICATIONS, "Notifications"))
    }
}

private fun missing(context: Context) = needs().filter {
    ContextCompat.checkSelfPermission(context, it.permission) != PackageManager.PERMISSION_GRANTED
}

private fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
    )
}

@Composable
fun HomeScreen(graph: SmartGraph, nav: Nav, resumes: Int) {
    val context = LocalContext.current
    var granted by remember { mutableIntStateOf(0) }
    val missing = remember(resumes, granted) { missing(context) }
    val isDefault = remember(resumes) { SmartGraph.isDefaultSmsApp(context) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted++
    }
    val rules by remember { graph.repo.watchRules() }.collectAsState(emptyList())
    val targets by remember { graph.repo.watchTargets() }.collectAsState(emptyList())
    val forwarding = rules.count { it.list == RuleList.FORWARD && it.enabled }

    SmScaffold("SMS Manager", onBack = null) {
        if (isDefault) {
            SectionCard("Forwarding is paused") {
                Text(
                    "SMS Manager is the default SMS app, and this version only runs rules while another app is. " +
                        "Choose your usual messaging app again in Android's default apps settings.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else {
            SectionCard("Shadow mode") {
                Text(
                    "Your usual app stays the default. SMS Manager reads each incoming SMS, runs your rules and " +
                        "forwards. Spam verdicts are only logged: nothing is hidden, muted or deleted.",
                )
                Hint("$forwarding active forwarding rule(s), ${targets.size} target(s).")
                if (forwarding == 0 || targets.isEmpty()) {
                    Hint("Nothing is forwarded until you add a target and a forwarding rule.")
                }
            }
        }
        if (missing.isNotEmpty()) {
            SectionCard("Permissions needed") {
                missing.forEach { Text("• ${it.why}") }
                Button(onClick = { request.launch(missing.map { it.permission }.toTypedArray()) }) { Text("Grant") }
                TextButton(onClick = { openAppSettings(context) }) { Text("Open app settings") }
            }
        }
        SectionCard("Rules", onClick = { nav.go(Screen.Rules) }) { Hint("Allow, spam, forwarding and deny lists") }
        SectionCard("Forwarding targets", onClick = { nav.go(Screen.Targets) }) { Hint("Webhooks and phone numbers") }
        SectionCard("Tester", onClick = { nav.go(Screen.Tester()) }) { Hint("Try a message against your rules") }
        SectionCard("Forwarding log", onClick = { nav.go(Screen.ForwardingLog) }) { Hint("What was sent, denied or failed") }
        SectionCard("Spam log", onClick = { nav.go(Screen.SpamLog) }) { Hint("What the spam rules would mute or hide") }
        SectionCard("Settings", onClick = { nav.go(Screen.Settings) }) { Hint("Country code, allow rules, rate limit") }
        SectionCard("Keep it running") {
            Hint("If messages arrive late here, set this app's battery use to Unrestricted in app settings.")
            TextButton(onClick = { openAppSettings(context) }) { Text("Open app settings") }
        }
    }
}

@Composable
fun SettingsScreen(graph: SmartGraph, nav: Nav) {
    val settings = graph.settings
    var country by remember { mutableStateOf(settings.countryCode) }
    var contacts by remember { mutableStateOf(settings.allowKnownContacts) }
    var replied by remember { mutableStateOf(settings.allowRepliedThreads) }
    var limit by remember { mutableStateOf(settings.rateLimitPerHour.toString()) }

    SmScaffold("Settings", onBack = nav::back) {
        OutlinedTextField(
            value = country,
            onValueChange = {
                country = it
                settings.countryCode = it
            },
            label = { Text("Default country code") },
            supportingText = { Text("A leading 0 in a number is replaced by this, e.g. +972") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            singleLine = true,
        )
        SwitchRow("Always allow known contacts", contacts) {
            contacts = it
            settings.allowKnownContacts = it
        }
        SwitchRow("Always allow threads I replied to", replied) {
            replied = it
            settings.allowRepliedThreads = it
        }
        OutlinedTextField(
            value = limit,
            onValueChange = { text ->
                limit = text.filter(Char::isDigit).take(4)
                limit.toIntOrNull()?.let { settings.rateLimitPerHour = it }
            },
            label = { Text("Forwards per target per hour") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
        )
    }
}
