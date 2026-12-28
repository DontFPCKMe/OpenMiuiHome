package com.miui.home.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.icu.util.ChineseCalendar
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.RoundedRectangle
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.home
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.stateIn
import com.miui.home.ui.LocalHomeInk
import java.io.File
import java.time.ZoneId
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.zip.ZipInputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.compose.ui.platform.LocalConfiguration
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text

data class Weather(
    val city: String,
    val temperature: String,
    val description: String,
    val high: String,
    val low: String,
    val air: String,
    val sky: Sky?,
    val type: Int,
    val airIndex: String,
    val humidity: String,
    val feelsLike: String,
    val ultraviolet: String,
    val wind: String,
    val locationId: String,
    val wireless: Boolean,
    val mobile: Boolean,
)

private fun readWeather(context: Context, cityId: String?): Weather? {
    val uris = if (cityId.isNullOrBlank()) listOf("weatherData/4/", "weatherData/1/", "realtimeLocalWeatherData", "weather")
        else listOf("weatherData/4/${Uri.encode(cityId)}", "weatherData/4/")
    for (path in uris) {
        val data = runCatching {
            context.contentResolver.query(Uri.parse("content://weather/$path"), null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                fun field(name: String): String {
                    val i = c.getColumnIndex(name)
                    return if (i < 0 || c.isNull(i)) "" else c.getString(i).trim()
                }
                fun degree(name: String) = Regex("-?\\d+").find(field(name))?.value.orEmpty()
                val temperature = degree("temperature")
                if (temperature.isEmpty()) return@use null
                val network = context.getSystemService(android.net.ConnectivityManager::class.java)
                val connection = runCatching { network?.getNetworkCapabilities(network.activeNetwork) }.getOrNull()
                Weather(field("city_name"), temperature, field("description"),
                    degree("tmphighs"), degree("tmplows"), field("aqilevel").toIntOrNull()?.let { index ->
                        val levels = context.resources.getStringArray(R.array.air_quality)
                        levels[when {
                            index <= 50 -> 0
                            index <= 100 -> 1
                            index <= 150 -> 2
                            index <= 200 -> 3
                            index <= 300 -> 4
                            else -> 5
                        }]
                    }.orEmpty(), runCatching { WeatherStyle.load(context, field("weather_type").toInt(), cityId) }.getOrNull(),
                    field("weather_type").toIntOrNull() ?: 0, degree("aqilevel"), degree("humidity"),
                    degree("feel_temperature"), degree("ultraviolet"), field("wind"), field("city_id"),
                    connection?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true,
                    connection?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true)
            }
        }.getOrNull()
        if (data != null) return data
    }
    return null
}

@Composable
fun currentWeather(cityId: String? = null): Weather? {
    val context = LocalContext.current
    val refresh = observeWidgetData(remember { listOf(Uri.parse("content://weather")) })
    val locales = LocalConfiguration.current.locales
    val weather by produceState<Weather?>(null, context, refresh, cityId, locales) {
        if (refresh > 0) delay(240)
        while (true) {
            value = withContext(Dispatchers.IO) { readWeather(context, cityId) } ?: value
            delay(5 * 60_000L)
        }
    }
    return weather
}

// The workspace, calendar icons, and page previews share a single registration.
internal fun HomeApplication.minuteUpdates() = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(LocalDateTime.now())
        }
    }
    registerReceiver(receiver, IntentFilter().apply {
        addAction(Intent.ACTION_TIME_TICK)
        addAction(Intent.ACTION_TIME_CHANGED)
        addAction(Intent.ACTION_DATE_CHANGED)
        addAction(Intent.ACTION_TIMEZONE_CHANGED)
    })
    trySend(LocalDateTime.now())
    awaitClose { unregisterReceiver(receiver) }
}.stateIn(scope, SharingStarted.WhileSubscribed(), LocalDateTime.now())

@Composable
fun currentTime(): LocalDateTime {
    val time by LocalContext.current.home.clock.collectAsStateWithLifecycle()
    return time
}

private fun lunarDate(context: Context): String {
    val lunar = ChineseCalendar()
    val locale = context.resources.configuration.locales[0]
    if (locale.language != "zh") {
        return android.icu.text.DateFormat.getInstanceForSkeleton(lunar, "MMMMd", locale).format(lunar.time)
    }
    val day = lunar.get(ChineseCalendar.DAY_OF_MONTH)
    val month = context.getString(R.string.lunar_months)[lunar.get(ChineseCalendar.MONTH)]
    val prefix = context.getString(R.string.lunar_prefix)
    val digits = context.getString(R.string.lunar_days)
    val lunarDay = when (day) {
        20 -> "${digits[1]}${digits[9]}"
        30 -> "${digits[2]}${digits[9]}"
        else -> "${prefix[(day - 1) / 10]}${digits[(day - 1) % 10]}"
    }
    val leap = if (lunar.get(ChineseCalendar.IS_LEAP_MONTH) > 0) context.getString(R.string.lunar_leap) else ""
    return "$leap$month${context.getString(R.string.month)}$lunarDay"
}

