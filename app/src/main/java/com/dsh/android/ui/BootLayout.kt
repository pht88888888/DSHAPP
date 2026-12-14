package com.dsh.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView
import com.dsh.android.R
import kotlin.math.cos
import kotlin.math.roundToInt

/** The artwork yields space to error actions on short screens, never to an unbounded stack. */
class BootLayout(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val density = resources.displayMetrics.density
    private val painting by lazy { findViewById<BootAnimationView>(R.id.bootAnim) }
    private val copy by lazy { findViewById<ScrollView>(R.id.overlayContentScroll) }
    private val tools by lazy { findViewById<View>(R.id.overlayActions) }
    private val logo by lazy { findViewById<View>(R.id.overlayTitle) }
    private var copyStart = 0
    private var copyTop = 0
    private var toolsTop = 0
    internal var wide = false
        private set

    private fun exact(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)
    private fun dp(n: Int) = (density * n).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        wide = w > h && w >= dp(440)
        copyStart = if (wide) (w * .49f).toInt() else 0
        val column = w - copyStart
        tools.measure(exact(column), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        val gap = if (h > dp(610)) (h * .0315f).toInt() else dp(4)
        toolsTop = (h - gap - tools.measuredHeight).coerceAtLeast(0)
        val logoHeight = (h * .057f).roundToInt().coerceIn(dp(34), dp(57))
        if (logo.layoutParams.height != logoHeight) logo.layoutParams.height = logoHeight
        val preferredTop = (h * if (wide) .22f else .665f).roundToInt()
        val earliest = (h * if (wide) .03f else .40f).roundToInt()
        copy.measure(exact(column), MeasureSpec.makeMeasureSpec((toolsTop - earliest).coerceAtLeast(0), MeasureSpec.AT_MOST))
        copyTop = minOf(preferredTop, toolsTop - copy.measuredHeight).coerceAtLeast(0)
        copy.measure(exact(column), exact(toolsTop - copyTop))
        val pictureHeight = if (wide) h else copyTop
        // Limit the crop on tablets: a full-width phone composition would cut off the face.
        val pictureWidth = minOf(if (wide) (w * .54f).toInt() else w, (pictureHeight * 1.12f).toInt())
        painting.measure(exact(pictureWidth), exact(pictureHeight))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val x = if (wide) 0 else (width - painting.measuredWidth) / 2
        painting.layout(x, 0, x + painting.measuredWidth, painting.measuredHeight)
        copy.layout(copyStart, copyTop, width, toolsTop)
        tools.layout(copyStart, toolsTop, width, toolsTop + tools.measuredHeight)
    }
}

/** A non-numeric activity indicator; only real extraction progress gets a percentage. */
class BootMeter(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff678cae.toInt() }
    private var phase = 0f
    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1900L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedFraction; invalidate() }
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && ValueAnimator.areAnimatorsEnabled()) pulse.start() else pulse.cancel()
    }
    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas: Canvas) {
        val r = width / 18f
        for (i in 0..4) {
            val a = (.5 + .5 * cos(2 * Math.PI * (phase - i * .09))).toFloat()
            val half = height * (.12f + .30f * a)
            paint.alpha = 140 + (a * 115).toInt()
            canvas.drawRoundRect(i * r * 4, height / 2f - half, (4 * i + 2) * r, height / 2f + half, r, r, paint)
        }
    }
}
