package com.miui.home.recents

import android.animation.ValueAnimator
import android.os.Build
import android.util.Log
import android.view.SurfaceControl
import android.view.animation.LinearInterpolator
import com.miui.home.BuildConfig
import kotlin.math.abs

internal const val DIVIDER_BACKGROUND = 0x40000000

/** Android 17 moved vendor flags out of TransitionInfo.Change.flags. */
internal fun isDividerBackground(change: Any, flags: Int): Boolean {
    if (Build.VERSION.SDK_INT < 37) return flags and DIVIDER_BACKGROUND != 0
    return runCatching {
        val vendor = change.javaClass.getMethod("getMiuiChange").invoke(change)
        vendor.javaClass.getMethod("hasMiuiFlags", Integer.TYPE).invoke(vendor, DIVIDER_BACKGROUND) == true
    }.getOrDefault(false)
}

// RemoteAnimationManager uses ceil(200 / 16) ticks. A new destination takes
// over at the currently published opacity, including during a partial fade.
internal class DividerFade(private val start: Float, val target: Float, private val closing: Boolean) {
    fun alpha(step: Int): Float {
        val time = step.coerceIn(0, STEPS) / STEPS.toFloat()
        val progress = if (closing) minOf(1f, time * 2.5f) else time
        return start + (target - start) * progress
    }

    companion object {
        const val STEPS = 13
    }
}

/** The divider's dimming layer is separate from the movable divider bar and from wallpaper. */
internal class DividerBackground {
    private val surfaces = mutableListOf<SurfaceControl>()
    private var animator: ValueAnimator? = null
    private var opacity = 0f
    private var target = 0f
    private var attached = false
    val present get() = surfaces.isNotEmpty()

    fun add(surface: SurfaceControl) {
        if (surface.isValid && surface !in surfaces) surfaces.add(surface)
    }

    fun attach(tx: SurfaceControl.Transaction, layer: Int, opening: Boolean) {
        if (!present) return
        if (BuildConfig.DEBUG) Log.d("HomeDivider", "Attach layer=$layer opening=$opening")
        for (surface in surfaces) {
            if (surface.isValid) tx.setLayer(surface, layer).setVisibility(surface, true)
        }
        if (!attached) {
            attached = true
            opacity = if (opening) 0f else .7f
            apply(tx)
            animate(opening, closing = !opening)
        } else {
            apply(tx)
            animate(opening)
        }
    }

    fun animate(visible: Boolean, closing: Boolean = false) {
        if (!attached) return
        val next = if (visible) 1f else 0f
        if (animator?.isRunning == true && target == next) return
        stop()
        target = next
        if (abs(opacity - target) < .001f) return
        val fade = DividerFade(opacity, target, closing)
        val run = ValueAnimator.ofInt(0, DividerFade.STEPS)
        run.duration = 16L * DividerFade.STEPS
        run.interpolator = LinearInterpolator()
        run.addUpdateListener { frame ->
            val updated = fade.alpha(frame.animatedValue as Int)
            if (opacity != updated) {
                opacity = updated
                SurfaceControl.Transaction().use { tx ->
                    apply(tx)
                    tx.apply()
                }
            }
        }
        animator = run
        run.start()
    }

    private fun apply(tx: SurfaceControl.Transaction) {
        for (surface in surfaces) if (surface.isValid) tx.setAlpha(surface, opacity)
    }

    fun clearNow() {
        if (!attached) return
        stop()
        opacity = 0f
        target = 0f
        SurfaceControl.Transaction().use { tx ->
            apply(tx)
            tx.apply()
        }
    }

    fun finish(tx: SurfaceControl.Transaction?, complete: Boolean = true) {
        stop()
        if (complete && attached && tx != null) {
            opacity = target
            apply(tx)
        }
        surfaces.clear()
        attached = false
    }

    private fun stop() {
        animator?.removeAllUpdateListeners()
        animator?.cancel()
        animator = null
    }
}
