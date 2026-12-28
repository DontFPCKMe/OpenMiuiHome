package com.miui.home.recents

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import com.miui.home.HomeHaptics
import com.miui.home.home
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import kotlin.math.roundToInt

/** Physical edge panel used by the back gesture on either side of the display. */
internal class GestureFeedback(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drop = buildDroplet()
    private val outline = Path()
    private val transform = Matrix()
    private val chevron = buildChevron()
    private val density get() = resources.displayMetrics.density
    val panelWidth get() = (36f * density).roundToInt()
    val panelHeight get() = (288f * density).roundToInt()
    private var right = false
    private var origin = 0f
    private var pull = 0f
    private var arrowAlpha = 0f
    private var visibleArrow = false
    private var feedbackSent = false
    private var fade: ValueAnimator? = null
    private var retract: ValueAnimator? = null

    fun prepare(fromRight: Boolean, y: Float, displayHeight: Int): Int {
        stop()
        right = fromRight
        val center = y - 20f
        val top = (center - panelHeight / 2f).roundToInt().coerceIn(0, (displayHeight - panelHeight).coerceAtLeast(0))
        origin = center - top
        arrowAlpha = 0f
        pull = 0f
        visibleArrow = false
        feedbackSent = false
        return top
    }

    fun stop() {
        retract?.removeAllListeners()
        retract?.cancel()
        retract = null
        fade?.cancel()
        fade = null
    }

    fun show(distance: Float, ready: Boolean) {
        pull = backPull(distance / density)
        if (visibleArrow != ready) {
            visibleArrow = ready
            fade?.cancel()
            fade = ValueAnimator.ofFloat(arrowAlpha, if (ready) 1f else 0f).apply {
                interpolator = DecelerateInterpolator(1.5f)
                duration = if (ready) 100L else 50L
                addUpdateListener {
                    arrowAlpha = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            if (ready && !feedbackSent) {
                feedbackSent = true
                context.home.haptics.play(HomeHaptics.Effect.HOLD)
            }
        }
        invalidate()
    }

    fun dismiss(remove: () -> Unit) {
        fade?.cancel()
        if (pull <= 0f) return remove()
        retract = ValueAnimator.ofFloat(pull, 0f).apply {
            duration = 100L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pull = it.animatedValue as Float
                invalidate()
            }
            doOnEnd { remove() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (pull <= 0f) return
        val wide = 28f * density * pull
        val tall = 286f * density
        val edge = if (right) width.toFloat() else 0f
        val direction = if (right) -1f else 1f
        transform.setScale(direction * wide / 76f, tall / 775f)
        transform.postTranslate(edge, origin - tall / 2f)
        drop.transform(transform, outline)
        paint.color = 0xCC000000.toInt()
        paint.style = Paint.Style.FILL
        canvas.drawPath(outline, paint)
        paint.style = Paint.Style.STROKE
        paint.color = 0x20000000
        paint.strokeWidth = 1f
        canvas.drawPath(outline, paint)
        if (arrowAlpha <= 0f || pull < .1f) return
        val saved = canvas.save()
        canvas.translate(edge + direction * wide / 2f, origin)
        canvas.scale(density * 20f / 54f, density * 13f / 36f)
        canvas.translate(-9f, -18f)
        paint.style = Paint.Style.FILL
        paint.color = 0xE6FFFFFF.toInt()
        paint.alpha = (230 * arrowAlpha).roundToInt()
        canvas.drawPath(chevron, paint)
        canvas.restoreToCount(saved)
    }

    private fun buildDroplet(): Path {
        // The launcher samples 17 edge-normal widths at five subdivisions per
        // segment. The final two samples are only 25 design units apart.
        val widths = floatArrayOf(0f, 2f, 5f, 12f, 24f, 41f, 60f, 73f, 76f, 70f, 54f, 35f, 20f, 10f, 4f, 1f, 0f)
        val heights = FloatArray(widths.size) { (it * 50f).coerceAtMost(775f) }
        fun sample(axis: FloatArray, index: Int, t: Float): Float {
            val a = axis[(index - 1).coerceAtLeast(0)]
            val b = axis[index]
            val c = axis[index + 1]
            val d = axis[(index + 2).coerceAtMost(axis.lastIndex)]
            val linear = c - a
            val quadratic = 2 * a - 5 * b + 4 * c - d
            val cubic = 3 * (b - c) - a + d
            return b + .5f * t * (linear + t * (quadratic + t * cubic))
        }
        return Path().apply {
            moveTo(0f, 0f)
            for (index in 0 until widths.lastIndex) {
                for (step in 1..5) {
                    val phase = step / 5f
                    lineTo(sample(widths, index, phase), sample(heights, index, phase))
                }
            }
            close()
        }
    }

    private fun buildChevron() = Path().apply {
        moveTo(15.02f, 0f)
        cubicTo(17.15f, 1.8f, 17.04f, 3.44f, 16.14f, 4.79f)
        lineTo(6.58f, 17.77f)
        lineTo(16.14f, 31.10f)
        cubicTo(18f, 34.71f, 14.55f, 38.12f, 11.03f, 34.10f)
        lineTo(1.18f, 20.9f)
        cubicTo(-.44f, 18.92f, -.44f, 16.85f, 1.18f, 15.12f)
        lineTo(10.8f, 2.08f)
        quadTo(12.27f, -.05f, 15.02f, 0f)
        close()
    }
}
