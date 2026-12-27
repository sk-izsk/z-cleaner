package com.zsk.zcleaner.ui

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.util.LruCache
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.remote.Protected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val icons = LruCache<String, ImageBitmap>(200)

@Composable
fun AppIcon(pkg: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon by produceState(icons.get(pkg), pkg) {
        value = icons.get(pkg)
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap().also { icons.put(pkg, it) } }.getOrNull()
        }
    }
    Box(modifier) { icon?.let { Image(it, null, Modifier.matchParentSize()) } }
}

private enum class Sort(val title: String) { SIZE("Biggest"), UNUSED("Longest unused"), CACHE("Most cache") }

@Composable
fun AppsScreen(graph: Graph, nav: Nav, visits: Int) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val level by graph.access.level.collectAsStateWithLifecycle()
    var turn by remember { mutableIntStateOf(0) }
    var sort by rememberSaveable { mutableStateOf(Sort.SIZE) }
    var system by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<AppInfo?>(null) }
    val apps by produceState<List<AppInfo>?>(null, visits, turn) { value = withContext(Dispatchers.IO) { graph.apps.list() + graph.apps.removed() } }
    fun act(step: suspend () -> Boolean) {
        scope.launch {
            Toast.makeText(context, if (step()) "Done" else "Android refused that", Toast.LENGTH_SHORT).show()
            turn++
        }
    }
    val hasUsage = remember(visits) { graph.apps.hasUsage }
    val untouchable = remember(visits) { graph.apps.untouchable() }
    val shown = remember(apps, sort, system) {
        apps.orEmpty().filter { it.system == system }.sortedWith(
            when (sort) {
                Sort.SIZE -> compareByDescending { it.size }
                Sort.UNUSED -> compareBy { it.lastUsed }
                Sort.CACHE -> compareByDescending { it.privateCache + it.sharedCache }
            },
        )
    }
    Box(Modifier.fillMaxWidth(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).padding(top = WindowInsets.systemBars.asPaddingValues().calculateTopPadding())) {
            Row(Modifier.padding(24.dp, 12.dp, 16.dp, 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Apps", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = c.onBackground)
                FilterChip(system, { system = !system }, { Text("Preinstalled") })
            }
            Segments(Sort.entries, sort, { it.title }, Modifier.padding(horizontal = 16.dp)) { sort = it }
            if (apps == null) return@Column Waiting("Measuring apps")
            LazyColumn(Modifier.padding(top = 12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (!hasUsage) item("usage") {
                    InfoRow("See app sizes", "Allow usage access to measure them", Icons.apps, onClick = { askUsage(context) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                }
                if (hasUsage && !system) item("unused") {
                    val idle = remember(apps) { com.zsk.zcleaner.access.unused(apps.orEmpty(), untouchable, 60, System.currentTimeMillis()) }
                    Box(Modifier.padding(bottom = 9.dp)) {
                        InfoRow("Unused apps", "${idle.size} not opened for 60 days, ${bytes(idle.sumOf { it.size })}", Icons.clock, onClick = { nav.go(Screen.Unused) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                    }
                }
                itemsIndexed(shown, { _, a -> a.pkg }) { i, app ->
                    Column(Modifier.animateItem().clip(rowShape(i == 0, i == shown.lastIndex)).background(c.surfaceContainer)) {
                        Row(
                            Modifier.fillMaxWidth().clickable { open = if (open == app.pkg) null else app.pkg }.heightIn(min = 64.dp).padding(16.dp, 10.dp),
                            Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                        ) {
                            AppIcon(app.pkg, Modifier.size(40.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.titleMedium, color = c.onSurface)
                                val used = if (app.lastUsed == 0L) "Not used lately" else "Used ${DateUtils.getRelativeTimeSpanString(app.lastUsed).toString().replaceFirstChar { it.lowercase() }}"
                                Text(if (app.removed) "Uninstalled" else if (app.frozen) "Frozen" else used, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(bytes(if (sort == Sort.CACHE) app.privateCache + app.sharedCache else app.size), color = c.onSurface, style = MaterialTheme.typography.titleSmall)
                        }
                        AnimatedVisibility(open == app.pkg) {
                            FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                                if (app.removed) {
                                    if (level == Level.NORMAL) Text("Connect ADB or root to bring it back.", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                    else SmallButton("Bring back") { act { graph.apps.bringBack(app.pkg) } }
                                    return@FlowRow
                                }
                                SmallButton("App info and cache") { openInfo(context, app.pkg) }
                                if (!app.system) SmallButton("Uninstall") {
                                    context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
                                }
                                val needed = Protected.keeps(app.pkg, untouchable, app.system)
                                if (level != Level.NORMAL && (!needed || app.frozen)) {
                                    if (!app.frozen) SmallButton("Force stop") { act { graph.apps.stop(app.pkg) } }
                                    SmallButton(if (app.frozen) "Unfreeze" else "Freeze") { act { graph.apps.freeze(app.pkg, !app.frozen) } }
                                    if (app.system && !needed) SmallButton("Uninstall") { removing = app }
                                }
                                SmallButton("Never clean") { scope.launch { graph.store.update { it.copy(never = it.never + "pkg:${app.pkg}") }; open = null } }
                            }
                        }
                    }
                }
            }
        }
    }
    removing?.let { app ->
        AlertDialog(
            { removing = null },
            confirmButton = { TextButton({ removing = null; act { graph.apps.removeForUser(app.pkg) } }) { Text("Uninstall") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
            title = { Text("Uninstall ${app.label}?") },
            text = { Text("This app came with your phone. Its data is deleted, and other parts of the phone may need it. You can bring the app back from this list, but not its data. Freezing keeps the data.") },
        )
    }
}