private fun weatherSymbol(id: Int, daylight: Boolean, dark: Boolean): Bitmap? {
    val theme = File("/system/media/theme/default/maml/maml_clock_4x2_v3.mtz")
    if (!theme.canRead()) return null
    val mapped = when (id) {
        in 4..6 -> 9
        8 -> 11
        13 -> 15
        14 -> 17
        in 18..20 -> 21
        25 -> 12
        else -> id.coerceIn(0, 25)
    }
    val time = if (daylight) "day" else "night"
    val suffix = if (dark) "_dark" else ""
    val name = "assets/weather/$time/weather_$mapped$suffix.png"
    ZipFile(theme).use { archive ->
        val widget = archive.getEntry("widget_4x2") ?: return null
        ZipInputStream(archive.getInputStream(widget).buffered()).use { file ->
            while (true) {
                val entry = file.nextEntry ?: break
                if (entry.name == name) return BitmapFactory.decodeStream(file)
            }
        }
    }
    return null
}

private fun Modifier.clockTarget(packageName: String, open: ((String) -> Unit)?): Modifier =
    if (open == null) this else clickable(interactionSource = null, indication = null) { open(packageName) }

private fun headlinePackage(id: Int) = when (id) {
    in 300..305 -> "com.android.deskclock"
    in 400..409 -> "com.miui.weather2"
    in 500..509 -> "com.mi.health"
    else -> "com.android.calendar"
}

@Composable
private fun healthProgress(kind: Int, now: LocalDateTime): String {
    val context = LocalContext.current
    val standing = kind == 504
    val uri = if (standing) ActivitySummary.STAND else ActivitySummary.STEPS
    val progress by produceState<Pair<String, String>?>(null, kind, now) {
        val field = if (standing) "finished" else "steps"
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.query(Uri.parse(uri), arrayOf(field, "goal"), null, null, null)?.use { data ->
                    if (data.moveToFirst()) data.getString(0) to data.getString(1) else null
                }
            }.getOrNull()
        }
    }
    return stringResource(if (standing) R.string.clock_standing else R.string.clock_steps,
        progress?.first ?: "--", progress?.second ?: "--")
}

