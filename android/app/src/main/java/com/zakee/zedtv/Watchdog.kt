package com.zakee.zedtv

/**
 * Watches a picture that isn't moving and tells a slow connection from a dead channel.
 *
 * Video still trickling in means the internet is slow: ask for a lighter picture and wait.
 * Nothing coming in means the channel itself is down: move on quickly.
 */
class Watchdog {
    enum class Step { WAIT, SAY_SLOW, LIGHTER, GIVE_UP }

    private val samples = ArrayDeque<Pair<Long, Long>>()
    private var began = 0L
    private var starting = true
    private var saidSlow = false
    private var askedLighter = false

    fun begin(now: Long, bytes: Long, starting: Boolean) {
        samples.clear()
        samples.add(now to bytes)
        began = now
        this.starting = starting
        saidSlow = false
        askedLighter = false
    }

    /** Speed over the last few seconds, including a download that hasn't finished yet. */
    fun kbps(): Int {
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        return if (t1 <= t0) 0 else ((b1 - b0) * 8 / (t1 - t0)).toInt()
    }

    fun tick(now: Long, bytes: Long): Step {
        samples.add(now to bytes)
        while (samples.size > 2 && samples.first().first < now - WINDOW_MS) samples.removeFirst()
        val waited = now - began
        if (waited < NOTICE_MS) return Step.WAIT
        val speed = kbps()
        if (speed < DEAD_KBPS) return if (waited >= (if (starting) DEAD_START_MS else DEAD_MID_MS)) Step.GIVE_UP else Step.WAIT
        // Plenty is arriving and still no picture: something other than speed is wrong.
        if (speed > FAST_KBPS) return if (waited >= FAST_LIMIT_MS) Step.GIVE_UP else Step.WAIT
        if (!saidSlow) { saidSlow = true; return Step.SAY_SLOW }
        if (!askedLighter && waited >= LIGHTER_MS) { askedLighter = true; return Step.LIGHTER }
        return if (waited >= SLOW_LIMIT_MS) Step.GIVE_UP else Step.WAIT
    }

    companion object {
        const val WINDOW_MS = 8_000L
        const val NOTICE_MS = 5_000L
        const val DEAD_START_MS = 9_000L
        const val DEAD_MID_MS = 15_000L
        const val LIGHTER_MS = 8_000L
        const val FAST_LIMIT_MS = 15_000L
        const val SLOW_LIMIT_MS = 45_000L
        /** Less than this is only playlists being refreshed, not video. */
        const val DEAD_KBPS = 50
        const val FAST_KBPS = 6_000
    }
}
