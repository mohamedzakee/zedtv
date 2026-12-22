package com.zakee.zedtv

import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What's on now and next, shown the same way on the home screen and over the picture. */
class GuideText(
    private val group: View,
    private val now: TextView,
    private val times: View,
    private val start: TextView,
    private val bar: ProgressBar,
    private val stop: TextView,
    private val next: TextView,
) {
    private val clock = SimpleDateFormat("h:mm a", Locale.getDefault())
    private fun at(sec: Long) = clock.format(Date(sec * 1000))

    fun show(ch: Channel) {
        val (on, then) = Repo.guide.nowNext(ch.id)
        group.visibility = if (on == null && then == null) View.GONE else View.VISIBLE
        val playing = if (on == null) View.GONE else View.VISIBLE
        now.visibility = playing
        times.visibility = playing
        if (on != null) {
            now.text = on.title
            start.text = at(on.start)
            stop.text = at(on.stop)
            bar.progress = (on.progress(System.currentTimeMillis() / 1000) * bar.max).toInt()
        }
        next.visibility = if (then == null) View.GONE else View.VISIBLE
        if (then != null) next.text = next.context.getString(R.string.next_fmt, then.title, at(then.start))
    }
}
