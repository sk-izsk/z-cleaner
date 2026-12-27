package com.zsk.zcleaner.ui

import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Paint
import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

/** One bump for each kind of clutter. No clutter is a plain circle. */
fun clutterPath(cx: Float, cy: Float, radius: Float, bumps: List<Float>, turn: Float): Path = Path().apply {
    val width = .62f * PI.toFloat() / bumps.size
    for (k in 0 until 144) {
        val angle = k / 144f * 2 * PI.toFloat()
        var r = 1f
        bumps.forEachIndexed { i, bump ->
            val gap = abs(angle - i * 2 * PI.toFloat() / bumps.size).let { min(it, 2 * PI.toFloat() - it) }
            r += bump * exp(-(gap * gap) / (width * width))
        }
        val x = cx + radius * r * cos(angle + turn)
        val y = cy + radius * r * sin(angle + turn)
        if (k == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** Ten times more clutter adds the same step, so a small kind still shows next to a huge one. */
fun bump(bytes: Long): Float = if (bytes <= 0) 0f else (.06f + .055f * ln(1 + bytes / 20_000_000f)).coerceAtMost(.36f)

val restingBumps = listOf(.34f, .2f, .16f, .1f, .3f, .24f)

@Composable
fun calm(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** Turns fast while [busy], then coasts to a stop so an idle screen costs no battery. */
@Composable
fun Clutter(bumps: List<Float>, color: Color, busy: Boolean, modifier: Modifier = Modifier, radius: Float = .31f) {
    val now = bumps.map {
        animateFloatAsState(it, spring(.45f, Spring.StiffnessLow), label = "bump").value
    }
    var turn by remember { mutableFloatStateOf(-.4f) }
    val calm = calm()
    LaunchedEffect(busy, calm) {
        if (calm) return@LaunchedEffect
        var speed = if (busy) .3f else .9f
        var last = withFrameNanos { it }
        while (busy || speed > .01f) withFrameNanos { t ->
            val dt = ((t - last) / 1e9f).coerceAtMost(.05f)
            last = t
            speed += ((if (busy) 1.1f else 0f) - speed) * dt * if (busy) 3f else .9f
            turn += speed * dt
        }
    }
    Canvas(modifier) {
        drawPath(clutterPath(size.width / 2, size.height / 2, size.minDimension * radius, now, turn), color)
    }
}

fun clutterBitmap(px: Int, bumps: List<Float>, turn: Float, color: Int): Bitmap =
    Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
        val path = clutterPath(px / 2f, px / 2f, px * .33f, bumps, turn).asAndroidPath()
        BitmapCanvas(it).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
    }
