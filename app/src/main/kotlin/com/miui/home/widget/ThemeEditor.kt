package com.miui.home.widget

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.miui.home.home
import com.miui.home.launcher.Launcher
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.parsedIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

/** Personal Assistant edits the per-instance configuration, not the theme archive. */
internal class ThemeEditor(private val launcher: Launcher) {
    private val app = launcher.home
    private var preparing = false
    private var active: Edit? = null

    private class Edit(
        val item: Item,
        val archive: Uri,
        val config: Uri,
        val file: File,
        val previous: Map<String, String>,
        val intent: Intent,
    )

    fun open(item: Item, fallback: () -> Unit) {
        if (preparing || active != null) return
        if (openCustom(item)) return
        if (launcher.checkSelfPermission("$PACKAGE.permission.ACCESS_ACTIVITY") != PackageManager.PERMISSION_GRANTED) {
            fallback()
            return
        }
        preparing = true
        launcher.lifecycleScope.launch {
            try {
                val edit = withContext(Dispatchers.IO) {
                    runCatching { prepare(item) }.onFailure { Log.w(TAG, "Cannot prepare widget editor", it) }.getOrNull()
                }
                if (!launcher.hasWindowFocus()) return@launch
                if (edit != null) {
                    val opened = runCatching {
                        launcher.grantUriPermission(PACKAGE, edit.archive, READ)
                        launcher.grantUriPermission(PACKAGE, edit.config, READ or WRITE)
                        launcher.startActivity(edit.intent)
                        true
                    }.onFailure { Log.d(TAG, "Using local widget editor: ${it.javaClass.simpleName}") }.getOrDefault(false)
                    if (opened) {
                        active = edit
                        return@launch
                    }
                    revoke(edit)
                }
                fallback()
            } finally {
                preparing = false
            }
        }
    }

