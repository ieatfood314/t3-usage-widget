package ca.heeney.t3usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaceTest {
    private val now = 1_000_000_000_000L
    private fun window(used: Int, minutesLeft: Long?, duration: Int? = 300) = UsageWindow(
        id = "w", kind = "session", label = "Session", usedPercent = used,
        resetsAt = minutesLeft?.let { now + it * 60_000L }, durationMins = duration,
    )

    @Test fun aheadWhenUsingFasterThanTimePasses() {
        // 300-minute window, 150 left: half elapsed, 70% used -> 20 points ahead.
        val pace = Pace.of(window(used = 70, minutesLeft = 150), now)!!
        assertEquals(Pace.Kind.AHEAD, pace.kind)
        assertEquals(20, pace.delta)
        assertEquals(0.5f, pace.elapsed, 0.0001f)
    }

    @Test fun underWhenHeadroomLeft() {
        val pace = Pace.of(window(used = 10, minutesLeft = 30), now)!!
        assertEquals(Pace.Kind.UNDER, pace.kind)
        assertEquals(-80, pace.delta)
    }

    @Test fun onPaceWithinFivePoints() {
        assertEquals(Pace.Kind.ON, Pace.of(window(used = 55, minutesLeft = 150), now)!!.kind)
        assertEquals(Pace.Kind.ON, Pace.of(window(used = 45, minutesLeft = 150), now)!!.kind)
    }

    @Test fun noPaceWithoutLengthOrResetOrAfterReset() {
        assertNull(Pace.of(window(used = 50, minutesLeft = 100, duration = null), now))
        assertNull(Pace.of(window(used = 50, minutesLeft = null), now))
        assertNull(Pace.of(window(used = 50, minutesLeft = -1), now))
    }

    @Test fun elapsedClampedWhenResetIsFurtherAwayThanTheWindow() {
        assertEquals(0f, Pace.of(window(used = 0, minutesLeft = 400), now)!!.elapsed, 0f)
    }
}
