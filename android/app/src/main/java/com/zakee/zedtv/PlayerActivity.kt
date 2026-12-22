package com.zakee.zedtv

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "channel_id"
        private const val SETTLED_MS = 60_000L         // played this long without a pause -> all is well
        private const val SLOW_LIVE_OFFSET_MS = 30_000L // stay further behind live, for a bigger cushion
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
    private lateinit var slowNote: TextView
    private lateinit var qualityMenu: QualityMenu
    private var player: ExoPlayer? = null

    private val channels get() = Repo.channels
    private var index = 0
    private var streams: List<Stream> = emptyList()
    private var streamIndex = 0
    private var forceHls = false
    private var reconnects = 0

    /** Goes up with every channel change, so late answers about an earlier channel are ignored. */
    private var visit = 0
    private var starting = false
    private var played = false
    private val failed = mutableSetOf<String>()

    // Slow internet
    private val watchdog = Watchdog()
    private var forceLow = false
    private var holdLowMs = SETTLED_MS
    private var switchedLighter = false
    private var tooSlow = false

    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable {
        info.animate().alpha(0f).translationY(24f).setDuration(300).withEndAction { info.visibility = View.GONE }.start()
    }
    private val watch = object : Runnable {
        override fun run() {
            val step = watchdog.tick(SystemClock.elapsedRealtime(), Net.bytes.get())
            if (step != Watchdog.Step.WAIT) Log.i("ZedTV", "${channels.getOrNull(index)?.name}: $step at ${watchdog.kbps()} kbps, usually ${Net.kbps}")
            when (step) {
                Watchdog.Step.WAIT -> Unit
                Watchdog.Step.SAY_SLOW -> saySlow()
                Watchdog.Step.LIGHTER -> if (goLighter()) return
                Watchdog.Step.GIVE_UP -> { gaveUpWaiting(); return }
            }
            handler.postDelayed(this, 1000)
        }
    }

    /** Playing well for a while: forget old hiccups and let the quality climb again. */
    private val settled = Runnable { reconnects = 0; failed.clear() }
    private val allowBetter = Runnable { forceLow = false; applyQuality() }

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
        slowNote = findViewById(R.id.slowNote)
        qualityMenu = QualityMenu(findViewById(R.id.quality)) { q ->
            Prefs.setQuality(this, q)
            forceLow = false
            applyQuality()
            // A different source may suit the new choice better.
            if (orderFor(channels[index]).firstOrNull() != streams.getOrNull(streamIndex)) play(index)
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
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 1_500, 4_000).build()
        player = ExoPlayer.Builder(this).setLoadControl(load).setBandwidthMeter(Net.meter(this)).build().also { p ->
            playerView.player = p
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_READY -> {
                            starting = false
                            played = true
                            tooSlow = false
                            handler.removeCallbacks(watch)
                            slowNote.visibility = View.GONE
                            streams.getOrNull(streamIndex)?.let { Repo.streamHealth[it.url] = true }
                            failed.forEach { Repo.streamHealth[it] = false }
                            Repo.setHealth(channels[index].id, true)
                            handler.postDelayed(settled, SETTLED_MS)
                            if (forceLow) handler.postDelayed(allowBetter, holdLowMs)
                        }
                        Player.STATE_BUFFERING -> {
                            handler.removeCallbacks(settled)
                            handler.removeCallbacks(allowBetter)
                            if (!starting) startWatching(starting = false)
                        }
                        else -> Unit
                    }
                }

                override fun onRenderedFirstFrame() = hideTuning()

                override fun onVideoSizeChanged(size: VideoSize) {
                    Log.i("ZedTV", "${channels.getOrNull(index)?.name}: showing ${size.height}p, speed ${Net.kbps} kbps")
                    showSub()
                }

                override fun onTracksChanged(tracks: Tracks) {
                    val pictures = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g ->
                        (0 until g.length).map { i ->
                            val f = g.getTrackFormat(i)
                            "${f.height}p ${f.bitrate / 1000}k ${f.codecs}${if (g.isTrackSelected(i)) " on" else ""}${if (g.isTrackSupported(i)) "" else " unsupported"}"
                        }
                    }
                    if (pictures.isNotEmpty()) Log.i("ZedTV", "${channels.getOrNull(index)?.name}: $pictures")
                }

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
        Net.save(this)
        player?.release()
        player = null
    }

    private fun play(i: Int) {
        if (channels.isEmpty()) return
        index = (i + channels.size) % channels.size
        val ch = channels[index]
        streams = orderFor(ch)
        streamIndex = 0
        visit++
        forceHls = false
        reconnects = 0
        failed.clear()
        forceLow = false
        holdLowMs = SETTLED_MS
        switchedLighter = false
        tooSlow = false
        Prefs.setLastChannel(this, ch.id)
        panelList.adapter?.notifyDataSetChanged()
        showTuning(ch)
        showInfo()
        startStream()
    }

    private fun orderFor(ch: Channel) = Net.order(Repo.orderedStreams(ch), Net.kbps, Prefs.quality(this))

    private fun startStream() {
        val p = player ?: return
        val s = streams.getOrNull(streamIndex) ?: return
        val slow = forceLow || Net.kbps in 1 until s.lowKbps * 3 / 2
        val item = MediaItem.Builder().setUri(s.url).apply {
            if (forceHls || s.url.contains(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
            if (slow) setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(SLOW_LIVE_OFFSET_MS).build())
        }.build()
        starting = true
        played = false
        handler.removeCallbacks(settled)
        handler.removeCallbacks(allowBetter)
        startWatching(starting = true)
        applyQuality()
        p.setMediaSource(DefaultMediaSourceFactory(this).setDataSourceFactory(Net.source(s)).createMediaSource(item))
        p.prepare()
        p.playWhenReady = true
    }

    /** Current stream failed: retry as HLS once, then move to the next backup, then find out why. */
    private fun fail(reason: String) {
        val wasPlaying = played
        starting = false
        played = false
        handler.removeCallbacks(watch)
        slowNote.visibility = View.GONE
        val ch = channels.getOrNull(index) ?: return
        val s = streams.getOrNull(streamIndex) ?: return
        when {
            // It was fine a moment ago, so it's worth asking the same place once more.
            wasPlaying && reconnects++ < 1 -> Unit
            !wasPlaying && !forceHls && !s.url.contains(".m3u8", ignoreCase = true) -> forceHls = true
            nextStream(s) -> showTuning(ch, getString(R.string.trying_backup))
            // A live channel that needs more than the connection gives falls so far behind that its
            // server drops us. That is still slowness, not a broken channel.
            Net.kbps in 1 until s.lowKbps -> { keepTryingSlowly(ch); return }
            else -> { findOutWhy(ch, reason); return }
        }
        startStream()
    }

    private fun nextStream(s: Stream): Boolean {
        failed.add(s.url)
        if (streamIndex + 1 >= streams.size) return false
        streamIndex++
        forceHls = false
        reconnects = 0
        return true
    }

    /** Nothing plays. Only call the channel broken if the internet itself is fine; otherwise keep trying. */
    private fun findOutWhy(ch: Channel, reason: String) {
        val asked = visit
        player?.stop()
        showTuning(ch)
        lifecycleScope.launch {
            val online = Net.reachable()
            if (asked != visit || player == null) return@launch
            if (online) {
                failed.forEach { Repo.streamHealth[it] = false }
                Repo.setHealth(ch.id, false)
                Repo.logFailure(this@PlayerActivity, ch, reason)
                showTuning(ch, getString(R.string.not_available, ch.name), busy = false)
                return@launch
            }
            showTuning(ch, getString(R.string.no_internet))
            delay(5_000)
            if (asked != visit || player == null) return@launch
            failed.clear()
            streamIndex = 0
            forceHls = false
            startStream()
        }
    }

    // ---- slow internet -------------------------------------------------------------------

    private fun startWatching(starting: Boolean) {
        watchdog.begin(SystemClock.elapsedRealtime(), Net.bytes.get(), starting)
        handler.removeCallbacks(watch)
        handler.postDelayed(watch, 1000)
    }

    /** The speeds this channel's pictures need; empty until the stream has opened. */
    private fun offered(): List<Int> = player?.currentTracks?.groups.orEmpty()
        .filter { it.type == C.TRACK_TYPE_VIDEO }
        .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g.getTrackFormat(it).bitrate } }

    private fun oneQuality(s: Stream): Boolean {
        val tracks = offered()
        return if (tracks.isNotEmpty()) tracks.size == 1 else s.lowKbps > 0 && s.lowKbps == s.topKbps
    }

    private fun lighterThan(s: Stream): Stream? = streams.filter {
        it.lowKbps > 0 && it.lowKbps < s.lowKbps && it.url !in failed && Repo.streamHealth[it.url] != false
    }.minByOrNull { it.lowKbps }

    private fun applyQuality() {
        val p = player ?: return
        val q = Prefs.quality(this)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, q.maxHeight)
            .setMaxVideoBitrate(if (q.maxKbps == Int.MAX_VALUE) Int.MAX_VALUE else q.maxKbps * 1000)
            .setForceLowestBitrate(forceLow)
            .build()
    }

    private fun saySlow() {
        val s = streams.getOrNull(streamIndex) ?: return
        val text = getString(
            when {
                oneQuality(s) && lighterThan(s) == null -> R.string.slow_one_quality
                forceLow -> R.string.slow_wait
                else -> R.string.slow
            }
        )
        if (tuning.visibility == View.VISIBLE) {
            if (!tooSlow) message.text = text
        } else {
            slowNote.text = text
            slowNote.visibility = View.VISIBLE
        }
    }

    /** Drop to the lightest picture: first this stream's own, then a lighter stream. True if it restarted. */
    private fun goLighter(): Boolean {
        val s = streams.getOrNull(streamIndex) ?: return false
        val lighter = lighterThan(s)
        when {
            !forceLow && !oneQuality(s) -> forceLow = true
            lighter != null && !switchedLighter -> {
                switchedLighter = true
                streams = listOf(lighter) + (streams - lighter)
                streamIndex = 0
                forceLow = true
            }
            else -> return false
        }
        // Each time the connection lets us down, wait longer before trying a better picture again.
        holdLowMs = (holdLowMs * 2).coerceAtMost(10 * 60_000L)
        startStream()
        return true
    }

    private fun gaveUpWaiting() {
        val speed = watchdog.kbps()
        val ch = channels.getOrNull(index) ?: return
        val s = streams.getOrNull(streamIndex) ?: return
        if (speed !in Watchdog.DEAD_KBPS..Watchdog.FAST_KBPS) {
            fail(if (starting) "no picture" else "kept buffering")
            return
        }
        // Video is coming, just too slowly. That isn't the channel's fault, so never mark it broken.
        slowNote.visibility = View.GONE
        if (streamIndex + 1 < streams.size) streamIndex++ else streamIndex = 0
        if (streams[streamIndex].url in failed) streamIndex = streams.indexOf(s)
        keepTryingSlowly(ch)
    }

    private fun keepTryingSlowly(ch: Channel) {
        val asked = visit
        tooSlow = true
        forceLow = true
        showTuning(ch, getString(R.string.too_slow))
        handler.postDelayed({ if (asked == visit) startStream() }, 1_500)
    }

    // ---- what's on screen ----------------------------------------------------------------

    private fun showSub() {
        val ch = channels.getOrNull(index) ?: return
        val height = player?.videoSize?.height ?: 0
        findViewById<TextView>(R.id.infoSub).text =
            if (height > 0 && !starting) getString(R.string.group_live_quality, ch.group, height) else getString(R.string.group_live, ch.group)
    }

    private fun openQuality() {
        handler.removeCallbacks(hideInfo); hideInfo.run()
        val s = streams.getOrNull(streamIndex) ?: return
        val height = player?.videoSize?.height ?: 0
        val note = buildList {
            if (height > 0) add(getString(R.string.quality_now, height))
            if (Net.kbps > 0) add(getString(R.string.quality_speed, Net.kbps / 1000f))
            if (oneQuality(s) && streams.none { it.lowKbps in 1 until s.lowKbps }) add(getString(R.string.quality_only_one))
        }.joinToString("\n")
        qualityMenu.open(Prefs.quality(this), note)
    }

    private fun showInfo() {
        val ch = channels[index]
        findViewById<TextView>(R.id.infoName).text = ch.name
        findViewById<TextView>(R.id.infoNumber).text = ch.number.toString()
        showSub()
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
        if (qualityMenu.isOpen) {
            return when (keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_LEFT -> { qualityMenu.close(); true }
                else -> super.onKeyDown(keyCode, event)
            }
        }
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
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> showInfo()
            KeyEvent.KEYCODE_DPAD_RIGHT -> openQuality()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}
