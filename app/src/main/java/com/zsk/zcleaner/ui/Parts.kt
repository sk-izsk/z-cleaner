package com.zsk.zcleaner.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.zsk.zcleaner.remote.Spot
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Type
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun bytes(n: Long): String {
    val v = n.coerceAtLeast(0).toDouble()
    fun f(x: Double, unit: String) = String.format(Locale.getDefault(), if (x < 10) "%.1f %s" else "%.0f %s", x, unit)
    return when {
        v >= 999.5e6 -> f(v / 1e9, "GB")
        v >= 999.5e3 -> f(v / 1e6, "MB")
        v >= 1000 -> f(v / 1e3, "KB")
        else -> "${v.toLong()} B"
    }
}

private fun stroke(d: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    .build()

object Icons {
    val cache = stroke("M4 7c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3ZM4 7v5c0 1.7 3.6 3 8 3s8-1.3 8-3V7M4 12v5c0 1.7 3.6 3 8 3s8-1.3 8-3v-5")
    val chat = stroke("M5 5h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-7l-5 4v-4H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z")
    val dupe = stroke("M9 9h10a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2ZM4 15a2 2 0 0 1-1-2V5a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2")
    val ghost = stroke("M5 20V11a7 7 0 0 1 14 0v9l-2.3-1.8L14.3 20 12 18.2 9.7 20l-2.4-1.8ZM9.5 11h.01M14.5 11h.01")
    val box = stroke("M4 8l8-4 8 4v8l-8 4-8-4ZM4 8l8 4 8-4M12 12v8")
    val log = stroke("M6 3h8l4 4v14H6ZM9 12h6M9 16h4")
    val memory = stroke("M7 7h10v10H7ZM10 3v4M14 3v4M10 17v4M14 17v4M3 10h4M3 14h4M17 10h4M17 14h4")
    val settings = stroke("M4 7h9M17 7h3M4 17h3M11 17h9M15 5v4M9 15v4")
    val check = stroke("M5 12.5l4.5 4.5L19 7.5")
    val part = stroke("M6 12h12")
    val close = stroke("M6 6l12 12M18 6 6 18")
    val back = stroke("M19 12H5M11 6l-6 6 6 6")
    val next = stroke("M9 6l6 6-6 6")
    val down = stroke("M6 9l6 6 6-6")
    val apps = stroke("M5 5h5v5H5ZM14 5h5v5h-5ZM5 14h5v5H5ZM14 14h5v5h-5Z")
    val storage = stroke("M12 3a9 9 0 1 0 9 9h-9ZM15 3.5A9 9 0 0 1 20.5 9H15Z")
    val spark = stroke("M12 3c.8 5 3 7.5 9 9-6 1.5-8.2 4-9 9-.8-5-3-7.5-9-9 6-1.500 8.200-4 9-9Z")
    val bin = stroke("M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13")
    val photo = stroke("M5 5h14v14H5ZM5 16l4-4 3 3 3-4 4 5M9 9h.01")
    val video = stroke("M9 7l8 5-8 5Z")
    val audio = stroke("M12 4a2.500 2.500 0 0 1 2.500 2.500v5a2.500 2.500 0 0 1-5 0v-5A2.500 2.500 0 0 1 12 4ZM6.500 11.500a5.500 5.500 0 0 0 11 0M12 17v3")
    val lock = stroke("M7 11h10v9H7ZM9 11V8a3 3 0 0 1 6 0v3")
    val plug = stroke("M9 3v5M15 3v5M7 8h10v4a5 5 0 0 1-10 0ZM12 17v4")
    val root = stroke("M9 4 7 20M17 4l-2 16M4 9h16M3.500 15h16")
    val phone = stroke("M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1ZM11 18h2")
    val palette = stroke("M12 3a9 9 0 1 0 0 18c1.500 0 2-1 1.500-2.200-.6-1.500.3-2.800 2-2.800H18a3 3 0 0 0 3-3c0-5.500-4-10-9-10ZM8 12h.01M10 8h.01M15 8h.01")
    val power = stroke("M12 3v8M7.500 6a8 8 0 1 0 9 0")
    val camera = stroke("M4 8h3l2-3h6l2 3h3v11H4ZM12 10a3 3 0 1 0 0 6 3 3 0 0 0 0-6Z")
    val keyboard = stroke("M3 7h18v10H3ZM7 10h.01M11 10h.01M15 10h.01M8 14h8")
    val home = stroke("M4 11l8-7 8 7v9h-6v-5h-4v5H4Z")
    val menu = stroke("M5 7h14M5 12h14M5 17h14")
    val play = stroke("M5 6l8 6-8 6ZM16 6v12M20 6v12")
    val previous = stroke("M18 6l-9 6 9 6ZM6 6v12")
    val skip = stroke("M6 6l9 6-9 6ZM18 6v12")
    val mute = stroke("M4 10v4h4l5 4V6L8 10ZM16 10l5 5M21 10l-5 5")
    val quieter = stroke("M4 10v4h4l5 4V6L8 10ZM16 12h5")
    val louder = stroke("M4 10v4h4l5 4V6L8 10ZM16 12h5M18.500 9.500v5")
    val tv = stroke("M4 5h16a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1ZM8 21h8")
    val folder = stroke("M4 6h5l2 2h9v11H4Z")
    val swipe = stroke("M8 5h8v14H8ZM4 8v8M20 8v8")
    val shrink = stroke("M4 9h5V4M20 9h-5V4M4 15h5v5M20 15h-5v5")
    val grew = stroke("M4 17l5-6 4 3 7-8M15 6h5v5")
    val clock = stroke("M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16ZM12 8v4l3 2")
    val undo = stroke("M8 5 4 9l4 4M4 9h10a5 5 0 0 1 0 10h-3")
}

val Kind.icon get() = when (this) {
    Kind.CACHES -> Icons.cache
    Kind.LEFTOVERS -> Icons.ghost
    Kind.APKS -> Icons.box
    Kind.LOGS -> Icons.log
    Kind.CHATS -> Icons.chat
    Kind.DUPLICATES -> Icons.dupe
    Kind.LARGE -> Icons.storage
}

val Type.icon get() = when (this) {
    Type.PHOTO -> Icons.photo
    Type.VIDEO -> Icons.video
    Type.AUDIO -> Icons.audio
    else -> Icons.log
}

/** Rows in one group touch; only the outer corners are round. */
fun rowShape(first: Boolean, last: Boolean, big: Dp = 24.dp): RoundedCornerShape {
    val top = if (first) big else 6.dp
    val bottom = if (last) big else 6.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** The whole-screen frame: back, title, body, and one button that never scrolls away. */
@Composable
fun Page(title: String, onBack: (() -> Unit)?, action: @Composable RowScope.() -> Unit = {}, button: (@Composable () -> Unit)? = null, content: @Composable (PaddingValues) -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = if (onBack == null) 24.dp else 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp).heightIn(min = 48.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    if (onBack != null) RoundButton(Icons.back, "Back", onClick = onBack)
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                    action()
                }
                Box(Modifier.weight(1f)) {
                    content(PaddingValues(start = 16.dp, end = 16.dp, bottom = if (button == null) 24.dp else 104.dp))
                    if (button != null) Box(Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { button() }
                }
            }
        }
    }
}

