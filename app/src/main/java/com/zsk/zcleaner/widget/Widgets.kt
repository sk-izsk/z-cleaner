package com.zsk.zcleaner.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.widget.RemoteViews
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.zsk.zcleaner.Brightness
import com.zsk.zcleaner.R
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.access.Memory
import com.zsk.zcleaner.graph
import com.zsk.zcleaner.ui.bytes
import com.zsk.zcleaner.ui.clutterBitmap
import com.zsk.zcleaner.ui.restingBumps
import com.zsk.zcleaner.ui.scheme
import java.util.Locale
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Task { CLEAN, MEMORY }

data class WidgetState(
    val settings: Settings, val free: Long, val total: Long, val memory: Memory,
    val files: Boolean, val adb: Boolean,
    /** What is running now, or has just finished and shows its result. */
    val busy: Task? = null, val done: Task? = null, val back: Long = 0,
    /** Where the wave in the memory tank is. */
    val wave: Float = 0f,
)

private val state = MutableStateFlow<WidgetState?>(null)
private val widgets = listOf(HeroWidget(), MemoryWidget(), ButtonsWidget(), StripWidget())

/** Always one decimal, so a small clean still moves the number. */
private fun space(n: Long) = if (n < 1_000_000_000) bytes(n) else String.format(Locale.getDefault(), "%.1f GB", n / 1e9)

private fun freeSpace() = StatFs(Environment.getDataDirectory().path).availableBytes

private suspend fun read(context: Context): WidgetState {
    val graph = context.graph
    withTimeoutOrNull(2_000) { graph.ready.join() }
    return WidgetState(
        graph.store.settings.first(), freeSpace(), StatFs(Environment.getDataDirectory().path).totalBytes,
        graph.apps.memory(), graph.hasFiles, graph.access.elevated,
    )
}

private suspend fun show(context: Context, change: (WidgetState) -> WidgetState) {
    val fresh = state.value ?: read(context)
    state.update { change(it ?: fresh) }
    widgets.forEach { it.updateAll(context) }
}

/** Leaves a running or just finished job on screen. */
suspend fun refreshWidgets(context: Context) {
    val fresh = read(context)
    state.update { now -> if (now?.busy != null || now?.done != null) now.copy(settings = fresh.settings) else fresh }
    widgets.forEach { it.updateAll(context) }
}

/** Counts in small steps: a launcher shows about twelve widget updates a second. */
private suspend fun glide(step: (WidgetState, Float) -> WidgetState) {
    val from = state.value ?: return
    for (i in 1..14) {
        val t = 1 - (1 - i / 14f).pow(3)
        state.value = step(from, t).copy(wave = from.wave + i * .45f)
        delay(80)
    }
}

/** Shows [task] running in place, counts to the new value, holds the result for a moment, then rests. */
suspend fun runInWidgets(context: Context, task: Task, work: suspend () -> Long): Long = try {
    show(context) { it.copy(busy = task, done = null) }
    val back = coroutineScope {
        val waves = launch {
            while (task == Task.MEMORY) {
                state.update { it?.copy(wave = it.wave + .45f) }
                delay(120)
            }
        }
        work().also { waves.cancel() }
    }
    val free = freeSpace()
    val memory = context.graph.apps.memory()
    glide { s, t ->
        s.copy(free = s.free + ((free - s.free) * t).toLong(), memory = Memory(s.memory.used + ((memory.used - s.memory.used) * t).toLong(), memory.total))
    }
    show(context) { it.copy(busy = null, done = task, back = back) }
    delay(5_000)
    back
} finally {
    withContext(NonCancellable) {
        state.value = null
        refreshWidgets(context)
    }
}

class CleanAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        if (!context.graph.hasFiles) return context.startActivity(openApp(context))
        if (state.value.let { it?.busy != null || it?.done != null }) return
        show(context) { it.copy(busy = Task.CLEAN, done = null) } // at once, so the tap is felt
        quickClean(context)
    }
}

class CloseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        context.graph.ready.join()
        if (!context.graph.access.elevated) return context.startActivity(openApp(context, "memory"))
        if (state.value.let { it?.busy != null || it?.done != null }) return
        show(context) { it.copy(busy = Task.MEMORY, done = null) }
        quickClose(context)
    }
}

