package com.zsk.zcleaner.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.access.RunningApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun openInfo(context: Context, pkg: String) {
    runCatching { context.startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) }
}

@Composable
fun MemoryScreen(graph: Graph, nav: Nav) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val level by graph.access.level.collectAsStateWithLifecycle()
    var turn by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<RunningApp>?>(null) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var result by remember { mutableStateOf<String?>(null) }
    val memory = remember(turn) { graph.apps.memory() }
    LaunchedEffect(level, turn) {
        val now = withContext(Dispatchers.IO) { graph.apps.running() }
        apps = now
        // Only at first: closing one app must not tick the ones left out.
        val idle = now.filter { it.idle }.mapTo(HashSet()) { it.pkg }
        picked = if (turn == 0) idle else picked intersect idle
    }
    val idle = apps.orEmpty().filter { it.idle }
    val busy = apps.orEmpty().filter { !it.idle }
    Page("Memory", nav::back, button = if (level == Level.NORMAL) ({ BigButton("Connect ADB to close apps") { nav.go(Screen.Access) } }) else {
        {
            BigButton(if (picked.isEmpty()) "Nothing picked" else if (picked.size == 1) "Close 1 app" else "Close ${picked.size} apps", enabled = picked.isNotEmpty()) {
                val closing = picked
                picked = emptySet()
                scope.launch {
                    val before = graph.apps.memory().used
                    withContext(Dispatchers.IO) { graph.apps.close(closing) }
                    delay(1_200)
                    val back = before - graph.apps.memory().used
                    result = if (back > 0) "${bytes(back)} back" else "Android already took that memory back"
                    turn++
                }
            }
        }
    }) { padding ->
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item("card") {
                Column(Modifier.fillMaxWidth().background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(20.dp)) {
                    Text("${memory.percent}%", color = c.onPrimaryContainer, style = MaterialTheme.typography.displayMedium)
                    Text(result ?: "${bytes(memory.used)} of ${bytes(memory.total)} in use", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                    val bars = apps.orEmpty().take(6)
                    if (bars.isNotEmpty()) Row(Modifier.fillMaxWidth().height(170.dp).padding(top = 20.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
                        bars.forEach { app ->
                            val height by animateFloatAsState((app.bytes.toFloat() / bars.first().bytes).coerceIn(.12f, 1f), MaterialTheme.motionScheme.slowSpatialSpec(), label = "bar")
                            Box(
                                Modifier.weight(1f).fillMaxHeight(height.coerceIn(0f, 1f)).background(if (app.pkg in picked) c.primary else c.onPrimaryContainer.copy(alpha = .3f), RoundedCornerShape(16.dp)).padding(6.dp), Alignment.BottomCenter,
                            ) { AppIcon(app.pkg, Modifier.size(28.dp)) }
                        }
                    }
                }
            }
            if (level == Level.NORMAL) {
                item("why") {
                    Label("What Android allows")
                    InfoRow("Only ADB or root can close other apps", "Since Android 14 no normal app can. These were used last; open one to stop it yourself.", Icons.memory)
                    Label("Used last")
                }
                item("recent") { RecentApps(graph) { openInfo(context, it) } }
            } else if (apps == null) item("wait") { Box(Modifier.height(200.dp)) { Waiting("Asking Android") } }
            else {
                item("idle") {
                    Row(Modifier.padding(top = 10.dp, bottom = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label(if (idle.isEmpty()) "No idle apps" else "Idle, safe to close") }
                        if (idle.isNotEmpty()) {
                            SmallButton("All") { picked = idle.mapTo(HashSet()) { it.pkg } }
                            SmallButton("None") { picked = emptySet() }
                        }
                    }
                }
                itemsIndexed(idle, { _, a -> a.pkg }) { i, app ->
                    val on = app.pkg in picked
                    Box(Modifier.animateItem().clip(rowShape(i == 0, i == idle.lastIndex)).toggleable(on, role = Role.Checkbox) { picked = if (on) picked - app.pkg else picked + app.pkg }) {
                        InfoRow(app.label, "Up to ${bytes(app.bytes)}", first = i == 0, last = i == idle.lastIndex) { Tick(on) }
                    }
                }
                item("busy") {
                    Label("Working now, left alone")
                    InfoRow("${busy.size} apps", "Playing, showing, or needed by your phone. Android reopens what it needs, so closing apps does not make a phone faster.", Icons.lock)
                }
            }
        }
    }
}

@Composable
private fun RecentApps(graph: Graph, onOpen: (String) -> Unit) {
    val recent by produceState(emptyList<AppInfo>()) {
        value = withContext(Dispatchers.IO) { graph.apps.list().filter { it.lastUsed > 0 && !it.system }.sortedByDescending { it.lastUsed }.take(8) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        recent.forEachIndexed { i, app ->
            InfoRow(app.label, null, first = i == 0, last = i == recent.lastIndex, onClick = { onOpen(app.pkg) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
        }
    }
}
