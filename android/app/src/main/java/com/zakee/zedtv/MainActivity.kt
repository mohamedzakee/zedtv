package com.zakee.zedtv

import android.content.Intent
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
class MainActivity : AppCompatActivity() {
    private val vm: MainViewModel by viewModels()

    private lateinit var rows: RecyclerView
    private lateinit var ambient: AmbientView
    private lateinit var heroArt: ImageView
    private lateinit var preview: LivePreview
    private lateinit var guide: GuideText
    private lateinit var heroName: TextView
    private lateinit var heroNumber: TextView
    private lateinit var heroDot: View
    private lateinit var heroSub: TextView
    private lateinit var status: TextView
    private lateinit var updateBtn: TextView
    private lateinit var numbers: NumberEntry

    private var shownChannels: List<Channel>? = null
    private var rowAdapter: RowAdapter? = null
    private var focused: Channel? = null
    private var lastArt: String? = null
    private var installing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        rows = findViewById(R.id.rows)
        ambient = findViewById(R.id.ambient)
        heroName = findViewById(R.id.heroName)
        heroNumber = findViewById(R.id.heroNumber)
        heroDot = findViewById(R.id.heroDot)
        heroSub = findViewById(R.id.heroSub)
        heroArt = findViewById(R.id.heroArt)
        guide = GuideText(
            findViewById(R.id.heroGuide), findViewById(R.id.heroNow), findViewById(R.id.heroTimes),
            findViewById(R.id.heroStart), findViewById(R.id.heroBar), findViewById(R.id.heroStop), findViewById(R.id.heroNext),
        )
        preview = LivePreview(findViewById(R.id.previewFrame), findViewById(R.id.previewTexture), heroArt)
        findViewById<TextView>(R.id.brand).text = SpannableString(getString(R.string.app_name)).apply {
            // The dot in the name is the same dot that means "live" everywhere else.
            setSpan(ForegroundColorSpan(ContextCompat.getColor(this@MainActivity, R.color.turmeric)), 3, 4, 0)
        }
        status = findViewById(R.id.status)
        updateBtn = findViewById(R.id.updateBtn)
        numbers = NumberEntry(findViewById(R.id.numberEntry)) { n -> Repo.byNumber(n)?.let { openPlayer(it) } }

