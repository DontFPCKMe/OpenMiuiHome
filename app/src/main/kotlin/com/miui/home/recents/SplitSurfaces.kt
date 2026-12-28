package com.miui.home.recents

import android.graphics.Rect
import android.view.SurfaceControl
import androidx.compose.ui.geometry.Rect as FloatRect
import kotlin.math.max
import kotlin.math.roundToInt

/** A split task is transformed from the display-visible union of both panes.
 * A local crop clips each leash, but every pane and the bar share one scale. */
internal class SplitPlacement(frame: WindowPose, val root: FloatRect) {
    val scale = max(frame.width / root.width, frame.height / root.height).coerceAtLeast(.01f)
    private val x = frame.x - frame.width / 2f
    private val y = frame.y - frame.height / 2f
    val crop = FloatRect(root.left, root.top, root.left + frame.width / scale, root.top + frame.height / scale)

    fun screenX(left: Float) = x + (left - root.left) * scale
    fun screenY(top: Float) = y + (top - root.top) * scale

    fun radii(part: FloatRect, outer: WindowCorners) = WindowCorners(
        if (part.top <= crop.top && part.left <= crop.left) outer.topLeft else 0f,
        if (part.top <= crop.top && part.right >= crop.right - .5f) outer.topRight else 0f,
        if (part.bottom >= crop.bottom - .5f && part.right >= crop.right - .5f) outer.bottomRight else 0f,
        if (part.bottom >= crop.bottom - .5f && part.left <= crop.left) outer.bottomLeft else 0f,
    )
}

internal class SplitSurfaces private constructor(
    val bounds: Rect, private val panes: List<AnimationTarget>, private val bar: AnimationTarget?,
) {
    private val root = bounds.asFloatRect()
    private val layers = (panes + listOfNotNull(bar)).associateWith { it.bounds.asFloatRect() }
    private val crop = Rect()
    private val corners = SurfaceCorners()
    private val members = panes.mapNotNull { task -> task.component?.packageName?.let { it to task.userId } }

    fun destination(home: HomeTransitions): HomeTransitions.IconTarget? =
        if (members.size == 2) home.locatePair?.invoke(members) else null

    fun contains(taskId: Int) = panes.any { it.id == taskId }

    fun hide(tx: SurfaceControl.Transaction) {
        for (layer in layers.keys) if (layer.leash.isValid) tx.setAlpha(layer.leash, 0f)
    }

    fun place(tx: SurfaceControl.Transaction, frame: WindowPose) {
        val placement = SplitPlacement(frame, root)
        for ((layer, part) in layers) {
            val leash = layer.leash
            if (!leash.isValid) continue
            val visible = part.intersect(placement.crop)
            if (visible.isEmpty) {
                tx.setAlpha(leash, 0f)
                continue
            }
            crop.set(
                (visible.left - part.left).roundToInt(), (visible.top - part.top).roundToInt(),
                (visible.right - part.left).roundToInt(), (visible.bottom - part.top).roundToInt(),
            )
            if (crop.isEmpty) {
                tx.setAlpha(leash, 0f)
                continue
            }
            tx.setVisibility(leash, true)
                .setPosition(leash, placement.screenX(part.left), placement.screenY(part.top))
                .setScale(leash, placement.scale, placement.scale)
                .setCrop(leash, crop)
                .setAlpha(leash, frame.alpha)
            if (layer !== bar) {
                val ratios = placement.radii(part, frame.cornerRatios)
                corners.apply(tx, leash, frame.copy(cornerRatios = ratios), placement.scale)
            }
        }
    }

    companion object {
        fun from(primary: AnimationTarget, targets: List<AnimationTarget>): SplitSurfaces? {
            val bar = targets.firstOrNull { it.divider && !it.bounds.isEmpty }
            if (bar == null && targets.none { it.dividerBackground }) return null
            val panes = targets.filter { it.mode == primary.mode && it.id >= 0 && !it.home &&
                !it.divider && !it.dividerBackground && !it.element && !it.bounds.isEmpty && it.leash.isValid }
                .distinctBy { it.id }
            if (panes.size < 2 || panes.none { it.id == primary.id }) return null
            val union = Rect(primary.bounds)
            for (pane in panes) union.union(pane.bounds)
            val display = targets.firstOrNull { it.home && !it.bounds.isEmpty }?.bounds
            if (display != null && !union.intersect(display)) return null
            if (union.isEmpty || panes.all { it.bounds.contains(union) }) return null
            return SplitSurfaces(union, panes, bar)
        }
    }
}

private fun Rect.asFloatRect() = FloatRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
