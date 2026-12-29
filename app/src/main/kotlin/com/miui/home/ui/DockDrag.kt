package com.miui.home.ui

import android.app.PendingIntent
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.miui.home.home
import com.miui.home.model.AppEntry
import kotlin.math.abs
import kotlin.math.roundToInt

/** The floating dock transfers the pointer to Shell. A normal home drag still edits the grid. */
internal fun Modifier.dockDrag(dock: AppDock?, entry: AppEntry?, centerX: Float): Modifier {
    if (dock == null || entry == null) return this
    return graphicsLayer { alpha = if (dock.dragging == entry.key) .32f else 1f }
        .pointerInput(dock, entry.key, centerX) {
            val timeout = maxOf(300L, viewConfiguration.longPressTimeoutMillis)
            val distance = 8f * density
            val reject = 30f * density
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val point = event.changes.singleOrNull() ?: break
                    if (point.id != down.id || !point.pressed) break
                    val delta = point.position - down.position
                    val upward = delta.y < 0f && -delta.y >= abs(delta.x)
                    val moved = delta.getDistance()
                    if (!upward && moved > reject) break
                    if (point.uptimeMillis - down.uptimeMillis < timeout || moved < distance || !upward) continue
                    if (dock.startDrag(entry, centerX)) point.consume()
                    break
                }
            }
        }
}

private const val ICON_DRAG_FLAGS = 0x00C00000 or View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_OPAQUE

/** DockDragManager sends the launcher activity and a user-scoped pending intent to the system drop target. */
internal fun View.startDockDrag(
    app: AppEntry, bitmap: Bitmap, geometry: Geometry, count: Int, centerX: Float, owner: AppDock,
): Boolean = runCatching {
    val policy = Class.forName("android.util.MiuiMultiWindowUtils")
    if (policy.getMethod("isMultiWindowSwitchEnabled").invoke(null) != true) return false
    val launch = Intent(Intent.ACTION_MAIN).setComponent(app.key.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val pending = context.home.splitScreen.pending(context, app, launch,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) ?: return false
    val plate = geometry.dockPlate(count)
    val side = (geometry.dockIcon(count) * 1.175f).roundToInt().coerceAtLeast(1)
    val open = Rect(0, plate.top.roundToInt(), geometry.size.width, geometry.size.height)
    val closed = Rect(open).apply { top = (top + side / 2).coerceAtMost(bottom) }
    val left = (centerX - side / 2f).roundToInt()
    val icon = Rect(left, open.top, left + side, open.top + side)
    val data = Intent(launch)
        .putExtra("android.intent.extra.PENDING_INTENT", pending)
        .putExtra(Intent.EXTRA_USER, app.user)
        .putExtra("miui.intent.extra.ICON_DRAG_VERSION", 0)
        .putExtra("miui.intent.extra.BAR_OPEN_RECT", open)
        .putExtra("miui.intent.extra.BAR_CLOSE_RECT", closed)
        .putExtra("miui.intent.extra.ICON_RECT", icon)
        .putExtra("miui.intent.extra.ICON_DRAG_CALLER", 1)
    val item = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        ClipData.Item.Builder().setIntent(data).setIntentSender(pending.intentSender).build()
    } else {
        ClipData.Item(data)
    }
    val clip = ClipData(app.title, arrayOf("application/vnd.android.activity"), item)
    val shadow = object : View.DragShadowBuilder(this) {
        override fun onProvideShadowMetrics(size: Point, touch: Point) {
            size.set(side, side)
            touch.set(side / 2, side / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            val image = if (bitmap.config == Bitmap.Config.HARDWARE && !canvas.isHardwareAccelerated)
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return else bitmap
            canvas.drawBitmap(image, null, Rect(0, 0, side, side), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }
    startDragAndDrop(clip, shadow, owner, ICON_DRAG_FLAGS)
}.onFailure { Log.w("HomeDock", "System icon drag unavailable", it) }.getOrDefault(false)
