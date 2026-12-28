package com.miui.home.model

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.util.Log
import android.util.Xml
import com.miui.home.BuildConfig
import java.io.File
import org.xmlpull.v1.XmlPullParser

/** The two layout sources have different schemas. ROM favorites refer to folder and
 * stack rows by ID, while workspace files nest children and number dock items by rank. */
internal class InitialWorkspace(
    private val context: Context,
    private val catalog: Catalog,
    private val grid: Grid,
) {
    private val packages = context.packageManager
    private val profile = context.getSystemService(UserManager::class.java).getSerialNumberForUser(Process.myUserHandle())
    private val items = catalog.entries.filter { it.user == Process.myUserHandle() && it.key.key !in catalog.suppressed }
    private val providers by lazy {
        AppWidgetManager.getInstance(context).installedProviders.filter { it.profile == Process.myUserHandle() }
            .associateBy { it.provider }
    }
    private val tablet = context.isLauncherTablet()

    fun load(): Workspace? {
        if (BuildConfig.FLAVOR != "system") return null
        return source("demo") { external("com.xiaomi.mihomemanager.layoutprovider", "demo_phone_layout", Grid(4, 6)) }
            ?: source("operator") {
                val key = if (context.packageName == "com.mi.android.globallauncher") "poco_global_layout" else "layout"
                external("com.mi.globallayout.provider", key, grid)
            }
            ?: source("auto install") { automatic() }
            ?: source("factory") { factory() }
    }

    private inline fun source(label: String, read: () -> Workspace?): Workspace? = runCatching(read)
        .onSuccess { if (it != null) Log.i(TAG, "$label layout: ${it.grid}, ${it.items.size} items") }
        .onFailure { Log.w(TAG, "Cannot read $label layout", it) }.getOrNull()

    private fun systemResources(pkg: String): Resources? {
        val factory = pkg == context.packageName
        val flags = if (factory) 0x00200000L else 0L
        val info = packages.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags)).applicationInfo ?: return null
        if (info.flags and ApplicationInfo.FLAG_SYSTEM == 0) return null
        if (!factory) return packages.getResourcesForApplication(info)
        // PackageManager can return this update's resources for the active package.
        // Read the read-only factory APK in a separate asset table.
        val assets = AssetManager::class.java.getConstructor().newInstance()
        val cookie = AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(assets, info.sourceDir)
        if (cookie == 0) {
            assets.close()
            return null
        }
        @Suppress("DEPRECATION")
        return Resources(assets, context.resources.displayMetrics, context.resources.configuration)
    }

    private fun external(authority: String, path: String, spans: Grid): Workspace? {
        val provider = packages.resolveContentProvider(authority, 0) ?: return null
        if (provider.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0) return null
        val args = arrayOf(spans.columns.toString(), spans.rows.toString(), grid.dockCapacity.toString())
        val uri = Uri.Builder().scheme("content").authority(authority).path(path).build()
        context.contentResolver.query(uri, null, null, args, null)?.use { rows ->
            if (!rows.moveToFirst()) return null
            val pkg = rows.getString(rows.getColumnIndexOrThrow("packageName")) ?: return null
            val layout = rows.getString(rows.getColumnIndexOrThrow("layoutName")) ?: return null
            if (pkg.isBlank() || layout.isBlank() || layout.length > 1_048_576) return null
            val res = systemResources(pkg) ?: return null
            try {
                val parser = Parser(res, pkg)
                if (layout.trimStart().startsWith("<")) {
                    val xml = Xml.newPullParser()
                    xml.setInput(layout.reader())
                    parser.document(xml)
                } else {
                    for (name in layout.split(',')) parser.include(name.trim())
                }
                return parser.finish()
            } finally {
                if (pkg == context.packageName) res.assets.close()
            }
        }
        return null
    }

    private fun automatic(): Workspace? {
        val request = Intent("android.autoinstalls.config.action.PLAY_AUTO_INSTALL")
        val app = packages.queryBroadcastReceivers(request, PackageManager.MATCH_SYSTEM_ONLY)
            .firstOrNull()?.activityInfo?.packageName ?: return null
        val base = "default_layout_$grid"
        return inflate(app, listOf("${base}_h${grid.dockCapacity}", base, "default_layout"))
    }

    private fun factory(): Workspace? {
        val names = buildList {
            if (tablet) {
                val shape = if (grid.columns > grid.rows) "6x4" else "4x6"
                add("pad_default_wokspace${shape}_os4")
                add("pad_default_wokspace$shape")
            }
            if (foldableDevice) add("default_fold_workspace")
            if (grid.rows < 6) add("default_low_workspace")
            add("default_workspace")
        }
        val variants = if (Process.myUid() / 100000 == 0) names else
            names.map { "${it}_private_model" } + names
        return inflate(context.packageName, variants)
    }

    private fun inflate(pkg: String, names: List<String>): Workspace? {
        val resources = systemResources(pkg) ?: return null
        try {
            val chosen = names.firstOrNull { resources.getIdentifier(it, "xml", pkg) != 0 } ?: return null
            val parser = Parser(resources, pkg)
            parser.include(chosen)
            return parser.finish()
        } finally {
            if (pkg == context.packageName) resources.assets.close()
        }
    }

    private val brand by lazy { property("ro.product.brand").ifEmpty { Build.BRAND } }
    private val marketName by lazy { property("ro.product.marketname").ifEmpty { Build.MODEL } }
    private val redmiK by lazy { Regex("^Redmi\\s*K[0-9]+", RegexOption.IGNORE_CASE).containsMatchIn(marketName) }

    private fun matches(method: String?, params: String?, expected: String?): Boolean {
        val value = params.orEmpty()
        val result = when (method) {
            "checkDevices" -> value.split(',', '|').any { it.trim().equals(Build.DEVICE, ignoreCase = true) }
            "checkBuildProperty" -> when (value) {
                "BRAND" -> return brand.equals(expected, true)
                "IS_HONGMI" -> brand.equals("Redmi", true) || Build.MODEL.contains("Redmi", true)
                "IS_CM_CUSTOMIZATION" -> runCatching {
                    Class.forName("miui.os.Build").getField(value).getBoolean(null)
                }.getOrDefault(false)
                else -> return false
            }
            "checkInstalled" -> runCatching { packages.getApplicationInfo(value, 0).enabled }.getOrDefault(false)
            "checkHasApp" -> value.split(';').any { name ->
                val component = ComponentName.unflattenFromString(name)
                items.any { it.key.component == component }
            }
            "checkHideApp" -> ComponentName.unflattenFromString(value)?.let { component ->
                items.none { it.key.component == component }
            } == true
            "isRedmiSeries" -> brand.startsWith("Redmi", true)
            "isRedmiKSeries" -> redmiK
            "isXiaomiOrRedmiKSeries" -> brand.startsWith("Xiaomi", true) || brand.startsWith("Mi", true) || redmiK
            "isRedmiButNotHighEndSeries" -> brand.startsWith("Redmi", true) && !redmiK &&
                !Regex("^Redmi\\s*[0-9]+X", RegexOption.IGNORE_CASE).containsMatchIn(marketName)
            "isWestCoast" -> property("ro.boot.product.theme_customize") == "WestCoast-II"
            "checkUltimate" -> redmiK || Regex("\\bMIX\\b", RegexOption.IGNORE_CASE).containsMatchIn(marketName) ||
                Regex("(Xiaomi|Mi)\\s*[0-9]+\\s*((Pro|Explorer|SE|Ultra).*)?", RegexOption.IGNORE_CASE).matches(marketName)
            else -> return false
        }
        return result.toString().equals(expected, ignoreCase = true)
    }

    private fun property(key: String) = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as String
    }.getOrDefault("")

    private inner class Parser(val resources: Resources, val pkg: String) {
        private val output = mutableListOf<Item>()
        private val placed = mutableSetOf<AppKey>()
        private val included = mutableSetOf<Int>()
        private var defaultPage = 1L
        private var serial = 0L
        private var tags = 0

        fun include(name: String, parent: Long? = null) {
            val key = name.substringAfterLast('/')
            val id = resources.getIdentifier(key, "xml", pkg)
            require(id != 0 && included.size < 32 && included.add(id)) { "Invalid workspace include" }
            resources.getXml(id).use { document(it, parent) }
        }

        private fun attributes(xml: XmlPullParser): Map<String, String> = buildMap {
            for (index in 0 until xml.attributeCount) {
                val name = xml.getAttributeName(index)
                val ref = (xml as? XmlResourceParser)?.getAttributeResourceValue(index, 0) ?: 0
                val value = when {
                    ref == 0 -> xml.getAttributeValue(index)
                    name in setOf("layout", "workspace", "folderItems") -> resources.getResourceEntryName(ref)
                    resources.getResourceTypeName(ref) == "string" -> resources.getString(ref)
                    else -> resources.getResourceName(ref)
                }
                if (value != null) put(name, value)
            }
        }

        fun document(xml: XmlPullParser, parent: Long? = null) {
            var event = xml.eventType
            while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) event = xml.next()
            require(event == XmlPullParser.START_TAG && xml.name in setOf("workspace", "favorites", "folder"))
            parse(xml, emptyMap(), parent, resolve = false)
        }

        private fun parse(xml: XmlPullParser, position: Map<String, String>, parent: Long?, resolve: Boolean) {
            val depth = xml.depth
            require(depth <= 30)
            val start = output.size
            while (true) {
                when (xml.next()) {
                    XmlPullParser.END_DOCUMENT -> return
                    XmlPullParser.END_TAG -> if (xml.depth == depth) return
                    XmlPullParser.START_TAG -> {
                        require(++tags <= 4096)
                        if (xml.depth != depth + 1 || resolve && output.size > start) continue
                        val attr = position + attributes(xml)
                        when (val tag = xml.name) {
                            "default" -> defaultPage = attr["screen"]?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L
                            "include" -> (attr["layout"] ?: attr["workspace"])?.let { include(it, parent) }
                            "command" -> {
                                if (matches(attr["methodName"], attr["methodParams"], attr["methodResult"])) {
                                    parse(xml, position, parent, resolve)
                                }
                            }
                            "resolve" -> parse(xml, attr, parent, resolve = true)
                            else -> {
                                val entry = item(tag, attr, parent) ?: continue
                                output += entry
                                if (entry.isFolder) {
                                    attr["folderItems"]?.let { include(it, entry.id) }
                                    parse(xml, emptyMap(), entry.id, resolve = false)
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun item(tag: String, attr: Map<String, String>, parent: Long?): Item? {
            val id = ++serial
            val pkg = attr["packageName"].orEmpty()
            val cls = attr["className"].orEmpty()
            val container = when {
                parent != null -> parent
                attr["container"] == "hotseat" -> HOTSEAT
                else -> attr["container"]?.toLongOrNull() ?: DESKTOP
            }
            val page = if (container > 0) -1 else (attr["screen"]?.toLongOrNull() ?: 0L).coerceIn(0, 999) + 1
            val x = if (container > 0) output.count { it.cell.container == container } else
                layoutPosition(attr["rank"] ?: attr["x"], grid.columns)
            val y = if (container > 0) x / 3 else layoutPosition(attr["y"], grid.rows)
            val cell = Cell(page, x, y, container)
            val width = (attr["spanX"]?.toIntOrNull() ?: 1).coerceIn(1, grid.columns)
            val height = (attr["spanY"]?.toIntOrNull() ?: 1).coerceIn(1, grid.rows)
            val title = when (val text = attr["title"].orEmpty()) {
                "com.miui.home:string/default_folder_title_tools" -> "com.miui.home:string/new_default_folder_title_tools"
                else -> text
            }
            val component = if (pkg.isBlank() || cls.isBlank()) null else ComponentName.createRelative(pkg, cls)
            val props = buildMap {
                if (pkg.isNotBlank()) put("iconPackage", pkg)
                for (key in listOf("productId", "iconResource", "extendContainer", "sortMode", "isOnlySupportExtend")) {
                    attr[key]?.let { put(if (key == "productId") "product_id" else key, it) }
                }
            }
            val basic = Item(id, title, cell = cell, spanX = width, spanY = height,
                flags = attr["itemFlags"]?.toIntOrNull() ?: 0, attributes = props, profile = profile)
            return when (tag) {
                "appicon", "favorite", "autoinstall" -> {
                    val entry = items.firstOrNull { it.key.component == component }
                        ?: items.firstOrNull { it.packageName == pkg }
                    if (entry == null) {
                        if (tag != "autoinstall" || pkg.isBlank() || items.any { it.packageName == pkg }) return null
                        val pending = Intent.makeMainActivity(component ?: ComponentName(pkg, "invalidClassName"))
                        return basic.copy(title = title.ifBlank { pkg }, type = ItemType.PROGRESS, intent = pending.toUri(0),
                            attributes = props + ("iconType" to "4"))
                    }
                    if (!placed.add(entry.key)) return null
                    entry.item(id).copy(cell = cell, attributes = props)
                }
                "folder" -> basic.copy(type = ItemType.FOLDER)
                "folder_2x2_4", "folder_2x2_9" -> {
                    val type = if (tag.endsWith("_4")) ItemType.LARGE_FOLDER else ItemType.DENSE_FOLDER
                    val side = if (tablet) 1 else 2
                    basic.copy(type = type, spanX = side, spanY = side)
                }
                "extendWidget" -> basic.copy(type = ItemType.STACK, flags = 64)
                "appwidget" -> {
                    if (component == null) return null
                    val provider = providers[component] ?: return null
                    val intent = Intent().putExtra("appPackage", pkg).putExtra("pickerID", attr["pickerId"])
                        .putExtra("status", 1)
                    val name = title.ifBlank { provider.loadLabel(packages).orEmpty() }
                    basic.copy(title = name, type = ItemType.WIDGET, widgetId = -id.toInt() - 1,
                        provider = component.flattenToString(), intent = intent.toUri(0))
                }
                "maml" -> {
                    val uri = Uri.parse(attr["uri"] ?: return null)
                    val file = uri.path?.let { File(it).canonicalFile } ?: return null
                    if (uri.scheme != "file" || !file.isFile || !file.path.startsWith("/system/media/theme/default/maml/") &&
                        !file.path.startsWith("/product/media/theme/default/maml/")) return null
                    val intent = Intent().putExtra("appPackage", pkg).putExtra("pickerID", attr["pickerId"])
                        .putExtra("mamlUri", uri.toString()).putExtra("mamlVer", attr["versionCode"]?.toIntOrNull() ?: 0)
                        .putExtra("mamlConfigSpanX", attr["configSpanX"]?.toIntOrNull() ?: width)
                        .putExtra("mamlConfigSpanY", attr["configSpanY"]?.toIntOrNull() ?: height)
                        .putExtra("status", 1).putExtra("source", 0)
                    val localId = context.applicationInfo.uid % 100000 * 10000 + 1000 + id.toInt()
                    basic.copy(type = ItemType.MAML, widgetId = localId, intent = intent.toUri(0))
                }
                "clock2x4", "clock1x4", "clock3x4", "gadget" -> {
                    val kind = (attr["name"] ?: attr["gadget"] ?: tag).removePrefix("clock")
                    val clock = Gadget.entries.firstOrNull { it.clockSize == kind } ?: return null
                    basic.copy(type = ItemType.GADGET, spanX = minOf(grid.columns, clock.spanX), spanY = clock.spanY,
                        widgetId = clock.id)
                }
                "toggle" -> {
                    val toggle = attr["toggleId"]?.toIntOrNull() ?: return null
                    val intent = Intent("com.miui.action.TOGGLE_SHURTCUT").putExtra("ToggleId", toggle)
                    basic.copy(type = ItemType.SHORTCUT, intent = intent.toUri(0))
                }
                "shortcut" -> {
                    val intent = if (component != null) Intent(attr["action"] ?: Intent.ACTION_MAIN).setComponent(component)
                        else Intent(Intent.ACTION_VIEW, Uri.parse(attr["url"] ?: return null))
                    if (packages.resolveActivity(intent, 0) == null) return null
                    val label = runCatching {
                        val res = packages.getResourcesForApplication(pkg)
                        res.getString(res.getIdentifier(title, "string", pkg))
                    }.getOrDefault(title)
                    basic.copy(title = label, type = ItemType.SHORTCUT, intent = intent.toUri(0))
                }
                else -> null
            }
        }

        fun finish(): Workspace? {
            if (output.none { it.type == ItemType.APP }) return null
            val members = output.mapTo(hashSetOf()) { it.cell.container }
            val stacks = output.mapNotNullTo(hashSetOf()) { it.attributes["extendContainer"]?.toLongOrNull() }
            val ready = output.filterNot { it.isFolder && it.id !in members || it.isStack && it.id !in stacks }
                .decodeStackRows()
            val pages = ready.filter(Item::onDesktop).map(Item::cell).map(Cell::screen)
                .distinct().sorted().ifEmpty { listOf(1L) }
            val result = ready.toMutableList()
            for (entry in catalog.entries.sortedBy { it.launcherOrder }) {
                if (entry.key.key in catalog.suppressed || !placed.add(entry.key)) continue
                result += entry.item(++serial).copy(cell = Cell(pages.last(), -1, -1))
            }
            var layout = Workspace(grid, pages, result, defaultPage.takeIf { it in pages } ?: pages.first())
            for (stack in output.filter(Item::isStack)) layout = layout.finishStackEdit(stack.id)
            return layout.arrange()
        }
    }

    private companion object {
        const val TAG = "HomeInitialLayout"
    }
}

internal fun layoutPosition(raw: String?, size: Int): Int {
    val value = raw?.toIntOrNull() ?: return -1
    return if (value < 0) size + value else value
}
