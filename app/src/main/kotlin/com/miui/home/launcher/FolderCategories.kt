package com.miui.home.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.IBinder
import android.os.ResultReceiver
import com.market.sdk.IMarketService
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.model.ItemType
import com.miui.home.model.Workspace
import com.miui.home.model.internationalBuild
import com.miui.home.model.packageName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

private val folderCategories = mapOf(
    1 to R.string.app_category_finance,
    2 to R.string.app_category_social,
    3 to R.string.app_category_travel,
    4 to R.string.app_category_lifestyle,
    5 to R.string.app_category_tools,
    6 to R.string.app_category_photos,
    7 to R.string.app_category_books,
    8 to R.string.app_category_sport,
    9 to R.string.app_category_shopping,
    10 to R.string.app_category_productivity,
    11 to R.string.app_category_news,
    12 to R.string.app_category_education,
    13 to R.string.app_category_entertainment,
    14 to R.string.app_category_health,
    15 to R.string.app_category_games,
    27 to R.string.app_category_music_movie,
    209 to R.string.app_category_vr,
)

internal fun Context.categoryFolderLabel(key: String): Int? {
    if (key == "quick_app") return R.string.quick_app
    if (!key.startsWith("app_category_")) return null
    return folderCategories.values.firstOrNull { resources.getResourceEntryName(it) == key }
}

private const val DEFAULT_FOLDER = "com.miui.home:string/folder_name"

/** Keep resource keys in the database so generated titles can change with the locale. */
internal suspend fun HomeApplication.folderNames(workspace: Workspace): Map<Long, String> {
    val apps = workspace.items.filter { it.canReorganize && it.type == ItemType.APP }
        .mapNotNull { icon -> icon.packageName()?.let { icon.id to it } }.toMap()
    val names = marketCategories(apps.values.toSet())
    val titles = apps.mapValuesTo(mutableMapOf()) { (_, pkg) ->
        names[pkg] ?: categories.categoryId(pkg)?.let(folderCategories::get)?.let(resources::getResourceName)
            ?: DEFAULT_FOLDER
    }
    for (item in workspace.items) {
        if (item.canReorganize && item.type == ItemType.SHORTCUT && item.packageName() == "com.miui.hybrid") {
            titles[item.id] = "com.miui.home:string/quick_app"
        }
    }
    return titles
}

private suspend fun HomeApplication.marketCategories(packages: Set<String>): Map<String, String> {
    if (packages.isEmpty()) return emptyMap()
    val market = if (internationalBuild) "com.xiaomi.mipicks" else "com.xiaomi.market"
    val target = Intent().setClassName(market, "com.xiaomi.market.data.MarketService")
    val service = packageManager.resolveService(target, 0)?.serviceInfo ?: return emptyMap()
    if (service.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0) return emptyMap()
    val connected = CompletableDeferred<IMarketService?>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            connected.complete(IMarketService.Stub.asInterface(service))
        }

        override fun onServiceDisconnected(name: ComponentName) { connected.complete(null) }
        override fun onNullBinding(name: ComponentName) { connected.complete(null) }
    }
    if (!runCatching { bindService(target, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)) {
        return emptyMap()
    }
    val translations = folderCategories.values.associateBy { getString(it) }
    val result = ConcurrentHashMap<String, String>()
    try {
        val remote = withTimeoutOrNull(1_500) { connected.await() } ?: return emptyMap()
        // The service returns a localized title and a numeric category together.
        // Keep the binder lifetime bounded even if a package has no result.
        val replies = packages.map { pkg ->
            val done = CompletableDeferred<Unit>()
            val reply = object : ResultReceiver(null) {
                override fun onReceiveResult(code: Int, data: Bundle?) {
                    val title = data?.getString("categoryName")
                    val resource = translations[title] ?: folderCategories[code]
                    if (title == "Folder" || title == getString(R.string.folder)) result[pkg] = DEFAULT_FOLDER
                    else if (resource != null) result[pkg] = resources.getResourceName(resource)
                    done.complete(Unit)
                }
            }
            runCatching { remote.getCategoryV2(arrayOf(pkg), reply) }.onFailure { done.complete(Unit) }
            done
        }
        withTimeoutOrNull(4_500) { replies.forEach { it.await() } }
        return result.toMap()
    } finally {
        unbindService(connection)
    }
}
