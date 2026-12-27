package com.zsk.zcleaner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ApplicationProvider
import com.zsk.zcleaner.access.Memory
import com.zsk.zcleaner.widget.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws every widget into build/widgets. The gallery previews in drawable-nodpi are made from these. */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "xxhdpi")
class WidgetTest {
    private val gb = 1_000_000_000L
    private val rest = WidgetState(Settings(safeBytes = 13 * gb), 161 * gb, 234 * gb, Memory(7_300_000_000, 12 * gb), files = true, adb = true)

    private fun draw(name: String, widget: ZWidget, w: Int, h: Int, s: WidgetState): List<String> = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val views = GlanceRemoteViews().compose(context, DpSize(w.dp, h.dp)) { widget.Content(s) }.remoteViews
        val density = context.resources.displayMetrics.density
        val pw = (w * density).toInt()
        val ph = (h * density).toInt()
        val frame = FrameLayout(context)
        val view = views.apply(context, frame)
        frame.addView(view, ViewGroup.LayoutParams(-1, -1))
        frame.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, pw, ph)
        val bitmap = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        frame.draw(Canvas(bitmap))
        round(frame, frame, bitmap)
        File("build/widgets").mkdirs()
        File("build/widgets/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        fun words(v: View): List<String> = when (v) {
            is TextView -> listOf(v.text.toString())
            is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
            else -> listOfNotNull(v.contentDescription?.toString())
        }
        words(frame).filter { it.isNotEmpty() }
    }

    /** A drawing in memory skips rounded corners, which the launcher does draw. */
    private fun round(view: View, top: ViewGroup, bitmap: Bitmap) {
        if (view is ViewGroup) for (i in 0 until view.childCount) round(view.getChildAt(i), top, bitmap)
        val outline = android.graphics.Outline().also { view.outlineProvider?.getOutline(view, it) }
        if (!view.clipToOutline || outline.radius <= 0) return
        val box = android.graphics.Rect(0, 0, view.width, view.height).also { top.offsetDescendantRectToMyCoords(view, it) }
        val r = minOf(outline.radius, box.width() / 2f, box.height() / 2f)
        val behind = if (box.left > 2 && box.top > 2) bitmap.getPixel(box.left - 2, box.top - 2) else 0
        for (x in 0 until r.toInt()) for (y in 0 until r.toInt()) if (kotlin.math.hypot(r - x, r - y) > r)
            for (px in listOf(box.left + x, box.right - 1 - x)) for (py in listOf(box.top + y, box.bottom - 1 - y)) bitmap.setPixel(px, py, behind)
    }

    @Test fun eachStateSaysWhatHappens() {
        val cleaning = rest.copy(busy = Task.CLEAN)
        val cleaned = rest.copy(free = 174 * gb, done = Task.CLEAN, back = 13 * gb, settings = Settings(safeBytes = 0))
        val closed = rest.copy(memory = Memory(5 * gb, 12 * gb), done = Task.MEMORY, back = 2_300_000_000)
        assertTrue("Clean 13 GB" in draw("hero", HeroWidget(), 360, 176, rest))
        assertTrue("Cleaning" in draw("hero_busy", HeroWidget(), 360, 176, cleaning))
        assertTrue(draw("hero_done", HeroWidget(), 360, 176, cleaned).containsAll(listOf("174.0 GB", "free, 13 GB back")))
        assertTrue("Allow file access" in draw("hero_access", HeroWidget(), 360, 176, rest.copy(files = false)))
        draw("hero_small", HeroWidget(), 280, 84, rest)
        draw("hero_square", HeroWidget(), 180, 176, rest)
        assertTrue(draw("memory", MemoryWidget(), 176, 176, rest).single().endsWith("Tap to free"))
        assertTrue(draw("memory_done", MemoryWidget(), 176, 176, closed).single().endsWith("2.3 GB back"))
        assertTrue(draw("memory_noadb", MemoryWidget(), 176, 90, rest.copy(adb = false)).single().endsWith("See recent apps"))
        assertTrue("61%" in draw("buttons", ButtonsWidget(), 176, 176, rest.copy(memory = Memory(61, 100))))
        assertTrue("13 GB" in draw("buttons_done", ButtonsWidget(), 176, 176, cleaned))
        assertTrue("13 GB can go" in draw("strip", StripWidget(), 360, 76, rest))
        draw("strip_busy", StripWidget(), 360, 76, cleaning)
        assertTrue("13 GB back" in draw("strip_done", StripWidget(), 360, 76, cleaned))
    }

    @Test @Config(sdk = [34], qualifiers = "night-xxhdpi") fun night() {
        draw("night_hero", HeroWidget(), 360, 176, rest)
        draw("night_memory", MemoryWidget(), 176, 176, rest)
        draw("night_buttons", ButtonsWidget(), 176, 176, rest)
        draw("night_strip", StripWidget(), 360, 76, rest)
    }

    @Test fun barFitsEveryShare() {
        // An SD card can hold more clutter than the phone itself is big.
        for (used in listOf(0f, .5f, 1f)) for (safe in listOf(0f, .001f, .96f, 1f, 3f)) barBitmap(300f, used, safe, androidx.compose.material3.lightColorScheme())
    }
}
