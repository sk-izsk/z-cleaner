package com.zsk.zcleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.SHARED_ALL

private class Line(val node: Node, val depth: Int, val open: Boolean, val never: Boolean = false)

private fun lines(nodes: List<Node>, open: Set<String>, never: Boolean, depth: Int = 0): List<Line> = nodes.flatMap { node ->
    val isOpen = node.key in open
    listOf(Line(node, depth, isOpen)) +
        (if (isOpen) lines(node.children, open, never, depth + 1) + listOfNotNull(if (never) Line(node, depth + 1, false, never = true) else null) else emptyList())
}

/** The same list for every kind of clutter: tick at any depth, open as deep as it goes. Files of another device have no [onNever] and no preview. */
@Composable
fun PickList(root: Node, picked: Set<String>, padding: PaddingValues, onToggle: (Node) -> Unit, onSet: (Boolean) -> Unit, onNever: ((Node) -> Unit)?) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val rows = remember(root, open) { lines(root.children, open.toSet(), onNever != null) }
    Column {
        Row(Modifier.padding(start = 24.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(bytes(root.pickedSize(picked)), style = MaterialTheme.typography.displaySmall)
                Text("picked of ${bytes(root.size)}", color = c.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
            }
            SmallButton("All") { onSet(true) }
            SmallButton("None") { onSet(false) }
        }
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            itemsIndexed(rows, key = { _, l -> if (l.never) "never:${l.node.key}" else l.node.key }) { i, line ->
                val node = line.node
                val shape = rowShape(i == 0, i == rows.lastIndex)
                val indent = 16.dp + 18.dp * line.depth.coerceAtMost(3)
                if (line.never) {
                    Row(
                        Modifier.animateItem().fillMaxWidth().clip(shape).background(c.surfaceContainer.copy(alpha = .55f))
                            .clickable { onNever?.invoke(node) }.heightIn(min = 52.dp).padding(start = indent, end = 16.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Icon(Icons.lock, null, Modifier.padding(horizontal = 6.dp).size(18.dp), c.primary)
                        Text(if (node.pkg != null) "Never clean ${context.appLabel(node.pkg)}" else "Never clean ${node.title}", style = MaterialTheme.typography.bodyMedium)
                    }
                    return@itemsIndexed
                }
                val state = node.state(picked)
                Row(
                    Modifier.animateItem().fillMaxWidth().clip(shape).background(c.surfaceContainer.copy(alpha = if (line.depth == 0) 1f else .55f))
                        .height(IntrinsicSize.Min).heightIn(min = if (line.depth == 0) 58.dp else 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.fillMaxHeight().triStateToggleable(state.toggleable(), role = Role.Checkbox) { onToggle(node) }
                            .semantics { contentDescription = "Clean ${node.title}" }.padding(start = indent, end = 12.dp),
                        Alignment.Center,
                    ) { Tick(state) }
                    Row(
                        Modifier.weight(1f).fillMaxHeight().combinedClickable(
                            onLongClickLabel = if (onNever != null && node.key.startsWith("/")) "Preview" else null,
                            onLongClick = { if (onNever != null && node.isLeaf && node.key.startsWith("/")) preview(context, node.key.removeSuffix("/")) },
                            onClickLabel = if (node.isLeaf) null else if (line.open) "Close" else "Open",
                        ) {
                            if (node.isLeaf && node.key == SHARED_ALL) onToggle(node)
                            else open = if (line.open) open - node.key else open + node.key
                        }.padding(end = 12.dp, top = 8.dp, bottom = 8.dp),
                        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                node.title, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                                style = if (line.depth == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                            )
                            if (node.detail != null) Text(node.detail, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (node.size > 0) Text(bytes(node.size), style = MaterialTheme.typography.titleSmall)
                        if (!node.isLeaf || node.key != SHARED_ALL)
                            Icon(Icons.next, null, Modifier.size(18.dp).rotate(if (line.open) 90f else 0f), c.onSurfaceVariant)
                        else Box(Modifier.width(18.dp))
                    }
                }
            }
        }
    }
}

fun android.content.Context.appLabel(pkg: String): String = try {
    packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
} catch (_: android.content.pm.PackageManager.NameNotFoundException) {
    pkg
}
