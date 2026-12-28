package com.miui.home.model.core

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Display
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.text.TextPaint
import android.text.TextUtils
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.ui.unit.IntSize
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.launcher.folderTitle
import com.miui.home.model.HOTSEAT
import com.miui.home.model.HomeState
import com.miui.home.model.Item
import com.miui.home.model.Preference
import com.miui.home.model.isLauncherTablet
import com.miui.home.ui.FolderSlots
import com.miui.home.ui.TabletDisplay
import com.miui.home.ui.launcherUnit
import com.miui.home.ui.workspaceRadius
import com.miui.home.ui.Geometry
import com.miui.home.ui.drawContinuousRect
import com.miui.home.ui.isClock
import com.miui.home.widget.ClockStyle
import com.miui.home.ui.isWeather
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Render only the requested workspace layer; a background caller may have another app in front. */
class DesktopPreview(private val app: HomeApplication) {
    private fun capture(target: Bitmap): Boolean {
        val window = app.previewWindow?.get() ?: return false
        if (!app.visible.value || !window.decorView.isAttachedToWindow) return false
        val complete = CountDownLatch(1)
        var success = false
        return runCatching {
            PixelCopy.request(window, target, { code ->
                success = code == PixelCopy.SUCCESS
                complete.countDown()
            }, Handler(Looper.getMainLooper()))
            complete.await(300, TimeUnit.MILLISECONDS) && success
        }.getOrDefault(false)
    }

    fun bytes(state: HomeState, options: Bundle?, lock: Boolean): ByteArray {
        val canCopy = Looper.myLooper() != Looper.getMainLooper() && !lock
            && options?.getBoolean("onlyShortCut") != true && options?.getInt("wallpaperColorMode", 0) in listOf(0, null)
        return runBlocking(Dispatchers.Default) { render(state, options, lock, canCopy) }
    }

    private suspend fun render(state: HomeState, options: Bundle?, lock: Boolean, canCopy: Boolean): ByteArray {
        val wm = app.getSystemService(WindowManager::class.java)
        val metrics = wm.maximumWindowMetrics
        val area = metrics.bounds
        val density = app.resources.displayMetrics.density
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val mode = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.mode
        val pad = if (mode != null && app.isLauncherTablet()) TabletDisplay(app.resources.displayMetrics, mode) else null
        val geometry = Geometry(IntSize(area.width(), area.height()), density, insets.top, insets.bottom, state,
            unit = app.resources.launcherUnit(mode), padIcon = pad?.icon(state.iconScale), smallTablet = pad?.small == true)
        val layout = state.workspace
        val large = app.resources.configuration.smallestScreenWidthDp >= 600
        val fold = large && app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
        fun corner(item: Item, bounds: RectF) = workspaceRadius(
            item, minOf(bounds.width(), bounds.height()), geometry.unit, layout.grid.columns == 5, large, fold,
        )
        val page = if (options?.getInt("screenType") == 1) app.activeScreen.value else layout.defaultScreen
        val iconOnly = options?.getBoolean("onlyShortCut") == true
        val catalog = app.catalog.value
        val hidden = catalog.hidden(state)
        val includeLabels = state.get(Preference.NO_WORD) != "all"
        val forceDark = options?.getInt("wallpaperColorMode")
        val ink = when (forceDark) {
            1 -> Color.WHITE
            2 -> Color.BLACK
            else -> {
                val colors = WallpaperManager.getInstance(app).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                if ((colors?.colorHints ?: 0) and android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0) Color.BLACK
                else Color.WHITE
            }
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = ink
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        val now = LocalDateTime.now()
        val target = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)
        fun clock(y: Float) {
            paint.textSize = density * 19
            val locale = app.resources.configuration.locales[0]
            val datePattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMEd")
            canvas.drawText(now.format(DateTimeFormatter.ofPattern(datePattern, locale)), area.width() / 2f, y + 25 * density, paint)
            val style = ClockStyle.read(app)
            val previous = paint.typeface
            paint.typeface = style.typeface ?: previous
            paint.textSize = density * 101
            val pattern = if (style.use24Hour) "HH:mm" else "h:mm"
            canvas.drawText(now.format(DateTimeFormatter.ofPattern(pattern)), area.width() / 2f, y + 119 * density, paint)
            paint.typeface = previous
        }
        suspend fun drawIcon(item: Item, box: RectF) {
            val entry = catalog.resolve(item)
            val image = when {
                entry != null -> app.apps.icon(entry, now)
                item.icon != null -> BitmapFactory.decodeByteArray(item.icon, 0, item.icon.size)
                else -> null
            }
            if (image != null) canvas.drawBitmap(image, null, box, paint)
        }
        if (lock) {
            clock(area.height() * .12f)
        } else if (!canCopy || !capture(target)) {
            val dock = catalog.visibleChildren(state, HOTSEAT)
            for (item in layout.items) {
                if (!(item.onDesktop && item.cell.screen == page || item.inDock)) continue
                val entry = catalog.resolve(item)
                if (!catalog.isVisible(item, hidden) || item.isWidget && iconOnly) continue
                val showLabel = includeLabels && !item.inDock && geometry.showLabel(item)
                val bounds = if (item.inDock) {
                    val x = geometry.dockX(dock.indexOf(item), dock.size)
                    val r = geometry.dockIcon(dock.size) / 2f
                    RectF(x - r, geometry.dockY - r, x + r, geometry.dockY + r)
                } else {
                    val rect = geometry.desktopBounds(item, showLabel)
                    RectF(rect.left, rect.top, rect.right, rect.bottom)
                }
                when {
                    item.isClock() -> clock(bounds.top)
                    item.isFolder -> {
                        val members = catalog.visibleChildren(state, item.id)
                        val slots = FolderSlots(item.type, bounds.width(), bounds.height(), members.size,
                            geometry.unit, geometry.tablet, geometry.icon)
                        paint.color = 0x60DDDDDD
                        canvas.drawContinuousRect(bounds, corner(item, bounds), paint)
                        paint.color = ink
                        repeat(slots.visible) { index ->
                            val box = slots.icon(index)
                            val x = bounds.left + box.left
                            val y = bounds.top + box.top
                            drawIcon(members[index], RectF(x, y, x + box.width, y + box.height))
                        }
                    }
                    item.isWidget -> {
                        paint.color = if (item.isWeather()) 0xFF729EE8.toInt() else 0x80EEEEEE.toInt()
                        canvas.drawContinuousRect(bounds, corner(item, bounds), paint)
                        paint.color = ink
                    }
                    else -> drawIcon(item, bounds)
                }
                if (showLabel) {
                    val title = when {
                        item.isFolder -> app.resources.folderTitle(item.title)
                        item.isWeather() -> app.getString(R.string.weather)
                        else -> item.label ?: entry?.title ?: item.title
                    }
                    paint.textSize = geometry.text
                    val caption = TextUtils.ellipsize(title, paint, geometry.cellWidth * item.spanX, TextUtils.TruncateAt.END)
                    canvas.drawText(caption.toString(), bounds.centerX(), bounds.bottom + geometry.labelGap + paint.textSize, paint)
                }
            }
        }
        return try {
            ByteArrayOutputStream().use {
                target.compress(Bitmap.CompressFormat.WEBP_LOSSY, 50, it)
                it.toByteArray()
            }
        } finally {
            target.recycle()
        }
    }
}
