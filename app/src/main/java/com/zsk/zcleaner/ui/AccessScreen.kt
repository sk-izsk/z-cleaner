package com.zsk.zcleaner.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.access.AutoTap
import com.zsk.zcleaner.access.Helper
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.access.Own
import com.zsk.zcleaner.access.SHIZUKU
import com.zsk.zcleaner.widget.askCode
import kotlinx.coroutines.launch

private class Power(val title: String, val from: Level)

private val powers = listOf(
    Power("Chats, duplicates, install files", Level.NORMAL),
    Power("Shared app caches, Android asks you first", Level.NORMAL),
    Power("Files in Android/data, without asking", Level.ADB),
    Power("Close and freeze apps", Level.ADB),
    Power("All inner caches together", Level.ADB),
    Power("Inner cache of one app at a time", Level.ROOT),
    Power("System crash reports", Level.ROOT),
)

@Composable
fun AccessScreen(graph: Graph, nav: Nav, visits: Int) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val level by graph.access.level.collectAsStateWithLifecycle()
    val helper by graph.access.helper.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(if (level == Level.NORMAL) Level.ADB else level) }
    var problem by remember { mutableStateOf<String?>(null) }
    val autoTap = remember(visits) { AutoTap.on }
    val own by graph.access.own.collectAsStateWithLifecycle()
    // Wireless debugging came with Android 11.
    val canPair = Build.VERSION.SDK_INT >= 30
    fun developer() { runCatching { context.startActivity(Intent(ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }.onFailure { problem = "This phone does not open Developer options from here. Look for them in Settings." } }
    val askNotes = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        if (ok) { askCode(context); developer() } else problem = "The code is typed into a notification, because Android closes its pairing box when you leave it. Allow notifications for z-helm first."
    }
    val askNear = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        if (ok) graph.scope.launch { graph.access.connect(wake = true) } else problem = "Android counts this as a device on your network. Allow it to connect."
    }
    fun connect() {
        problem = null
        if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(NEAR) != PackageManager.PERMISSION_GRANTED) askNear.launch(NEAR)
        else graph.scope.launch { graph.access.connect(wake = true) }
    }
    // Back from the settings, where it may be on now.
    LaunchedEffect(visits) { if (graph.access.own.value == Own.NOT_FOUND) graph.scope.launch { graph.access.connect(wake = false) } }
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    val button: Pair<String, () -> Any?>? = when (shown) {
        Level.NORMAL -> null
        Level.ADB -> if (canPair) when (own) {
            Own.ON -> "Stop using it" to { scope.launch { graph.access.leave() } }
            Own.BUSY -> null
            Own.OFF -> "Connect this phone" to { connect() }
            Own.NOT_FOUND -> "Open Developer options" to { developer() }
            Own.NEEDS_CODE -> "Pair this phone" to {
                if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(context).areNotificationsEnabled()) askNotes.launch(POST_NOTIFICATIONS)
                else { askCode(context); developer() }
            }
        } else when (helper) {
            Helper.READY -> null
            Helper.MISSING -> "Get Shizuku" to { runCatching { open("market://details?id=$SHIZUKU") }.onFailure { open("https://shizuku.rikka.app/download/") } }
            Helper.STOPPED -> "Open Shizuku to start it" to { context.packageManager.getLaunchIntentForPackage(SHIZUKU)?.let(context::startActivity) }
            Helper.NOT_ALLOWED -> "Allow z-helm in Shizuku" to { graph.access.askShizuku() }
        }
        Level.ROOT -> if (level == Level.ROOT) "Stop using root" to {
            graph.access.leaveRoot()
            scope.launch { graph.store.update { it.copy(root = false) } }
        } else "Ask for root" to {
            scope.launch {
                val ok = graph.access.askRoot()
                graph.store.update { it.copy(root = ok) }
                problem = if (ok) null else "Root was refused, or this phone is not rooted."
            }
        }
    }
    Page("Clean deeper", nav::back, button = button?.let { (text, click) -> { BigButton(text) { click() } } }) { padding ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(12.dp)) {
            val connected = level >= shown && shown != Level.NORMAL
            Box(Modifier.fillMaxWidth().height(220.dp).background(c.primaryContainer, RoundedCornerShape(36.dp)), Alignment.Center) {
                val rings by animateFloatAsState(shown.ordinal.toFloat(), MaterialTheme.motionScheme.slowSpatialSpec(), label = "rings")
                val tint = if (connected) c.tertiary else c.primary
                Canvas(Modifier.fillMaxSize()) {
                    for (i in 2 downTo 0) {
                        val grow = (rings - i + 1).coerceIn(0f, 1f)
                        if (grow > 0) drawCircle(tint.copy(alpha = listOf(1f, .45f, .22f)[i]), size.height * (.2f + .13f * i) * (if (i == 0) 1f else grow))
                    }
                }
                Icon(listOf(Icons.phone, Icons.plug, Icons.root)[shown.ordinal], null, Modifier.size(32.dp), if (connected) c.onTertiary else c.onPrimary)
            }
            Segments(Level.entries, shown, { listOf("Normal", "ADB", "Root")[it.ordinal] }) { shown = it; problem = null }
            Text(
                problem ?: when (shown) {
                    Level.NORMAL -> "What every phone can do, with no setup."
                    Level.ADB -> if (canPair && (own != Own.OFF || helper != Helper.READY)) when (own) {
                        Own.OFF -> "z-helm can connect to this phone by itself, over Wireless debugging. No computer and no other app needed."
                        Own.BUSY -> "Looking for this phone's Wireless debugging."
                        Own.NOT_FOUND -> "Connect to Wi-Fi and turn on Wireless debugging in Developer options, then come back. If there are no Developer options, tap Build number seven times under About phone."
                        Own.NEEDS_CODE -> "Pair once: open Wireless debugging, Pair device with pairing code. Keep that box open, pull down your notifications and type the code into the one from z-helm. If the keyboard covers the field, type anyway and press send."
                        Own.ON -> if (graph.access.canWake) "ADB is connected. After a restart z-helm turns Wireless debugging on and connects by itself, once this phone is on a Wi-Fi you allowed for it."
                            else "ADB is connected. After a restart, turn Wireless debugging on again and z-helm connects by itself."
                    } else when (helper) {
                        Helper.READY -> "ADB is connected through Shizuku."
                        Helper.MISSING -> "Shizuku is a free app that lends ADB rights to apps you choose. No computer needed after the first start."
                        Helper.STOPPED -> "Shizuku is installed but not running. It has to be started again after each restart."
                        Helper.NOT_ALLOWED -> "Shizuku is running. It will ask whether z-helm may use it."
                    }
                    Level.ROOT -> if (level == Level.ROOT) "Root is connected." else "Only for phones that are already rooted. Root support has not been tested on a rooted phone yet."
                },
                Modifier.padding(horizontal = 8.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                powers.forEachIndexed { i, power ->
                    val has = level >= power.from
                    InfoRow(power.title, if (has) null else "Needs ${if (power.from == Level.ADB) "ADB" else "root"}", first = i == 0, last = i == powers.lastIndex) {
                        Box(Modifier.size(28.dp).background(if (has) c.tertiary else if (shown >= power.from) c.primaryContainer else c.surfaceContainerHigh, RoundedCornerShape(14.dp)), Alignment.Center) {
                            Icon(if (has) Icons.check else Icons.lock, null, Modifier.size(16.dp), if (has) c.onTertiary else c.onSurfaceVariant)
                        }
                    }
                }
            }
            // Someone who already set Shizuku up can stay with it.
            if (canPair && shown == Level.ADB && own != Own.ON) when (helper) {
                Helper.STOPPED -> InfoRow("Or use Shizuku", "Installed, not running", Icons.plug, onClick = { context.packageManager.getLaunchIntentForPackage(SHIZUKU)?.let(context::startActivity) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                Helper.NOT_ALLOWED -> InfoRow("Or use Shizuku", "Running. It asks whether z-helm may use it", Icons.plug, onClick = { graph.access.askShizuku() }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                else -> Unit
            }
            Label("Without ADB or root")
            InfoRow(
                "Auto-tap", if (autoTap) "On. While you clean, it opens each app's storage page and taps Clear cache."
                else "Clears inner caches one app at a time by tapping for you. Turn it on under Accessibility.",
                Icons.spark, onClick = { context.startActivity(Intent(ACTION_ACCESSIBILITY_SETTINGS)) },
            ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
        }
    }
}