    private fun openCustom(item: Item): Boolean {
        val source = item.parsedIntent() ?: return false
        val base = source.getStringExtra("mamlCustomEditUri")?.takeIf { it.length > 1 } ?: return false
        val type = source.getStringExtra("mamlType") ?: "${item.spanX}x${item.spanY}"
        val uri = Uri.parse(base + item.mamlLocalId).buildUpon()
            .appendQueryParameter("from", "home")
            .appendQueryParameter("type", type)
            .appendQueryParameter("launcherLocalId", item.mamlLocalId)
            .apply {
                source.getStringExtra("pickerID")?.let { appendQueryParameter("implUniqueCode", it) }
                if (launcher.assistant.overlap || app.resources.configuration.smallestScreenWidthDp >= 600) {
                    appendQueryParameter("miuiWidgetId", item.widgetId.toString())
                }
            }.build()
        val intent = Intent(Intent.ACTION_EDIT, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("appWidgetId", item.widgetId).putExtra("picker_tip_source", 12)
        val target = app.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            ?: return false
        if (target.packageName != PACKAGE && target.packageName != item.themePackage()) return false
        return launcher.open(intent.setClassName(target.packageName, target.name))
    }

    private fun prepare(item: Item): Edit? {
        if (item.type != ItemType.MAML || item.widgetId <= 0) return null
        val source = item.parsedIntent() ?: return null
        val product = item.attributes["product_id"]?.takeIf { PRODUCT.matches(it) } ?: return null
        val theme = item.installedTheme(app, source) ?: return null
        val requested = item.mamlSize(source)
        val resource = java.util.zip.ZipFile(theme).use { it.widgetEntry(app, requested)?.name } ?: requested.name
        val version = source.getIntExtra("mamlVer", 0)
        val directory = File(app.cacheDir, "widget_edit/res/${item.profile}/$product/$version")
        directory.mkdirs()
        val archive = File(directory, "$product.zip")
        if (!archive.isFile || archive.length() != theme.length() || archive.lastModified() < theme.lastModified()) {
            val copy = File.createTempFile("edit", ".tmp", directory)
            try {
                theme.inputStream().use { copyThemeArchive(it, copy) }
                check(copy.renameTo(archive))
            } finally {
                copy.delete()
            }
        }
        val name = "config_${item.widgetId}"
        val file = File(app.filesDir, "widget_edit/config/$name")
        val original = item.mamlConfig(app)
        if (!file.isFile || original.lastModified() > file.lastModified()) {
            file.parentFile?.mkdirs()
            if (original.isFile && original.length() in 1L..MAX_CONFIG) original.copyTo(file, overwrite = true)
            else file.createNewFile()
        }
        val authority = "${app.packageName}.fileprovider"
        val resources = FileProvider.getUriForFile(app, authority, archive)
        val config = FileProvider.getUriForFile(app, authority, file)
        fun encoded(uri: Uri) = Base64.encodeToString(uri.toString().toByteArray(), Base64.NO_WRAP)
        val url = Uri.Builder().scheme("pa").authority(PACKAGE).appendPath("editmaml")
            .appendQueryParameter("id", product)
            .appendQueryParameter("type", resource.removePrefix("widget_"))
            .appendQueryParameter("resourcePath", encoded(resources))
            .appendQueryParameter("configPath", encoded(config))
            .appendQueryParameter("from", "home")
            .appendQueryParameter("reEdit", "true")
            .appendQueryParameter("launcherLocalId", item.mamlLocalId)
            .apply {
                source.getStringExtra("pickerID")?.let { appendQueryParameter("implUniqueCode", it) }
                if (launcher.assistant.overlap || app.resources.configuration.smallestScreenWidthDp >= 600) {
                    appendQueryParameter("miuiWidgetId", item.widgetId.toString())
                }
            }
            .build()
        val intent = Intent(Intent.ACTION_EDIT, url).setPackage(PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("appWidgetId", item.widgetId).putExtra("picker_tip_source", 12)
        return Edit(item, resources, config, file, read(file), intent)
    }

    fun onResume() {
        val edit = active ?: return
        active = null
        revoke(edit)
        app.scope.launch {
            runCatching {
                val values = read(edit.file)
                val original = edit.item.mamlConfig(app)
                if (edit.file.length() in 1..MAX_CONFIG && edit.file.lastModified() > original.lastModified()) {
                    original.writeConfig(edit.file.readBytes())
                }
                if (values == edit.previous) return@runCatching
                app.change { state ->
                    state.updateLayouts { _, space ->
                        val items = space.items.map { item ->
                            if (item.type != ItemType.MAML || item.widgetId != edit.item.widgetId ||
                                item.profile != edit.item.profile || item.attributes["product_id"] != edit.item.attributes["product_id"]
                            ) return@map item
                            val source = item.parsedIntent() ?: return@map item
                            for (name in edit.previous.keys - values.keys) source.removeExtra("open_home.config.$name")
                            for ((name, value) in values) source.putExtra("open_home.config.$name", value)
                            item.copy(intent = source.toUri(Intent.URI_INTENT_SCHEME))
                        }
                        space.copy(items = items)
                    }
                }
            }.onFailure { Log.w(TAG, "Cannot load edited widget", it) }
        }
    }

    private fun revoke(edit: Edit) {
        launcher.revokeUriPermission(PACKAGE, edit.archive, READ)
        launcher.revokeUriPermission(PACKAGE, edit.config, READ or WRITE)
    }

    private fun read(file: File): Map<String, String> {
        require(file.length() <= MAX_CONFIG)
        return ThemeScene.readConfiguration(file.readBytes())
    }

    private companion object {
        const val TAG = "HomeWidgets"
        const val PACKAGE = "com.miui.personalassistant"
        const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
        const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val MAX_CONFIG = 256L * 1024
        val PRODUCT = Regex("[a-zA-Z0-9_-]{1,128}")
    }
}

internal fun File.writeConfig(bytes: ByteArray) {
    val writer = AtomicFile(this)
    val output = writer.startWrite()
    try {
        output.write(bytes)
        writer.finishWrite(output)
    } catch (error: Throwable) {
        writer.failWrite(output)
        throw error
    }
}

/** Keep the editable controls in the same per-instance OneConfig file as
 * Personal Assistant. Gallery keeps its photo selection in its own provider.
 */
internal fun Item.saveThemeChoices(context: android.content.Context, choices: Map<String, String>) {
    if (choices.isEmpty() || widgetId <= 0) return
    val file = mamlConfig(context)
    val previous = if (file.isFile && file.length() in 1..262144) file.readText().trim() else ""
    if (previous.isNotEmpty() && !previous.startsWith("{")) return
    val root = if (previous.isEmpty()) JSONObject() else JSONObject(previous)
    val dropdown = root.optJSONObject("dropDownSaveConfig") ?: JSONObject()
    for ((key, value) in choices) dropdown.put(key, value)
    root.put("dropDownSaveConfig", dropdown)
    file.writeConfig(root.toString().toByteArray())
}