@Composable
private fun lineValue(id: Int, now: LocalDateTime, weather: Weather?, use24Hour: Boolean): String {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    fun formatted(pattern: String) = now.format(DateTimeFormatter.ofPattern(pattern, locale))
    return when (id) {
        100 -> formatted(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMEd"))
        101 -> lunarDate(context)
        201, 203 -> formatted(android.text.format.DateFormat.getBestDateTimePattern(locale, "Md"))
        202, 210 -> formatted("EEEE")
        204 -> formatted("E d")
        205 -> formatted("d")
        206 -> formatted("MMM")
        300, 301 -> formatted(if (use24Hour) "HH:mm" else "h:mm")
        302, 304 -> formatted(if (use24Hour) "HH" else "hh")
        303, 305 -> formatted("mm")
        400 -> if (weather == null) stringResource(R.string.weather_temperature, "--")
            else stringResource(R.string.weather_current, weather.temperature, weather.description)
        401 -> stringResource(R.string.weather_aqi, weather?.airIndex?.ifBlank { null } ?: "--")
        404 -> {
            val sky = weather?.sky
            val millis = now.toLocalTime().toNanoOfDay() / 1_000_000L
            val sunset = sky != null && millis in sky.rise until sky.set
            val next = if (sunset) sky.set else sky?.rise
            val time = next?.let { LocalTime.ofNanoOfDay(it * 1_000_000L).format(DateTimeFormatter.ofPattern("HH:mm")) }
            stringResource(if (sunset) R.string.clock_sunset else R.string.clock_sunrise, time ?: "--:--")
        }
        405 -> stringResource(R.string.clock_uv, weather?.ultraviolet?.ifBlank { null } ?: "--")
        406 -> stringResource(R.string.clock_feels_like, weather?.feelsLike?.ifBlank { null } ?: "--")
        407 -> weather?.wind?.ifBlank { null } ?: "--"
        408 -> stringResource(R.string.clock_humidity, weather?.humidity?.ifBlank { null } ?: "--")
        500, 504 -> healthProgress(id, now)
        else -> {
            val date = formatted(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMEd"))
            if (locale.language == "zh") stringResource(R.string.clock_calendar, date, lunarDate(context)) else date
        }
    }
}

@Composable
private fun DualClock(now: LocalDateTime, style: ClockStyle, family: FontFamily, scale: Float) {
    val zone = ZoneId.systemDefault()
    val other = style.secondZone ?: return
    val locale = LocalConfiguration.current.locales[0]
    val ink = LocalHomeInk.current
    val local = now.atZone(zone)
    val timeFormat = DateTimeFormatter.ofPattern(if (style.use24Hour) "HH:mm" else "h:mm", locale)
    val dateFormat = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMEd"), locale)
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        for (place in listOf(zone, other)) {
            val instant = local.withZoneSameInstant(place)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(instant.format(dateFormat), color = ink, fontSize = (14 * scale).sp, maxLines = 1)
                Text(instant.format(timeFormat), color = ink, fontSize = (58 * scale).sp,
                    fontFamily = family, fontWeight = FontWeight(style.weight), maxLines = 1)
                Text(place.getDisplayName(TextStyle.FULL, locale), color = ink, fontSize = (14 * scale).sp, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun SimpleClock(now: LocalDateTime, weather: Weather?, modifier: Modifier, open: (String) -> Unit) {
    val ink = LocalHomeInk.current
    val density = LocalDensity.current
    val unit = com.miui.home.ui.launcherDensity().density
    fun font(size: Float) = with(density) { (size * unit).toSp() }
    val date = lineValue(100, now, weather, false)
    val use24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val clock = lineValue(300, now, weather, use24Hour)
    Row(modifier, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Column {
            Text(clock, Modifier.clockTarget("com.android.deskclock", open), color = ink,
                fontSize = font(46f), lineHeight = font(53f), maxLines = 1)
            Text(date, Modifier.clockTarget("com.android.calendar", open), color = ink,
                fontSize = font(15f), lineHeight = font(20f), maxLines = 1)
        }
        if (weather != null) Column(Modifier.clockTarget("com.miui.weather2", open),
            horizontalAlignment = Alignment.End) {
            val sky = weather.sky
            val millis = now.toLocalTime().toNanoOfDay() / 1_000_000L
            val daylight = sky == null || millis in sky.rise..sky.set
            val side = with(density) { (34f * unit).toDp() }
            Box(Modifier.size(side, with(density) { (48f * unit).toDp() }), contentAlignment = Alignment.Center) {
                if (daylight && weather.type == 0) {
                    Canvas(Modifier.size(side)) { drawCircle(Color(0xFFFFC532)) }
                } else WeatherGlyph(weather.type, side)
            }
            Text(stringResource(R.string.simple_temperature, weather.description, weather.temperature),
                fontSize = font(15f), lineHeight = font(20f), color = ink, maxLines = 1)
        }
    }
}

@Composable
fun ClassicClock(
    now: LocalDateTime, weather: Weather?, modifier: Modifier = Modifier,
    open: ((String) -> Unit)? = null, compact: Boolean = false,
) {
    val ink = LocalHomeInk.current
    val style = clockStyle()
    val clockFont = remember(style.typeface) { style.typeface?.let { FontFamily(it) } ?: FontFamily.SansSerif }
    val locale = LocalConfiguration.current.locales[0]
    val format = if (style.use24Hour) "HH:mm" else "h:mm"
    val clock = now.format(DateTimeFormatter.ofPattern(format, locale))
    val component = style.headline
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val scale = minOf(maxWidth.value / 330f, maxHeight.value / 152f) * if (compact) .915f else 1f
        if (style.secondZone != null) {
            DualClock(now, style, clockFont, scale)
            return@BoxWithConstraints
        }
        if (style.lines.isNotEmpty()) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                style.lines.forEachIndexed { index, id ->
                    val line = if (id == 0) listOf(300, 100, 400)[index] else id
                    Text(lineValue(line, now, weather, style.use24Hour), color = ink, fontFamily = clockFont,
                        fontWeight = FontWeight(style.weight), fontSize = (44 * scale).sp, lineHeight = (49 * scale).sp,
                        maxLines = 1, modifier = Modifier.clockTarget(headlinePackage(line), open))
                }
            }
            return@BoxWithConstraints
        }
        Column(Modifier.offset(y = if (compact) 3.dp else (-8).dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Row(Modifier.offset(y = if (compact) (-1).dp else (-2).dp), verticalAlignment = Alignment.CenterVertically) {
                val label = (19.5f * scale).sp
                Text(lineValue(component, now, weather, style.use24Hour), color = ink, fontSize = label,
                    maxLines = 1, modifier = Modifier.clockTarget(headlinePackage(component), open))
                if (weather != null && component in setOf(0, 11, 100, 101, 103)) {
                    Row(Modifier.clockTarget("com.miui.weather2", open), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.clock_separator), color = ink, fontSize = label)
                        val sky = weather.sky
                        val millis = now.toLocalTime().toNanoOfDay() / 1_000_000L
                        val daylight = sky == null || millis in sky.rise..sky.set
                        val symbol by produceState<Bitmap?>(null, weather.type, daylight, ink) {
                            value = withContext(Dispatchers.IO) {
                                runCatching { weatherSymbol(weather.type, daylight, ink == Color.Black) }.getOrNull()
                            }
                        }
                        val icon = symbol
                        val side = (20 * scale).dp
                        if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(side))
                        else WeatherGlyph(weather.type, side, ink = ink)
                        Text(stringResource(R.string.weather_temperature, weather.temperature), color = ink, fontSize = label)
                    }
                }
            }
            Text(clock, color = ink, fontFamily = clockFont, fontWeight = FontWeight(style.weight),
                fontSize = (101 * scale).sp, lineHeight = (114 * scale).sp, maxLines = 1)
        }
    }
}

