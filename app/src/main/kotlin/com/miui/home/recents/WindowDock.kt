package com.miui.home.recents

import android.graphics.RectF
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.translate
import com.miui.home.ui.continuousPath
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

internal enum class DockSide { SPLIT, MINI }

internal data class DockDestination(val side: DockSide, val bounds: RectF, val radius: Float, val stroke: Float = 0f)

/** The two physical corners are independent of text direction. Keep the middle available for Home. */
internal fun dockSide(x: Float, y: Float, width: Float, height: Float, previous: DockSide?): DockSide? {
    if (width <= 0 || height <= 0) return null
    val side = if (x < width / 2) DockSide.SPLIT else DockSide.MINI
    val dx = if (side == DockSide.SPLIT) x else width - x
    val hysteresis = if (previous == side) .045f else 0f
    val range = if (width > height) .55f else .363f
    if (dx > width * (.38f + hysteresis) || hypot(dx, y) > height * (range + hysteresis)) return null
    return side
}

@Stable
internal class WindowDock(val split: Boolean, val mini: Boolean) {
    var selected by mutableStateOf<DockSide?>(null)
        private set
    var splitProximity by mutableFloatStateOf(0f)
        private set
    var miniProximity by mutableFloatStateOf(0f)
        private set
    var pose by mutableStateOf<WindowPose?>(null)
    var finishing by mutableStateOf<DockDestination?>(null)
    var settlement by mutableFloatStateOf(0f)
    private var candidate: DockSide? = null
    private var entered = 0L

    fun track(x: Float, y: Float, width: Float, height: Float, now: Long) {
        if (finishing != null) return
        val portrait = height >= width
        val show = if (portrait) .8f else .9f
        val active = if (portrait) .363f else .55f
        fun proximity(dx: Float) = ((show - hypot(dx, y) / height) / (show - active)).coerceIn(0f, 1f)
        splitProximity = proximity(x)
        miniProximity = proximity(width - x)
        val near = dockSide(x, y, width, height, selected)
        val next = when (near) {
            DockSide.SPLIT -> near.takeIf { split }
            DockSide.MINI -> near.takeIf { mini }
            null -> null
        }
        if (candidate != next) {
            candidate = next
            entered = now
            selected = null
        }
        if (next != null && now - entered >= 70L) selected = next
    }
}

@Composable
internal fun DockHints(dock: WindowDock) {
    val top = WindowInsets.statusBarsIgnoringVisibility.getTop(LocalDensity.current).toFloat()
    if (dock.split) DockHint(dock, DockSide.SPLIT, top)
    if (dock.mini) DockHint(dock, DockSide.MINI, top)
}

@Composable
private fun DockHint(dock: WindowDock, side: DockSide, top: Float) {
    val split = side == DockSide.SPLIT
    val expanded by animateFloatAsState(if (dock.selected == side) 1f else 0f, spring(.86f, 440f))
    val visibility by animateFloatAsState(if (dock.selected == null || dock.selected == side) 1f else 0f, spring(.88f, 540f))
    val proximity by animateFloatAsState(if (split) dock.splitProximity else dock.miniProximity, spring(.95f, 420f))
    fun lerp(start: Float, end: Float) = start + (end - start) * expanded
    val action = if (split) TaskAction.SPLIT else TaskAction.WINDOW

    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer {
        val fade = if (split) (1f - 1.6f * dock.settlement) else (1f - dock.settlement)
        alpha = visibility.coerceIn(0f, 1f) * fade.coerceIn(0f, 1f)
    }) {
        val width = constraints.maxWidth.toFloat()
        val portrait = constraints.maxHeight >= constraints.maxWidth
        Canvas(Modifier.fillMaxSize()) {
            val ratio = proximity.coerceIn(0f, 1f)
            val diameter = (32f + 42f * ratio).dp.toPx()
            val x = if (split) 60.dp.toPx() else size.width - 60.dp.toPx()
            val y = (if (portrait) top else 0f) + (42f + 26f * ratio).dp.toPx()
            val inset = 20.dp.toPx()
            val app = dock.pose
            val margin = 11.dp.toPx()
            val goalWidth = when {
                !split -> (app?.width ?: diameter) + 2 * margin
                portrait -> size.width - 2 * inset
                else -> size.width / 2f - inset
            }
            val goalHeight = when {
                !split -> (app?.height ?: diameter) + 2 * margin
                portrait -> size.height / 2f - top
                else -> size.height - 2 * inset
            }
            val cx = if (split) inset + goalWidth / 2f else app?.x ?: x
            val cy = if (split) (if (portrait) top else inset) + goalHeight / 2f else app?.y ?: y
            val shape = Size(lerp(diameter, goalWidth), lerp(diameter, goalHeight))
            val origin = Offset(lerp(x, cx) - shape.width / 2f, lerp(y, cy) - shape.height / 2f)
            val radius = lerp(diameter / 2f, if (split) 24.dp.toPx() else (app?.radius ?: 0f) + margin)
            val path = continuousPath(shape, radius)
            val brush = Brush.linearGradient(
                listOf(Color.White.copy(alpha = .37f), Color.White.copy(alpha = .19f)),
                Offset.Zero, Offset(shape.width, shape.height),
            )
            translate(origin.x, origin.y) {
                drawPath(path, brush)
                drawPath(path, Color.White.copy(alpha = .35f), style = Stroke(1.dp.toPx()))
            }
        }
        TaskActionIcon(action, Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).size(29.dp).graphicsLayer {
            rotationZ = if (split) 90f else 0f
            val ratio = proximity.coerceIn(0f, 1f)
            val x = if (split) 60.dp.toPx() else width - 60.dp.toPx()
            val y = (if (portrait) top else 0f) + (42f + 26f * ratio).dp.toPx()
            val centerX = if (portrait) width / 2f else width / 4f
            translationX = lerp(x, centerX) - size.width / 2f
            translationY = lerp(y, top + 44.dp.toPx()) - size.height / 2f
            alpha = if (split) 1f else (1f - expanded * 2f).coerceIn(0f, 1f)
            scaleX = .72f + .28f * ratio
            scaleY = scaleX
        })
    }
}
