package ca.heeney.t3usage

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import kotlin.math.abs

/**
 * Draws the widget with real Android graphics and writes PNGs to app/build/previews, so the layout
 * can be checked without a phone. Without Nothing's system fonts it falls back to monospace.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class RenderPreviewTest {
    private val now = Instant.parse("2026-11-29T13:30:00Z").toEpochMilli()
    private val snapshot = UsageSnapshot.parse(
        """
        {"generatedAt":"2026-11-29T13:30:00Z","providers":[
         {"id":"claudeAgent","name":"Claude","checkedAt":"2026-11-29T13:28:28Z","windows":[
          {"id":"five_hour","kind":"session","label":"Session","usedPercent":58,"resetsAt":"2026-11-29T13:50:00Z","windowDurationMins":300},
          {"id":"seven_day","kind":"weekly","label":"Weekly","usedPercent":24,"resetsAt":"2026-12-03T19:00:00Z","windowDurationMins":10080}]},
         {"id":"antigravity","name":"Antigravity","checkedAt":"2026-11-29T13:28:26Z","windows":[
          {"id":"gemini-5h","kind":"session","label":"Gemini 5h","usedPercent":91.4,"resetsAt":"2026-11-29T14:00:13Z","windowDurationMins":300},
          {"id":"gemini-weekly","kind":"weekly","label":"Gemini wk","usedPercent":57.3,"resetsAt":"2026-12-03T08:13:32Z","windowDurationMins":10080},
          {"id":"3p-5h","kind":"session","label":"Claude+GPT 5h","usedPercent":0,"windowDurationMins":300},
          {"id":"3p-weekly","kind":"weekly","label":"Claude+GPT wk","usedPercent":0,"windowDurationMins":10080}]}]}
        """.trimIndent(),
    )
    private val ok = UsageRenderer.Status(fetchedAt = now, error = null, errorAt = 0)
    private val out = File("build/previews").apply { mkdirs() }

    private fun save(name: String, renderer: UsageRenderer, layers: UsageRenderer.Layers) {
        File(out, "$name.png").outputStream().use { renderer.composite(layers).compress(Bitmap.CompressFormat.PNG, 100, it) }
        // Light mode: the launcher tints the same masks with widget_fg (values/colors.xml) over the light glass.
        val light = renderer.composite(layers, foreground = 0xFF000000.toInt(), background = 0xFFF2F2F2.toInt())
        File(out, "$name-light.png").outputStream().use { light.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun rendersWidgetPreviews() {
        val context = RuntimeEnvironment.getApplication()
        for (showLeft in listOf(true, false)) {
            val renderer = UsageRenderer(context, showLeft)
            val mode = if (showLeft) "left" else "used"
            // 2x2 square, 2x3 default, and 2x5 single-screen sizes from Nothing Phone (3a).
            save("2x2-$mode", renderer, renderer.render(159f, 160f, snapshot, ok, now))
            save("2x3-$mode", renderer, renderer.render(159f, 249f, snapshot, ok, now))
            save("2x5-$mode", renderer, renderer.render(159f, 420f, snapshot, ok, now))
        }
        val renderer = UsageRenderer(context)
        val failing = UsageRenderer.Status(fetchedAt = now - 60_000, error = "UnknownHostException", errorAt = now)
        save("2x3-failing", renderer, renderer.render(159f, 249f, snapshot, failing, now))
        save("empty", renderer, renderer.render(159f, 249f, null, failing, now))
        save("4x2-wide", renderer, renderer.render(330f, 160f, snapshot, ok, now))
        save("tall-3x4", renderer, renderer.render(278f, 367f, snapshot, ok, now))
    }

    @Test fun tallWidgetFitsEverythingOnOneScreen() {
        val plan = UsageRenderer.plan(159f, 420f, snapshot.providers)
        assertTrue(plan.fitsAll)
        assertEquals(2 + 6, plan.rows.size)
        assertEquals(plan.rows.size, plan.visibleCount)
    }

    @Test fun square2x2ShowsWholeClaudeSectionWithoutBlankGap() {
        val plan = UsageRenderer.plan(159f, 160f, snapshot.providers)
        assertFalse(plan.fitsAll)
        assertEquals("2x2 should show Claude header + Session + Weekly cleanly", 3, plan.visibleCount)
        val visibleH = plan.rows.take(plan.visibleCount).sumOf { UsageRenderer.rowHeightDp(it, plan.k).toDouble() }.toFloat()
        assertTrue("exact fit at 2x2", abs(14f + visibleH + plan.footerHeightDp - 160f) < 0.5f)
    }

    @Test fun eachProviderHeaderAppearsExactlyOnce() {
        for ((w, h) in listOf(159f to 160f, 159f to 249f, 278f to 367f, 330f to 160f, 159f to 420f)) {
            val plan = UsageRenderer.plan(w, h, snapshot.providers)
            val headers = plan.rows.filterIsInstance<UsageRenderer.Row.Header>()
            assertEquals("headers at ${w}x$h", snapshot.providers.map { it.id }, headers.map { it.provider.id })
            assertTrue("first header omits separator", headers.first().first)
            assertTrue("other headers draw separator", headers.drop(1).all { !it.first })
            val windows = plan.rows.filterIsInstance<UsageRenderer.Row.Window>().map { it.window }
            assertEquals("windows at ${w}x$h", snapshot.providers.flatMap { it.windows }, windows)
        }
    }

    @Test fun standardScrollableSizesCutCleanlyBetweenWholeRows() {
        val sizes = listOf(
            159f to 160f,
            159f to 200f,
            159f to 249f,
            159f to 280f,
            159f to 320f,
            240f to 249f,
            278f to 367f,
            330f to 160f,
            330f to 300f,
        )
        for ((w, h) in sizes) {
            val plan = UsageRenderer.plan(w, h, snapshot.providers)
            assertFalse("expected scroll at ${w}x$h", plan.fitsAll)
            assertTrue("visibleCount in range at ${w}x$h", plan.visibleCount in 2 until plan.rows.size)
            assertTrue(
                "last visible row at ${w}x$h must be a Window (not a dangling Header)",
                plan.rows[plan.visibleCount - 1] is UsageRenderer.Row.Window,
            )
            val visibleH = plan.rows.take(plan.visibleCount).sumOf { UsageRenderer.rowHeightDp(it, plan.k).toDouble() }.toFloat()
            val totalH = 14f + visibleH + plan.footerHeightDp
            assertTrue(
                "viewport mismatch at ${w}x$h: 14 + visibleH=$visibleH + footer=${plan.footerHeightDp} = $totalH vs $h",
                abs(totalH - h) < 0.5f,
            )
        }
    }

    @Test fun singleProviderFitsWithoutScrollingAt2x2() {
        val single = listOf(snapshot.providers.first())
        val plan = UsageRenderer.plan(159f, 160f, single)
        assertTrue(plan.fitsAll)
        assertEquals(3, plan.rows.size)
    }

    @Test fun awkwardHeightsNeverLeaveDanglingHeaders() {
        for ((w, h) in listOf(159f to 140f, 159f to 215f, 159f to 350f)) {
            val plan = UsageRenderer.plan(w, h, snapshot.providers)
            assertTrue("visibleCount positive at ${w}x$h", plan.visibleCount in 1..plan.rows.size)
            assertTrue(
                "last visible row at ${w}x$h must be a Window",
                plan.rows[plan.visibleCount - 1] is UsageRenderer.Row.Window,
            )
        }
    }

    @Test fun resetLabelAndDescribeHandleEdgeCases() {
        val renderer = UsageRenderer(RuntimeEnvironment.getApplication(), showLeft = true)
        assertEquals("--", renderer.resetLabel(null, now))
        assertEquals("RESET", renderer.resetLabel(now - 1_000, now))
        assertEquals("20M", renderer.resetLabel(now + 20 * 60_000L, now))
        assertEquals("2H 05M", renderer.resetLabel(now + (2 * 60 + 5) * 60_000L, now))
        assertTrue(renderer.describe(snapshot, now).contains("42% left"))
        assertTrue(renderer.describe(null, now).contains("no data"))
    }
}
