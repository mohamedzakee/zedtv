package com.zakee.zedtv

import com.zakee.zedtv.Watchdog.Step
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowInternetTest {
    /** Steps other than WAIT, with the second they happened, at a steady download speed. */
    private fun run(kbps: Int, starting: Boolean = true, seconds: Int = 60): List<Pair<Int, Step>> {
        val w = Watchdog().apply { begin(0, 0, starting) }
        return (1..seconds).map { it to w.tick(it * 1000L, it * kbps * 125L) }.filter { it.second != Step.WAIT }
    }

    @Test fun deadChannelIsDroppedQuickly() {
        assertEquals(9 to Step.GIVE_UP, run(0).first())
        assertEquals(15 to Step.GIVE_UP, run(0, starting = false).first())
    }

    @Test fun playlistRefreshesAloneDoNotCountAsVideo() = assertEquals(9 to Step.GIVE_UP, run(10).first())

    @Test fun slowInternetGetsALighterPictureInsteadOfAnError() {
        val steps = run(700)
        assertEquals(listOf(5 to Step.SAY_SLOW, 8 to Step.LIGHTER, 45 to Step.GIVE_UP), steps.take(3))
    }

    @Test fun fastButNoPictureMovesOn() = assertEquals(15 to Step.GIVE_UP, run(20_000).first())

    @Test fun measuresSpeed() {
        val w = Watchdog().apply { begin(0, 0, true) }
        for (i in 1..20) w.tick(i * 1000L, i * 1000 * 125L)
        assertEquals(1000, w.kbps())
    }

    private val heavy = Stream("heavy", null, null, 3200, 3200)
    private val light = Stream("light", null, null, 400, 2000)

    @After fun reset() = Repo.streamHealth.clear()

    @Test fun lighterStreamGoesFirstOnlyWhenNeeded() {
        val both = listOf(heavy, light)
        assertEquals(heavy, Net.order(both, 0, Quality.AUTO).first())
        assertEquals(heavy, Net.order(both, 9000, Quality.AUTO).first())
        assertEquals(light, Net.order(both, 1500, Quality.AUTO).first())
        assertEquals(light, Net.order(both, 9000, Quality.LOW).first())
        assertEquals(2, Net.order(both, 1500, Quality.AUTO).size)
    }

    @Test fun brokenLightStreamIsNotPreferred() {
        Repo.streamHealth["light"] = false
        assertEquals(heavy, Net.order(listOf(heavy, light), 1500, Quality.AUTO).first())
        assertTrue(Net.order(emptyList(), 1500, Quality.AUTO).isEmpty())
    }
}
