package com.zsk.zcleaner.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.zsk.zcleaner.BuildConfig
import com.zsk.zcleaner.graph
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.widget.refreshWidgets
import java.io.File
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data class Choose(val kind: Kind) : Screen
    data object Caches : Screen
    data object Chats : Screen
    data object Duplicates : Screen
    data object Memory : Screen
    data object Access : Screen
    data object Settings : Screen
    data object Bin : Screen
}

class Nav : ViewModel() {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    /** 0 Clean, 1 Apps, 2 Storage. */
    val tab = mutableIntStateOf(0)

    fun go(screen: Screen) { if (stack.lastOrNull() != screen) stack += screen }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun home(tab: Int = 0) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        this.tab.intValue = tab
    }

    fun open(name: String?) {
        if (name == null || name == "null") return
        home(if (name == "storage") 2 else 0)
        when (name) {
            "chats" -> go(Screen.Chats)
            "duplicates" -> go(Screen.Duplicates)
            "memory" -> go(Screen.Memory)
            "bin" -> go(Screen.Bin)
        }
    }
}

class MainActivity : ComponentActivity() {
    private val nav: Nav by viewModels()
    /** Goes up each time the app comes back, so permissions are read again. */
    private val visits = mutableIntStateOf(0)

    /** Access may have changed in here, and the widgets show it. */
    override fun onStop() {
        super.onStop()
        graph.scope.launch { refreshWidgets(application) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) read(intent)
        setContent {
            val settings by graph.settings.collectAsStateWithLifecycle()
            val s = settings ?: return@setContent
            val dark = isDark(s)
            DisposableEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(bars, bars)
                onDispose {}
            }
            ZTheme(s) {
                Surface(color = MaterialTheme.colorScheme.background) { NavDisplay(nav.stack, onBack = nav::back, entryProvider = entryProvider {
                    entry<Screen.Home> { HomeScreen(graph, nav, s, visits.intValue) }
                    entry<Screen.Choose> { ChooseScreen(graph, nav, it.kind) }
                    entry<Screen.Caches> { CachesScreen(graph, nav, visits.intValue) }
                    entry<Screen.Chats> { ChatsScreen(graph, nav, s) }
                    entry<Screen.Duplicates> { DuplicatesScreen(graph, nav, s) }
                    entry<Screen.Memory> { MemoryScreen(graph, nav) }
                    entry<Screen.Access> { AccessScreen(graph, nav, visits.intValue) }
                    entry<Screen.Settings> { SettingsScreen(graph, nav, s) }
                    entry<Screen.Bin> { BinScreen(graph, nav) }
                }) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    override fun onResume() {
        super.onResume()
        graph.access.refresh()
        visits.intValue++
    }

    private fun read(intent: Intent) {
        if (BuildConfig.DEBUG) intent.getStringExtra("sandbox")?.let { path -> graph.sandbox = path.takeIf { it != "off" }?.let(::File) }
        nav.open(intent.getStringExtra("open"))
    }
}
