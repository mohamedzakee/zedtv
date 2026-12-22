package com.zakee.zedtv

import android.content.Context

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("zedtv", Context.MODE_PRIVATE)

    fun lastChannel(ctx: Context): String? = sp(ctx).getString("last_channel", null)
    fun setLastChannel(ctx: Context, id: String) = sp(ctx).edit().putString("last_channel", id).apply()

    /** Live picture of the selected channel on the home screen. */
    fun livePreview(ctx: Context): Boolean = sp(ctx).getBoolean("live_preview", true)
    fun setLivePreview(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("live_preview", on).apply()
}
