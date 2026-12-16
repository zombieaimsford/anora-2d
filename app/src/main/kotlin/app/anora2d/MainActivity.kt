package app.anora2d

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Prefs.init(this)
        applyThreads()
        setContent { AnoraTheme { Box0 { App() } } }
    }
}

fun applyThreads() = Native.nSetThreads(if (Prefs.threads == 0) Runtime.getRuntime().availableProcessors() else Prefs.threads)

@Composable
fun Box0(content: @Composable () -> Unit) = androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().systemBarsPadding()) { content() }

sealed class Screen {
    object Home : Screen()
    object Settings : Screen()
    object Files : Screen()
    class Work(val ws: Workspace, val scope: CoroutineScope) : Screen()
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(Dispatchers.Default) {
            val ms = Native.nBench()
            Prefs.tier = if (ms < 140f) 2 else if (ms < 450f) 1 else 0
        }
    }
    fun open(p: Project) {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        screen = Screen.Work(Workspace(ctx, p, sc), sc)
    }
    fun close() { (screen as? Screen.Work)?.let { it.ws.release(); it.scope.cancel() }; screen = Screen.Home }
    BackHandler(enabled = screen !is Screen.Home) { if (screen is Screen.Work) close() else screen = Screen.Home }
    AnimatedContent(targetState = screen,
        transitionSpec = {
            if (Prefs.animations) (fadeIn(androidx.compose.animation.core.tween(280)) + slideInHorizontally { it / 10 }) togetherWith fadeOut(androidx.compose.animation.core.tween(180))
            else EnterTransition.None togetherWith ExitTransition.None
        }, label = "screens", contentKey = { it::class }) { s ->
        when (s) {
            is Screen.Home -> HomeScreen(onOpen = { open(it) }, onSettings = { screen = Screen.Settings }, onFiles = { screen = Screen.Files })
            is Screen.Settings -> SettingsScreen(onBack = { screen = Screen.Home })
            is Screen.Files -> FilesScreen(onBack = { screen = Screen.Home }, onPick = null)
            is Screen.Work -> WorkScreen(s.ws, onClose = { close() })
        }
    }
}
