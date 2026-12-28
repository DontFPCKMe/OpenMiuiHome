package com.miui.home.launcher

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.util.AtomicFile
import com.miui.home.model.AppKey
import com.miui.home.model.ShortcutVisibility
import com.miui.home.model.withHiddenIcons
import com.miui.home.provider.HomeProvider
import java.io.File

@android.annotation.SuppressLint("ProviderReadPermissionOnly")
class HideAppProvider : HomeProvider() {
    private fun key(pkg: String?, activity: String?, serial: String?): String? {
        if (pkg.isNullOrEmpty() || activity.isNullOrEmpty()) return null
        val component = ComponentName.createRelative(pkg, activity)
        return AppKey(component, serial?.toLongOrNull() ?: return null).key
    }

    private fun hidden(id: String, hide: Boolean): Boolean {
        var changed = false
        app.change { state ->
            changed = (id in state.hidden) != hide
            if (!changed) state else {
                val entries = if (hide) state.hidden + id else state.hidden - id
                state.withHiddenIcons(entries, app.catalog.value)
            }
        }
        return changed
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (!trustedCaller() || values == null) return null
        val id = key(values.getAsString("packageName"), values.getAsString("activityName"),
            values.getAsString("serialNumber")) ?: return null
        hidden(id, true)
        return uri
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        if (!trustedCaller() || selectionArgs?.size != 3) return 0
        val id = key(selectionArgs[0], selectionArgs[1], selectionArgs[2]) ?: return 0
        return if (hidden(id, false)) 1 else 0
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!trustedCaller()) return null
        val result = Bundle()
        when (method) {
            "isShowShortcutManager" -> {
                val state = app.load()
                val managed = state.hidden.isNotEmpty() ||
                    ShortcutVisibility.managedApps(app.catalog.value, state, app.apps).isNotEmpty()
                result.putBoolean("isShowShortcutManager", managed)
            }
            "isSupportHideAppFromOtherApp" -> result.putBoolean("isSupportHideAppFromOtherApp", true)
            "getMiuiHideAppList" -> {
                result.putString("result", ShortcutVisibility.encode(app.load().hidden))
            }
            else -> {
                val pkg = extras?.getString("packageName")
                val activity = extras?.getString("activityName")
                val serial = extras?.getString("serialNumber")
                val id = key(pkg, activity, serial)
                val text = when {
                    pkg.isNullOrEmpty() -> "noPackageName"
                    activity.isNullOrEmpty() -> "noActivityName"
                    id == null -> "noSerialNumber"
                    method == "isAppHidded" -> (id in app.load().hidden).toString()
                    method == "hideApp" -> { hidden(id, true); "1" }
                    method == "restoreHiddenApp" -> if (hidden(id, false)) "1" else "0"
                    else -> return null
                }
                result.putString("result", text)
            }
        }
        return result
    }
}

class LauncherDownloadStateProvider : HomeProvider() {
    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (callingPackage != "com.xiaomi.market" || values == null || uri.lastPathSegment != "downloadInfos") return null
        val pkg = values.getAsString("package_name") ?: return null
        val status = values.getAsString("status") ?: return null
        if (values.getAsString("server").isNullOrEmpty()) return null
        val updates = progressUpdates(pkg, values.getAsString("progress") ?: status)
        if (updates.isEmpty()) return null
        app.updateProgress(updates, values.getAsString("server"))
        return uri
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        if (callingPackage != "com.xiaomi.market") return 0
        val pkg = selectionArgs?.firstOrNull() ?: return 0
        app.updateProgress(mapOf(pkg to -100), callingPackage)
        return 1
    }
}

class SearchBarStyleDataProvider : HomeProvider() {
    private val directory by lazy { app.searchResources().apply { mkdirs() } }

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!trustedCaller()) return null
        val key = extras?.getString("key")
        val file = key?.takeIf { it.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")) }?.let { File(directory, it) }
        val output = Bundle()
        when (method) {
            "cacheList" -> {
                output.putStringArray("cacheList", directory.listFiles().orEmpty().filter { it.isFile }.map { it.name }.toTypedArray())
                return output
            }
            "update" -> {
                val data = extras?.getString("data") ?: return null
                if (!app.launcherPreferences.edit().putString(SEARCH_PROVIDER_DATA, data).commit()) return null
            }
            "addResource" -> {
                val bytes = extras?.getByteArray("data") ?: return null
                if (file == null || bytes.isEmpty()) return null
                if (file.isFile) return output
                val target = AtomicFile(file)
                val stream = target.startWrite()
                try {
                    stream.write(bytes)
                    target.finishWrite(stream)
                } catch (error: Exception) {
                    target.failWrite(stream)
                    throw error
                }
            }
            "delete_cache" -> file?.delete()
            "clear_cache" -> directory.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            else -> return null
        }
        val identity = Binder.clearCallingIdentity()
        try {
            app.contentResolver.notifyChange(Settings.System.getUriFor(SEARCH_ENGINE_RESOURCE), null)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        return output
    }
}

class WallpaperPaletteProvider : HomeProvider() {
    private fun palette(): IntArray {
        val colors = WallpaperManager.getInstance(app).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        return listOfNotNull(colors?.primaryColor, colors?.secondaryColor, colors?.tertiaryColor)
            .map { it.toArgb() }.toIntArray()
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = query(uri, projection, null, null)

    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?): Cursor? {
        cancellationSignal?.throwIfCanceled()
        val which = queryArgs?.getInt("which", WallpaperManager.FLAG_SYSTEM) ?: WallpaperManager.FLAG_SYSTEM
        val value = app.wallpaperPalette.query(which, queryArgs?.getString("rect")) ?: return null
        cancellationSignal?.throwIfCanceled()
        return MatrixCursor(arrayOf("result"), 1).apply { addRow(arrayOf(value)) }
    }

    override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply {
        putIntArray("colors", palette())
    }
}
