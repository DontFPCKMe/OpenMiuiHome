package com.miui.home.recents

import android.app.ActivityManager
import android.app.TaskInfo
import android.graphics.Rect
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.miui.home.BuildConfig

internal class RecentGroup(val tasks: List<TaskInfo>, val bounds: Map<Int, Rect> = emptyMap()) {
    val split get() = bounds.size > 1
}

@Suppress("DEPRECATION")
internal val TaskInfo.recentId: Int
    get() = if (this is ActivityManager.RecentTaskInfo) persistentId else taskId

/** Use the system's own parcelable readers. GroupedTaskInfo and the layout of
 * SplitBounds both changed across Android versions. */
internal object ShellRecentTasks {
    const val FLAGS = 63
    const val DESCRIPTOR = "com.android.wm.shell.recents.IRecentTasks"
    private val stub by lazy {
        runCatching { Class.forName("$DESCRIPTOR\$Stub").getMethod("asInterface", IBinder::class.java) }.getOrNull()
    }

    fun read(service: IBinder?): List<RecentGroup>? {
        if (service == null || !service.isBinderAlive) return null
        val asInterface = stub ?: return null
        return runCatching {
            val proxy = asInterface.invoke(null, service) ?: return null
            val method = proxy.javaClass.getMethod("getRecentTasks", Integer.TYPE, Integer.TYPE, Integer.TYPE)
            method.isAccessible = true
            val groups = method.invoke(proxy, Int.MAX_VALUE, FLAGS, Process.myUid() / 100000) as? Array<*> ?: return null
            if (groups.isEmpty()) return emptyList()
            val reader = GroupReader(groups.javaClass.componentType!!)
            groups.mapNotNull { group -> group?.let { reader.read(it) } }
        }.onFailure {
            if (BuildConfig.DEBUG) Log.w("HomeOverview", "Cannot read Shell groups", it)
        }.getOrNull()
    }

    private class GroupReader(type: Class<*>) {
        private val base = type.methods.firstOrNull { it.name == "getBaseGroupedTask" && it.parameterCount == 0 }
        private val tasks = type.methods.firstOrNull { it.name == "getTaskInfoList" && it.parameterCount == 0 }
        private val first = type.getMethod("getTaskInfo1")
        private val second = type.getMethod("getTaskInfo2")
        private val split = type.getMethod("getSplitBounds")

        fun read(group: Any): RecentGroup? {
            val item = base?.invoke(group) ?: group
            val primary = first.invoke(item) as? TaskInfo ?: return null
            val bounds = split.invoke(item) ?: return RecentGroup(listOf(primary))
            val members = (tasks?.invoke(item) as? List<*>)?.filterIsInstance<TaskInfo>()
                ?: listOfNotNull(primary, second.invoke(item) as? TaskInfo)
            val positions = positions(bounds)
            val visible = members.filter { it.recentId in positions }
            return if (visible.size > 1) RecentGroup(visible, positions) else RecentGroup(listOf(primary))
        }

        private fun positions(split: Any): Map<Int, Rect> {
            val type = split.javaClass
            val ids = runCatching { type.getField("mMultipleSplitTaskIds").get(split) as? List<*> }.getOrNull()
            if (!ids.isNullOrEmpty()) {
                val bounds = type.getField("mMultipleSplitBounds").get(split) as List<*>
                return ids.filterIsInstance<Int>().zip(bounds.filterIsInstance<Rect>()).toMap()
            }
            return mapOf(
                type.getField("leftTopTaskId").getInt(split) to (type.getField("leftTopBounds").get(split) as Rect),
                type.getField("rightBottomTaskId").getInt(split) to (type.getField("rightBottomBounds").get(split) as Rect),
            )
        }
    }
}
