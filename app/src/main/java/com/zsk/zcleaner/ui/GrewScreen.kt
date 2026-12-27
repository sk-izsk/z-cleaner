package com.zsk.zcleaner.ui

import android.text.format.DateUtils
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Cleaned
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Grew
import com.zsk.zcleaner.Watch
import com.zsk.zcleaner.clean.BIN_DAYS
import com.zsk.zcleaner.scan.ChatApp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

private val dayMonth = DateTimeFormatter.ofPattern("d MMM")

fun signed(n: Long) = (if (n < 0) "\u2212" else "+") + bytes(kotlin.math.abs(n))

@Composable
fun rememberChange(graph: Graph, back: Int): Watch.Change? {
    val days by graph.watch.days.collectAsStateWithLifecycle(emptyList())
    // The newest day is measured again with each scan, so a new scan counts as a change too.
    val scan by graph.session.scan.collectAsStateWithLifecycle()
    return produceState<Watch.Change?>(null, days, back, scan) { value = graph.watch.change(back) }.value
}

fun since(day: Long): String = LocalDate.ofEpochDay(day).format(dayMonth)

@Composable
fun GrewScreen(graph: Graph, nav: Nav, visits: Int) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    rememberScan(graph)
    var back by rememberSaveable { mutableIntStateOf(7) }
    val change = rememberChange(graph, back)
    val hasUsage = remember(visits) { graph.apps.hasUsage }
    Page("What grew", nav::back) { padding ->
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item("period") { Segments(listOf(1, 7, 30), back, { if (it == 1) "1 day" else "$it days" }, Modifier.padding(bottom = 9.dp)) { back = it } }
            item("card") {
                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(20.dp)) {
                    Text(if (change == null) "Measured today" else signed(change.total), color = c.onPrimaryContainer, style = MaterialTheme.typography.displaySmall)
                    Text(
                        if (change == null) "Come back tomorrow to see what changed. z-cleaner measures once a day by itself." else "of used space since ${since(change.since)}",
                        color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            if (!hasUsage) item("usage") {
                InfoRow("See which apps grew", "Allow usage access. Folders are measured without it.", Icons.apps, onClick = { askUsage(context) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            }
            if (change == null) return@LazyColumn
            if (hasUsage && !change.apps) item("soon") { InfoRow("Apps join in tomorrow", "Their sizes could not be read on ${since(change.since)}.", Icons.apps) }
            val more = change.list.filter { it.by > 0 }
            val less = change.list.filter { it.by < 0 }.reversed()
            val most = change.list.maxOfOrNull { kotlin.math.abs(it.by) } ?: 1
            if (change.list.isEmpty()) item("same") { InfoRow("Nothing changed by more than 1 MB") }
            listOf("Bigger" to more, "Smaller" to less).forEach { (title, list) ->
                if (list.isEmpty()) return@forEach
                item(title) { Label(title) }
                itemsIndexed(list, { _, g -> g.name }) { i, g -> GrewRow(g, most, i == 0, i == list.lastIndex, nav) }
            }
        }
    }
}

@Composable
private fun GrewRow(g: Grew, most: Long, first: Boolean, last: Boolean, nav: Nav) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val key = g.name.substringAfter(':')
    val app = g.name.startsWith("app:")
    val chat = ChatApp.all.any { it.name == key || key in it.pkgs }
    val name = when {
        app -> remember(key) { context.appLabel(key) }
        g.name == "dir:" -> "Files outside folders"
        else -> key.substringAfterLast('/')
    }
    val share by animateFloatAsState((kotlin.math.abs(g.by).toFloat() / most).coerceIn(.02f, 1f), MaterialTheme.motionScheme.slowSpatialSpec(), label = "share")
    val open: (() -> Unit)? = when {
        chat && g.by > 0 -> ({ nav.go(Screen.Chats) })
        app && g.now > 0 -> ({ openInfo(context, key) })
        else -> null
    }
    InfoRow(name, if (g.now == 0L) "Gone" else "${bytes(g.now)} now", first = first, last = last, onClick = open) {
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(signed(g.by), style = MaterialTheme.typography.titleSmall)
            Box(Modifier.size(84.dp, 8.dp), Alignment.CenterEnd) {
                Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).fillMaxHeight().background(if (g.by > 0) c.primary else c.tertiary, RoundedCornerShape(4.dp)))
            }
        }
    }
}

@Composable
fun HistoryScreen(graph: Graph, nav: Nav) {
    val c = MaterialTheme.colorScheme
    val all by graph.watch.history.collectAsStateWithLifecycle(null)
    val list = all ?: return Page("Clean history", nav::back) {}
    val locale = LocalConfiguration.current.locales[0]
    fun month(item: Cleaned) = YearMonth.from(Instant.ofEpochMilli(item.time).atZone(ZoneId.systemDefault()))
    Page("Clean history", nav::back) { padding ->
        if (list.isEmpty()) return@Page Blank("Nothing cleaned yet", "What you clean from now on is listed here.")
        val now = YearMonth.now()
        val freed = remember(list) { list.filter { !it.binned }.groupBy(::month).mapValues { (_, l) -> l.sumOf { it.bytes } } }
        val months = (5 downTo 0).map { now.minusMonths(it.toLong()) }
        val most = months.maxOf { freed[it] ?: 0 }.coerceAtLeast(1)
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item("card") {
                Column(Modifier.fillMaxWidth().background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(20.dp)) {
                    Text(bytes(freed[now] ?: 0), color = c.onPrimaryContainer, style = MaterialTheme.typography.displaySmall)
                    Text("back this month", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth().padding(top = 18.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
                        months.forEach { month ->
                            val size = freed[month] ?: 0
                            val high by animateFloatAsState((size.toFloat() / most).coerceIn(.05f, 1f), MaterialTheme.motionScheme.slowSpatialSpec(), label = "month")
                            val name = month.month.getDisplayName(TextStyle.SHORT, locale)
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "$name, ${bytes(size)}" }, horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.height(90.dp).fillMaxWidth(), Alignment.BottomCenter) {
                                    Box(Modifier.fillMaxWidth().fillMaxHeight(high.coerceIn(0f, 1f)).background(if (month == now) c.primary else c.onPrimaryContainer.copy(alpha = .3f), RoundedCornerShape(12.dp)))
                                }
                                Text(name, Modifier.padding(top = 6.dp), color = c.onPrimaryContainer, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            item("note") { Text("Files in the bin count once they leave it, after $BIN_DAYS days or when you empty it.", Modifier.padding(8.dp, 12.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
            itemsIndexed(list, { _, l -> l.id }) { i, item ->
                val day = DateUtils.getRelativeTimeSpanString(item.time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
                InfoRow(item.what, if (item.binned) "$day, moved to the bin" else day, first = i == 0, last = i == list.lastIndex) {
                    Text(bytes(item.bytes), color = if (item.binned) c.onSurfaceVariant else c.onSurface, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}
