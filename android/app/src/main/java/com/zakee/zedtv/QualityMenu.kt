package com.zakee.zedtv

import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView

/** The picture quality choices that slide in from the right (▶). */
class QualityMenu(private val sheet: View, private val onPick: (Quality) -> Unit) {
    private val rows = listOf(
        Triple(Quality.AUTO, R.string.quality_auto, R.string.quality_auto_sub),
        Triple(Quality.MEDIUM, R.string.quality_medium, R.string.quality_medium_sub),
        Triple(Quality.LOW, R.string.quality_low, R.string.quality_low_sub),
    )
    private val list: ViewGroup = sheet.findViewById(R.id.qualityRows)
    private val note: TextView = sheet.findViewById(R.id.qualityNote)

    val isOpen get() = sheet.visibility == View.VISIBLE

    init {
        rows.forEachIndexed { i, (quality, name, sub) ->
            val row = list.getChildAt(i)
            row.findViewById<TextView>(R.id.qName).setText(name)
            row.findViewById<TextView>(R.id.qSub).setText(sub)
            row.setOnClickListener { close(); onPick(quality) }
        }
    }

    fun open(current: Quality, text: String) {
        note.text = text
        note.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        rows.forEachIndexed { i, (quality, _, _) ->
            list.getChildAt(i).findViewById<View>(R.id.qChosen).visibility = if (quality == current) View.VISIBLE else View.INVISIBLE
        }
        sheet.animate().cancel()
        sheet.visibility = View.VISIBLE
        sheet.alpha = 0f
        sheet.translationX = 60f
        sheet.animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        list.getChildAt(rows.indexOfFirst { it.first == current }).requestFocus()
    }

    fun close() {
        sheet.animate().cancel()
        sheet.visibility = View.GONE
    }
}
