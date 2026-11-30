package ca.heeney.t3usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SnapshotTest {
    @Test fun roundsAndClampsPercentAndHandlesOptionalDuration() {
        val snap = UsageSnapshot.parse(
            """
            {"generatedAt":"2026-11-29T13:30:00Z","providers":[
             {"id":"claude","name":"Claude","checkedAt":"2026-11-29T13:28:00Z","windows":[
              {"id":"a","kind":"session","label":"Session","usedPercent":57.6,"resetsAt":"2026-11-29T18:00:00Z","windowDurationMins":300},
              {"id":"b","kind":"weekly","label":"","usedPercent":-5,"windowDurationMins":0},
              {"id":"c","kind":"","label":"","usedPercent":142.3}]}]}
            """.trimIndent(),
        )
        assertEquals(Instant.parse("2026-11-29T13:30:00Z").toEpochMilli(), snap.generatedAt)
        assertEquals(1, snap.providers.size)
        val windows = snap.providers.single().windows
        assertEquals(3, windows.size)
        assertEquals(58, windows[0].usedPercent)
        assertEquals(300, windows[0].durationMins)
        assertEquals(0, windows[1].usedPercent)
        assertEquals("weekly", windows[1].label)
        assertNull(windows[1].durationMins)
        assertEquals(100, windows[2].usedPercent)
        assertEquals("Limit", windows[2].label)
        assertNull(windows[2].resetsAt)
    }

    @Test fun skipsNullAndNonNumericPercentAndEmptyProviders() {
        val snap = UsageSnapshot.parse(
            """
            {"generatedAt":"not-a-date","providers":[
             {"id":"empty","windows":[
              {"id":"n1","kind":"session","usedPercent":null},
              {"id":"n2","kind":"session","usedPercent":"oops"}]},
             {"id":"fallbackName","checkedAt":"bad","windows":[
              {"id":"ok","kind":"session","label":"Session","usedPercent":25,"resetsAt":"bad"}]}]}
            """.trimIndent(),
        )
        assertNull(snap.generatedAt)
        assertEquals(1, snap.providers.size)
        val p = snap.providers.single()
        assertEquals("fallbackName", p.name)
        assertNull(p.checkedAt)
        assertEquals(1, p.windows.size)
        assertEquals(25, p.windows.single().usedPercent)
        assertNull(p.windows.single().resetsAt)
    }

    @Test fun emptyJsonProducesNoProviders() {
        val snap = UsageSnapshot.parse("{}")
        assertNull(snap.generatedAt)
        assertTrue(snap.providers.isEmpty())
    }
}
