package com.zakee.zedtv

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * The light a channel throws into the room: one soft pool in the channel's own colour over the
 * background. It is a tinted gradient, not a blur, so it costs nothing even on older TVs.
 */
class AmbientView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var color = Color.TRANSPARENT
    private var anim: ValueAnimator? = null

    /** Where the light sits, as fractions of the view; the radius is a fraction of its width. */
    var centerX = 0.74f
    var centerY = 0.24f
    var radius = 0.62f
    var strength = 0.62f

    fun shine(target: Int) {
        if (target == color && anim == null) return
        anim?.cancel()
        val from = if (color == Color.TRANSPARENT) target else color
        anim = ValueAnimator.ofObject(ArgbEvaluator(), from, target).apply {
            duration = 520
            interpolator = DecelerateInterpolator()
            addUpdateListener { set(it.animatedValue as Int) }
            start()
        }
    }

    private fun set(c: Int) {
        color = c
        paint.colorFilter = PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        fun a(f: Float) = Color.argb((255 * strength * f).toInt(), 255, 255, 255)
        paint.shader = RadialGradient(
            w * centerX, h * centerY, w * radius,
            intArrayOf(a(1f), a(0.62f), a(0.26f), a(0.07f), a(0f)),
            floatArrayOf(0f, 0.28f, 0.55f, 0.8f, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (color != Color.TRANSPARENT) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}

/** Shows its content melting into the background on the left and bottom instead of ending in an edge. */
class MeltFrame @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    private val side = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val top = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val base = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null) // the mask only cuts this view, not what is behind it
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fun k(a: Float) = Color.argb((255 * a).toInt(), 0, 0, 0)
        side.shader = LinearGradient(0f, 0f, w * 0.55f, 0f,
            intArrayOf(k(0f), k(0.12f), k(0.55f), k(1f)), floatArrayOf(0f, 0.3f, 0.65f, 1f), Shader.TileMode.CLAMP)
        top.shader = LinearGradient(0f, 0f, 0f, h * 0.3f, k(0.3f), k(1f), Shader.TileMode.CLAMP) // calm ground for the clock
        base.shader = LinearGradient(0f, h * 0.42f, 0f, h.toFloat(),
            intArrayOf(k(1f), k(0.6f), k(0.15f), k(0f)), floatArrayOf(0f, 0.4f, 0.75f, 1f), Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), side)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), top)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), base)
    }
}
