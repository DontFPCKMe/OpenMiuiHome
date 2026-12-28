package com.miui.home.recents

import android.app.ActivityManager
import android.content.res.Resources
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.RoundedCorner
import android.view.Surface
import android.view.SurfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.kyant.shapes.UnevenRoundedRectangle
import com.kyant.shapes.RoundedCornerStyle
import com.miui.home.HomeApplication
import kotlin.math.max
import kotlin.math.roundToInt

internal const val ICON_ROUNDING = 16f / 60f

internal fun windowOpacity(alpha: Float) = ((alpha - .2f) / .2f).coerceIn(0f, 1f)

internal data class WindowCorners(
    val topLeft: Float,
    val topRight: Float,
    val bottomRight: Float,
    val bottomLeft: Float,
) {
    constructor(radius: Float) : this(radius, radius, radius, radius)

    inline fun map(transform: (Float) -> Float) = WindowCorners(
        transform(topLeft), transform(topRight), transform(bottomRight), transform(bottomLeft),
    )

    inline fun combine(target: WindowCorners, velocity: WindowCorners, transform: (Float, Float, Float) -> Float) =
        WindowCorners(
            transform(topLeft, target.topLeft, velocity.topLeft),
            transform(topRight, target.topRight, velocity.topRight),
            transform(bottomRight, target.bottomRight, velocity.bottomRight),
            transform(bottomLeft, target.bottomLeft, velocity.bottomLeft),
        )

    operator fun times(scale: Float) = map { it * scale }

    fun valid() = topLeft.isFinite() && topRight.isFinite() && bottomRight.isFinite() && bottomLeft.isFinite()

    fun velocity(previous: WindowCorners, seconds: Float) = WindowCorners(
        (topLeft - previous.topLeft) / seconds, (topRight - previous.topRight) / seconds,
        (bottomRight - previous.bottomRight) / seconds, (bottomLeft - previous.bottomLeft) / seconds,
    )
}

// An off-screen or missing icon closes into the upper third of the viewport.
internal fun noSourcePose(screen: Rect, corners: WindowCorners): WindowPose {
    val halfWidth = screen.width() / 30f
    val halfHeight = screen.height() / 30f
    val x = screen.exactCenterX()
    val y = screen.top + screen.height() / 3f
    val bounds = RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
    return WindowPose.frame(bounds, corners * (1f / 15f), 0f)
}

// SystemUI can reduce the bottom radii to fit a navigation inset. Reconstruct
// the physical outline from the panel's resource entry in its natural rotation.
private val displayUniqueId by lazy { runCatching { Display::class.java.getMethod("getUniqueId") }.getOrNull() }
private val taskDisplay by lazy { runCatching { Class.forName("android.app.TaskInfo").getField("displayId") }.getOrNull() }

internal fun HomeApplication.screenCorners(task: ActivityManager.RunningTaskInfo? = null): WindowCorners {
    val view = launcherWindow?.get()?.decorView
    val id = task?.let { runCatching { taskDisplay?.getInt(it) }.getOrNull() }?.takeIf { it >= 0 }
        ?: view?.display?.displayId ?: Display.DEFAULT_DISPLAY
    val local = view?.takeIf { it.display?.displayId == id }
    val display = local?.display ?: getSystemService(DisplayManager::class.java)?.getDisplay(id)
    fun corner(position: Int): Float {
        val value = display?.getRoundedCorner(position) ?: local?.rootWindowInsets?.getRoundedCorner(position)
        return value?.radius?.toFloat() ?: 0f
    }
    val reported = WindowCorners(
        corner(RoundedCorner.POSITION_TOP_LEFT), corner(RoundedCorner.POSITION_TOP_RIGHT),
        corner(RoundedCorner.POSITION_BOTTOM_RIGHT), corner(RoundedCorner.POSITION_BOTTOM_LEFT),
    )
    if (display == null || !display.isValid) return reported
    return runCatching {
        val res = local?.resources ?: createDisplayContext(display).resources
        val unique = displayUniqueId?.invoke(display) as? String
        val ids = res.getIdentifier("config_displayUniqueIdArray", "array", "android")
        val panels = if (ids == 0) emptyArray() else res.getStringArray(ids)
        val index = panels.indexOfFirst { it == unique }
        if (index < 0 && (id != Display.DEFAULT_DISPLAY || panels.size > 1)) return reported
        val natural = res.panelRadii(index) ?: return reported
        val physical = display.supportedModes.maxByOrNull { it.physicalWidth } ?: display.mode
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        val rotation = display.rotation
        val flipped = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val width = if (flipped) size.y else size.x
        val height = if (flipped) size.x else size.y
        if (width < 1 || height < 1) return reported
        panelCorners(natural, rotation, width, height, physical.physicalWidth, physical.physicalHeight)
    }.getOrDefault(reported)
}

