package com.miui.home.widget

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.graphics.Bitmap
import android.os.Process
import android.os.UserManager
import com.miui.home.home
import com.miui.home.model.Item
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.parsedIntent
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.zip.ZipFile

/** The provider owns the selection under this exact ID, including the
 * Assistant origin when a widget was moved between hosts.
 */
internal val Item.mamlLocalId: String
    get() {
        val origin = attributes["originWidgetId"]?.toIntOrNull() ?: -1
        return if (origin > 0) "$origin,$widgetId" else widgetId.toString()
    }

internal fun Item.mamlConfig(context: Context): File =
    File(context.createDeviceProtectedStorageContext().filesDir, "maml/config/config_$widgetId")

internal val Item.themeProduct get() = attributes["product_id"]?.takeIf(productId::matches)

/** The stock launcher stores a download URL in the intent and the installed archive by product/version. */
internal fun Item.installedTheme(context: Context, intent: Intent): File? {
    val own = context.createDeviceProtectedStorageContext().filesDir.canonicalFile
    // Stock rows keep their original factory URL after an update. The installed
    // version owns both the active resource tree and the sibling font directory.
    val store = context.home.themeStore
    fun File.authorized() = isFile && store.authorized(this, intent)
    val product = themeProduct
    if (product != null) {
        store.cached(this, intent, product).takeIf { it.authorized() }?.let { return it }
        installedVersion(context, intent, own, product)?.takeIf { it.authorized() }?.let { return it }
        cachedTheme(context, intent)?.takeIf { it.authorized() }?.let { return it }
    }
    val uri = intent.getStringExtra("mamlUri")?.let(Uri::parse)
    if (uri?.scheme == "file" || uri?.scheme == null) {
        val file = uri?.path?.let { File(it).canonicalFile }
        val roots = listOf("/system/media/theme/default/maml/", "/product/media/theme/default/maml/",
            "$own/open_maml/", "$own/maml/res/")
        if (file != null && roots.any { file.path.startsWith(it) } && file.authorized()) return file
    }
    return null
}

internal fun Item.installedVersion(context: Context, intent: Intent, own: File, product: String): File? {
    val users = context.getSystemService(UserManager::class.java)
    val user = users?.getUserForSerialNumber(profile) ?: Process.myUserHandle()
    val uid = if (user == Process.myUserHandle()) Process.myUid() else {
        val pkg = themePackage() ?: return null
        context.getSystemService(LauncherApps::class.java)?.getApplicationInfo(pkg, 0, user)?.uid ?: return null
    }
    val root = File(own, "maml/res/${uid / 100000}/$product").canonicalFile
    if (!root.path.startsWith("$own/maml/res/")) return null
    val version = intent.getIntExtra("mamlVer", 0)
    fun archive(v: Int) = File(root, "$v/$product.zip").canonicalFile.takeIf {
        it.path.startsWith("$root/") && it.isFile
    }
    if (version > 0) archive(version)?.let { return it }
    return root.list().orEmpty().mapNotNull { it.toIntOrNull() }.filter { it >= version }
        .sortedDescending().firstNotNullOfOrNull(::archive)
}

// Full-grid tablets use fewer cells than the resource's authored phone size.
// Several resource sizes share a footprint. Keep the native lookup order.
internal data class MamlSize(val x: Int, val y: Int) {
    val name get() = "widget_${x}x$y"

    val tabletSpan: MamlSize get() = tabletMap[this] ?: MamlSize(
        when {
            x > 3 && y == 1 -> 2
            x > 3 -> 4
            x == 3 -> 2
            else -> x
        },
        minOf(y, 2),
    )

    fun resolve(entries: List<String>, tablet: Boolean): String? {
        if (name in entries) return name
        if (tablet) {
            for ((resource, display) in tabletMap) {
                if (display == this && resource.name in entries) return resource.name
            }
        }
        return entries.firstOrNull(widgetFile::matches)
    }

    companion object {
        private val widgetFile = Regex("widget_([1-9][0-9]?)x([1-9][0-9]?)")
        private val tabletMap = linkedMapOf(
            MamlSize(2, 2) to MamlSize(1, 1),
            MamlSize(4, 2) to MamlSize(2, 1),
            MamlSize(4, 4) to MamlSize(2, 2),
            MamlSize(1, 2) to MamlSize(1, 2),
            MamlSize(2, 1) to MamlSize(2, 1),
            MamlSize(2, 3) to MamlSize(1, 2),
            MamlSize(8, 4) to MamlSize(4, 2),
        )
    }
}