@Composable
fun RoundButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick, modifier.size(48.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(22.dp)) }
    }
}

/** Squares up a little while pressed, then springs back. */
@Composable
fun BigButton(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary, ink: Color = MaterialTheme.colorScheme.onPrimary, onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 18.dp else 34.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
    val size by animateFloatAsState(if (pressed) .97f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    Surface(
        onClick, modifier.fillMaxWidth().heightIn(min = 64.dp).scale(size), enabled, RoundedCornerShape(corner.coerceAtLeast(0.dp)),
        if (enabled) color else MaterialTheme.colorScheme.surfaceContainerHigh, if (enabled) ink else MaterialTheme.colorScheme.onSurfaceVariant,
        interactionSource = source,
    ) {
        Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), Alignment.Center) {
            Text(text, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun SmallButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        onClick, modifier.heightIn(min = 48.dp), enabled, RoundedCornerShape(16.dp),
        MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .5f),
    ) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Alignment.Center) { Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }
    }
}

/** A square when empty, a circle when full. The shape says it, not only the colour. */
@Composable
fun Tick(state: Boolean?, size: Dp = 30.dp, idle: ImageVector? = null) {
    val c = MaterialTheme.colorScheme
    val corner by animateDpAsState(if (state == false) size * .3f else size / 2, MaterialTheme.motionScheme.fastSpatialSpec(), label = "tick")
    val fill by animateColorAsState(if (state == true) c.primary else if (state == null) c.primaryContainer else if (idle != null) c.surfaceContainerHigh else Color.Transparent, label = "tick")
    val shape = RoundedCornerShape(corner.coerceAtLeast(0.dp))
    Box(
        Modifier.size(size).background(fill, shape).then(if (state == false && idle == null) Modifier.border(2.dp, c.outline, shape) else Modifier),
        Alignment.Center,
    ) {
        val icon = when (state) { true -> Icons.check; null -> Icons.part; false -> idle }
        if (icon != null) Icon(icon, null, Modifier.size(size * .55f), if (state == true) c.onPrimary else if (state == null) c.onPrimaryContainer else c.onSurfaceVariant)
    }
}

