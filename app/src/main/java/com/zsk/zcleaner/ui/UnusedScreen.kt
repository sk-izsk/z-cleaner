package com.zsk.zcleaner.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.access.unused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun UnusedScreen(graph: Graph, nav: Nav, visits: Int) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val level by graph.access.level.collectAsStateWithLifecycle()
    var days by rememberSaveable { mutableIntStateOf(60) }
    var turn by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var queue by remember { mutableStateOf(emptyList<AppInfo>()) }
    val hasUsage = remember(visits) { graph.apps.hasUsage }
    val apps by produceState<List<AppInfo>?>(null, visits, turn) { value = withContext(Dispatchers.IO) { graph.apps.list() } }
    val untouchable = remember(visits) { graph.apps.untouchable() }
    if (!hasUsage) return Page("Unused apps", nav::back) {
        Blank("Allow usage access first", "Only Android knows when you last opened an app.", "Allow") { askUsage(context) }
    }
    val list = remember(apps, days) { unused(apps.orEmpty(), untouchable, days, System.currentTimeMillis()) }
    val chosen = list.filter { it.pkg in picked }
    // Android asks about each app itself. The next question follows when the last one closes.
    lateinit var next: (List<AppInfo>) -> Unit
    val asker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val app = queue.firstOrNull() ?: return@rememberLauncherForActivityResult
        scope.launch {
            if (withContext(Dispatchers.IO) { app.pkg !in graph.apps.present() }) graph.watch.log("Removed ${app.label}", app.size)
            next(queue.drop(1))
        }
    }
    next = { rest ->
        queue = rest
        if (rest.isEmpty()) { picked = emptySet(); turn++ }
        else @Suppress("DEPRECATION") asker.launch(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:${rest.first().pkg}")).putExtra(Intent.EXTRA_RETURN_RESULT, true))
    }
    Page("Unused apps", nav::back, button = if (list.isEmpty()) null else {
        {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (level != Level.NORMAL && chosen.isNotEmpty()) BigButton("Freeze ${chosen.size}", color = c.surfaceContainerHigh, ink = c.onSurface) {
                    picked = emptySet()
                    scope.launch { withContext(Dispatchers.IO) { chosen.forEach { graph.apps.freeze(it.pkg, true) } }; turn++ }
                }
                BigButton(if (chosen.isEmpty()) "Pick apps to remove" else "Uninstall ${chosen.size}, ${bytes(chosen.sumOf { it.size })}", enabled = chosen.isNotEmpty() && queue.isEmpty()) { next(chosen) }
            }
        }
    }) { padding ->
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item("period") { Segments(listOf(30, 60, 180), days, { "$it days" }, Modifier.padding(bottom = 9.dp)) { days = it; picked = emptySet() } }
            if (apps == null) {
                item("wait") { Box(Modifier.heightIn(min = 200.dp)) { Waiting("Measuring apps") } }
                return@LazyColumn
            }
            item("card") {
                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(20.dp)) {
                    Text(bytes(list.sumOf { it.size }), color = c.onPrimaryContainer, style = MaterialTheme.typography.displaySmall)
                    Text(if (list.size == 1) "in 1 app you have not opened" else "in ${list.size} apps you have not opened", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                }
            }
            item("why") {
                Text(
                    "Uninstalling deletes an app's data. " + if (level == Level.NORMAL) "With ADB or root you could also freeze apps, which keeps it." else "Freezing keeps it, and you can unfreeze under Apps.",
                    Modifier.padding(8.dp, 4.dp, 8.dp, 10.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
            itemsIndexed(list, { _, a -> a.pkg }) { i, app ->
                val on = app.pkg in picked
                Row(
                    Modifier.animateItem().fillMaxWidth().clip(rowShape(i == 0, i == list.lastIndex)).background(c.surfaceContainer)
                        .toggleable(on, role = Role.Checkbox) { picked = if (on) picked - app.pkg else picked + app.pkg }.heightIn(min = 64.dp).padding(16.dp, 10.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    AppIcon(app.pkg, Modifier.size(40.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium)
                        val ago = (System.currentTimeMillis() - app.lastUsed) / 86_400_000
                        Text("${bytes(app.size)}, " + if (app.lastUsed == 0L) "no use on record" else "$ago days ago", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Tick(on)
                }
            }
        }
    }
}
