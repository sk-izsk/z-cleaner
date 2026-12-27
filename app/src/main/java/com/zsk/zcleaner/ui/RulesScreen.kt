package com.zsk.zcleaner.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Rule
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.clean.BIN_DAYS
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Type
import kotlinx.coroutines.launch

private val ages = listOf(30, 60, 90, 180)

@Composable
fun RulesScreen(graph: Graph, nav: Nav, settings: Settings) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val scan = rememberScan(graph)
    val level by graph.access.level.collectAsStateWithLifecycle()
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val rules = remember(settings.rules) { settings.rules.mapNotNull(Rule::parse).associateBy { it.app } }
    fun save(app: String, rule: Rule?) {
        if (rule != null && rules.isEmpty() && Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        scope.launch { graph.store.update { s -> s.copy(rules = s.rules.filterTo(HashSet()) { Rule.parse(it)?.app != app } + listOfNotNull(rule?.toString())) } }
    }
    Box {
        Page("Chat rules", nav::back) { padding ->
            if (scan == null) return@Page Waiting("Looking through your chats")
            val installed = remember(scan) { scan.apps.mapTo(HashSet()) { it.pkg } }
            val apps = ChatApp.all.filter { app -> app.name in rules || scan.chats.any { it.app == app } || app.pkgs.any { it in installed } }
            if (apps.isEmpty()) return@Page Blank("No chat apps found")
            LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item("note") {
                    Text(
                        "Once a day, files older than you choose go to the bin. You can put them back for $BIN_DAYS days. Messages are never touched.",
                        Modifier.padding(8.dp, 0.dp, 8.dp, 12.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                itemsIndexed(apps, { _, a -> a.name }) { i, app ->
                    val rule = rules[app.name]
                    val shape = rowShape(i == 0, i == apps.lastIndex)
                    Column(Modifier.clip(shape).background(c.surfaceContainer)) {
                        Box(Modifier.clickable { open = if (open == app.name) null else app.name }) {
                            InfoRow(
                                app.name,
                                if (rule == null) "Keeps everything" else "${rule.types.joinToString { it.title }} over ${rule.days} days",
                                first = i == 0, last = i == apps.lastIndex,
                            ) { Icon(if (rule == null) Icons.down else Icons.check, if (rule == null) "Off" else "On", Modifier.size(20.dp), if (rule == null) c.onSurfaceVariant else c.primary) }
                        }
                        AnimatedVisibility(open == app.name) {
                            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(10.dp)) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(Type.PHOTO, Type.VIDEO, Type.AUDIO, Type.DOCUMENT).forEach { type ->
                                        val on = type in rule?.types.orEmpty()
                                        FilterChip(on, {
                                            val types = if (on) rule?.types.orEmpty() - type else rule?.types.orEmpty() + type
                                            save(app.name, if (types.isEmpty()) null else Rule(app.name, types, rule?.days ?: 60))
                                        }, { Text(type.title) })
                                    }
                                }
                                if (rule == null) Text("Pick what may go.", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                else {
                                    Segments(ages, rule.days, { "$it days" }) { save(app.name, rule.copy(days = it)) }
                                    val due = remember(scan, rule, settings.never) { rule.due(scan.chats, settings.never, System.currentTimeMillis()) }
                                    Row2(if (due.isEmpty()) "Nothing is that old now" else "${due.size} files, ${bytes(due.sumOf { it.entry.size })} would go now") {
                                        if (due.isNotEmpty()) SmallButton("Do it now") {
                                            scope.launch {
                                                val result = graph.session.bin(Kind.CHATS, due.map { it.entry.node() }, "${app.name} rule")
                                                snack.binned(graph, result.gone, result.binned)
                                            }
                                        }
                                        SmallButton("Turn off") { save(app.name, null) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (level == Level.NORMAL) item("adb") {
                    Box(Modifier.padding(top = 9.dp)) {
                        InfoRow("Works without ADB", "Some Telegram, Viber and WeChat folders are hidden by Android. Rules reach those too while ADB or root is connected.", Icons.plug, onClick = { nav.go(Screen.Access) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                    }
                }
            }
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
    }
}

@Composable
private fun Row2(text: String, buttons: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
    }
}