fun Boolean?.toggleable() = when (this) { true -> ToggleableState.On; false -> ToggleableState.Off; null -> ToggleableState.Indeterminate }

@Composable
fun Label(text: String) = Text(
    text, Modifier.padding(start = 8.dp, top = 14.dp, bottom = 6.dp).semantics { heading() },
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall,
)

@Composable
fun InfoRow(
    title: String, detail: String? = null, icon: ImageVector? = null, first: Boolean = true, last: Boolean = true,
    onClick: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(rowShape(first, last)).background(c.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Box(Modifier.size(44.dp).background(c.primaryContainer, RoundedCornerShape(16.dp)), Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), c.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        end()
    }
}

@Composable
fun SwitchRow(title: String, detail: String?, on: Boolean, first: Boolean = true, last: Boolean = true, enabled: Boolean = true, icon: ImageVector? = null, onChange: (Boolean) -> Unit) {
    Box(Modifier.clip(rowShape(first, last)).toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)) {
        InfoRow(title, detail, icon, first, last) { Switch(on, null, enabled = enabled) }
    }
}

/** The picked one grows and turns into a pill. */
@Composable
fun <T> Segments(options: List<T>, picked: T, title: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            val on = option == picked
            val weight by animateFloatAsState(if (on) 1.35f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "weight")
            val corner by animateDpAsState(if (on) 28.dp else 14.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
            val fill by animateColorAsState(if (on) c.primary else c.surfaceContainer, label = "fill")
            Box(
                Modifier.weight(weight.coerceAtLeast(.5f)).clip(RoundedCornerShape(corner.coerceAtLeast(0.dp))).background(fill)
                    .selectable(on, role = Role.RadioButton) { onPick(option) }.heightIn(min = 52.dp).padding(horizontal = 6.dp, vertical = 8.dp),
                Alignment.Center,
            ) {
                Text(title(option), color = if (on) c.onPrimary else c.onSurface, style = MaterialTheme.typography.labelLarge, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun Blank(title: String, detail: String? = null, button: String? = null, onClick: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        if (button != null) SmallButton(button, Modifier.padding(top = 12.dp), onClick = onClick)
    }
}

private val thumbs = object : LruCache<String, Bitmap>(24_000_000) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

fun smallPicture(entry: FileEntry, px: Int): Bitmap? = try {
    val photo = Type.of(entry) == Type.PHOTO
    when {
        Build.VERSION.SDK_INT >= 29 && photo -> ThumbnailUtils.createImageThumbnail(File(entry.path), Size(px, px), null)
        Build.VERSION.SDK_INT >= 29 -> ThumbnailUtils.createVideoThumbnail(File(entry.path), Size(px, px), null)
        photo -> BitmapFactory.decodeFile(entry.path, BitmapFactory.Options().apply { inSampleSize = 8 })
        else -> @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(entry.path, MediaStore.Images.Thumbnails.MINI_KIND)
    }
} catch (_: java.io.IOException) {
    null
}

/** [from]: the device the file is on, when it is not this phone. */
@Composable
fun Thumb(entry: FileEntry, modifier: Modifier = Modifier, px: Int = 256, fit: ContentScale = ContentScale.Crop, from: Spot? = null) {
    val type = Type.of(entry)
    val key = "${from?.device?.id}:${entry.path}:${entry.time}:$px"
    val picture by produceState(thumbs.get(key), key) {
        value = thumbs.get(key) // the old picture would stay when the file changes
        if (value == null && (type == Type.PHOTO || type == Type.VIDEO))
            value = (if (from != null) from.picture(entry) else withContext(Dispatchers.IO) { smallPicture(entry, px) })?.also { thumbs.put(key, it) }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
        val now = picture
        if (now != null) Image(now.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = fit)
        else Icon(type.icon, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Opens a file in whatever app shows it, so it can be checked before it goes. */
fun preview(context: Context, path: String) {
    val opened = runCatching {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(path))
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(path).extension.lowercase()) ?: "*/*"
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.isSuccess
    if (!opened) Toast.makeText(context, "No app can open this file", Toast.LENGTH_SHORT).show()
}

fun Modifier.says(state: String) = semantics { stateDescription = state }
