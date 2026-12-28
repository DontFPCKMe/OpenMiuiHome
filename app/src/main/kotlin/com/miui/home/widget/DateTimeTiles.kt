package com.miui.home.widget

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.withRotation
import androidx.core.graphics.withScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.shapes.RoundedRectangle
import com.miui.home.home
import com.miui.home.model.Item
import com.miui.home.model.parsedIntent
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Standard picker products with an independent Android display while a theme
 * is unavailable. Inputs are the system clock and Calendar's daily picture.
 */
internal enum class DateTimeTile { Calendar, Analog, Digital }

internal fun Item.dateTimeTile(): DateTimeTile? {
    val tile = when (themeProduct) {
        "5b4d0378-1f64-4a11-a18b-f0cbd4bc1382" -> DateTimeTile.Calendar
        "021c6977-1afe-4f4a-b9bf-0f90458f5958" -> DateTimeTile.Analog
        "44a9b1cd-e434-4360-b604-b15bc3d0a14c" -> DateTimeTile.Digital
        else -> return null
    }
    val source = parsedIntent() ?: return null
    val pkg = if (tile == DateTimeTile.Calendar) "com.android.calendar" else "com.android.deskclock"
    return tile.takeIf {
        source.getStringExtra("appPackage") == pkg && source.getLongExtra("mamlPriceCent", 0L) == 0L &&
            mamlSize(source) == MamlSize(2, 2)
    }
}

@Composable
internal fun SystemDateTimeTile(
    tile: DateTimeTile, item: Item, radius: Dp, active: Boolean, interactive: Boolean, open: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val now = currentTime()
    val date = now.toLocalDate()
    val weekday = remember(date, locale) { date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale) }
    val day = date.dayOfMonth.toString()
    val dark = isSystemInDarkTheme()
    val ink = if (dark) 0xfffafafa.toInt() else 0xff222222.toInt()
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG) }
    val calendar = tile == DateTimeTile.Calendar
    val digital = tile == DateTimeTile.Digital
    val use24Hour = if (digital) {
        val revision = observeWidgetData(remember { listOf(Settings.System.getUriFor(Settings.System.TIME_12_24)) })
        remember(revision, locale) { android.text.format.DateFormat.is24HourFormat(context) }
    } else false
    val stamp = remember(date, locale) {
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMddE")
        date.format(DateTimeFormatter.ofPattern(pattern, locale))
    }
    val formatter = remember(use24Hour, locale) { DateTimeFormatter.ofPattern(if (use24Hour) "H:mm" else "h:mm", locale) }
    val time = remember(now, formatter) { now.format(formatter) }
    val label = if (calendar) "$weekday $day" else "$time $stamp"
    val touch = if (interactive) Modifier.clickable(interactionSource = null, indication = null, onClick = open) else Modifier
    Box(Modifier.fillMaxSize().clip(RoundedRectangle(radius)).then(touch).semantics { contentDescription = label }
        .background(if (dark) Color(0xff171719) else Color(0xfff8f8f8))) {
        if (calendar) {
            val provider = remember(context) { CalendarArtwork(context.applicationContext) }
            val ownProfile = remember(context, item.profile) { context.home.apps.serial(Process.myUserHandle()) == item.profile }
            val revision = observeWidgetData(CalendarArtwork.notifications)
            val picture by produceState<android.graphics.Bitmap?>(null, date, active, ownProfile, revision) {
                if (!active || !ownProfile) return@produceState
                value = withContext(Dispatchers.IO) { provider.dailyPicture(revision) }
            }
            val image = picture
            if (image != null) {
                // The picture bleeds beyond the 440-unit calendar viewport.
                Image(remember(image) { image.asImageBitmap() }, null, Modifier.fillMaxSize().graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = 446f / 440f
                    scaleY = scaleX
                }, contentScale = ContentScale.Crop)
            }
            Canvas(Modifier.fillMaxSize()) {
                drawContext.canvas.nativeCanvas.withScale(size.width / 160f, size.height / 160f) {
                    val color = if (image == null) ink else android.graphics.Color.WHITE
                    drawLabel(weekday, 12.8f, 101f, 14f, color, paint)
                    withScale(1.085f, 1f) {
                        drawLabel(day, 10.9f, 144.5f, 52f, color, paint, face = Typeface.SERIF)
                    }
                }
            }
        } else {
            val owner = LocalLifecycleOwner.current
            // Keep the second hand on the wall-clock boundary. A hidden card
            // neither runs a ticker nor invalidates the other stack layers.
            val tick = produceState(now, interactive, owner, now) {
                value = now
                if (!interactive) return@produceState
                owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (isActive) {
                        value = LocalDateTime.now()
                        delay(1000L - System.currentTimeMillis() % 1000L)
                    }
                }
            }
            val face = remember { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
            Canvas(Modifier.fillMaxSize()) {
                drawContext.canvas.nativeCanvas.withScale(size.width / 160f, size.height / 160f) {
                    drawDial(tick.value, digital, dark, paint)
                    if (digital) {
                        drawDigital(time, stamp, paint, face, ink)
                    } else {
                        drawAnalog(tick.value, day, weekday, dark, paint, face, ink)
                    }
                }
            }
        }
    }
}

