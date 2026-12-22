package com.zakee.zedtv

data class Stream(
    val url: String,
    val userAgent: String?,
    val referrer: String?,
    /** Internet speed (kbps) its lightest and its best picture need; 0 when not known. */
    val lowKbps: Int = 0,
    val topKbps: Int = 0,
)

data class Channel(
    val id: String,
    val number: Int,
    val name: String,
    val group: String,
    val logo: String?,
    val streams: List<Stream>,
    /** The channel's own colour (ARGB), used for the light it throws on the screen. */
    val color: Int = DEFAULT_COLOR,
) {
    companion object {
        const val DEFAULT_COLOR = 0xFF5C8DFF.toInt()
    }
}

/** A TV programme; times are epoch seconds. */
data class Programme(val start: Long, val stop: Long, val title: String) {
    fun progress(now: Long): Float =
        if (stop <= start) 0f else ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
}