private class Look(context: Context, private val s: Settings) {
    private val light = scheme(context, s, false)
    private val dark = scheme(context, s, true)
    val isDark = when (s.brightness) {
        Brightness.AUTO -> context.resources.configuration.uiMode and 48 == 32
        else -> s.brightness == Brightness.DARK
    }

    private fun of(pick: (ColorScheme) -> Color) = when (s.brightness) {
        Brightness.AUTO -> ColorProvider(pick(light), pick(dark))
        Brightness.LIGHT -> ColorProvider(pick(light), pick(light))
        Brightness.DARK -> ColorProvider(pick(dark), pick(dark))
    }

    val card = of { it.primaryContainer }
    val onCard = of { it.onPrimaryContainer }
    val accent = of { it.primary }
    val onAccent = of { it.onPrimary }
    val row = of { it.surfaceContainer }
    val ink = of { it.onSurface }
    val soft = of { it.onSurfaceVariant }
    val mint = of { it.tertiary }
    val onMint = of { it.onTertiary }
    /** For what is drawn as a picture. */
    val now = if (isDark) dark else light
}

abstract class ZWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        if (state.value.let { it == null || it.busy == null && it.done == null }) state.value = read(context)
        provideContent {
            val now by state.collectAsState()
            now?.let { Content(it) }
        }
    }

    @Composable abstract fun Content(s: WidgetState)
}

@Composable
private fun Words(text: String, color: androidx.glance.unit.ColorProvider, size: Int, bold: Boolean = false, modifier: GlanceModifier = GlanceModifier) =
    Text(text, modifier, TextStyle(color, size.sp, if (bold) FontWeight.Bold else FontWeight.Medium), maxLines = 1)

@Composable
private fun Glyph(icon: Int, color: androidx.glance.unit.ColorProvider, size: Dp, label: String? = null) =
    Image(ImageProvider(icon), label, GlanceModifier.size(size), colorFilter = ColorFilter.tint(color))

/** The one thing a launcher animates smoothly by itself is a progress bar, so the working shape is one. */
@Composable
private fun Working(color: Color, size: Dp) {
    val views = RemoteViews(LocalContext.current.packageName, R.layout.widget_busy)
    if (Build.VERSION.SDK_INT >= 31) views.setColorStateList(R.id.busy, "setIndeterminateTintList", ColorStateList.valueOf(color.toArgb()))
    Box(GlanceModifier.size(size)) { AndroidRemoteViews(views, GlanceModifier.fillMaxSize()) }
}

class HeroWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        val size = LocalSize.current
        val small = size.height < 130.dp
        val narrow = size.width < 250.dp
        val busy = s.busy == Task.CLEAN
        val done = s.done == Task.CLEAN
        val safe = s.settings.safeBytes
        val ink = if (done) look.onMint else look.onCard
        Row(
            GlanceModifier.fillMaxSize().background(if (done) look.mint else look.card).cornerRadius(36.dp)
                .padding(horizontal = 20.dp, vertical = 10.dp).clickable(actionStartActivity(openApp(context))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(GlanceModifier.defaultWeight()) {
                Words(space(s.free), ink, if (small) 24 else if (narrow) 28 else 36, true)
                Words(
                    when {
                        done -> if (s.back > 0) "free, ${bytes(s.back)} back" else "free, all clean"
                        else -> "free of ${bytes(s.total)}"
                    }, ink, 14,
                )
                if (size.height > 100.dp) {
                    Spacer(GlanceModifier.height(if (size.height > 190.dp) 16.dp else 8.dp))
                    Box(
                        GlanceModifier.background(if (done) look.onMint else look.accent).cornerRadius(24.dp).height(48.dp).padding(horizontal = if (narrow) 14.dp else 22.dp).clickable(actionRunCallback<CleanAction>()),
                        Alignment.Center,
                    ) {
                        Words(
                            when {
                                !s.files -> if (narrow) "Allow access" else "Allow file access"
                                busy -> "Cleaning"
                                done -> "Done"
                                safe > 0 -> "Clean ${bytes(safe)}"
                                else -> "Clean"
                            }, if (done) look.mint else look.onAccent, 16, true,
                        )
                    }
                }
            }
            val side = minOf(size.height - 24.dp, size.width * .4f, 170.dp)
            // Without room for the shape, a narrow widget keeps the words and the button.
            if (side > 48.dp && (!narrow || size.height <= 100.dp)) Box(GlanceModifier.size(side).clickable(actionRunCallback<CleanAction>()), Alignment.Center) {
                if (busy) Working(look.now.primary, side)
                else {
                    val bumps = if (done || safe == 0L) restingBumps.map { 0f } else restingBumps
                    Image(ImageProvider(clutterBitmap(360, bumps, -.4f, (if (done) look.now.onTertiary else look.now.primary).toArgb())), null, GlanceModifier.fillMaxSize())
                    Glyph(if (done) R.drawable.ic_done else R.drawable.ic_clean, if (done) look.mint else look.onAccent, side / 4, "Clean")
                }
            }
        }
    }
}

class MemoryWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        val size = LocalSize.current
        val line = when {
            s.busy == Task.MEMORY -> "Closing apps"
            s.done == Task.MEMORY -> if (s.back > 0) "${bytes(s.back)} back" else "Nothing to close"
            s.adb -> "Tap to free"
            else -> "See recent apps"
        }
        Image(
            ImageProvider(tankBitmap(context, size.width.value, size.height.value, s, line, look.now)), "Memory, ${s.memory.percent} percent in use. $line",
            GlanceModifier.fillMaxSize().cornerRadius(36.dp).clickable(actionRunCallback<CloseAction>()), ContentScale.FillBounds,
        )
    }
}

/** A tank of liquid. The words change colour exactly where the surface crosses them. */
private fun tankBitmap(context: Context, wide: Float, high: Float, s: WidgetState, line: String, c: ColorScheme): Bitmap {
    val scale = minOf(context.resources.displayMetrics.density, 480 / maxOf(wide, high, 1f))
    val w = (wide * scale).toInt().coerceAtLeast(1)
    val h = (high * scale).toInt().coerceAtLeast(1)
    val font = context.resources.getFont(R.font.google_sans_flex_file)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    fun words(ink: Int) {
        val text = context.resources.configuration.fontScale.coerceAtMost(1.3f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = ink }
        fun draw(words: String, sp: Float, bold: Int, y: Float) {
            paint.fontVariationSettings = "'wght' $bold, 'ROND' 100"
            paint.textSize = sp * text * scale
            paint.textSize *= minOf(1f, (w - 32 * scale) / paint.measureText(words))
            canvas.drawText(words, 16 * scale, y, paint)
        }
        val big = if (high < 130) 30f else 44f
        draw("${s.memory.percent}%", big, 800, 14 * scale + big * text * scale * .85f)
        if (high >= 100) draw("${bytes(s.memory.used)} of ${bytes(s.memory.total)}", 13f, 600, h - 16 * scale - 20 * text * scale)
        draw(line, 15f, 700, h - 16 * scale)
    }
    canvas.drawColor(c.primaryContainer.toArgb())
    words(c.onPrimaryContainer.toArgb())
    val top = h * (1 - s.memory.used.toFloat() / s.memory.total.coerceAtLeast(1))
    val liquid = Path().apply {
        moveTo(0f, h.toFloat())
        for (x in 0..w step 4) lineTo(x.toFloat(), top + 5 * scale * sin(x / w.toFloat() * 2 * PI.toFloat() * 1.3f + s.wave))
        lineTo(w.toFloat(), top); lineTo(w.toFloat(), h.toFloat()); close()
    }
    canvas.clipPath(liquid)
    canvas.drawColor(c.primary.toArgb())
    words(c.onPrimary.toArgb())
    return bitmap
}

private fun back(s: WidgetState) = if (s.back > 0) bytes(s.back) else "Done"

class ButtonsWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        @Composable
        fun Cell(icon: Int, label: String, back: androidx.glance.unit.ColorProvider, ink: androidx.glance.unit.ColorProvider, action: Action, modifier: GlanceModifier, busy: Color? = null) =
            Column(
                modifier.fillMaxHeight().background(back).cornerRadius(32.dp).clickable(action),
                Alignment.CenterVertically, Alignment.CenterHorizontally,
            ) {
                if (busy != null) Working(busy, 30.dp) else Glyph(icon, ink, 26.dp)
                Spacer(GlanceModifier.height(4.dp))
                Words(label, ink, 13, true)
            }
        val clean = s.done == Task.CLEAN
        val closed = s.done == Task.MEMORY
        Column(GlanceModifier.fillMaxSize()) {
            Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                Cell(
                    if (clean) R.drawable.ic_done else R.drawable.ic_clean,
                    if (clean) back(s) else if (!s.files) "Allow" else if (s.settings.safeBytes > 0) bytes(s.settings.safeBytes) else "Clean",
                    if (clean) look.mint else look.accent, if (clean) look.onMint else look.onAccent, actionRunCallback<CleanAction>(), GlanceModifier.defaultWeight(),
                    look.now.onPrimary.takeIf { s.busy == Task.CLEAN },
                )
                Spacer(GlanceModifier.width(6.dp))
                Cell(
                    if (closed) R.drawable.ic_done else R.drawable.ic_memory, if (closed) back(s) else "${s.memory.percent}%",
                    if (closed) look.mint else look.card, if (closed) look.onMint else look.onCard, actionRunCallback<CloseAction>(), GlanceModifier.defaultWeight(),
                    look.now.primary.takeIf { s.busy == Task.MEMORY },
                )
            }
            Spacer(GlanceModifier.height(6.dp))
            Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                Cell(R.drawable.ic_chat, "Chats", look.row, look.ink, actionStartActivity(openApp(context, "chats")), GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                Cell(R.drawable.ic_dupe, "Copies", look.row, look.ink, actionStartActivity(openApp(context, "duplicates")), GlanceModifier.defaultWeight())
            }
        }
    }
}

class StripWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        val done = s.done == Task.CLEAN
        val safe = s.settings.safeBytes.coerceAtLeast(0).takeIf { !done } ?: 0
        Row(
            GlanceModifier.fillMaxSize().background(look.row).cornerRadius(36.dp).padding(start = 20.dp)
                .clickable(actionStartActivity(openApp(context, "storage"))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(GlanceModifier.defaultWeight()) {
                Row(GlanceModifier.fillMaxWidth()) {
                    Words("${space(s.free)} free", look.ink, 15, true, GlanceModifier.defaultWeight())
                    Words(
                        if (s.busy == Task.CLEAN) "Cleaning" else if (done) (if (s.back > 0) "${bytes(s.back)} back" else "All clean")
                        else if (!s.files) "Needs access" else if (safe > 0) "${bytes(safe)} can go" else "", look.soft, 13,
                    )
                }
                Spacer(GlanceModifier.height(7.dp))
                Image(
                    ImageProvider(barBitmap(LocalSize.current.width.value - 92, (s.total - s.free).toFloat() / s.total, safe.toFloat() / s.total, look.now)), null,
                    GlanceModifier.fillMaxWidth().height(12.dp), ContentScale.FillBounds,
                )
            }
            // The whole end of the strip cleans, so a tap beside the circle does not open the app.
            Box(GlanceModifier.width(72.dp).fillMaxHeight().clickable(actionRunCallback<CleanAction>()), Alignment.Center) {
                Box(GlanceModifier.size(48.dp).background(if (done) look.mint else look.accent).cornerRadius(24.dp), Alignment.Center) {
                    if (s.busy == Task.CLEAN) Working(look.now.onPrimary, 34.dp)
                    else Glyph(if (done) R.drawable.ic_done else R.drawable.ic_clean, if (done) look.onMint else look.onAccent, 22.dp, "Clean")
                }
            }
        }
    }
}

/** Used, then what can go, then free: three soft pills. Drawn at the size it is shown, so the ends stay round. */
internal fun barBitmap(width: Float, used: Float, safe: Float, c: ColorScheme): Bitmap {
    val high = 24f
    val wide = maxOf(width * 2, high * 4)
    val bitmap = Bitmap.createBitmap(wide.toInt(), high.toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    // A small share still gets a dot, or nobody would see it.
    val go = if (safe > 0) maxOf(wide * safe, high).coerceAtMost(wide) else 0f
    val end = (wide * used).coerceIn(minOf(high + go, wide), wide)
    fun pill(from: Float, to: Float, ink: Color) {
        if (to - from >= high / 2) canvas.drawRoundRect(from, 0f, to, high, high / 2, high / 2, paint.apply { color = ink.toArgb() })
    }
    pill(0f, end - go - if (go > 0) 5 else 0, c.primary)
    pill(end - go, end, c.tertiary)
    pill(end + 5, wide, c.surfaceContainerHighest)
    return bitmap
}

class HeroWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = HeroWidget() }
class MemoryWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = MemoryWidget() }
class ButtonsWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = ButtonsWidget() }
class StripWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = StripWidget() }
