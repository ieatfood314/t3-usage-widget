package ca.heeney.t3usage

import kotlin.math.roundToInt

/**
 * Whether a window is being used faster or slower than time is passing, using T3 Code's own rule:
 * compare percent used with percent of the window elapsed; more than [TOLERANCE] points apart is
 * ahead (spending faster than the window elapses) or under (headroom left).
 */
data class Pace(val kind: Kind, val delta: Int, val elapsed: Float) {
    enum class Kind { AHEAD, ON, UNDER }

    companion object {
        private const val TOLERANCE = 5f

        /** Null when the window has no reset time or length, or it has already reset. */
        fun of(window: UsageWindow, now: Long): Pace? {
            val resetsAt = window.resetsAt ?: return null
            val durationMs = (window.durationMins ?: return null) * 60_000L
            if (durationMs <= 0 || resetsAt <= now) return null
            val elapsed = ((durationMs - (resetsAt - now)).toFloat() / durationMs).coerceIn(0f, 1f)
            val delta = window.usedPercent - elapsed * 100f
            val kind = when {
                delta > TOLERANCE -> Kind.AHEAD
                delta < -TOLERANCE -> Kind.UNDER
                else -> Kind.ON
            }
            return Pace(kind, delta.roundToInt(), elapsed)
        }
    }
}