internal fun Item.mamlSize(intent: Intent): MamlSize {
    fun axis(name: String, fallback: Int) = intent.getIntExtra("mamlConfigSpan$name", 0).takeIf { it > 0 }
        ?: attributes["widgetConfigSpan$name"]?.toIntOrNull()?.takeIf { it > 0 } ?: fallback
    return MamlSize(axis("X", spanX), axis("Y", spanY))
}

internal fun ZipFile.widgetEntry(context: Context, requested: MamlSize): java.util.zip.ZipEntry? {
    getEntry(requested.name)?.let { return it }
    val names = entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
    return requested.resolve(names, context.isLauncherTablet())?.let(::getEntry)
}

/** MamlView consumes the inner ZIP, not the outer Theme Market package. */
internal fun Item.mamlResource(context: Context): File? {
    gadget?.clockSize?.let { return gadgetClockFile(context, it) }
    val intent = parsedIntent() ?: return null
    val file = installedTheme(context, intent) ?: return null
    ZipFile(file).use { archive ->
        if (archive.getEntry("manifest.xml") != null) return file
        val entry = archive.widgetEntry(context, mamlSize(intent)) ?: return null
        val name = entry.name
        if (entry.size !in 1L..32L * 1024 * 1024) return null
        val extracted = File(File(file.parentFile, file.nameWithoutExtension), name)
        if (extracted.isFile && extracted.length() == entry.size &&
            extracted.canonicalPath.startsWith(file.parentFile!!.canonicalPath + "/")) return extracted
        val cache = File(context.createDeviceProtectedStorageContext().cacheDir,
            "maml_widgets/$profile-${file.path.hashCode()}-${file.lastModified()}-${entry.crc}")
        val target = File(cache, name)
        if (!cache.isDirectory && !cache.mkdirs() && !cache.isDirectory) return null
        if (target.length() == entry.size) return target
        var total = entry.size
        for (font in archive.entries()) {
            if (!themeFont.matches(font.name) || font.size !in 1L..16L * 1024 * 1024) continue
            total += font.size
            if (total > MAX_THEME_BYTES) break
            archive.extract(font, File(cache, font.name))
        }
        return target.takeIf { archive.extract(entry, it) }
    }
}

private val themeFont = Regex("etc/[a-zA-Z0-9_ .-]+[.](ttf|otf|ttc)", RegexOption.IGNORE_CASE)

private fun ZipFile.extract(entry: java.util.zip.ZipEntry, target: File): Boolean {
    if (target.isFile && target.length() == entry.size) return true
    val directory = target.parentFile ?: return false
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return false
    val temp = File.createTempFile("widget-", ".tmp", directory)
    try {
        getInputStream(entry).use { copyThemeArchive(it, temp) }
        return temp.length() == entry.size && (temp.renameTo(target) || target.length() == entry.size)
    } finally {
        temp.delete()
    }
}

private val productId = Regex("[a-zA-Z0-9_-]{1,128}")

/** The picker can supply a preview and a free Theme Market URL before the resource is cached. */
internal fun marketThemeUrl(value: String?): URL? {
    val url = value?.let { runCatching { URI(it).toURL() }.getOrNull() } ?: return null
    if (url.protocol != "https" || url.userInfo != null || url.port !in listOf(-1, 443)) return null
    val domain = url.host.lowercase()
    return url.takeIf { (domain == "market.xiaomi.com" || domain.endsWith(".market.xiaomi.com")) &&
        it.path.startsWith("/download/ThemeMarket/") }
}

internal fun Item.fetchTheme(context: Context, intent: Intent): File? {
    if (intent.getLongExtra("mamlPriceCent", 0L) > 0L) return null
    if (!intent.getBooleanExtra("open_home.fetchTheme", false)) return null
    val initial = marketThemeUrl(intent.getStringExtra("mamlUri")) ?: return null
    val file = cachedTheme(context, intent) ?: return null
    synchronized(themeTransfer) {
        if (file.isFile) return file
        val directory = file.parentFile ?: return null
        if (!directory.isDirectory && !directory.mkdirs()) return null
        val draft = File.createTempFile("theme-", ".part", directory)
        try {
            var address = initial
            repeat(4) {
                val connection = address.openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 6_000
                    connection.readTimeout = 10_000
                    connection.instanceFollowRedirects = false
                    when (connection.responseCode) {
                        in 300..399 -> {
                            val location = connection.getHeaderField("Location") ?: return null
                            address = marketThemeUrl(address.toURI().resolve(location).toString()) ?: return null
                        }
                        200 -> {
                            if (connection.contentLengthLong > MAX_THEME_BYTES) return null
                            connection.inputStream.use { copyThemeArchive(it, draft) }
                            val x = intent.getIntExtra("mamlConfigSpanX", spanX)
                            val y = intent.getIntExtra("mamlConfigSpanY", spanY)
                            ZipFile(draft).use { archive ->
                                if (archive.getEntry("widget_${x}x$y") == null && archive.getEntry("manifest.xml") == null) return null
                            }
                            return file.takeIf { draft.renameTo(file) || file.isFile }
                        }
                        else -> return null
                    }
                } finally {
                    connection.disconnect()
                }
            }
        } finally {
            draft.delete()
        }
    }
    return null
}

