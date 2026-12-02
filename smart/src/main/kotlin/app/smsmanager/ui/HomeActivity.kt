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
}

class Nav {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    fun go(screen: Screen) {
        stack.add(screen)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
}

/** SMS Manager Home: what the launcher opens while another app is the default SMS app. */
class HomeActivity : ComponentActivity() {
    private val nav = Nav()
    private val resumes = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes.intValue++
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
