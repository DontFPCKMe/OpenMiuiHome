package com.miui.home.ui

import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.miui.home.recents.SpringMotion
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The old drag velocity expires while a finger rests on the page. */
internal class WorkspaceFling(private val pager: PagerState, private val unit: Float) : TargetedFlingBehavior {
    private val spring = SpringMotion(.95, Math.PI / 10.0)
    private var releaseNanos = 0L
    private var held = false

    fun observe(): Modifier = Modifier.pointerInput(this) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            releaseNanos = 0L
            var x = down.position.x
            var moved = down.uptimeMillis
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    held = change.uptimeMillis - moved > 60L
                    releaseNanos = change.uptimeMillis * 1_000_000L
                    break
                }
                if (abs(change.position.x - x) >= 1f) {
                    x = change.position.x
                    moved = change.uptimeMillis
                }
            }
        }
    }

    override suspend fun ScrollScope.performFling(
        initialVelocity: Float,
        onRemainingDistanceUpdated: (Float) -> Unit,
    ): Float {
        val layout = pager.layoutInfo
        val stride = layout.pageSize + layout.pageSpacing
        if (stride <= 0 || pager.pageCount == 0) return initialVelocity
        val now = System.nanoTime()
        val released = releaseNanos.takeIf { now - it in 0L..180_000_000L }
        val velocity = if (released != null && held) 0f else initialVelocity
        releaseNanos = 0L
        val position = pager.currentPage + pager.currentPageOffsetFraction
        val target = when {
            velocity > 50f * unit -> ceil(position).toInt()
            velocity < -50f * unit -> floor(position).toInt()
            else -> position.roundToInt()
        }.coerceIn(0, pager.pageCount - 1)
        val distance = (target - position) * stride
        if (abs(distance) < .5f) return velocity
        val start = released ?: now
        var consumed = 0f
        onRemainingDistanceUpdated(distance)
        do {
            val t = withFrameNanos { (it - start).coerceAtLeast(0) / 1_000_000_000f }
            val requested = spring.position(t, 0f, distance, velocity) - consumed
            val applied = scrollBy(requested)
            consumed += applied
            onRemainingDistanceUpdated(distance - consumed)
            if (abs(applied - requested) > 1f) return spring.velocity(t, 0f, distance, velocity)
        } while (t < .44f && abs(distance - consumed) >= .5f)
        scrollBy(distance - consumed)
        onRemainingDistanceUpdated(0f)
        return 0f
    }
}
