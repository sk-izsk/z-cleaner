package com.zsk.zcleaner.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.Brightness
import com.zsk.zcleaner.BuildConfig
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Hue
import com.zsk.zcleaner.Schedule
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.widget.refreshWidgets
import com.zsk.zcleaner.widget.schedule
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(graph: Graph, nav: Nav, s: Settings) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun set(change: (Settings) -> Settings) {
        scope.launch {
            graph.store.update(change)
            refreshWidgets(context)
        }
    }
    fun open(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    Page("Settings", nav::back) { padding ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(6.dp)) {
            Label("Colour")
            if (Build.VERSION.SDK_INT >= 31) SwitchRow("Follow my wallpaper", null, s.wallpaper, icon = Icons.palette) { on -> set { it.copy(wallpaper = on) } }
            AnimatedVisibility(!s.wallpaper || Build.VERSION.SDK_INT < 31) {
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
                    Hue.entries.forEach { hue ->
                        val on = s.hue == hue
                        val corner by animateDpAsState(if (on) 44.dp else 22.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "hue")
                        val shape = RoundedCornerShape(corner.coerceAtLeast(0.dp))
                        Column(
                            Modifier.weight(1f).then(if (on) Modifier.border(3.dp, c.primary, shape) else Modifier).padding(5.dp).clip(shape).background(oklch(.36, .12, hue.degrees))
                                .selectable(on, role = Role.RadioButton) { set { it.copy(hue = hue) } }.padding(vertical = 14.dp),
                            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
                        ) {
                            Box(Modifier.size(40.dp).background(oklch(.84, .1, hue.degrees), CircleShape))
                            Text(hue.title, color = oklch(.95, .035, hue.degrees), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
            Label("Brightness")
            Segments(Brightness.entries, s.brightness, { it.title }) { b -> set { it.copy(brightness = b) } }
            SwitchRow("Pure black when dark", "Saves battery on AMOLED screens", s.black) { on -> set { it.copy(black = on) } }
            if (s.brightness == Brightness.AUTO) Text(
                "Follows your phone, which is ${if (isSystemInDarkTheme()) "dark" else "light"} now.",
                Modifier.padding(8.dp, 4.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )

            Label("Look for clutter")
            Segments(Schedule.entries, s.schedule, { it.title }) { pick ->
                set { it.copy(schedule = pick) }
                schedule(context, pick)
                if (pick != Schedule.OFF && Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            SwitchRow("Clean it too", "Only caches, logs and leftovers. Never your files.", s.autoClean, enabled = s.schedule != Schedule.OFF) { on -> set { it.copy(autoClean = on) } }

            Label("Warn me when free space is below")
            Segments(listOf(0L, 5L, 10L, 20L), s.low, { if (it == 0L) "Off" else "$it GB" }) { pick ->
                set { it.copy(low = pick, warned = 0) }
                if (pick > 0 && Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            Label("Chats")
            InfoRow("Chat rules", if (s.rules.isEmpty()) "Move old chat media to the bin by itself" else if (s.rules.size == 1) "On for 1 app" else "On for ${s.rules.size} apps", Icons.chat, last = false, onClick = { nav.go(Screen.Rules) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            InfoRow("Watched folders", if (s.folders.isEmpty()) "For modded apps with a folder of their own" else s.folders.sorted().joinToString(), Icons.folder, first = false, onClick = { nav.go(Screen.Folders) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }

            Label("Remote control")
            SwitchRow("Vibrate on every key", "Also when touch feedback is off on this phone", s.buzz) { on -> set { it.copy(buzz = on) } }

            Label("Never clean")
            if (s.never.isEmpty()) InfoRow("Nothing yet", "Open any list and tap Never clean on an app, folder or file.", Icons.lock)
            else Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val list = s.never.sorted()
                list.forEachIndexed { i, key ->
                    val name = if (key.startsWith("pkg:")) context.appLabel(key.drop(4)) else key.substringAfterLast('/').substringAfterLast(':')
                    InfoRow(name, if (key.startsWith("/")) key.substringBeforeLast('/') else null, first = i == 0, last = i == list.lastIndex) {
                        RoundButton(Icons.close, "Allow cleaning $name again") { set { it.copy(never = it.never - key) } }
                    }
                }
            }

            Label("More")
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                InfoRow("Other devices", "Clean and control phones and TVs over Wi-Fi", Icons.tv, last = false, onClick = { nav.go(Screen.Devices) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow("Access", "ADB, root and auto-tap", Icons.plug, first = false, last = false, onClick = { nav.go(Screen.Access) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow(
                    "Thanks to SD Maid SE", "z-helm reuses its app database, cache rules, chat paths and photo comparison. By d4rken and contributors, GPL-3.0.",
                    Icons.spark, first = false, last = false, onClick = { open("https://github.com/d4rken-org/sdmaid-se") },
                ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow(
                    "Thanks to Tellyscope, CleanMyTV and Kadb", "Other devices follows Tellyscope (GPL-3.0), uses the TV lists of CleanMyTV and cleanyourtv (MIT), and connects with Kadb (Apache 2.0).",
                    Icons.tv, first = false, last = false, onClick = { open("https://github.com/man15h/tellyscope") },
                ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow(
                    "Source code", "z-helm ${BuildConfig.VERSION_NAME}, GPL-3.0. No ads, no tracking, nothing sent to the internet.",
                    Icons.log, first = false, onClick = { open("https://github.com/sk-izsk/z-helm") },
                ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            }
        }
    }
}