private val themeTransfer = Any()
private const val MAX_THEME_BYTES = 64 * 1024 * 1024

private fun Item.cachedTheme(context: Context, intent: Intent): File? {
    val product = attributes["product_id"]?.takeIf { productId.matches(it) } ?: return null
    val version = intent.getIntExtra("mamlVer", 0)
    return File(context.createDeviceProtectedStorageContext().cacheDir, "widget_themes/$profile-$product-$version.mtz")
}

internal fun copyThemeArchive(input: InputStream, output: File) {
    output.outputStream().buffered().use { stream ->
        val buffer = ByteArray(8192)
        var bytes = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            bytes += count
            require(bytes <= MAX_THEME_BYTES)
            stream.write(buffer, 0, count)
        }
    }
}

/** ContentProviderBinder can read the public daily artwork and consent state of the Calendar widget. */
internal class CalendarArtwork(private val context: Context) {
    private var granted = false
    private var date = -1L
    private var image: Map<String, Any> = emptyMap()
    private var lastRevision = -1

    fun dailyPicture(revision: Int): Bitmap? {
        val now = System.currentTimeMillis()
        if (lastRevision != revision) {
            image = emptyMap()
            lastRevision = revision
        }
        query(CONSENT, now, ThemeScene::decode)
        return query(PICTURE, now, ThemeScene::decode)["picture_data"] as? Bitmap
    }

    fun query(uri: String, epoch: Long, decode: (ByteArray) -> Bitmap?): Map<String, Any> {
        return when (uri) {
            CONSENT -> {
                val value = runCatching {
                    context.contentResolver.query(Uri.parse(CONSENT), arrayOf("is_agree_with_cta"), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                }.getOrNull()
                granted = value == "true" || value == "1"
                if (!granted) image = emptyMap()
                mapOf("is_agree_with_cta" to granted.toString())
            }
            PICTURE -> {
                if (!granted) return emptyMap()
                val day = java.time.Instant.ofEpochMilli(epoch).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
                if (date == day && image.isNotEmpty()) return image
                val columns = arrayOf("picture_data", "picture_id")
                image = runCatching {
                    context.contentResolver.query(Uri.parse(PICTURE), columns, null, null, null)?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        val bytes = cursor.getBlob(cursor.getColumnIndexOrThrow("picture_data")) ?: return@use null
                        val bitmap = decode(bytes) ?: return@use null
                        val id = cursor.getLong(cursor.getColumnIndexOrThrow("picture_id"))
                        mapOf("picture_data" to bitmap, "picture_id" to id)
                    }
                }.getOrNull().orEmpty()
                date = day
                image
            }
            else -> emptyMap()
        }
    }

    companion object {
        private const val CONSENT = "content://com.miui.calendar/ctaPermission"
        private const val PICTURE = "content://com.miui.calendar/picture"
        val notifications = listOf(Uri.parse(CONSENT), Uri.parse(PICTURE))
    }
}

/** Read the same scoped activity summaries used by the built-in clock. */
internal class ActivitySummary(private val context: Context) {
    private val snapshots = mutableMapOf<String, List<Map<String, String>>>()
    private var minute = -1L

    fun query(uri: String, time: Long): List<Map<String, String>> {
        val columns = when (uri) {
            STEPS -> arrayOf("steps", "goal", "distance", "energy", "strength_duration")
            GOALS -> arrayOf("goal_type", "goal_target")
            STAND -> arrayOf("finished", "goal")
            else -> return emptyList()
        }
        if (time / 60_000L != minute) {
            minute = time / 60_000L
            snapshots.clear()
        }
        return snapshots.getOrPut(uri) {
            runCatching {
                context.contentResolver.query(Uri.parse(uri), columns, null, null, null)?.use { cursor ->
                    buildList {
                        while (size < 16 && cursor.moveToNext()) {
                            add(buildMap {
                                for (column in columns) {
                                    val position = cursor.getColumnIndex(column)
                                    if (position >= 0 && !cursor.isNull(position)) put(column, cursor.getString(position))
                                }
                            })
                        }
                    }
                }
            }.getOrNull().orEmpty()
        }
    }

    companion object {
        const val STEPS = "content://com.mi.health.provider.main/activity/steps/brief"
        const val STAND = "content://com.mi.health.provider.main/widget/stand/simple"
        private const val GOALS = "content://com.mi.health.provider.main/activity/steps/goals"
    }
}
