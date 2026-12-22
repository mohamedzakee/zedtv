package com.zakee.zedtv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load

data class Row(val title: String, val channels: List<Channel>)

/** Payload for partial rebinds (guide/health changes) so the focused card keeps focus. */
const val PAYLOAD_LIVE = "live"

fun TextView.showNow(ch: Channel, dead: Boolean) {
    val now = Repo.guide.nowNext(ch.id).first
    text = when {
        dead -> context.getString(R.string.offline)
        now != null && !now.title.equals(ch.name, ignoreCase = true) -> now.title
        else -> ""
    }
    visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
}

private const val REST = 0.7f

/** Vertical list of categories; each one is a horizontal row of glass tiles. */
class RowAdapter(
    private val rows: List<Row>,
    private val onFocus: (Channel) -> Unit,
    private val onClick: (Channel) -> Unit,
) : RecyclerView.Adapter<RowAdapter.VH>() {
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 40) }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.rowTitle)
        val list: RecyclerView = view.findViewById(R.id.rowList)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val vh = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))
        vh.list.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
            .apply { initialPrefetchItemCount = 6 }
        vh.list.setRecycledViewPool(pool)
        vh.list.itemAnimator = null
        return vh
    }

    override fun getItemCount() = rows.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = rows[position]
        holder.title.text = row.title
        holder.title.alpha = REST
        holder.list.adapter = ChannelAdapter(row.channels, onFocus, onClick) { has ->
            holder.title.animate().alpha(if (has) 1f else REST).setDuration(200).start()
        }
    }

    /** Refresh "now playing" and offline state on visible cards without losing focus. */
    fun refreshLive(rv: RecyclerView) {
        for (i in 0 until rv.childCount) {
            val vh = rv.getChildViewHolder(rv.getChildAt(i)) as? VH ?: continue
            vh.list.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount, PAYLOAD_LIVE) }
        }
    }
}

class ChannelAdapter(
    private val items: List<Channel>,
    private val onFocus: (Channel) -> Unit,
    private val onClick: (Channel) -> Unit,
    private val onRowFocus: (Boolean) -> Unit,
) : RecyclerView.Adapter<ChannelAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val zone: View = view.findViewById(R.id.zone)
        val glow: ImageView = view.findViewById(R.id.glow)
        val light: ImageView = view.findViewById(R.id.light)
        val card: View = view.findViewById(R.id.card)
        val logo: ImageView = view.findViewById(R.id.logo)
        val number: TextView = view.findViewById(R.id.number)
        val name: TextView = view.findViewById(R.id.name)
        val now: TextView = view.findViewById(R.id.now)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_LIVE)) bindLive(holder, items[position]) else super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindLive(holder: VH, ch: Channel) {
        val dead = Repo.health.value[ch.id] == false
        holder.logo.alpha = if (dead) 0.3f else 1f
        holder.light.alpha = if (dead) 0f else 0.6f
        holder.now.showNow(ch, dead)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ch = items[position]
        holder.name.text = ch.name
        holder.number.text = ch.number.toString()
        holder.logo.load(ch.logo) {
            placeholder(R.drawable.ic_tv)
            error(R.drawable.ic_tv)
        }
        holder.glow.setColorFilter(ch.color)
        holder.light.setColorFilter(ch.color)
        bindLive(holder, ch)
        select(holder, holder.card.isFocused, animate = false)
        holder.card.setOnClickListener { onClick(ch) }
        holder.card.setOnFocusChangeListener { _, has ->
            select(holder, has, animate = true)
            onRowFocus(has)
            if (has) onFocus(ch)
        }
    }

    /** The selected tile comes forward and lights its surroundings; its label stays put. */
    private fun select(holder: VH, has: Boolean, animate: Boolean) {
        val ctx = holder.itemView.context
        val scale = if (has) 1.09f else 1f
        val glow = if (has) 0.75f else 0f
        holder.itemView.translationZ = if (has) 8f else 0f
        holder.zone.animate().cancel()
        holder.glow.animate().cancel()
        if (animate) {
            holder.zone.animate().scaleX(scale).scaleY(scale)
                .setInterpolator(if (has) OvershootInterpolator(1.6f) else DecelerateInterpolator())
                .setDuration(if (has) 260 else 180).start()
            holder.glow.animate().alpha(glow).setDuration(if (has) 320 else 160).start()
        } else {
            holder.zone.scaleX = scale; holder.zone.scaleY = scale; holder.glow.alpha = glow
        }
        holder.number.setTextColor(ContextCompat.getColor(ctx, if (has) R.color.turmeric else R.color.text_faint))
        holder.name.setTextColor(ContextCompat.getColor(ctx, if (has) R.color.text else R.color.text_dim))
        holder.name.typeface = ResourcesCompat.getFont(ctx, if (has) R.font.atkinson_bold else R.font.atkinson_regular)
    }
}

/** Channel list shown inside the player (press ◀). */
class PanelAdapter(
    private val items: List<Channel>,
    private val current: () -> Int,
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<PanelAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val group: TextView = view.findViewById(R.id.pGroup)
        val row: View = view.findViewById(R.id.pRow)
        val number: TextView = view.findViewById(R.id.pNumber)
        val logo: ImageView = view.findViewById(R.id.pLogo)
        val name: TextView = view.findViewById(R.id.pName)
        val now: TextView = view.findViewById(R.id.pNow)
        val playing: View = view.findViewById(R.id.pPlaying)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_panel_channel, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ch = items[position]
        val dead = Repo.health.value[ch.id] == false
        holder.number.text = ch.number.toString()
        holder.name.text = ch.name
        holder.now.showNow(ch, dead)
        holder.group.visibility = if (position == 0 || items[position - 1].group != ch.group) View.VISIBLE else View.GONE
        holder.group.text = ch.group
        holder.row.alpha = if (dead) 0.45f else 1f
        val on = position == current()
        holder.playing.visibility = if (on) View.VISIBLE else View.INVISIBLE
        holder.number.setTextColor(ContextCompat.getColor(holder.row.context, if (on) R.color.turmeric else R.color.text_dim))
        holder.logo.load(ch.logo) { error(R.drawable.ic_tv) }
        holder.row.setOnClickListener { onClick(holder.bindingAdapterPosition) }
    }
}
