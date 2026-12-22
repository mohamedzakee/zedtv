package com.zakee.zedtv

import android.content.Context

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("zedtv", Context.MODE_PRIVATE)

    fun lastChannel(ctx: Context): String? = sp(ctx).getString("last_channel", null)
    fun setLastChannel(ctx: Context, id: String) = sp(ctx).edit().putString("last_channel", id).apply()

    /** The best picture allowed; Automatic follows the internet speed. */
    fun quality(ctx: Context): Quality = Quality.values().getOrElse(sp(ctx).getInt("quality", 0)) { Quality.AUTO }
    fun setQuality(ctx: Context, q: Quality) = sp(ctx).edit().putInt("quality", q.ordinal).apply()

    /** Speed seen last time, so the first channel starts at a sensible quality. */
    fun lastSpeed(ctx: Context): Int = sp(ctx).getInt("speed_kbps", 0)
    fun setLastSpeed(ctx: Context, kbps: Int) = sp(ctx).edit().putInt("speed_kbps", kbps).apply()

    /** Live picture of the selected channel on the home screen. */
    fun livePreview(ctx: Context): Boolean = sp(ctx).getBoolean("live_preview", true)
    fun setLivePreview(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("live_preview", on).apply()
}
