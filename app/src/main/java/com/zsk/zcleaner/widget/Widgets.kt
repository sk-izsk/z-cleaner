package com.zsk.zcleaner.widget

import android.content.Context
import android.os.Environment
import android.os.StatFs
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
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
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
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

class WidgetState(
    val settings: Settings, val free: Long, val total: Long, val memory: Memory,
    /** 1 is the resting shape, 0 a plain circle. */
    val clutter: Float, val turn: Float, val busy: Boolean,
) {
    fun copy(clutter: Float, turn: Float, busy: Boolean) = WidgetState(settings, free, total, memory, clutter, turn, busy)
}

private val state = MutableStateFlow<WidgetState?>(null)
private val widgets = listOf(HeroWidget(), MemoryWidget(), ButtonsWidget(), StripWidget())

private suspend fun read(context: Context): WidgetState {
    val disk = StatFs(Environment.getDataDirectory().path)
    val settings = context.graph.store.settings.first()
    return WidgetState(
        settings, disk.availableBytes, disk.totalBytes, context.graph.apps.memory(),
        if (settings.safeBytes == 0L) 0f else 1f, -.4f, false,
    )
}

suspend fun refreshWidgets(context: Context) {
    val fresh = read(context)
    state.update { now -> if (now?.busy == true) fresh.copy(now.clutter, now.turn, true) else fresh }
    widgets.forEach { it.updateAll(context) }
}

/** Home screen widgets cannot run an animation, so the shape moves in a few steps. */
suspend fun animateWidgets(context: Context, busy: Boolean) {
    if (busy) for (step in 1..5) {
        state.value = (state.value ?: read(context)).copy(1f - step * .16f, -.4f + step * .25f, true)
        widgets.forEach { it.updateAll(context) }
        delay(160)
    } else {
        state.value = null
        refreshWidgets(context)
    }
}

class CleanAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        if (context.graph.hasFiles) quickClean(context) else context.startActivity(openApp(context))
    }
}

class CloseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val graph = context.graph
        if (!graph.access.elevated) return context.startActivity(openApp(context, "memory"))
        graph.apps.close(graph.apps.running().filter { it.idle }.map { it.pkg })
        delay(1_000)
        refreshWidgets(context)
    }
}

private class Look(context: Context, private val s: Settings) {
    private val light = scheme(context, s, false)
    private val dark = scheme(context, s, true)
    val isDark = when (s.brightness) {
        Brightness.AUTO -> context.resources.configuration.uiMode and 48 == 32
        else -> s.brightness == Brightness.DARK
    }

    private fun of(pick: (androidx.compose.material3.ColorScheme) -> Color) = when (s.brightness) {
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
    val shape = (if (isDark) dark else light).primary.toArgb()
}

abstract class ZWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        if (state.value?.busy != true) state.value = read(context)
        provideContent {
            val now by state.collectAsState()
            now?.let { Content(it) }
        }
    }

    @Composable internal abstract fun Content(s: WidgetState)
}

@Composable
private fun Words(text: String, color: androidx.glance.unit.ColorProvider, size: Int, bold: Boolean = false, modifier: GlanceModifier = GlanceModifier) =
    Text(text, modifier, TextStyle(color, size.sp, if (bold) FontWeight.Bold else FontWeight.Medium), maxLines = 1)

private fun cleanLine(s: WidgetState) = when {
    s.busy -> "Cleaning"
    s.settings.safeBytes < 0 -> "Tap Clean to look"
    s.settings.safeBytes == 0L -> "All clean"
    else -> "${bytes(s.settings.safeBytes)} can go"
}

@Composable
private fun Pill(text: String, look: Look, action: Action) = Box(
    GlanceModifier.background(look.accent).cornerRadius(24.dp).height(48.dp).padding(horizontal = 24.dp).clickable(action),
    Alignment.Center,
) { Words(text, look.onAccent, 16, true) }

class HeroWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        val size = LocalSize.current
        val small = size.height < 130.dp
        Row(
            GlanceModifier.fillMaxSize().background(look.card).cornerRadius(28.dp).padding(if (small) 14.dp else 20.dp).clickable(actionStartActivity(openApp(context))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(GlanceModifier.defaultWeight()) {
                Words("${bytes(s.free)} free", look.onCard, if (small) 19 else 24, true)
                if (!small) Words(cleanLine(s), look.onCard, 14)
                Spacer(GlanceModifier.height(if (small) 6.dp else 12.dp))
                Pill(if (s.busy) "Cleaning" else "Clean", look, actionRunCallback<CleanAction>())
            }
            val side = minOf(size.height - 32.dp, size.width / 3, 160.dp)
            if (side > 56.dp) Image(
                ImageProvider(clutterBitmap(320, restingBumps.map { it * s.clutter }, s.turn, look.shape)), null, GlanceModifier.size(side),
            )
        }
    }
}

class MemoryWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val look = Look(LocalContext.current, s.settings)
        val size = LocalSize.current
        val fill: Dp = size.height * (s.memory.percent / 100f)
        Box(
            GlanceModifier.fillMaxSize().background(look.card).cornerRadius(28.dp).clickable(actionRunCallback<CloseAction>())
                .semantics { contentDescription = "Memory, ${s.memory.percent} percent in use. Closes idle apps." },
            Alignment.BottomStart,
        ) {
            Box(GlanceModifier.fillMaxWidth().height(fill).background(look.accent)) {}
            // With too little fill for the words, they stand on the card above it.
            val small = size.height < 130.dp
            val inside = fill >= if (small) 60.dp else 90.dp
            val ink = if (inside) look.onAccent else look.onCard
            Box(GlanceModifier.fillMaxSize(), if (inside) Alignment.BottomStart else Alignment.TopStart) {
                Column(GlanceModifier.padding(if (small) 10.dp else 16.dp)) {
                    Words("${s.memory.percent}%", ink, if (small) 22 else 28, true)
                    Words("Memory", ink, 14)
                }
            }
        }
    }
}

class ButtonsWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        @Composable
        fun Cell(icon: Int, label: String, action: Action, modifier: GlanceModifier) =
            Box(modifier.fillMaxHeight().background(look.row).cornerRadius(24.dp).clickable(action), Alignment.Center) {
                Image(ImageProvider(icon), label, GlanceModifier.size(26.dp), colorFilter = ColorFilter.tint(look.accent))
            }
        Column(GlanceModifier.fillMaxSize()) {
            Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                Cell(R.drawable.ic_clean, "Clean", actionRunCallback<CleanAction>(), GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                Cell(R.drawable.ic_chat, "Chat media", actionStartActivity(openApp(context, "chats")), GlanceModifier.defaultWeight())
            }
            Spacer(GlanceModifier.height(6.dp))
            Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                Cell(R.drawable.ic_dupe, "Duplicates", actionStartActivity(openApp(context, "duplicates")), GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                Cell(R.drawable.ic_bin, "Bin", actionStartActivity(openApp(context, "bin")), GlanceModifier.defaultWeight())
            }
        }
    }
}

class StripWidget : ZWidget() {
    @Composable
    override fun Content(s: WidgetState) {
        val context = LocalContext.current
        val look = Look(context, s.settings)
        Row(
            GlanceModifier.fillMaxSize().background(look.row).cornerRadius(28.dp).padding(start = 20.dp, end = 10.dp)
                .clickable(actionStartActivity(openApp(context, "storage"))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(GlanceModifier.defaultWeight()) {
                Words(if (s.busy) "Cleaning" else "${bytes(s.total - s.free)} of ${bytes(s.total)} used", look.ink, 14, true)
                Spacer(GlanceModifier.height(6.dp))
                LinearProgressIndicator(
                    1f - s.free.toFloat() / s.total, GlanceModifier.fillMaxWidth().height(6.dp), look.accent, look.card,
                )
            }
            Spacer(GlanceModifier.width(14.dp))
            Box(
                GlanceModifier.size(48.dp).background(look.accent).cornerRadius(24.dp).clickable(actionRunCallback<CleanAction>()), Alignment.Center,
            ) { Image(ImageProvider(R.drawable.ic_clean), "Clean", GlanceModifier.size(22.dp), colorFilter = ColorFilter.tint(look.onAccent)) }
        }
    }
}

class HeroWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = HeroWidget() }
class MemoryWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = MemoryWidget() }
class ButtonsWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = ButtonsWidget() }
class StripWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = StripWidget() }
