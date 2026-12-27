package com.zsk.zcleaner.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.zsk.zcleaner.Brightness
import com.zsk.zcleaner.R
import com.zsk.zcleaner.Settings
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Equal steps in OKLCH look equally bright in every hue, so one recipe makes all four colours. */
fun oklch(l: Double, c: Double, hue: Float): Color {
    val h = Math.toRadians(hue.toDouble())
    val a = c * cos(h)
    val b = c * sin(h)
    val x = (l + .3963377774 * a + .2158037573 * b).pow(3)
    val y = (l - .1055613458 * a - .0638541728 * b).pow(3)
    val z = (l - .0894841775 * a - 1.291485548 * b).pow(3)
    fun s(v: Double) = (if (v <= .0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - .055).coerceIn(.0, 1.0).toFloat()
    return Color(
        s(4.0767416621 * x - 3.3077115913 * y + .2309699292 * z),
        s(-1.2684380046 * x + 2.6097574011 * y - .3413193965 * z),
        s(-.0041960863 * x - .7034186147 * y + 1.707614701 * z),
    )
}

private fun dark(h: Float) = darkColorScheme(
    background = oklch(.19, .018, h), surface = oklch(.19, .018, h),
    surfaceContainer = oklch(.245, .025, h), surfaceContainerHigh = oklch(.31, .035, h), surfaceContainerHighest = oklch(.36, .04, h),
    outline = oklch(.6, .05, h), outlineVariant = oklch(.43, .05, h),
    onBackground = oklch(.95, .015, h), onSurface = oklch(.95, .015, h), onSurfaceVariant = oklch(.82, .035, h),
    inversePrimary = oklch(.47, .16, h),
    primary = oklch(.84, .1, h), onPrimary = oklch(.29, .11, h),
    primaryContainer = oklch(.41, .14, h), onPrimaryContainer = oklch(.95, .035, h),
    secondaryContainer = oklch(.41, .14, h), onSecondaryContainer = oklch(.95, .035, h),
).mint(true)

private fun light(h: Float) = lightColorScheme(
    background = oklch(.965, .014, h), surface = oklch(.965, .014, h),
    surfaceContainer = Color.White, surfaceContainerHigh = oklch(.91, .04, h), surfaceContainerHighest = oklch(.88, .05, h),
    outline = oklch(.55, .06, h), outlineVariant = oklch(.83, .05, h),
    onBackground = oklch(.22, .04, h), onSurface = oklch(.22, .04, h), onSurfaceVariant = oklch(.45, .05, h),
    inversePrimary = oklch(.84, .1, h),
    primary = oklch(.47, .16, h), onPrimary = Color.White,
    primaryContainer = oklch(.88, .08, h), onPrimaryContainer = oklch(.3, .12, h),
    secondaryContainer = oklch(.88, .08, h), onSecondaryContainer = oklch(.3, .12, h),
).mint(false)

/** Mint means done or connected, whatever the theme. */
private fun ColorScheme.mint(dark: Boolean) = copy(
    tertiary = if (dark) oklch(.87, .1, 175f) else oklch(.82, .11, 175f), onTertiary = oklch(.27, .06, 175f),
)

fun scheme(context: Context, s: Settings, dark: Boolean): ColorScheme {
    val base = when {
        s.wallpaper && Build.VERSION.SDK_INT >= 31 ->
            (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).mint(dark)
        dark -> dark(s.hue.degrees)
        else -> light(s.hue.degrees)
    }
    return if (dark && s.black) base.copy(
        background = Color.Black, surface = Color.Black,
        surfaceContainer = oklch(.18, .012, s.hue.degrees), surfaceContainerHigh = oklch(.25, .02, s.hue.degrees),
    ) else base
}

@Composable
fun isDark(s: Settings) = when (s.brightness) {
    Brightness.AUTO -> isSystemInDarkTheme()
    Brightness.LIGHT -> false
    Brightness.DARK -> true
}

private fun face(weight: Int) = Font(
    R.font.google_sans_flex_file, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("ROND", 100f)),
)

private val sans = FontFamily(face(400), face(500), face(600), face(700), face(800))

private fun type(size: Int, line: Int, weight: Int) =
    TextStyle(fontFamily = sans, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), fontFeatureSettings = "tnum")

private val typography = Typography(
    displayLarge = type(64, 68, 800), displayMedium = type(52, 56, 800), displaySmall = type(40, 46, 800),
    headlineLarge = type(32, 38, 800), headlineMedium = type(28, 34, 800), headlineSmall = type(24, 30, 800),
    titleLarge = type(20, 26, 800), titleMedium = type(16, 21, 700), titleSmall = type(14, 19, 700),
    bodyLarge = type(16, 22, 500), bodyMedium = type(14, 19, 500), bodySmall = type(13, 17, 500),
    labelLarge = type(16, 20, 700), labelMedium = type(13, 17, 600), labelSmall = type(12, 15, 600),
)

@Composable
fun ZTheme(settings: Settings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isDark(settings)
    val colors = remember(settings.wallpaper, settings.hue, settings.black, dark) { scheme(context, settings, dark) }
    MaterialExpressiveTheme(colors, MotionScheme.expressive(), typography = typography, content = content)
}
