package com.zakee.zedtv

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "channel_id"
        private const val START_TIMEOUT_MS = 8_000L   // no picture by then -> try the backup
        private const val STALL_TIMEOUT_MS = 15_000L  // stuck buffering mid-show -> reconnect
    }

    private lateinit var playerView: PlayerView
    private lateinit var info: View
    private lateinit var tuning: View
    private lateinit var tuningLight: AmbientView
    private lateinit var tuningLogo: ImageView
    private lateinit var tuningSpinner: View
    private lateinit var guide: GuideText
    private lateinit var message: TextView
    private lateinit var panel: View
    private lateinit var panelList: RecyclerView
    private lateinit var numbers: NumberEntry
    private var player: ExoPlayer? = null

    private val channels get() = Repo.channels
    private var index = 0
    private var streams: List<Stream> = emptyList()
    private var streamIndex = 0
    private var forceHls = false
    private var reconnects = 0
    private var starting = false

    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable {
        info.animate().alpha(0f).translationY(24f).setDuration(300).withEndAction { info.visibility = View.GONE }.start()
    }
    private val startTimeout = Runnable { fail("no picture after ${START_TIMEOUT_MS / 1000}s") }
    private val stallTimeout = Runnable {
        if (reconnects++ < 1) startStream() else fail("kept buffering")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (channels.isEmpty()) { finish(); return }
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.playerView)
        info = findViewById(R.id.info)
        tuning = findViewById(R.id.tuning)
        tuningLight = findViewById(R.id.tuningLight)
        tuningLight.centerX = 0.5f
        tuningLight.centerY = 0.34f
        tuningLogo = findViewById(R.id.tuningLogo)
        tuningSpinner = findViewById(R.id.tuningSpinner)
        guide = GuideText(
            findViewById(R.id.infoGuide), findViewById(R.id.infoNow), findViewById(R.id.infoTimes),
            findViewById(R.id.infoStart), findViewById(R.id.infoProgress), findViewById(R.id.infoStop), findViewById(R.id.infoNext),
        )
        message = findViewById(R.id.message)
        panel = findViewById(R.id.panel)
        panelList = findViewById(R.id.panelList)
        numbers = NumberEntry(findViewById(R.id.numberEntry)) { n ->
            Repo.byNumber(n)?.let { play(channels.indexOf(it)) }
        }
        val id = intent.getStringExtra(EXTRA_ID)
        index = channels.indexOfFirst { it.id == id }.coerceAtLeast(0)

        panelList.layoutManager = LinearLayoutManager(this)
        panelList.itemAnimator = null
        panelList.adapter = PanelAdapter(channels, { index }) { i -> closePanel(); play(i) }
    }

    override fun onStart() {
        super.onStart()
        if (channels.isEmpty()) return
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 1_500, 3_000).build()
        player = ExoPlayer.Builder(this).setLoadControl(load).build().also { p ->
            playerView.player = p
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_READY -> {
                            starting = false
                            handler.removeCallbacks(startTimeout)
                            handler.removeCallbacks(stallTimeout)
                            streams.getOrNull(streamIndex)?.let { Repo.streamHealth[it.url] = true }
                            Repo.setHealth(channels[index].id, true)
                        }
                        Player.STATE_BUFFERING -> if (!starting) {
                            handler.removeCallbacks(stallTimeout)
                            handler.postDelayed(stallTimeout, STALL_TIMEOUT_MS)
                        }
                        else -> Unit
                    }
                }

                override fun onRenderedFirstFrame() = hideTuning()

                override fun onPlayerError(error: PlaybackException) {
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                        p.seekToDefaultPosition(); p.prepare(); return
                    }
                    fail(error.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ').lowercase())
                }
            })
        }
        play(index)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        if (::numbers.isInitialized) numbers.cancel()
        player?.release()
        player = null
    }

    private fun play(i: Int) {
        if (channels.isEmpty()) return
        index = (i + channels.size) % channels.size
        val ch = channels[index]
        streams = Repo.orderedStreams(ch)
        streamIndex = 0
        forceHls = false
        reconnects = 0
        Prefs.setLastChannel(this, ch.id)
        panelList.adapter?.notifyDataSetChanged()
        showTuning(ch)
        showInfo()
        startStream()
    }

    private fun startStream() {
        val p = player ?: return
        val s = streams.getOrNull(streamIndex) ?: return
        val ds = OkHttpDataSource.Factory(Repo.http).setUserAgent(s.userAgent ?: HealthCheck.DEFAULT_UA)
        s.referrer?.let { ds.setDefaultRequestProperties(mapOf("Referer" to it)) }
        val item = MediaItem.Builder().setUri(s.url).apply {
            if (forceHls || s.url.contains(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        handler.removeCallbacks(stallTimeout)
        handler.removeCallbacks(startTimeout)
        starting = true
        handler.postDelayed(startTimeout, START_TIMEOUT_MS)
        p.setMediaSource(DefaultMediaSourceFactory(this).setDataSourceFactory(ds).createMediaSource(item))
        p.prepare()
        p.playWhenReady = true
    }

    /** Current stream failed: retry as HLS once, then move to the next backup, then give up. */
    private fun fail(reason: String) {
        starting = false
        handler.removeCallbacks(startTimeout)
        handler.removeCallbacks(stallTimeout)
        val ch = channels.getOrNull(index) ?: return
        val s = streams.getOrNull(streamIndex) ?: return
        when {
            !forceHls && !s.url.contains(".m3u8", ignoreCase = true) && reason != "kept buffering" -> forceHls = true
            streamIndex + 1 < streams.size -> {
                Repo.streamHealth[s.url] = false
                streamIndex++; forceHls = false; reconnects = 0
                showTuning(ch, getString(R.string.trying_backup))
            }
            else -> {
                Repo.streamHealth[s.url] = false
                Repo.setHealth(ch.id, false)
                Repo.logFailure(this, ch, reason)
                player?.stop()
                showTuning(ch, getString(R.string.not_available, ch.name), busy = false)
                return
            }
        }
        startStream()
    }

    private fun showInfo() {
        val ch = channels[index]
        findViewById<TextView>(R.id.infoName).text = ch.name
        findViewById<TextView>(R.id.infoNumber).text = ch.number.toString()
        findViewById<TextView>(R.id.infoSub).text = getString(R.string.group_live, ch.group)
        guide.show(ch)
        info.animate().cancel()
        info.visibility = View.VISIBLE
        info.alpha = 1f
        info.translationY = 0f
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 5000)
    }

    /** Between channels: the channel's logo in its own light, so changing channel is never a black screen. */
    private fun showTuning(ch: Channel, text: String = "", busy: Boolean = true) {
        tuning.animate().cancel()
        tuning.alpha = 1f
        tuning.visibility = View.VISIBLE
        tuningLight.shine(ch.color)
        tuningLogo.load(ch.logo) { error(R.drawable.ic_tv) }
        tuningSpinner.visibility = if (busy) View.VISIBLE else View.GONE
        message.text = text
        // The message says it all when nothing will play; the bar would only sit on top of it.
        if (!busy) { handler.removeCallbacks(hideInfo); hideInfo.run() }
    }

    private fun hideTuning() {
        if (tuning.visibility != View.VISIBLE) return
        tuning.animate().alpha(0f).setDuration(350).withEndAction { tuning.visibility = View.GONE }.start()
    }

    // ---- channel panel -------------------------------------------------------------------

    private val panelOpen get() = panel.visibility == View.VISIBLE

    private fun openPanel() {
        handler.removeCallbacks(hideInfo); hideInfo.run()
        panel.animate().cancel()
        panel.visibility = View.VISIBLE
        panel.alpha = 0f
        panel.translationX = -60f
        panel.animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        panelList.adapter?.notifyDataSetChanged()
        // Start with the current channel in the middle, so its neighbours show on both sides.
        (panelList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, resources.displayMetrics.heightPixels * 2 / 5)
        panelList.post { panelList.findViewHolderForAdapterPosition(index)?.itemView?.findViewById<View>(R.id.pRow)?.requestFocus() }
    }

    private fun closePanel() {
        panel.animate().alpha(0f).translationX(-60f).setDuration(180)
            .withEndAction { panel.visibility = View.GONE }.start()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (numbers.handle(keyCode)) return true
        if (panelOpen) {
            return when (keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_RIGHT -> { closePanel(); true }
                else -> super.onKeyDown(keyCode, event)
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> play(index - 1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> play(index + 1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE -> openPanel()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_DPAD_RIGHT -> showInfo()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}