        // Apple TV style: the focused row slides up to a fixed spot near the top, so the
        // last row always ends up fully on screen with space below it.
        rows.layoutManager = object : LinearLayoutManager(this) {
            override fun requestChildRectangleOnScreen(
                parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean,
            ): Boolean {
                val dy = getDecoratedTop(child) - parent.paddingTop
                if (dy == 0) return false
                if (immediate) parent.scrollBy(0, dy) else parent.smoothScrollBy(0, dy)
                return true
            }
        }
        rows.itemAnimator = null
        // Empty space after the last row (as part of the content, so nothing needs to draw outside the list).
        val bottomSpace = (100 * resources.displayMetrics.density).toInt()
        rows.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(out: android.graphics.Rect, v: View, parent: RecyclerView, state: RecyclerView.State) {
                if (parent.getChildAdapterPosition(v) == state.itemCount - 1) out.bottom = bottomSpace
            }
        })
        rows.setItemViewCacheSize(8)
        updateBtn.setOnClickListener { vm.state.value.update?.let { installUpdate(it) } }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.state.collect { render(it) } }
                // Results arrive one channel at a time while streams are being tested: redraw in batches.
                launch { vm.health.sample(700).collect { refreshLive() } }
                // Keep "what's on" and its progress moving while the screen is left open.
                launch { while (true) { delay(30_000); refreshLive() } }
            }
        }
        if (savedInstanceState == null) Repo.crashLog(this)?.let { showCrash(it) }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshIfStale()
        refreshLive()
        focused?.let { showPreview(it) }
    }

    override fun onPause() {
        super.onPause()
        preview.stop() // frees the video decoder before the full-screen player needs it
        numbers.cancel()
    }

    private fun refreshLive() {
        rowAdapter?.refreshLive(rows)
        focused?.let { showHero(it) }
    }

    private fun showPreview(ch: Channel) {
        val resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (resumed && Prefs.livePreview(this) && Repo.health.value[ch.id] != false) preview.show(ch) else preview.stop()
    }

    private fun onChannelFocused(ch: Channel) {
        showHero(ch)
        showPreview(ch)
    }

    private fun render(s: MainViewModel.UiState) {
        status.visibility = if (s.channels.isEmpty()) View.VISIBLE else View.GONE
        status.setText(if (s.error) R.string.load_failed else R.string.loading)
        updateBtn.visibility = if (s.update != null) View.VISIBLE else View.GONE

        if (s.channels.isNotEmpty() && s.channels !== shownChannels) {
            val keep = focused?.takeIf { rows.hasFocus() }?.id
            shownChannels = s.channels
            val grouped = s.channels.groupBy { it.group }.map { (g, chs) -> Row(g, chs) }
            rowAdapter = RowAdapter(grouped, ::onChannelFocused, ::openPlayer)
            rows.adapter = rowAdapter
            showHero(focused?.let { f -> s.channels.firstOrNull { it.id == f.id } } ?: s.channels.first())
            // The nightly list can arrive while you are browsing: stay on the same channel if it is still there.
            val at = grouped.indexOfFirst { r -> r.channels.any { it.id == keep } }
            if (at >= 0) focusChannel(at, grouped[at].channels.indexOfFirst { it.id == keep })
            else rows.post { firstCard()?.requestFocus() }
            maybeResumeLastChannel(s.channels)
        } else {
            refreshLive()
        }
    }

    private fun focusChannel(row: Int, position: Int) {
        rows.scrollToPosition(row)
        rows.post {
            val list = (rows.findViewHolderForAdapterPosition(row) as? RowAdapter.VH)?.list ?: return@post
            list.scrollToPosition(position)
            list.post { (list.findViewHolderForAdapterPosition(position) as? ChannelAdapter.VH)?.card?.requestFocus() }
        }
    }

    /** Opening the app goes straight back to the last channel, like a normal TV. */
    private fun maybeResumeLastChannel(list: List<Channel>) {
        if (vm.autoResumeDone) return
        vm.autoResumeDone = true
        val id = Prefs.lastChannel(this) ?: return
        list.firstOrNull { it.id == id }?.let { openPlayer(it) }
    }

    private fun firstCard(): View? {
        val row = rows.findViewHolderForAdapterPosition(0) as? RowAdapter.VH ?: return null
        return (row.list.findViewHolderForAdapterPosition(0) as? ChannelAdapter.VH)?.card
    }

    private fun showHero(ch: Channel) {
        focused = ch
        heroName.text = ch.name
        val dead = Repo.health.value[ch.id] == false
        heroNumber.text = ch.number.toString()
        heroSub.text = getString(if (dead) R.string.group_offline else R.string.group_live, ch.group)
        heroDot.visibility = if (dead) View.GONE else View.VISIBLE
        guide.show(ch)
        ambient.shine(ch.color)
        if (ch.logo != lastArt) {
            lastArt = ch.logo
            heroArt.load(ch.logo) { crossfade(300) }
        }
    }

    private fun openPlayer(ch: Channel) {
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_ID, ch.id))
    }

    /**
     * Predictable remote navigation (Apple TV style): ▲/▼ go to the card directly above/below,
     * and ◀/▶ stop at the ends of a row instead of jumping to another row.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && rows.hasFocus()) {
            val focused = currentFocus
            val rowVh = focused?.let { rows.findContainingViewHolder(it) } as? RowAdapter.VH
            if (focused != null && rowVh != null) {
                val inner = rowVh.list
                val cardPos = inner.findContainingViewHolder(focused)?.bindingAdapterPosition ?: -1
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val target = rowVh.bindingAdapterPosition + if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                        if (target in 0 until (rows.adapter?.itemCount ?: 0)) moveToRow(target, centerX(focused))
                        else if (target < 0 && updateBtn.visibility == View.VISIBLE) updateBtn.requestFocus()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (cardPos == 0) return true
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (cardPos == (inner.adapter?.itemCount ?: 0) - 1) return true
                }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && updateBtn.isFocused) {
            moveToRow(0, 0)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun centerX(v: View): Int {
        val loc = IntArray(2); v.getLocationOnScreen(loc); return loc[0] + v.width / 2
    }

    /** Focus the card in row [target] that sits closest to screen position [x]. */
    private fun moveToRow(target: Int, x: Int, retry: Boolean = true) {
        val vh = rows.findViewHolderForAdapterPosition(target) as? RowAdapter.VH
        if (vh == null) {
            if (retry) { rows.scrollToPosition(target); rows.post { moveToRow(target, x, false) } }
            return
        }
        val list = vh.list
        var best: View? = null
        var bestDist = Int.MAX_VALUE
        for (i in 0 until list.childCount) {
            val card = (list.getChildViewHolder(list.getChildAt(i)) as? ChannelAdapter.VH)?.card ?: continue
            val d = kotlin.math.abs(centerX(card) - x)
            if (d < bestDist) { bestDist = d; best = card }
        }
        best?.requestFocus()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (numbers.handle(keyCode)) return true
        // Info screen lives on the remote's Menu / Info button instead of an on-screen button.
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO) { showDiagnostics(); return true }
        return super.onKeyDown(keyCode, event)
    }

    // ---- update / diagnostics ------------------------------------------------------------

    private fun installUpdate(rel: Updater.Release) {
        if (installing) return
        installing = true
        lifecycleScope.launch {
            try {
                val apk = Updater.download(this@MainActivity, rel) { p ->
                    runOnUiThread { updateBtn.text = getString(R.string.downloading, p) }
                }
                updateBtn.setText(R.string.update_available)
                Updater.install(this@MainActivity, apk)
            } catch (e: Exception) {
                updateBtn.setText(R.string.update_failed)
            } finally {
                installing = false
            }
        }
    }

    private fun showDiagnostics() {
        val health = Repo.health.value
        val offline = Repo.channels.filter { health[it.id] == false }.joinToString { it.name }
        val failures = Repo.failures(this).take(15).joinToString("\n").ifEmpty { "None" }
        val msg = buildString {
            appendLine("Version ${BuildConfig.VERSION_NAME}")
            appendLine("${Repo.channels.size} channels, ${health.count { it.value }} reachable from this TV")
            appendLine("Internet speed: ${if (Net.kbps > 0) "about %.1f Mbps".format(Net.kbps / 1000f) else "not measured yet"}")
            appendLine("TV guide: ${if (Repo.guide.isEmpty) "not loaded" else "loaded"}")
            appendLine()
            appendLine("Offline now: ${offline.ifEmpty { "none" }}")
            appendLine()
            appendLine("Recent playback problems:")
            append(failures)
        }
        dialog(
            AlertDialog.Builder(this, R.style.ZedDialog).setTitle(R.string.info).setMessage(msg)
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(if (Prefs.livePreview(this)) R.string.preview_off else R.string.preview_on) { _, _ ->
                    Prefs.setLivePreview(this, !Prefs.livePreview(this))
                    focused?.let { showPreview(it) }
                }
        )
    }

    private fun showCrash(log: String) {
        dialog(
            AlertDialog.Builder(this, R.style.ZedDialog).setTitle(R.string.crashed).setMessage(log.take(1500))
                .setPositiveButton(R.string.close, null)
                .setOnDismissListener { Repo.clearCrashLog(this) }
        )
    }

    /** The app's own type, and buttons that clearly show which one the remote is on. */
    private fun dialog(b: AlertDialog.Builder) {
        val d = b.show()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val regular = ResourcesCompat.getFont(this, R.font.atkinson_regular)
        val bold = ResourcesCompat.getFont(this, R.font.atkinson_bold)
        d.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.typeface = bold
        d.findViewById<TextView>(android.R.id.message)?.apply { typeface = regular; textSize = 15f }
        for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL)) d.getButton(which)?.apply {
            isAllCaps = false
            typeface = bold
            setBackgroundResource(R.drawable.button_flat)
            setTextColor(ContextCompat.getColorStateList(this@MainActivity, R.color.button_text))
            setPadding(pad, 0, pad, 0)
        }
        (d.getButton(AlertDialog.BUTTON_POSITIVE)?.parent as? View)?.setPadding(pad, pad, pad, pad)
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }
}
