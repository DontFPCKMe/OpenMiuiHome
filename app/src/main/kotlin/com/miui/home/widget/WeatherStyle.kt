package com.miui.home.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.Color
import java.io.File
import java.time.LocalTime
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

data class Sky(val stops: List<Pair<Float, Color>>, val cloud: Bitmap?, val icon: Bitmap?,
    val rise: Long, val set: Long)

internal object WeatherStyle {
    private val file = File("/system/media/theme/default/maml/maml_weather_2x2_new.mtz")
    private val layers = listOf("top", "mid1", "mid2", "mid3", "bottom")
    private const val DAY = 86_400_000L
    private val colors = Regex("""name="((?:clear|cloudy|gradient)_\w+_(?:colors|poses)_(?:new|day|night))_\w+"[^>]*values="([^"]+)"""")

    private fun daylight(context: Context, cityId: String?): Pair<Long, Long> {
        val uri = Uri.parse("content://weather/hourlyData/4/${Uri.encode(cityId.orEmpty())}")
        val hours = runCatching {
            context.contentResolver.query(uri, arrayOf("sunrise", "sunset"), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val rise = c.getLong(c.getColumnIndexOrThrow("sunrise"))
                val set = c.getLong(c.getColumnIndexOrThrow("sunset"))
                if (rise in 1 until set && set < DAY) rise to set else null
            }
        }.getOrNull()
        return hours ?: (21_600_000L to 64_800_000L)
    }

    // The ROM theme indexes its clear and cloudy gradients by solar phase.
    private fun phase(rise: Long, set: Long): Int {
        val now = LocalTime.now().toNanoOfDay() / 1_000_000
        val dayPart = (set - rise) / 12f
        val nightPart = (DAY - (set - rise)) / 12f
        if (now < rise) {
            val before = (rise - now) / nightPart
            return if (before <= 3) 4 - kotlin.math.ceil(before).toInt() else 0
        }
        if (now >= set) {
            val after = (now - set) / nightPart
            return when {
                after < 1 -> 12 + (3 * after).toInt()
                after < 2 -> 15
                else -> 0
            }
        }
        return when (((now - rise) / dayPart).toInt()) {
            0 -> 4
            1 -> 5
            2, 3 -> 6
            4, 5 -> 7
            6, 7 -> 8
            8, 9 -> 9
            10 -> 10
            else -> 11
        }
    }

    private fun background(id: Int) = when (id) {
        2 -> 4
        3 -> 5
        in 4..12 -> 6
        in 13..17 -> 7
        20, 21 -> 8
        18, 19 -> 9
        23, 24 -> 10
        22, 25 -> 11
        else -> id
    }

    private fun icon(id: Int) = when (id) {
        5, 6, 9 -> 4
        8 -> 11
        13, 15 -> 15
        16 -> 13
        14, 17 -> 17
        19, 20, 21 -> 18
        23 -> 20
        else -> id
    }

    private var cached: Pair<Pair<Int, Int>, Sky>? = null

    @Synchronized
    fun load(context: Context, id: Int, cityId: String? = null): Sky? {
        if (!file.canRead() || id !in 0..25) return null
        val (rise, set) = daylight(context, cityId)
        val phase = phase(rise, set)
        val key = id to phase
        cached?.takeIf { it.first == key && it.second.rise == rise && it.second.set == set }?.let { return it.second }
        val group = background(id)
        val prefix = when (group) { 0 -> "clear"; 1 -> "cloudy"; else -> "gradient" }
        val suffix = when {
            group < 2 -> "new"
            phase < 5 -> "night"
            else -> "day"
        }
        val index = if (group < 2) phase else group
        val cloud = when (id) {
            0 -> if (phase in 6..11) 1 else 2
            in 1..3 -> 3
            in 4..12 -> 4
            in 13..17 -> 5
            else -> 6
        }
        val iconId = icon(id)
        val light = if (iconId in 0..1 && phase < 3) "night" else "day"
        val cloudPath = "assets/cloud/cloud$cloud.png"
        val iconPath = "assets/weather1/weather_$iconId/$light.png"
        val palette = mutableMapOf<String, String>()
        var texture: Bitmap? = null
        var symbol: Bitmap? = null
        ZipFile(file).use { theme ->
            val widget = theme.getEntry("widget_2x2") ?: return null
            ZipInputStream(theme.getInputStream(widget).buffered()).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    when (entry.name) {
                        "manifest.xml" -> {
                            val text = archive.readNBytes(512 * 1024).decodeToString()
                            for (match in colors.findAll(text)) {
                                val name = match.groupValues[1]
                                if (!name.startsWith(prefix) || !name.endsWith(suffix)) continue
                                val value = match.groupValues[2].split(',').getOrNull(index)
                                if (value != null) palette[name] = value.trim().trim('\'')
                            }
                        }
                        cloudPath -> texture = BitmapFactory.decodeStream(archive)
                        iconPath -> symbol = BitmapFactory.decodeStream(archive)
                    }
                    if (texture != null && symbol != null && palette.isNotEmpty()) break
                }
            }
        }
        val stops = layers.mapIndexedNotNull { i, layer ->
            val color = palette["${prefix}_${layer}_colors_$suffix"] ?: return@mapIndexedNotNull null
            val offset = palette["${prefix}_${layer}_poses_$suffix"]?.toFloatOrNull() ?: i * .25f
            offset to Color(android.graphics.Color.parseColor(color))
        }
        return Sky(stops, texture, symbol, rise, set).also { cached = key to it }
    }
}
