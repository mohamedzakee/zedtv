package com.zakee.zedtv

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** The best picture allowed. Width is unlimited because old channels are 4:3 and new ones 16:9. */
enum class Quality(val maxHeight: Int, val maxKbps: Int) {
    AUTO(Int.MAX_VALUE, Int.MAX_VALUE), MEDIUM(720, 3_000), LOW(480, 1_300)
}

/** How fast the internet is, learned from the video that has already been downloaded. */
@OptIn(UnstableApi::class)
object Net {
    /** Video bytes received since the app started; if this moves, the connection is alive. */
    val bytes = AtomicLong()

    /** Measured speed in this session, 0 until some video has been downloaded. */
    @Volatile var kbps = 0
        private set

    private var meter: DefaultBandwidthMeter? = null

    private val counter = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferEnd(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, spec: DataSpec, isNetwork: Boolean, count: Int) {
            bytes.addAndGet(count.toLong())
        }
    }

    /** One meter for the whole app, so a new channel starts at the quality the last one ended on. */
    fun meter(ctx: Context): DefaultBandwidthMeter = meter ?: run {
        val app = ctx.applicationContext
        val builder = DefaultBandwidthMeter.Builder(app).setResetOnNetworkTypeChange(false)
        Prefs.lastSpeed(app).takeIf { it > 0 }?.let { builder.setInitialBitrateEstimate(it * 1000L) }
        builder.build().also { m ->
            m.addEventListener(Handler(Looper.getMainLooper())) { _, _, estimate ->
                kbps = (estimate / 1000).toInt()
            }
            meter = m
        }
    }

    fun save(ctx: Context) { if (kbps > 0) Prefs.setLastSpeed(ctx, kbps) }

    fun source(s: Stream): DataSource.Factory =
        OkHttpDataSource.Factory(Repo.http).setUserAgent(s.userAgent ?: HealthCheck.DEFAULT_UA)
            .setTransferListener(counter)
            .also { f -> s.referrer?.let { f.setDefaultRequestProperties(mapOf("Referer" to it)) } }

    /** Is the internet itself working? Asked before blaming a channel. */
    suspend fun reachable(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Repo.http.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(Repo.PLAYLIST_URL).head().build()).execute().use { it.code < 500 }
        }.getOrDefault(false)
    }

    /**
     * Streams in the order to try them. Working ones come first; when the first needs more than the
     * connection can give (or a low quality was chosen), a lighter one goes ahead of it.
     */
    fun order(streams: List<Stream>, speed: Int, quality: Quality): List<Stream> {
        val first = streams.firstOrNull() ?: return streams
        val budget = if (speed > 0) minOf(quality.maxKbps, (speed / 1.2).toInt()) else quality.maxKbps
        if (first.lowKbps <= budget) return streams
        val lighter = streams.filter { it.lowKbps in 1 until first.lowKbps && Repo.streamHealth[it.url] != false }
            .minByOrNull { it.lowKbps } ?: return streams
        return listOf(lighter) + (streams - lighter)
    }
}
