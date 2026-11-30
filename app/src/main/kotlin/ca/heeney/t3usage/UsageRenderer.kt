package ca.heeney.t3usage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextUtils
import android.text.format.DateFormat
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws the widget as two alpha masks: [Layers.mono] for everything monochrome (the launcher tints
 * it black or white to match the system theme) and [Layers.red] for the sparse Nothing-red accents:
 * provider bullets, the failure "!", windows that are nearly exhausted, and running ahead of pace.
 *
 * Everything is drawn on one screen when it fits the widget (stretch the widget taller and it will).
 * When it doesn't, the rows scroll vertically in one continuous list (each provider header appears
 * once) with a pinned footer and an auto-hiding scrollbar. The scale is chosen so whole rows fill
 * standard widget heights cleanly without stretching the gaps between rows.
 *
 * @param showLeft show percent left (like Claude's own widget) rather than percent used.
 */
class UsageRenderer(context: Context, private val showLeft: Boolean = true) {

    /** A provider header or one limit window; [Header.first] omits the dotted divider above it. */
    sealed interface Row {
        data class Header(val provider: UsageProvider, val first: Boolean) : Row
        data class Window(val window: UsageWindow) : Row
    }

    /**
     * How a snapshot is laid out at one widget size:
     * - [fitsAll]: true when every row fits on one screen (no scrolling needed).
     * - [visibleCount]: number of leading rows that fit cleanly in the initial viewport (or all rows).
     */
    class Plan(
        val k: Float,
        val rows: List<Row>,
        val fitsAll: Boolean,
        val visibleCount: Int,
        val footerHeightDp: Float,
    )

    class Layers(val mono: Bitmap, val red: Bitmap)

    data class Status(val fetchedAt: Long, val error: String?, val errorAt: Long) {
        val failing: Boolean get() = error != null && errorAt >= fetchedAt
    }

    private val density = context.resources.displayMetrics.density
    private val is24h = DateFormat.is24HourFormat(context)
    private val zone: ZoneId = ZoneId.systemDefault()

    // Nothing OS ships its own typefaces in /system/fonts; fall back to the platform monospace elsewhere.
    val ndot: Typeface = systemFont("Ndot-57.otf") ?: Typeface.MONOSPACE
    val ndotCaps: Typeface = systemFont("NDot57Caps.otf") ?: ndot
    val mono: Typeface = systemFont("LetteraMonoLL-Regular.otf") ?: Typeface.MONOSPACE
    val monoMedium: Typeface = systemFont("LetteraMonoLL-Medium.otf") ?: mono
    val hasNothingFonts: Boolean = ndot !== Typeface.MONOSPACE && mono !== Typeface.MONOSPACE

    /** Pixel canvas for one strip: [d] converts design dp to pixels at scale [k]. */
    private inner class Strip(val k: Float, widthDp: Float, heightDp: Float) {
        val width = max(1, (widthDp * density).roundToInt())
        val height = max(1, (heightDp * density).roundToInt())
        val monoBitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val redBitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val monoCanvas = Canvas(monoBitmap)
        val redCanvas = Canvas(redBitmap)
        val x0 = PAD * density
        val x1 = width - PAD * density
        fun d(value: Float) = value * k * density
        fun layers() = Layers(monoBitmap, redBitmap)
    }

    fun rowHeightDp(row: Row, plan: Plan): Float = rowHeightDp(row, plan.k)

    fun renderRow(plan: Plan, widthDp: Float, row: Row, now: Long): Layers = when (row) {
        is Row.Header -> renderHeader(plan, widthDp, row)
        is Row.Window -> renderWindow(plan, widthDp, row.window, now)
    }

    private fun renderHeader(plan: Plan, widthDp: Float, row: Row.Header): Layers {
        val strip = Strip(plan.k, widthDp, rowHeightDp(row, plan))
        with(strip) {
            val y = if (row.first) {
                0f
            } else {
                drawDotRow(monoCanvas, x0, x1, d(SEP_TOP), d(SEP_DOT), d(SEP_PITCH), fill(SEPARATOR))
                d(SEPARATOR_H)
            }
            val headPaint = textPaint(ndotCaps, d(HEAD_TEXT), 1f)
            val smallPaint = textPaint(mono, d(SMALL_TEXT), SECONDARY)
            val headBaseline = y - headPaint.ascent()
            // Provider header: red dot + name, with what the big numbers mean on the right.
            val radius = d(HEAD_DOT) / 2f
            redCanvas.drawCircle(x0 + radius, y + d(HEAD_TEXT) / 2f, radius, fill(1f))
            val unit = if (showLeft) "% LEFT" else "% USED"
            val unitWidth = smallPaint.measureText(unit)
            monoCanvas.drawText(unit, x1 - unitWidth, headBaseline, smallPaint)
            val nameX = x0 + d(HEAD_DOT) + d(HEAD_DOT_GAP)
            val nameRoom = x1 - unitWidth - d(LABEL_GAP) - nameX
            monoCanvas.drawText(clip(row.provider.name.uppercase(), nameRoom, headPaint), nameX, headBaseline, headPaint)
        }
        return strip.layers()
    }

    private fun renderWindow(plan: Plan, widthDp: Float, window: UsageWindow, now: Long): Layers {
        val strip = Strip(plan.k, widthDp, rowHeightDp(Row.Window(window), plan))
        with(strip) {
            val pctPaint = textPaint(ndot, d(PCT_TEXT), 1f)
            val labelPaint = textPaint(monoMedium, d(LABEL_TEXT), SECONDARY)
            val smallPaint = textPaint(mono, d(SMALL_TEXT), SECONDARY)
            val resetPassed = window.resetsAt != null && window.resetsAt <= now
            val used = if (resetPassed) 0 else window.usedPercent
            val shown = if (showLeft) 100 - used else used
            val hot = used >= HOT_PERCENT
            val pace = if (resetPassed) null else Pace.of(window, now)
            val ahead = pace?.kind == Pace.Kind.AHEAD

            // Line 1: window label (left) and the big dot-matrix percentage (right), baseline aligned.
            var y = 0f
            val baseline = y - pctPaint.ascent()
            val pct = "$shown%"
            val pctWidth = pctPaint.measureText(pct)
            (if (hot) redCanvas else monoCanvas).drawText(pct, x1 - pctWidth, baseline, pctPaint)
            val labelRoom = x1 - pctWidth - d(LABEL_GAP) - x0
            monoCanvas.drawText(clip(window.label.uppercase(), labelRoom, labelPaint), x0, baseline, labelPaint)
            y += d(LINE1_H) + d(LINE1_GAP)

            // Dot-matrix bar: the shown share lit (red once nearly exhausted), the rest dim, plus a
            // taller column of dots where you would be if usage kept pace with the clock.
            val marker = pace?.let { if (showLeft) 1f - it.elapsed else it.elapsed }
            drawBar(
                monoCanvas, if (hot) redCanvas else monoCanvas, if (ahead) redCanvas else monoCanvas,
                x0, x1, y, d(DOT), d(PITCH), d(ROW_GAP), shown / 100f, marker,
            )
            y += BAR_ROWS * d(DOT) + (BAR_ROWS - 1) * d(ROW_GAP) + d(BAR_GAP)

            // Line 3: reset countdown (left) and pace (right; red when ahead).
            val textBaseline = y - smallPaint.ascent()
            var resetRoom = x1 - x0
            if (pace != null) {
                val text = paceLabel(pace)
                val paint = if (ahead) textPaint(monoMedium, d(SMALL_TEXT), 1f) else smallPaint
                val width = paint.measureText(text)
                (if (ahead) redCanvas else monoCanvas).drawText(text, x1 - width, textBaseline, paint)
                resetRoom -= width + d(LABEL_GAP)
            }
            monoCanvas.drawText(clip("RESETS " + resetLabel(window.resetsAt, now), resetRoom, smallPaint), x0, textBaseline, smallPaint)
        }
        return strip.layers()
    }

    /** Pinned footer strip for scrollable widgets (and composited at the bottom of single-view widgets). */
    fun renderFooter(plan: Plan, widthDp: Float, snapshot: UsageSnapshot, status: Status): Layers {
        val strip = Strip(plan.k, widthDp, plan.footerHeightDp)
        with(strip) {
            val smallPaint = textPaint(mono, d(SMALL_TEXT), SECONDARY)
            val footGap = if (plan.fitsAll) FOOT_GAP else SCROLL_FOOT_GAP
            val footTop = d(footGap)
            var footRight = x1
            if (status.failing) {
                val bang = textPaint(ndot, d(FOOT_BANG), 1f)
                val bangWidth = bang.measureText("!")
                redCanvas.drawText("!", footRight - bangWidth, footTop - bang.ascent() - (d(FOOT_BANG) - d(FOOT_H)) / 2f, bang)
                footRight -= bangWidth + d(LABEL_GAP)
            }
            val checked = snapshot.providers.mapNotNull { it.checkedAt }.minOrNull()
            val footer = if (checked != null) "AS OF " + clock(checked) else "NO CHECK TIME"
            monoCanvas.drawText(clip(footer, footRight - x0, smallPaint), x0, footTop - smallPaint.ascent(), smallPaint)
        }
        return strip.layers()
    }

    /** Full-widget picture for the empty/error state, which is not a list. */
    fun renderEmpty(widthDp: Float, heightDp: Float, status: Status): Layers {
        val width = max(1, (widthDp * density).roundToInt())
        val height = max(1, (heightDp * density).roundToInt())
        val mono = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val red = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val pad = PAD * density
        drawEmpty(Canvas(mono), Canvas(red), pad, width - pad, pad, status)
        return Layers(mono, red)
    }

    /** Layout at this size; [Plan.fitsAll] is true when everything fits without scrolling. */
    fun plan(widthDp: Float, heightDp: Float, snapshot: UsageSnapshot): Plan = plan(widthDp, heightDp, snapshot.providers)

    /**
     * Full-widget bitmap at [widthDp] x [heightDp]: used directly for single-screen widgets and as
     * the initial-viewport preview in settings and tests (matching the ListView clip at scroll=0).
     */
    fun render(widthDp: Float, heightDp: Float, snapshot: UsageSnapshot?, status: Status, now: Long): Layers {
        if (snapshot == null || snapshot.providers.isEmpty()) return renderEmpty(widthDp, heightDp, status)
        val plan = plan(widthDp, heightDp, snapshot)
        val width = max(1, (widthDp * density).roundToInt())
        val height = max(1, (heightDp * density).roundToInt())
        val monoBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val redBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val monoCanvas = Canvas(monoBitmap)
        val redCanvas = Canvas(redBitmap)

        val topInset = (PAD * density).roundToInt()
        val footer = renderFooter(plan, widthDp, snapshot, status)
        val footerTop = max(topInset, height - footer.mono.height)

        monoCanvas.save()
        redCanvas.save()
        monoCanvas.clipRect(0, topInset, width, footerTop)
        redCanvas.clipRect(0, topInset, width, footerTop)
        var y = topInset.toFloat()
        for (row in plan.rows) {
            if (y >= footerTop) break
            val layers = renderRow(plan, widthDp, row, now)
            monoCanvas.drawBitmap(layers.mono, 0f, y, null)
            redCanvas.drawBitmap(layers.red, 0f, y, null)
            y += layers.mono.height
        }
        monoCanvas.restore()
        redCanvas.restore()

        monoCanvas.drawBitmap(footer.mono, 0f, footerTop.toFloat(), null)
        redCanvas.drawBitmap(footer.red, 0f, footerTop.toFloat(), null)
        return Layers(monoBitmap, redBitmap)
    }

    /** Composited ARGB preview (black background) for the settings screen and debugging. */
    fun composite(layers: Layers, foreground: Int = Color.WHITE, background: Int = Color.BLACK): Bitmap {
        val out = Bitmap.createBitmap(layers.mono.width, layers.mono.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(background)
        canvas.drawBitmap(layers.mono, 0f, 0f, Paint().apply { color = foreground })
        canvas.drawBitmap(layers.red, 0f, 0f, Paint().apply { color = NOTHING_RED })
        return out
    }

    fun describe(snapshot: UsageSnapshot?, now: Long): String {
        if (snapshot == null || snapshot.providers.isEmpty()) return "T3 usage: no data yet"
        return snapshot.providers.joinToString("; ") { provider ->
            provider.name + ": " + provider.windows.joinToString(", ") { window ->
                val amount = if (showLeft) "${100 - window.usedPercent}% left" else "${window.usedPercent}% used"
                val pace = Pace.of(window, now)?.let { ", " + paceLabel(it).lowercase() } ?: ""
                "${window.label} $amount$pace, resets ${resetLabel(window.resetsAt, now).lowercase()}"
            }
        }
    }

    // ---- drawing helpers -----------------------------------------------------------------------

    /**
     * [fraction] of the dots lit from the left. If [marker] is set, the dot column nearest that
     * fraction becomes a taller column (one extra dot above and below) drawn on [markerCanvas].
     */
    private fun drawBar(
        monoCanvas: Canvas, litCanvas: Canvas, markerCanvas: Canvas, x0: Float, x1: Float, top: Float,
        dot: Float, pitch: Float, rowGap: Float, fraction: Float, marker: Float?,
    ) {
        val dim = fill(DIM)
        val lit = fill(1f)
        val count = max(2, ((x1 - x0 - dot) / pitch).toInt() + 1)
        val step = (x1 - x0 - dot) / (count - 1) // stretch so the last dot meets the right edge
        val filled = fraction.coerceIn(0f, 1f) * count
        val markerIndex = marker?.let { (it.coerceIn(0f, 1f) * (count - 1)).roundToInt() }
        val radius = dot / 2f
        val partial = Paint(lit)
        for (row in 0 until BAR_ROWS) {
            val cy = top + row * (dot + rowGap) + radius
            for (i in 0 until count) {
                if (i == markerIndex) continue
                val cx = x0 + i * step + radius
                when {
                    i + 1 <= filled -> litCanvas.drawCircle(cx, cy, radius, lit)
                    i < filled -> {
                        monoCanvas.drawCircle(cx, cy, radius, dim)
                        partial.alpha = ((filled - i) * 255).roundToInt().coerceIn(0, 255)
                        litCanvas.drawCircle(cx, cy, radius, partial)
                    }
                    else -> monoCanvas.drawCircle(cx, cy, radius, dim)
                }
            }
        }
        if (markerIndex != null) {
            val cx = x0 + markerIndex * step + radius
            for (row in -1..BAR_ROWS) markerCanvas.drawCircle(cx, top + row * (dot + rowGap) + radius, radius, lit)
        }
    }

    private fun drawDotRow(canvas: Canvas, x0: Float, x1: Float, top: Float, dot: Float, pitch: Float, paint: Paint) {
        val count = max(2, ((x1 - x0 - dot) / pitch).toInt() + 1)
        val step = (x1 - x0 - dot) / (count - 1)
        val radius = dot / 2f
        for (i in 0 until count) canvas.drawCircle(x0 + i * step + radius, top + radius, radius, paint)
    }

    private fun drawEmpty(monoCanvas: Canvas, redCanvas: Canvas, x0: Float, x1: Float, pad: Float, status: Status) {
        val title = textPaint(ndotCaps, 14f * density, 1f)
        val body = textPaint(mono, 8f * density, SECONDARY)
        var y = pad
        redCanvas.drawCircle(x0 + 2.5f * density, y + 7f * density, 2.5f * density, fill(1f))
        monoCanvas.drawText("NO DATA", x0 + 11f * density, y - title.ascent(), title)
        y += 14f * density + 10f * density
        val message = status.error ?: "WAITING FOR FIRST REFRESH"
        for (line in wrap(message.uppercase(), x1 - x0, body).take(4)) {
            monoCanvas.drawText(line, x0, y - body.ascent(), body)
            y += 11f * density
        }
        y += 6f * density
        monoCanvas.drawText("TAP TO RETRY", x0, y - body.ascent(), body)
    }

    private fun wrap(text: String, room: Float, paint: Paint): List<String> {
        val lines = ArrayList<String>()
        var current = StringBuilder()
        for (word in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= room || current.isEmpty()) {
                current = StringBuilder(candidate)
            } else {
                lines.add(current.toString())
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines.map { clip(it, room, paint) }
    }

    private fun clip(text: String, room: Float, paint: Paint): String =
        TextUtils.ellipsize(text, android.text.TextPaint(paint), max(room, 0f), TextUtils.TruncateAt.END).toString()

    private fun textPaint(font: Typeface, size: Float, alpha: Float): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = font
            textSize = size
            color = Color.WHITE
            this.alpha = (alpha * 255).roundToInt()
        }

    private fun fill(alpha: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        this.alpha = (alpha * 255).roundToInt()
    }

    fun paceLabel(pace: Pace): String = when (pace.kind) {
        Pace.Kind.AHEAD -> "AHEAD"
        Pace.Kind.UNDER -> "UNDER"
        Pace.Kind.ON -> "ON PACE"
    }

    // ---- time formatting -----------------------------------------------------------------------

    fun clock(epochMs: Long): String =
        DateTimeFormatter.ofPattern(if (is24h) "H:mm" else "h:mm a", Locale.US)
            .format(Instant.ofEpochMilli(epochMs).atZone(zone)).uppercase()

    fun resetLabel(resetsAt: Long?, now: Long): String {
        if (resetsAt == null) return "--"
        val delta = resetsAt - now
        if (delta <= 0) return "RESET"
        if (delta < DAY_MS) {
            val minutes = delta / 60_000L
            val hours = minutes / 60
            val rest = minutes % 60
            return if (hours > 0) "${hours}H ${rest.toString().padStart(2, '0')}M" else "${max(rest, 1)}M"
        }
        val at = Instant.ofEpochMilli(resetsAt).atZone(zone)
        val pattern = if (delta < 6 * DAY_MS) (if (is24h) "EEE H:mm" else "EEE h:mm a") else "MMM d"
        return DateTimeFormatter.ofPattern(pattern, Locale.US).format(at).uppercase()
    }

    private fun systemFont(name: String): Typeface? = runCatching {
        val file = File("/system/fonts/$name")
        if (file.canRead()) Typeface.createFromFile(file) else null
    }.getOrNull()

    companion object {
        const val NOTHING_RED = 0xFFD71921.toInt()

        /** Scale factor for a widget [widthDp] wide; the design width is a 2-cell widget on a 5-column grid. */
        private fun scale(widthDp: Float): Float = ((widthDp - 2 * PAD) / DESIGN_CONTENT_W).coerceIn(MIN_K, MAX_K)

        /** Design units for one row (top [PAD] lives on the ListView / canvas inset, not inside row 0). */
        private fun rowUnits(row: Row): Float = when (row) {
            is Row.Header -> (if (row.first) 0f else SEPARATOR_H) + HEAD_TEXT + HEAD_GAP
            is Row.Window -> WINDOW_H
        }

        fun rowHeightDp(row: Row, k: Float): Float = rowUnits(row) * k

        /**
         * One screen if every row fits (shrinking down to [MIN_FIT] at most). Otherwise build one
         * continuous list (each provider header appears once) with uniform tight spacing; when a
         * clean whole-row cut falls near the natural scale, pick that exact scale so no row sits
         * half-sliced at the bottom of the widget.
         */
        fun plan(widthDp: Float, heightDp: Float, providers: List<UsageProvider>): Plan {
            val widthK = scale(widthDp)
            val all = providers.flatMapIndexed { index, provider ->
                listOf<Row>(Row.Header(provider, first = index == 0)) + provider.windows.map { Row.Window(it) }
            }
            val innerH = max(1f, heightDp - 2 * PAD)
            if (all.isEmpty()) {
                return Plan(widthK, all, fitsAll = true, visibleCount = 0, footerHeightDp = (FOOT_GAP + FOOT_H) * widthK + PAD)
            }

            val totalUnits = all.sumOf { rowUnits(it).toDouble() }.toFloat()
            val singleNeeded = totalUnits - WIN_GAP + FOOT_GAP + FOOT_H
            val fitK = minOf(widthK, innerH / singleNeeded)
            val minFitK = minOf(widthK, 1f) * MIN_FIT

            // Valid scroll cut-points: prefixes that end on a Window (never a dangling provider header).
            data class Cut(val count: Int, val units: Float)
            val cuts = ArrayList<Cut>()
            var acc = 0f
            all.forEachIndexed { index, row ->
                acc += rowUnits(row)
                if (row is Row.Window) cuts.add(Cut(index + 1, acc))
            }

            if (fitK >= minFitK || cuts.size <= 1) {
                val k = max(0.4f, fitK)
                return Plan(k, all, fitsAll = true, visibleCount = all.size, footerHeightDp = (FOOT_GAP + FOOT_H) * k + PAD)
            }

            val scrollCuts = cuts.dropLast(1)
            val minScrollK = minOf(widthK, 1f) * MIN_SCROLL_FIT
            val maxScrollK = minOf(MAX_K, widthK * MAX_STRETCH)
            val footUnits = SCROLL_FOOT_GAP + FOOT_H

            // Pick a whole-row cut whose exact viewport-filling scale stays near widthK (no stretched gaps).
            val best = scrollCuts
                .map { cut -> cut to innerH / (cut.units + footUnits) }
                .filter { (_, k) -> k in minScrollK..maxScrollK }
                .minByOrNull { (cut, k) -> abs(k - widthK) - cut.count * 0.002f }

            if (best != null) {
                val (cut, k) = best
                return Plan(k, all, fitsAll = false, visibleCount = cut.count, footerHeightDp = footUnits * k + PAD)
            }

            // Unusual height between cuts: keep natural tight spacing instead of adding artificial gaps.
            val k = widthK
            val visible = scrollCuts.lastOrNull { (it.units + footUnits) * k <= innerH + 0.01f }?.count ?: scrollCuts.first().count
            return Plan(k, all, fitsAll = false, visibleCount = visible, footerHeightDp = footUnits * k + PAD)
        }

        // Alpha of monochrome elements (relative to the launcher's foreground tint).
        private const val SECONDARY = 0.55f
        private const val DIM = 0.18f
        private const val SEPARATOR = 0.30f
        /** Percent used at which a window's bar and number turn red ("almost out"). */
        private const val HOT_PERCENT = 85

        // Layout in dp at scale 1; the design width is a 2-cell widget on a 5-column grid.
        private const val PAD = 14f
        private const val DESIGN_CONTENT_W = 132f
        private const val MIN_K = 0.6f
        private const val MAX_K = 1.25f
        private const val HEAD_TEXT = 11f
        private const val HEAD_DOT = 5f
        private const val HEAD_DOT_GAP = 6f
        private const val HEAD_GAP = 8f
        private const val PCT_TEXT = 18f
        private const val LABEL_TEXT = 8.5f
        private const val LABEL_GAP = 6f
        private const val SMALL_TEXT = 8f
        private const val LINE1_H = 18f
        private const val LINE1_GAP = 7f // room for the pace marker's extra top dot
        private const val DOT = 3f
        private const val PITCH = 5f
        private const val ROW_GAP = 2f
        private const val BAR_ROWS = 3
        private const val BAR_GAP = 7f // room for the pace marker's extra bottom dot
        private const val RESET_H = 10f
        private const val WIN_GAP = 9f
        private const val WINDOW_H = LINE1_H + LINE1_GAP + BAR_ROWS * DOT + (BAR_ROWS - 1) * ROW_GAP + BAR_GAP + RESET_H + WIN_GAP
        private const val SEP_TOP = 1f
        private const val SEP_DOT = 1.5f
        private const val SEP_PITCH = 4f
        private const val SEP_BOTTOM = 10f
        private const val SEPARATOR_H = SEP_TOP + SEP_DOT + SEP_BOTTOM
        /** Smallest shrink accepted to fit every row on a single non-scrolling screen. */
        private const val MIN_FIT = 0.85f
        /** Smallest shrink accepted to land a clean whole-row cut in a scrolling widget (e.g. 2x2). */
        private const val MIN_SCROLL_FIT = 0.78f
        /** Largest stretch above width scale accepted to land a clean whole-row cut. */
        private const val MAX_STRETCH = 1.08f
        private const val FOOT_H = 10f
        private const val FOOT_GAP = 8f
        /** Smaller top gap inside the pinned footer because the last visible window already carries [WIN_GAP]. */
        private const val SCROLL_FOOT_GAP = 4f
        private const val FOOT_BANG = 12f
        private const val DAY_MS = 24 * 60 * 60_000L
    }
}
