package com.miui.home.recents

import android.view.MotionEvent
import kotlin.math.abs

/**
 * The pad's MultiFingerJudge observes a gesture before it takes ownership.
 * Every finger must have moved in the same direction within the join window.
 */
internal class TabletSwipe {
    private val x = FloatArray(4)
    private val y = FloatArray(4)
    private var count = 0
    private var horizontalSince = -1L
    var active = false
        private set
    val startX get() = x[0]
    val startY get() = y[0]

    fun reset() {
        count = 0
        active = false
        horizontalSince = -1L
    }

    fun pointerDown(event: MotionEvent) {
        if (active) return
        if (event.pointerCount != count + 1 || count == x.size) {
            reset()
            return
        }
        x[count] = event.getRawX(event.actionIndex)
        y[count] = event.getRawY(event.actionIndex)
        count++
        horizontalSince = -1L
    }

    fun recognize(event: MotionEvent, trackpad: Boolean, verticalOnly: Boolean): Boolean {
        if (event.pointerCount != count || count < 3 || active) return false
        if (event.eventTime - event.downTime > 800L) {
            reset()
            return false
        }
        var direction = 0
        for (i in 0 until count) {
            val dx = event.getRawX(i) - x[i]
            val dy = event.getRawY(i) - y[i]
            // Native thresholds are physical pixels, including for the fourth pointer.
            val threshold = if (i < 2) 10f else 2f
            if (dx * dx + dy * dy <= threshold * threshold) return false
            val axis = when {
                abs(dy) > abs(dx) -> if (dy < 0) UP else return false
                dx > 0 -> RIGHT
                else -> LEFT
            }
            if (i > 0 && direction != axis) return false
            direction = axis
        }
        if (direction != UP) {
            if (verticalOnly) return false
            if (!trackpad && count == 3) {
                // Allow a late fourth finger. A three-finger sideways swipe belongs to split screen.
                if (horizontalSince < 0L) horizontalSince = event.eventTime
                if (event.eventTime - horizontalSince >= 40) reset()
                return false
            }
        }
        active = true
        return true
    }

    private companion object {
        const val UP = 1
        const val LEFT = 3
        const val RIGHT = 4
    }
}
