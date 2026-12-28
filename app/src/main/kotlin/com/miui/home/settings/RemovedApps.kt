package com.miui.home.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Xml
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleStartEffect
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.home
import com.miui.home.ui.Illustration
import com.miui.home.ui.PreferencesGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.xmlpull.v1.XmlPullParser
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

private val configUri = Uri.parse("content://com.miui.core.autoinstall.config")
private val statusUri = Uri.parse("content://com.miui.core.restore.app.status")
private val coreApps = setOf(
    "com.xiaomi.scanner", "com.miui.weather2", "com.miui.notes", "com.miui.compass",
    "com.miui.calculator", "com.xiaomi.midrop", "com.android.soundrecorder",
    "com.miui.screenrecorder", "com.miui.gallery", "com.android.deskclock",
    "com.xiaomi.calendar", "com.android.providers.downloads.ui",
)

private data class RestorableApp(val name: String, val title: String, val icon: Bitmap?, val path: String?)

private fun Context.startRestore(app: RestorableApp? = null): Boolean = runCatching {
    val request = Intent("miui.autoinstall.config.ACTION_SINGLE_RESTORE").setPackage("com.miui.core")
    if (app != null) {
        request.putExtra("extra_package_name", app.name)
        app.path?.let { request.putExtra("apk_path", it) }
    }
    startService(request) != null
}.getOrDefault(false)

private fun removablePaths(): Map<String, String> {
    val names = "removable_apk_list"
    val paths = "removable_apk_path_list"
    val arrays = mutableMapOf<String, MutableList<String>>()
    runCatching {
        val read = Class.forName("miui.util.FeatureParser").getMethod("getStringArray", String::class.java)
        for (key in listOf(names, paths)) {
            val values = read.invoke(null, key) as? Array<*> ?: continue
            arrays[key] = values.filterIsInstance<String>().toMutableList()
        }
    }.onFailure { arrays.clear() }
    if (arrays[names].isNullOrEmpty() || arrays[names]?.size != arrays[paths]?.size) {
        arrays.clear()
        runCatching {
            // Product images can store two adjacent string-array elements without a root.
            val xml = File("/product/etc/removable_apk_info.xml").readText().substringAfter("?>")
            val parser = Xml.newPullParser()
            parser.setInput("<resources>$xml</resources>".reader())
            var group: MutableList<String>? = null
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                when (parser.name) {
                    "string-array" -> group = arrays.getOrPut(parser.getAttributeValue(null, "name")) { mutableListOf() }
                    "item" -> group?.add(parser.nextText().trim())
                }
            }
        }.onFailure { arrays.clear() }
    }
    if (arrays[names]?.size != arrays[paths]?.size) return emptyMap()
    return arrays[names].orEmpty().zip(arrays[paths].orEmpty()).toMap()
}

private fun Context.restorableApps(): List<RestorableApp> {
    val (owner, config, listed) = contentResolver.query(configUri, null, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return emptyList()
        fun read(column: String) = cursor.getString(cursor.getColumnIndexOrThrow(column)).orEmpty()
        Triple(read("packageName"), read("configName"), read("installList").split(',').filter(String::isNotBlank))
    } ?: return emptyList()
    val resources = packageManager.getResourcesForApplication(owner)
    val paths = removablePaths()
    val local = coreApps.filter { paths.isEmpty() || it in paths }
    val candidates = (local + listed).distinct().filter { name ->
        try {
            val app = packageManager.getApplicationInfo(name, PackageManager.GET_META_DATA)
            app.metaData?.getBoolean("miui_app_stub") == true
        } catch (_: PackageManager.NameNotFoundException) {
            true
        }
    }
    if (candidates.isEmpty()) return emptyList()
    val entries = mutableMapOf<String, RestorableApp>()
    val visited = mutableSetOf<Int>()
    fun parse(id: Int) {
        if (id == 0 || !visited.add(id)) return
        resources.getXml(id).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG) continue
                fun index(key: String) = (0 until xml.attributeCount).firstOrNull { xml.getAttributeName(it) == key }
                fun resource(key: String) = index(key)?.let { xml.getAttributeResourceValue(it, 0) } ?: 0
                if (xml.name == "include") parse(resource("install"))
                if (xml.name != "autoinstall") continue
                val name = index("packageName")?.let { xml.getAttributeValue(it) } ?: continue
                if (name !in candidates) continue
                val title = resource("title").takeIf { it != 0 }?.let(resources::getString) ?: continue
                val icon = runCatching { resources.getDrawable(resource("icon"), null).toBitmap(128, 128) }.getOrNull()
                val path = paths[name]?.takeIf { name in local && !it.startsWith("/data/miui/app") }
                entries[name] = RestorableApp(name, title, icon, path)
            }
        }
    }
    parse(resources.getIdentifier(config, "xml", owner))
    return candidates.mapNotNull(entries::get)
}

private fun Context.restoreStatus(): Map<String, Int> = buildMap {
    contentResolver.query(statusUri, null, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use
        val data = cursor.getString(cursor.getColumnIndexOrThrow("appInfo")) ?: return@use
        val status = JSONArray(data)
        for (index in 0 until status.length()) {
            val app = status.optJSONObject(index) ?: continue
            put(app.getString("packageName"), app.optInt("status", -1))
        }
    }
}

@Composable
fun RemovedApps() {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var generation by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<RestorableApp>?>(null) }
    var statuses by remember { mutableStateOf(emptyMap<String, Int>()) }
    LifecycleStartEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        val observing = runCatching { resolver.registerContentObserver(statusUri, false, observer) }.isSuccess
        context.startRestore()
        generation++
        onStopOrDispose { if (observing) resolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(generation) {
        apps = withContext(Dispatchers.IO) { runCatching { context.restorableApps() }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(generation, revision) {
        statuses = withContext(Dispatchers.IO) { runCatching { context.restoreStatus() }.getOrDefault(emptyMap()) }
    }
    val available = apps ?: return
    val colors = MiuixTheme.colorScheme
    PreferencesGroup {
        if (available.isEmpty()) {
            val empty = stringResource(R.string.no_removed_apps)
            Box(Modifier.fillMaxWidth().height(464.dp).padding(top = 16.dp).semantics {
                contentDescription = empty
            }, contentAlignment = Alignment.Center) {
                Illustration("ic_empty.svg", Modifier.size(270.dp), width = 840) {
                    Text(empty, color = colors.onSurfaceVariantActions)
                }
            }
        }
        for (app in available) {
            val status = statuses[app.name]
            val action = when (status) {
                1 -> R.string.installing
                2 -> R.string.open_app
                else -> R.string.install
            }
            BasicComponent(title = app.title, startAction = {
                app.icon?.let {
                    Image(it.asImageBitmap(), null, Modifier.padding(end = 12.dp).size(40.dp).clip(RoundedRectangle(10.dp)))
                }
            }, endActions = {
                Text(stringResource(action), color = colors.primary, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedRectangle(24.dp)).background(colors.primary.copy(.1f))
                        .clickable(enabled = status != 1) {
                            when (status) {
                                2 -> runCatching {
                                    context.startActivity(requireNotNull(context.packageManager.getLaunchIntentForPackage(app.name)))
                                }.onFailure { context.home.toast(R.string.not_available) }
                                else -> if (context.startRestore(app)) statuses = statuses + (app.name to 1)
                                    else context.home.toast(R.string.not_available)
                            }
                        }.padding(horizontal = 16.dp, vertical = 7.dp))
            })
        }
    }
}
