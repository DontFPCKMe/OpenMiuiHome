package com.miui.home.launcher

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.Settings
import com.miui.home.home
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONObject

internal const val SEARCH_PROVIDER_DATA = "key_search_bar_data_from_provider_new"
internal const val SEARCH_ENGINE_RESOURCE = "key_home_screen_search_bar_engine_chain_resource"
private const val CLOUD_DATA = "key_search_bar_data_from_cloud"
private const val INITIATED = "key_home_screen_search_bar_show_initiate"
private const val SHOW_ASSISTANT = "key_home_screen_search_bar_show_xiaoai_icon"
private const val BUCKET = "key_search_bar_test_hash"

internal val Context.launcherPreferences: SharedPreferences
    get() = createDeviceProtectedStorageContext().getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)

internal fun Context.searchResources(): File {
    val storage = createDeviceProtectedStorageContext()
    val directory = File(storage.dataDir, "SearchBarResource")
    val previous = File(storage.filesDir, directory.name)
    if (previous.isDirectory) {
        directory.mkdirs()
        for (item in previous.listFiles().orEmpty()) {
            if (!item.isFile) continue
            val target = File(directory, item.name)
            if (!target.exists()) item.renameTo(target)
        }
        previous.delete()
    }
    return directory
}

internal data class SearchBarStyle(
    val showAssistant: Boolean = false,
    val background: Int? = null,
    val border: Int? = null,
    val borderWidth: Int = 0,
    val leftIcon: String = "",
    val colorAssistant: Boolean = false,
)

internal fun Context.searchBarStyles() = callbackFlow {
    val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    for (key in listOf(SEARCH_ENGINE_RESOURCE, INITIATED, SHOW_ASSISTANT)) {
        contentResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
    }
    val cloud = Uri.parse("content://com.android.settings.cloud.CloudSettings/cloud_all_data/notify")
    runCatching { contentResolver.registerContentObserver(cloud, false, observer) }
        .onFailure { android.util.Log.d("HomeSearch", "Cloud settings unavailable") }
    trySend(Unit)
    awaitClose { contentResolver.unregisterContentObserver(observer) }
}.conflate().map { runCatching { readSearchStyle() }.getOrDefault(SearchBarStyle()) }.flowOn(Dispatchers.IO)

private fun Context.readSearchStyle(): SearchBarStyle {
    val show = Settings.System.getInt(contentResolver, SHOW_ASSISTANT, 1) == 1 && runCatching {
        packageManager.getApplicationInfo("com.miui.voiceassist", 0).enabled
    }.getOrDefault(false)
    val default = SearchBarStyle(showAssistant = show)
    if (Settings.System.getInt(contentResolver, INITIATED, 0) == 1) return default
    val prefs = launcherPreferences
    // Early builds stored provider updates in the workspace's cloud preference.
    val provider = prefs.getString(SEARCH_PROVIDER_DATA, null) ?: home.state.value?.preferences?.get(CLOUD_DATA)
    val style = searchStyle(provider, cloudSearchData(prefs), System.currentTimeMillis()) {
        searchBucket(prefs)
    } ?: return default
    val chain = if (style.optBoolean("engineChainChange")) {
        Settings.System.getString(contentResolver, SEARCH_ENGINE_RESOURCE)
    } else null
    return SearchBarStyle(
        showAssistant = show,
        background = style.hexColor("backgroundColor"),
        border = style.hexColor("backgroundBorderColor"),
        borderWidth = style.optInt("backgroundBorderWidth").coerceAtLeast(0),
        leftIcon = chain?.takeIf { it.isNotEmpty() } ?: style.optString("leftIcon"),
        colorAssistant = !style.isNull("rightIcon") && style.optString("rightIcon").isNotEmpty(),
    )
}

private fun JSONObject.hexColor(name: String): Int? {
    val digits = optString(name).removePrefix("#")
    if (digits.length != 6 && digits.length != 8) return null
    return runCatching { Color.parseColor("#$digits") }.getOrNull()
}

private fun Context.cloudSearchData(prefs: SharedPreferences): String? {
    val value = runCatching {
        val type = Class.forName("android.provider.MiuiSettings\$SettingsCloudData")
        val string = String::class.java
        type.getMethod("getCloudDataString", ContentResolver::class.java, string, string, string)
            .invoke(null, contentResolver, "home_search", "testData", "") as? String
    }.getOrNull()
    val cached = prefs.getString(CLOUD_DATA, null)
    if (value.isNullOrBlank()) return cached
    if (cached != value) prefs.edit().putString(CLOUD_DATA, value).apply()
    return value
}

private fun Context.searchBucket(prefs: SharedPreferences): Int {
    prefs.all[BUCKET]?.toString()?.toIntOrNull()?.takeIf { it in 0..999 }?.let { return it }
    val id = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
    if (id.isNullOrEmpty()) return 0
    // SearchBarStyleData uses the first eight hex digits as an unsigned number.
    val digest = MessageDigest.getInstance("MD5").digest(id.toByteArray())
    val bucket = ((ByteBuffer.wrap(digest).int.toLong() and 0xffffffffL) % 1000).toInt()
    prefs.edit().putInt(BUCKET, bucket).apply()
    return bucket
}

private fun searchStyle(provider: String?, cloud: String?, now: Long, bucket: () -> Int): JSONObject? {
    fun parse(raw: String?) = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
    val local = parse(provider)
    val remote = parse(cloud)
    if (local != null && (remote == null || remote.optLong("updateTime") <= local.optLong("updateTime"))) {
        if (now !in local.optLong("startTime")..local.optLong("endTime")) return null
        return local.optJSONObject("style")
    }
    val items = remote?.optJSONArray("uiTestList") ?: return null
    val value = bucket()
    for (index in 0 until items.length()) {
        val item = items.optJSONObject(index) ?: continue
        val start = item.optInt("testHashStart")
        val end = item.optInt("testHashEnd")
        if (start > 0 && value in start until end) return item
    }
    return null
}

internal fun Context.searchIcon(location: String): Bitmap? = runCatching {
    val uri = Uri.parse(location)
    val source = when (uri.scheme) {
        "https" -> {
            val connection = URL(location).openConnection().apply {
                connectTimeout = 3_000
                readTimeout = 3_000
            }
            val data = connection.getInputStream().use { it.readNBytes(1_048_577) }
            if (data.size > 1_048_576) return null
            ImageDecoder.createSource(ByteBuffer.wrap(data))
        }
        "searchBarResource", "file", null -> {
            val directory = searchResources().canonicalFile
            val file = if (uri.scheme == "searchBarResource") File(directory, uri.host ?: return null)
                else File(uri.path ?: return null)
            if (file.canonicalFile.parentFile != directory || !file.isFile) return null
            ImageDecoder.createSource(file)
        }
        else -> return null
    }
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val side = maxOf(info.size.width, info.size.height)
        if (side > 256) decoder.setTargetSampleSize((side + 255) / 256)
    }
}.getOrNull()
