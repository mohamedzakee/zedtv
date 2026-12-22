package com.zakee.zedtv

import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/**
 * Silent live picture of the selected channel on the home screen.
 *
 * It waits until you rest on a channel, asks for the smallest picture on offer, and stops by itself
 * after a short while, so browsing stays light on the connection.
 */
@OptIn(UnstableApi::class)
class LivePreview(private val frame: View, private val texture: TextureView, private val art: View) {
    private companion object {
        const val REST_MS = 1_100L
        const val GIVE_UP_MS = 9_000L
        const val SHOW_FOR_MS = 40_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var wanted: Channel? = null

    fun show(ch: Channel) {
        if (ch.id == wanted?.id) return
        stop()
        wanted = ch
        handler.postDelayed({ start(ch) }, REST_MS)
    }

    /** Stops and frees the video decoder (many TVs only have one or two). */
    fun stop() {
        wanted = null
        end()
    }

    private fun end() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        frame.animate().cancel()
        if (frame.alpha > 0f) frame.animate().alpha(0f).setDuration(220).start()
        art.animate().cancel()
        art.animate().alpha(1f).setDuration(260).start()
    }

    private fun start(ch: Channel) {
        val s = Net.order(Repo.orderedStreams(ch), Net.kbps, Quality.LOW).firstOrNull() ?: return
        if (Repo.streamHealth[s.url] == false) return
        // On a slow connection keep all of it for the channel you open; the logo stays instead.
        if (Net.kbps in 1 until 2 * s.lowKbps.coerceAtLeast(600)) return
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(4_000, 8_000, 800, 1_500).build()
        val p = ExoPlayer.Builder(frame.context).setLoadControl(load).setBandwidthMeter(Net.meter(frame.context)).build()
        player = p
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(854, 480).setMaxVideoBitrate(1_200_000)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        p.volume = 0f
        p.setVideoTextureView(texture)
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                handler.removeCallbacksAndMessages(null)
                handler.postDelayed({ end() }, SHOW_FOR_MS)
                frame.animate().alpha(1f).setDuration(600).start()
                art.animate().alpha(0f).setDuration(400).start()
            }
            override fun onVideoSizeChanged(size: VideoSize) = crop(size)
            override fun onPlayerError(error: PlaybackException) = end()
        })
        val item = MediaItem.Builder().setUri(s.url).apply {
            if (s.url.contains(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        p.setMediaSource(DefaultMediaSourceFactory(frame.context).setDataSourceFactory(Net.source(s)).createMediaSource(item))
        p.prepare()
        p.playWhenReady = true
        handler.postDelayed({ end() }, GIVE_UP_MS)
    }

    /** Fill the frame without stretching (older channels are still 4:3). */
    private fun crop(size: VideoSize) {
        if (size.width == 0 || size.height == 0 || texture.width == 0) return
        val video = size.width * size.pixelWidthHeightRatio / size.height
        val view = texture.width.toFloat() / texture.height
        val m = Matrix()
        if (video < view) m.setScale(1f, view / video, texture.width / 2f, texture.height / 2f)
        else m.setScale(video / view, 1f, texture.width / 2f, texture.height / 2f)
        texture.setTransform(m)
    }
}
