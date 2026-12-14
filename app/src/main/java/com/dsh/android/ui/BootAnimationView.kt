package com.dsh.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import com.dsh.android.R
import com.dsh.android.ui.BootOverlayPresenter.Motion
import kotlin.math.max
import kotlin.math.roundToInt

/** Local, silent decoration. Neither preparing nor finishing a movie can dismiss the overlay. */
class BootAnimationView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val cover = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
    }
    private val wash = Paint()
    private val tide = context.getDrawable(R.drawable.wanjian_tide)
    private var motion = Motion.Wave
    private var visibleToUser = false
    private var movie: TextureView? = null
    private var outgoing: TextureView? = null
    private var player: MediaPlayer? = null
    private var failed = false
    private var landscape = false
    private var artWidth = 0
    private var artHeight = 0
    private var artTop = 0

    init { addView(cover) }

    internal fun show(next: Motion) {
        if (motion == next) return
        motion = next
        releaseMovie(crossfade = visibleToUser && ValueAnimator.areAnimatorsEnabled())
        // UiReady may be only a few frames before first paint. Start at the gesture itself,
        // even when the device cannot deliver a decoded frame before the overlay fades.
        if (visibleToUser) updatePoster()
        playIfVisible()
    }

    private fun updatePoster() {
        cover.setImageResource(if (motion == Motion.Cheer) R.drawable.wanjian_ready else R.drawable.wanjian_cover)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        if (isVisible) {
            updatePoster()
            playIfVisible()
        } else {
            releaseMovie()
            cover.setImageDrawable(null)
        }
    }

    override fun onDetachedFromWindow() {
        visibleToUser = false
        releaseMovie()
        super.onDetachedFromWindow()
    }

    private fun playIfVisible() {
        if (!visibleToUser || movie != null || failed || !isHardwareAccelerated ||
            !ValueAnimator.areAnimatorsEnabled()) return
        // Each owner has a fresh texture: a queued frame from the previous decoder can never
        // uncover a stale image. The opaque poster underneath also covers unsupported codecs.
        val texture = TextureView(context).apply { alpha = 0f; isOpaque = false }
        movie = texture
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (texture === movie) prepare(st)
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (texture === movie) releasePlayer()
                return true
            }
            private var first = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                if (texture !== movie || !first) return
                first = false
                texture.animate().alpha(1f).setDuration(170).start()
            }
        }
        addView(texture)
    }

    private fun prepare(st: SurfaceTexture) {
        val resource = when (motion) {
            Motion.Wave -> R.raw.wanjian_wave
            Motion.Idle -> R.raw.wanjian_idle
            Motion.Think -> R.raw.wanjian_think
            Motion.Sleep -> R.raw.wanjian_sleep
            Motion.Cheer -> R.raw.wanjian_cheer
            Motion.Sad -> R.raw.wanjian_sad
        }
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setOnErrorListener { owner, what, extra ->
                if (owner === player) fallback("decoder $what/$extra")
                true
            }
            mp.setOnPreparedListener { owner ->
                if (owner === player && visibleToUser) {
                    try { owner.start() } catch (e: IllegalStateException) { fallback("start") }
                }
            }
            mp.setOnCompletionListener { owner ->
                if (owner === player) {
                    // Only the sea breeze repeats. Keep the actual status text and recovery actions.
                    if (motion == Motion.Cheer) releaseMovie() else show(Motion.Idle)
                }
            }
            val surface = Surface(st)
            try { mp.setSurface(surface) } finally { surface.release() }
            requireNotNull(resources.openRawResourceFd(resource)).use {
                mp.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            mp.setVolume(0f, 0f)
            mp.isLooping = motion == Motion.Idle
            mp.prepareAsync()
        } catch (e: Exception) {
            fallback(e.javaClass.simpleName)
        }
    }

    private fun fallback(reason: String) {
        Log.w("BootAnimation", "Static poster: $reason")
        failed = true
        releaseMovie()
    }

    private fun releasePlayer() {
        val old = player ?: return
        player = null
        old.release()
    }

    private fun releaseMovie(crossfade: Boolean = false) {
        outgoing?.let { it.animate().cancel(); removeView(it) }
        outgoing = null
        val texture = movie ?: return
        movie = null
        texture.animate().cancel()
        texture.surfaceTextureListener = null
        releasePlayer()
        // Fade the previous texture's last frame, never keep two decoders alive.
        if (crossfade && texture.alpha > 0f) {
            outgoing = texture
            texture.animate().alpha(0f).setDuration(180).withEndAction {
                if (outgoing === texture) {
                    outgoing = null
                    removeView(texture)
                }
            }.start()
        } else removeView(texture)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        landscape = (parent as? BootLayout)?.wide == true
        // Same top anchor and 720:832 aspect for both layers, including when rotating mid-clip.
        artWidth = max(w, (h * .993f).roundToInt())
        artHeight = (artWidth * 832f / 720f).roundToInt()
        artTop = if (landscape) 0 else (-h * .04135f).roundToInt()
        for (i in 0 until childCount) getChildAt(i).measure(
            MeasureSpec.makeMeasureSpec(artWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(artHeight, MeasureSpec.EXACTLY),
        )
        wash.shader = LinearGradient(0f, 0f, if (landscape) w.coerceAtLeast(1).toFloat() else 0f,
            if (landscape) 0f else h.coerceAtLeast(1).toFloat(),
            intArrayOf(0x1863628a, 0x0063628a, 0x00fff2dc, 0x10fff2dc, 0x68fff6ed,
                0xd1fff8ee.toInt(), 0xf5fffbf5.toInt(), 0xfffffbf5.toInt()),
            floatArrayOf(0f, .195f, .647f, .707f, .812f, .898f, .956f, 1f), Shader.TileMode.CLAMP)
        tide?.setBounds(0, (h * .824f).toInt(), w, (h * .978f).toInt())
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val x = (width - artWidth) / 2
        for (i in 0 until childCount) getChildAt(i).layout(x, artTop, x + artWidth, artTop + artHeight)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wash)
        if (!landscape) tide?.draw(canvas)
    }
}