@Composable
private fun WeatherGlyph(type: Int, side: Dp, modifier: Modifier = Modifier, ink: Color? = null) {
    Canvas(modifier.size(side)) {
        val w = size.width
        val cloudy = type != 0
        val center = if (cloudy) Offset(w * .65f, w * .36f) else this.center
        val sun = ink ?: Color(0xFFFFC532)
        val cloud = ink ?: Color(0xFFF2F6FF)
        if (type !in 3..12 && type != 25) {
            drawCircle(sun, .2f * w, center)
            repeat(8) {
                rotate(45f * it, center) {
                    drawLine(sun, center + Offset(0f, -.29f * w), center + Offset(0f, -.37f * w),
                        .053f * w, StrokeCap.Round)
                }
            }
        }
        if (cloudy) {
            drawCircle(cloud, .24f * w, Offset(w * .43f, w * .53f))
            drawCircle(cloud, .17f * w, Offset(w * .19f, w * .66f))
            drawCircle(cloud, .17f * w, Offset(w * .62f, w * .66f))
            drawRect(cloud, Offset(w * .19f, w * .5f), Size(w * .43f, w * .33f))
        }
    }
}

@Composable
fun WeatherCard(weather: Weather?, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val side = minOf(maxHeight, maxWidth)
        val density = LocalDensity.current
        fun font(ratio: Float) = with(density) { (side * ratio).toSp() }
        val style = weather?.sky
        val sky = remember(style) {
            if (style != null && style.stops.size >= 2) Brush.verticalGradient(*style.stops.toTypedArray())
            else Brush.verticalGradient(listOf(Color(0xFF4770C5), Color(0xFF86BAFF), Color(0xFFCADCEF)))
        }
        Box(Modifier.fillMaxSize().clip(RoundedRectangle(side * .16f)).background(sky)) {
            if (style?.cloud != null) Image(style.cloud.asImageBitmap(), null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop, alpha = .58f)
        }
        Box(Modifier.fillMaxSize().padding(side * .095f)) {
            Column(Modifier.fillMaxSize()) {
                Text(weather?.city?.ifEmpty { null } ?: stringResource(R.string.weather),
                    fontSize = font(.091f), color = Color.White, maxLines = 1)
                Text(stringResource(R.string.weather_temperature, weather?.temperature ?: "--"), fontSize = font(.275f),
                    lineHeight = font(.30f), color = Color.White, maxLines = 1)
                Spacer(Modifier.weight(1f))
                if (weather != null) {
                    Text(stringResource(R.string.weather_summary, weather.description, weather.air).trim(),
                        fontSize = font(.087f), color = Color.White, maxLines = 1)
                    if (weather.high.isNotBlank() && weather.low.isNotBlank()) {
                        Text(stringResource(R.string.weather_range, weather.high, weather.low), fontSize = font(.085f), color = Color.White)
                    }
                }
            }
            if (style?.icon != null) {
                Image(style.icon.asImageBitmap(), null, Modifier.align(Alignment.TopEnd).size(side * .15f))
            } else WeatherGlyph(weather?.type ?: -1, side * .14f, modifier = Modifier.align(Alignment.TopEnd))
        }
    }
}
