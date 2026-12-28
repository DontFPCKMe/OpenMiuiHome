package com.miui.home.widget

import android.content.Context
import android.database.ContentObserver
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.miui.home.model.Item
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val TEMPLATE = "constant_template_editor_info"
private const val DUAL = "auto_dual_clock"
private const val RESIDENT = "resident_timezone"
private val themeFonts = ThemeFonts(File("/system/media/theme/default/maml/maml_clock_4x2_v3.mtz"))

private fun Context.secondClockZone(): ZoneId? = runCatching {
    if (Settings.System.getInt(contentResolver, DUAL, 0) != 1) return@runCatching null
    ZoneId.of(Settings.System.getString(contentResolver, RESIDENT)).takeUnless { it == ZoneId.systemDefault() }
}.getOrNull()

internal fun Item.gadgetClockFile(context: Context, size: String): File? {
    val root = "/system/media/theme/.data/content"
    if (size in setOf("2x4", "3x4") && context.secondClockZone() != null) {
        val dual = File(root, "dual_clock_$size/dual_clock.mrc")
        if (dual.isFile) return dual
    }
    val system = File(root, "clock_$size/clock.mrc")
    val theme = File("/data/system/theme/clock_$size")
    val prefs = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
    val key = "clock_gadget_res_pin_$id"
    val stamp = Settings.System.getLong(context.contentResolver, "clock_changed_time_$size", 0L)
    val pinned = runCatching { JSONObject(prefs.getString(key, null) ?: return@runCatching null) }.getOrNull()
    if (pinned != null && pinned.optLong("themeTime", -1L) == stamp) {
        val path = pinned.optString("resPath")
        if (path == system.path && system.isFile) return system
        if (path == theme.path && theme.isFile) return theme
    }
    val selected = theme.takeIf { it.isFile } ?: system.takeIf { it.isFile } ?: return null
    val pin = JSONObject().put("themeTime", stamp).put("resPath", selected.path)
    prefs.edit().putString(key, pin.toString()).apply()
    return selected
}

@Composable
internal fun gadgetClockRevision(size: String): Int {
    val revision = observeWidgetData(remember(size) {
        listOf(DUAL, RESIDENT, "clock_changed_time_$size", Settings.System.TIME_12_24).map(Settings.System::getUriFor)
    })
    return 31 * revision + ZoneId.systemDefault().hashCode()
}

internal data class ClockStyle(
    val typeface: Typeface? = null,
    val weight: Int = 420,
    val headline: Int = 103,
    val lines: List<Int> = emptyList(),
    val secondZone: ZoneId? = null,
    val use24Hour: Boolean = false,
) {
    companion object {
        fun read(context: Context): ClockStyle {
            val resolver = context.contentResolver
            val info = runCatching {
                JSONObject(Settings.Secure.getString(resolver, TEMPLATE).orEmpty())
                    .getJSONObject("lockscreenInfo").getJSONObject("clockInfo")
            }.getOrNull() ?: JSONObject()
            val second = context.secondClockZone()
            val template = info.optString("templateId")
            val classic = second == null && template == "classic"
            val plus = template == "classic_plus" || template == "all_in_one" && info.optInt("style") in 1..3
            val style = when {
                second != null -> 21
                classic -> info.optInt("style")
                plus -> info.optInt("fontStyle")
                else -> 21
            }
            val path = if (classic) {
                when (style) {
                    24 -> "/product/fonts/MiSansRoundedSC.ttf"
                    25 -> "/product/fonts/BeihaibeiSC-Regular.ttf"
                    26 -> "/product/fonts/MiSerifSCVF.ttf"
                    else -> "/system/fonts/MiSansVF.ttf"
                }
            } else {
                when (style) {
                    22 -> "etc/MiSansRoundedFVF.ttf"
                    23 -> "etc/MiSerifFVF.ttf"
                    24 -> "etc/MiSansSquareFVF.ttf"
                    25 -> "etc/MiHausVF.ttf"
                    else -> "etc/MiSansRCF.ttf"
                }
            }
            val weight = when {
                second != null -> 380
                classic -> when (style) {
                    22 -> 280
                    23 -> 500
                    24 -> 430
                    else -> 400
                }
                plus -> info.optInt("clockWeight").takeIf { it > 0 }?.coerceIn(150, 700) ?: 420
                else -> 420
            }
            val lines = if (classic) (2..4).map { info.optInt("classicLine$it") } else emptyList()
            return ClockStyle(themeFonts.resolve(path, weight), weight, info.optInt("classicLine1", 103),
                lines, second, DateFormat.is24HourFormat(context))
        }
    }
}

@Composable
internal fun observeWidgetData(uris: List<Uri>): Int {
    val resolver = LocalContext.current.contentResolver
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(resolver, uris) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        val registered = uris.map { uri ->
            runCatching { resolver.registerContentObserver(uri, true, observer) }.isSuccess
        }.any { it }
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    return revision
}

@Composable
internal fun clockStyle(): ClockStyle {
    val context = LocalContext.current
    val revision = observeWidgetData(remember {
        listOf(Settings.Secure.getUriFor(TEMPLATE), Settings.System.getUriFor(DUAL),
            Settings.System.getUriFor(RESIDENT), Settings.System.getUriFor(Settings.System.TIME_12_24))
    })
    val zone = ZoneId.systemDefault()
    val style by produceState(ClockStyle(), context, revision, zone) {
        value = withContext(Dispatchers.IO) { ClockStyle.read(context) }
    }
    return style
}
