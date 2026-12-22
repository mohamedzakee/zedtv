package com.zakee.zedtv

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.TextView

/** Type a channel number on the remote: shows where it leads, then jumps after a short pause. */
class NumberEntry(private val box: View, private val onNumber: (Int) -> Unit) {
    private val digitsView: TextView = box.findViewById(R.id.entryDigits)
    private val nameView: TextView = box.findViewById(R.id.entryName)
    private val handler = Handler(Looper.getMainLooper())
    private var digits = ""
    private val commit = Runnable {
        val n = digits.toIntOrNull()
        cancel()
        n?.let(onNumber)
    }

    fun handle(keyCode: Int): Boolean {
        val d = when (keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> return false
        }
        if (digits.length >= 3) digits = ""
        digits += d
        digitsView.text = digits
        val ch = Repo.byNumber(digits.toInt())
        nameView.text = ch?.name ?: box.context.getString(R.string.no_channel)
        box.visibility = View.VISIBLE
        handler.removeCallbacks(commit)
        handler.postDelayed(commit, 1500)
        return true
    }

    fun cancel() {
        handler.removeCallbacks(commit)
        digits = ""
        box.visibility = View.GONE
    }
}
