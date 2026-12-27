package com.zsk.zcleaner.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularWavyProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.SHARED_ALL
import com.zsk.zcleaner.scan.Scan
import com.zsk.zcleaner.scan.stuck
import com.zsk.zcleaner.access.AutoTap
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Runs a quiet scan when a tool is opened before the main scan. */
@Composable
fun rememberScan(graph: Graph): Scan? {
    val scan by graph.session.scan.collectAsStateWithLifecycle()
    LaunchedEffect(scan == null) { if (scan == null && graph.hasFiles) graph.session.start(quiet = true) }
    return scan
}

@Composable
fun Waiting(text: String) {
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        CircularWavyProgressIndicator(Modifier.size(64.dp))
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

class Circle(val x: Float, val y: Float, val r: Float)

/** Biggest in the middle, each next one at the nearest free spot. */
fun pack(radii: List<Float>): List<Circle> {
    val placed = ArrayList<Circle>()
    for (r in radii) {
        var spot = Circle(0f, 0f, r)
        var step = 0
        while (placed.any { hypot(it.x - spot.x, it.y - spot.y) < it.r + spot.r + .02f }) {
            val angle = step * .4f
            spot = Circle(cos(angle) * step * .012f, sin(angle) * step * .012f, r)
            step++
        }
        placed += spot
    }
    return placed
}

@Composable
fun CachesScreen(graph: Graph, nav: Nav, visits: Int) {
    val scan = rememberScan(graph)
    val picked by graph.session.picked.collectAsStateWithLifecycle()
    val clean = rememberClean(graph, Kind.CACHES)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val group = scan?.group(Kind.CACHES)
    var popping by remember { mutableStateOf(false) }
    val hasUsage = remember(visits) { graph.apps.hasUsage }
    // Without ADB, Android clears all shared caches or none, so every bubble follows one tick.
    val shared = group?.nodes?.firstOrNull { it.key == SHARED_ALL }
    val bubbles = remember(scan) {
        if (shared == null) group?.nodes.orEmpty().take(11)
        else scan.apps.filter { it.sharedCache > 0 }.sortedByDescending { it.sharedCache }.take(11).map { Node(it.pkg, it.label, it.sharedCache) }
    }
    val level by graph.access.level.collectAsStateWithLifecycle()
    val settings by graph.settings.collectAsStateWithLifecycle()
    val stays = group?.let { stuck(it.root, picked, settings?.never.orEmpty(), level, AutoTap.on) } ?: 0
    val sum = (group?.root?.pickedSize(picked) ?: 0) - stays
    Page("App caches", nav::back, button = if (group == null || group.nodes.isEmpty()) null else {
        {
            BigButton("Clear ${bytes(sum)}", enabled = sum > 0 && !popping) {
                popping = true
                scope.launch {
                    delay(450)
                    nav.home()
                    clean()
                }
            }
        }
    }) { padding ->
        if (scan == null) return@Page Waiting("Measuring caches")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(12.dp)) {
            Column(Modifier.padding(start = 8.dp)) {
                Text(bytes(sum), style = MaterialTheme.typography.displaySmall)
                Text(if (shared != null) "from all your apps" else "in ${group!!.nodes.count { it.state(picked) != false }} of ${group.nodes.size} apps", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
            }
            if (group != null && group.nodes.isNotEmpty()) {
                if (bubbles.isNotEmpty()) Bubbles(bubbles, { if (shared != null) shared.state(picked) else it.state(picked) }, popping) { graph.session.toggle(shared ?: it) }
                InfoRow("Logins and files stay", if (shared != null) "Android clears these all together and asks you first" else "Tap a bubble to leave that app out", Icons.lock)
                if (stays > 0) InfoRow("${bytes(stays)} inside apps stays", "Android clears inner caches of all apps together. Leave no app out, or turn on auto-tap.", Icons.plug, onClick = { nav.go(Screen.Access) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                if (shared == null || group.nodes.size > 1) InfoRow("Choose inside each app", "Pick single kinds or files", Icons.cache, onClick = { nav.go(Screen.Choose(Kind.CACHES)) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            }
            if (!hasUsage) InfoRow("See app sizes", "Allow usage access to measure caches", Icons.apps, onClick = { askUsage(context) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            if (scan.locked > 0) InfoRow("${bytes(scan.locked)} more inside apps", "Needs ADB, root or auto-tap", Icons.plug, onClick = { nav.go(Screen.Access) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun Bubbles(nodes: List<Node>, stateOf: (Node) -> Boolean?, popping: Boolean, onToggle: (Node) -> Unit) {
    val c = MaterialTheme.colorScheme
    val top = nodes.first().size.coerceAtLeast(1)
    val circles = remember(nodes) { pack(nodes.map { (.32f + .68f * sqrt(it.size.toFloat() / top)) }) }
    val reachX = circles.maxOf { maxOf(it.x + it.r, it.r - it.x) }
    val reachY = circles.maxOf { maxOf(it.y + it.r, it.r - it.y) }
    BoxWithConstraints(Modifier.fillMaxWidth().height(400.dp).background(c.primaryContainer, RoundedCornerShape(36.dp))) {
        val unit = minOf((maxWidth - 16.dp) / (2 * reachX), (maxHeight - 16.dp) / (2 * reachY))
        nodes.forEachIndexed { i, node ->
            val at = circles[i]
            val state = stateOf(node)
            val size by animateFloatAsState(if (popping && state != false) 0f else if (state == false) .82f else 1f, MaterialTheme.motionScheme.slowSpatialSpec(), label = "bubble")
            val side = unit * (2 * at.r)
            Column(
                Modifier.offset(maxWidth / 2 + unit * at.x - side / 2, maxHeight / 2 + unit * at.y - side / 2).size(side).scale(size.coerceAtLeast(0f)).clip(CircleShape)
                    .background(if (state == false) c.onPrimaryContainer.copy(alpha = .16f) else c.primary)
                    .triStateToggleable(state.toggleable(), role = Role.Checkbox) { onToggle(node) }
                    .semantics { contentDescription = "Clear ${node.title}, ${bytes(node.size)}" }.padding(4.dp),
                Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                val ink = if (state == false) c.onPrimaryContainer else c.onPrimary
                if (side >= 64.dp) Text(node.title, color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                if (side >= 52.dp * LocalDensity.current.fontScale) Text(bytes(node.size), color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}
