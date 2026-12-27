package com.zsk.zcleaner.ui

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.clean.BIN_DAYS
import com.zsk.zcleaner.clean.Quality
import com.zsk.zcleaner.clean.Video
import com.zsk.zcleaner.clean.shrink
import com.zsk.zcleaner.clean.shrinking
import com.zsk.zcleaner.clean.stopShrinking
import com.zsk.zcleaner.clean.videos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ShrinkScreen(graph: Graph, nav: Nav, settings: Settings) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val run by shrinking.collectAsStateWithLifecycle()
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var quality by rememberSaveable { mutableStateOf(Quality.HIGH) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val all by produceState<List<Video>?>(null, run.busy) { value = withContext(Dispatchers.IO) { videos(context, graph.roots().map { it.path }, settings.never) } }
    val list = remember(all, quality) { all.orEmpty().filter { it.saves(quality) > 0 } }
    val chosen = list.filter { it.entry.path in picked }
    Page("Shrink videos", nav::back, button = when {
        run.busy -> ({ BigButton("Stop", color = c.surfaceContainerHigh, ink = c.onSurface) { stopShrinking(context) } })
        list.isEmpty() -> null
        else -> ({
            BigButton(if (chosen.isEmpty()) "Pick videos" else "Shrink ${chosen.size}, save about ${bytes(chosen.sumOf { it.saves(quality) })}", enabled = chosen.isNotEmpty()) {
                if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                shrink(context, chosen.map { it.entry.path }, quality)
                picked = emptySet()
            }
        })
    }) { padding ->
        if (all == null) return@Page Waiting("Looking for videos")
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (run.busy || run.of > 0) item("run") {
                Column(Modifier.fillMaxWidth().padding(bottom = 9.dp).background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(20.dp), Arrangement.spacedBy(8.dp)) {
                    Text(if (run.busy) "${run.percent}%" else "${bytes(run.saved)} smaller", color = c.onPrimaryContainer, style = MaterialTheme.typography.displaySmall)
                    val part by animateFloatAsState(run.percent / 100f, label = "part")
                    if (run.busy) LinearWavyProgressIndicator({ part }, Modifier.fillMaxWidth())
                    Text(
                        when {
                            run.busy -> "Video ${run.at.coerceAtLeast(1)} of ${run.of}. You can leave this screen."
                            run.failed > 0 -> "${run.failed} stayed as ${if (run.failed == 1) "it was" else "they were"}."
                            else -> "The originals are in the bin."
                        }, color = c.onPrimaryContainer, style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
            if (run.busy) return@LazyColumn
            item("quality") { Segments(Quality.entries, quality, { it.title }) { quality = it } }
            item("note") {
                Text(
                    "Makes a smaller copy and lowers quality a little. The original waits in the bin for $BIN_DAYS days, so the space comes back when it leaves.",
                    Modifier.padding(8.dp, 10.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (list.isEmpty()) item("none") { InfoRow("No video would get much smaller", "Videos under 20 MB are not listed.", Icons.video) }
            itemsIndexed(list, { _, v -> v.entry.path }) { i, video ->
                val on = video.entry.path in picked
                Row(
                    Modifier.animateItem().fillMaxWidth().clip(rowShape(i == 0, i == list.lastIndex)).background(c.surfaceContainer)
                        .toggleable(on, role = Role.Checkbox) { picked = if (on) picked - video.entry.path else picked + video.entry.path }.heightIn(min = 64.dp).padding(12.dp, 8.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Thumb(video.entry, Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)))
                    Column(Modifier.weight(1f)) {
                        Text(video.entry.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleSmall)
                        Text("${DateUtils.formatElapsedTime(video.ms / 1000)}, ${bytes(video.entry.size)} to about ${bytes(quality.size(video.ms))}", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Tick(on)
                }
            }
        }
    }
}