private fun Resources.panelRadii(index: Int): WindowCorners? {
    var hasEntry = false
    fun radius(axis: String, suffix: String): Float {
        if (index >= 0) {
            val config = getIdentifier("config_roundedCorner${axis}RadiusArray", "array", "android")
            if (config != 0) {
                val values = obtainTypedArray(config)
                try {
                    if (index < values.length()) {
                        hasEntry = true
                        return values.getDimensionPixelSize(index, 0).toFloat()
                    }
                } finally {
                    values.recycle()
                }
            }
        }
        val dimen = getIdentifier("rounded_corner_radius$suffix", "dimen", "android")
        return if (dimen == 0) 0f else getDimensionPixelSize(dimen).toFloat()
    }
    val common = radius("", "").coerceAtLeast(0f)
    val top = radius("Top", "_top").takeIf { it > 0f } ?: common
    val bottom = radius("Bottom", "_bottom").takeIf { it > 0f } ?: common
    val corners = WindowCorners(
        radius("TopLeft", "_top_left").takeIf { it > 0f } ?: top,
        radius("TopRight", "_top_right").takeIf { it > 0f } ?: top,
        radius("BottomRight", "_bottom_right").takeIf { it > 0f } ?: bottom,
        radius("BottomLeft", "_bottom_left").takeIf { it > 0f } ?: bottom,
    )
    return corners.takeIf { hasEntry || it != WindowCorners(0f) }
}

internal fun panelCorners(
    natural: WindowCorners, rotation: Int, width: Int, height: Int, physicalWidth: Int, physicalHeight: Int,
): WindowCorners {
    val ratio = minOf(width.toFloat() / physicalWidth.coerceAtLeast(1), height.toFloat() / physicalHeight.coerceAtLeast(1))
    val scaled = natural.map { (it * ratio).roundToInt().coerceIn(0, minOf(width, height) / 2).toFloat() }
    val (tl, tr, br, bl) = scaled
    return when (rotation) {
        Surface.ROTATION_90 -> WindowCorners(tr, br, bl, tl)
        Surface.ROTATION_180 -> WindowCorners(br, bl, tl, tr)
        Surface.ROTATION_270 -> WindowCorners(bl, tl, tr, br)
        else -> scaled
    }
}

/** A task uses one radius on all four corners, proportional to its displayed width. */
internal fun WindowCorners.taskRadius(density: Float): Float =
    if (topLeft > 0f) topLeft else 28f * density

@Composable
internal fun WindowCorners.shape(): UnevenRoundedRectangle {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return with(LocalDensity.current) {
        UnevenRoundedRectangle(
            (if (rtl) topRight else topLeft).toDp(),
            (if (rtl) topLeft else topRight).toDp(),
            (if (rtl) bottomLeft else bottomRight).toDp(),
            (if (rtl) bottomRight else bottomLeft).toDp(),
            style = RoundedCornerStyle.Continuous,
        )
    }
}

internal class SurfaceCorners {
    private val radii = FloatArray(8)

    fun apply(tx: SurfaceControl.Transaction, leash: SurfaceControl, pose: WindowPose, scale: Float) {
        val corners = pose.corners * (1f / scale)
        radii[0] = corners.topLeft
        radii[1] = corners.topLeft
        radii[2] = corners.topRight
        radii[3] = corners.topRight
        radii[4] = corners.bottomRight
        radii[5] = corners.bottomRight
        radii[6] = corners.bottomLeft
        radii[7] = corners.bottomLeft
        val method = setRadii
        if (method != null) method.invoke(tx, leash, radii)
        else setRadius?.invoke(tx, leash, corners.bottomRight)
    }

    fun reset(tx: SurfaceControl.Transaction, leash: SurfaceControl) {
        radii.fill(0f)
        val method = setRadii
        if (method != null) method.invoke(tx, leash, radii)
        else setRadius?.invoke(tx, leash, 0f)
    }

    private companion object {
        val setRadii = SurfaceControl.Transaction::class.java.methods.firstOrNull {
            it.name == "setMiCornerRadii" && it.parameterTypes.contentEquals(
                arrayOf(SurfaceControl::class.java, FloatArray::class.java))
        }
        val setRadius = SurfaceControl.Transaction::class.java.methods.firstOrNull {
            it.name == "setCornerRadius" && it.parameterTypes.contentEquals(
                arrayOf(SurfaceControl::class.java, java.lang.Float.TYPE))
        }
    }
}

/** All bounds and radii in a WindowPose are in display space, before the leash transform. */
internal class WindowSurface(private val screen: Rect) {
    private val crop = Rect()
    private val corners = SurfaceCorners()

    fun place(tx: SurfaceControl.Transaction, leash: SurfaceControl, pose: WindowPose, centered: Boolean = false) {
        val scale = max(pose.width / screen.width(), pose.height / screen.height()).coerceAtLeast(.01f)
        crop.set(0, 0, (pose.width / scale).roundToInt().coerceAtLeast(1), (pose.height / scale).roundToInt().coerceAtLeast(1))
        if (centered) crop.offsetTo((screen.width() - crop.width()) / 2, (screen.height() - crop.height()) / 2)
        tx.setPosition(leash, pose.x - pose.width / 2f - crop.left * scale, pose.y - pose.height / 2f - crop.top * scale)
            .setScale(leash, scale, scale).setCrop(leash, crop).setAlpha(leash, pose.alpha)
        corners.apply(tx, leash, pose, scale)
    }

    fun reset(tx: SurfaceControl.Transaction, leash: SurfaceControl) {
        tx.setScale(leash, 1f, 1f).setAlpha(leash, 1f)
            .setPosition(leash, screen.left.toFloat(), screen.top.toFloat()).setCrop(leash, null)
        corners.reset(tx, leash)
    }
}
