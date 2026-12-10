package app.smsmanager.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import app.smsmanager.SmartGraph
import app.smsmanager.engine.model.ForwardTarget
import app.smsmanager.engine.model.Rule
import kotlin.concurrent.thread

sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data object Rules : Screen
    data class RuleEdit(val rule: Rule, val isNew: Boolean) : Screen
    data object Targets : Screen
    data class TargetEdit(val target: ForwardTarget, val isNew: Boolean) : Screen
    data class Tester(val sender: String = "", val body: String = "", val sim: Int? = null) : Screen
    data object ForwardingLog : Screen
    data object SpamLog : Screen
    data object Diagnostics : Screen
    data object SpamFolder : Screen
    data class ThreadActions(val threadId: Long) : Screen
    data object PastCheck : Screen
}

/** [onExit] runs when Back is pressed on the first screen (the activity was opened straight into it). */
class Nav(start: Screen = Screen.Home, private val onExit: () -> Unit = {}) {
    val stack = mutableStateListOf(start)
    fun go(screen: Screen) {
        stack.add(screen)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else onExit()
    }
}

/** SMS Manager Home: what the launcher opens while another app is the default SMS app. */
class HomeActivity : ComponentActivity() {
    private lateinit var nav: Nav
    private val resumes = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1)
        // From a conversation's menu: only its actions; Back returns to the conversation.
        nav = Nav(if (threadId > 0) Screen.ThreadActions(threadId) else Screen.Home) { finish() }
        val graph = SmartGraph.get(this)
        thread { graph.repo.seedIfNeeded() }
        setContent {
            SmTheme {
                BackHandler(enabled = nav.stack.size > 1) { nav.back() }
                // Keeps what was typed on a screen while another one is stacked on top of it.
                val saved = rememberSaveableStateHolder()
                val screen = nav.stack.last()
                saved.SaveableStateProvider("${nav.stack.size}:${screen.javaClass.simpleName}") {
                    when (screen) {
                        Screen.Home -> HomeScreen(graph, nav, resumes.intValue)
                        Screen.Settings -> SettingsScreen(graph, nav)
                        Screen.Rules -> RulesScreen(graph, nav)
                        is Screen.RuleEdit -> RuleEditorScreen(graph, nav, screen)
                        Screen.Targets -> TargetsScreen(graph, nav)
                        is Screen.TargetEdit -> TargetEditorScreen(graph, nav, screen)
                        is Screen.Tester -> TesterScreen(graph, nav, screen)
                        Screen.ForwardingLog -> ForwardingLogScreen(graph, nav)
                        Screen.SpamLog -> SpamLogScreen(graph, nav)
                        Screen.Diagnostics -> DiagnosticsScreen(nav)
                        Screen.SpamFolder -> SpamFolderScreen(graph, nav)
                        is Screen.ThreadActions -> ThreadActionsScreen(graph, nav, screen)
                        Screen.PastCheck -> PastCheckScreen(graph, nav)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes.intValue++
    }

    companion object {
        const val EXTRA_THREAD_ID = "sm_thread_id"
    }
}

@Composable
private fun SmTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}