private const val BLUE = 0xff3787ff.toInt()

private fun Canvas.drawLabel(
    text: String, x: Float, y: Float, size: Float, color: Int, paint: Paint,
    centered: Boolean = false, face: Typeface = Typeface.DEFAULT,
) {
    paint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
    paint.color = color
    paint.typeface = face
    paint.textSize = size
    drawText(text, x, y, paint)
}

private fun Canvas.drawDial(now: LocalDateTime, digital: Boolean, dark: Boolean, paint: Paint) {
    paint.color = if (dark) 0xff242426.toInt() else android.graphics.Color.WHITE
    drawCircle(80f, 80f, 70f, paint)
    paint.strokeCap = Paint.Cap.ROUND
    val start = if (digital) 13.8f else 14.6f
    val major = if (dark) 0xffbbbbbb.toInt() else 0xff666666.toInt()
    val minor = if (dark) 0xff57575a.toInt() else 0xffd8d8d8.toInt()
    for (index in 0 until 60) {
        val hour = index % 5 == 0
        val length = when {
            digital -> if (index % 15 == 0) 10f else 4.1f
            hour -> 6.5f
            else -> 3.5f
        }
        paint.color = when {
            digital && index <= now.second -> BLUE
            !digital && hour -> major
            else -> minor
        }
        paint.strokeWidth = if (digital) 2.15f else 1.1f
        withRotation(index * 6f, 80f, 80f) {
            drawLine(80f, start, 80f, start + length, paint)
        }
    }
}

private fun Canvas.drawDigital(time: String, date: String, paint: Paint, face: Typeface, ink: Int) {
    paint.typeface = face
    paint.textSize = 36f
    val split = time.indexOf(':')
    val left = time.substring(0, split)
    val right = time.substring(split + 1)
    val middle = 80f + (paint.measureText(left) - paint.measureText(right)) / 2f
    drawLabel(left, middle - 7f - paint.measureText(left), 88f, 36f, ink, paint, face = face)
    drawLabel(right, middle + 7f, 88f, 36f, ink, paint, face = face)
    paint.color = BLUE
    drawCircle(middle, 67.5f, 3f, paint)
    drawCircle(middle, 82.5f, 3f, paint)
    drawLabel(date, 80f, 107f, 11.5f, 0xff999999.toInt(), paint, centered = true, face = face)
}

private fun Canvas.drawAnalog(
    now: LocalDateTime, day: String, weekday: String, dark: Boolean, paint: Paint, face: Typeface, ink: Int,
) {
    for (number in 1..12) {
        val angle = number * Math.PI / 6.0
        val x = 80f + 51.4f * kotlin.math.sin(angle).toFloat()
        val y = 85f - 51.4f * kotlin.math.cos(angle).toFloat()
        drawLabel(number.toString(), x, y, 14f, ink, paint, true, face)
    }
    paint.color = if (dark) 0xff343438.toInt() else 0xfff6f6f6.toInt()
    drawCircle(80f, 106.5f, 16f, paint)
    drawLabel(day, 80f, 104f, 12f, BLUE, paint, true, face)
    drawLabel(weekday, 80f, 116f, 7f, 0xff888888.toInt(), paint, true, face)
    paint.strokeWidth = .35f
    paint.color = 0x33999999
    drawLine(69f, 106.5f, 91f, 106.5f, paint)
    val minutes = now.minute + now.second / 60f
    paint.color = ink
    paint.strokeWidth = 3.2f
    withRotation((now.hour % 12) * 30f + minutes * .5f, 80f, 80f) { drawLine(80f, 80f, 80f, 43f, paint) }
    paint.strokeWidth = 2.5f
    withRotation(minutes * 6f, 80f, 80f) { drawLine(80f, 80f, 80f, 15.5f, paint) }
    drawCircle(80f, 80f, 3.6f, paint)
    paint.color = BLUE
    withRotation(now.second * 6f, 80f, 80f) {
        paint.strokeWidth = 1.4f
        drawLine(80f, 14.5f, 80f, 99f, paint)
        paint.strokeWidth = 2.7f
        drawLine(80f, 92f, 80f, 98.5f, paint)
    }
    drawCircle(80f, 80f, 2.7f, paint)
    paint.color = android.graphics.Color.WHITE
    drawCircle(80f, 80f, 1.35f, paint)
}
