package com.miui.home.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.model.isLauncherTablet
import com.xiaomi.dist.handoff.IActiveLocalHandoffTaskListener
import com.xiaomi.dist.handoff.IHandoffControlService
import com.xiaomi.dist.handoff.IRelayCallBack
import com.xiaomi.dist.handoff.parcel.LocalHandoffTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal enum class RelayDevice(val badge: String?) { Phone("phone"), Tablet("pad"), Computer("pc"), Unknown(null) }

internal data class RelayTask(
    val taskId: Int?,
    val packageName: String,
    val title: String,
    val deviceId: String,
    val deviceName: String,
    val device: RelayDevice,
    val lastActive: Long,
    val icon: Bitmap? = null,
    val iconUri: String? = null,
    val supportsPin: Boolean = false,
)

internal fun mergeRelayTasks(
    handoff: List<RelayTask>,
    mirror: List<RelayTask>,
    subScreen: Set<String>,
    mirrorFirst: Boolean,
    disabledDevices: Set<String>?,
): List<RelayTask> {
    if (disabledDevices != null && disabledDevices.isEmpty()) return emptyList()
    val direct = if (mirror.isEmpty()) handoff else handoff.filterNot { it.packageName in subScreen }
    val legacy = mirror.filterNot { task ->
        direct.any { it.packageName == task.packageName && it.deviceId == task.deviceId }
    }
    val sorted = if (mirrorFirst) legacy + direct.sortedByDescending { it.lastActive }
        else (direct + legacy).sortedByDescending { it.lastActive }
    return sorted.filterNot { it.deviceId in disabledDevices.orEmpty() }.distinctBy { it.deviceId to it.packageName }
}

private const val MI_LINK = "com.milink.service"
private const val APP_META = "com.xiaomi.dist.provider.app_meta"

// MiLink and Mirror independently publish the same activity. Keep callbacks and selection
// on one dispatcher so a disconnected service cannot overwrite a newer list.
internal class Handoff(private val app: HomeApplication) {
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private val worker = CoroutineScope(SupervisorJob() + serial +
        CoroutineExceptionHandler { _, error -> Log.w("HomeRelay", "Unavailable service: ${error.javaClass.simpleName}") })
    private val current = MutableStateFlow(emptyList<RelayTask>())
    val tasks = current.asStateFlow()
    private var session: Session? = null
    private val tablet = app.isLauncherTablet()
    private val pm = app.packageManager
    private val resolver = app.contentResolver

    init {
        if (BuildConfig.FLAVOR == "system") worker.launch {
            current.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { active ->
                if (active) {
                    if (session == null) {
                        val next = Session()
                        session = next
                        next.start()
                    }
                } else {
                    delay(5_000)
                    val retiring = session
                    session = null
                    retiring?.close()
                    current.value = emptyList()
                }
            }
        }
    }

    fun transfer(task: RelayTask) {
        worker.launch {
            val selected = current.value.firstOrNull {
                it.taskId == task.taskId && it.deviceId == task.deviceId && it.packageName == task.packageName
            } ?: return@launch
            session?.transfer(selected)
        }
    }

    private fun trusted(authority: String, owner: String): Boolean = runCatching {
        val info = pm.resolveContentProvider(authority, 0) ?: return false
        info.packageName == owner && info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
    }.getOrDefault(false)

    private inner class Session {
        private var connection: Connection? = null
        private val hasMeta = trusted(APP_META, MI_LINK)
        private val hasMirror = trusted(MIRROR, "com.xiaomi.mirror")
        private var mirrorBinder: IBinder? = null
        private val death = IBinder.DeathRecipient {
            worker.launch {
                if (session === this@Session && mirrorBinder?.isBinderAlive != true) {
                    mirrorBinder = null
                    mirror = emptyList()
                    pinDevices.clear()
                    disabled = null
                    pending?.takeIf { it.taskId == null }?.let { finish(it, false) }
                    publish()
                }
            }
        }
        private var direct = emptyList<RelayTask>()
        private var mirror = emptyList<RelayTask>()
        private val pinDevices = mutableSetOf<String>()
        private var disabled: Set<String>? = null
        private var pending: RelayTask? = null
        private var clickedAt = 0L
        private val visible = relayUri("relay_icon_visible")
        private val update = relayUri("relay_icon_update")
        private val disable = relayUri("disable_relay_icon")
        private val result = relayUri("relay_result")
        private val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                worker.launch {
                    if (session !== this@Session) return@launch
                    runCatching {
                        when (uri) {
                            result -> {
                                val task = pending ?: return@launch
                                if (task.taskId == null) finish(task, call("getRelayResult", result)?.getBoolean("value") == true)
                            }
                            disable -> readDisabled()
                            else -> readMirror()
                        }
                    }.onFailure { Log.w("HomeRelay", "Invalid Mirror update") }
                }
            }
        }

        fun start() {
            bind()
            if (!hasMirror) return
            runCatching {
                for (uri in listOf(visible, update, disable, result)) {
                    resolver.registerContentObserver(uri, false, observer)
                }
                readDisabled()
                readMirror()
                call("notifyUpdateIcon")
            }.onFailure { Log.d("HomeRelay", "Mirror observer unavailable") }
        }

        fun close() {
            if (hasMirror) runCatching { resolver.unregisterContentObserver(observer) }
                .onFailure { Log.d("HomeRelay", "Mirror observer already removed") }
            runCatching { mirrorBinder?.unlinkToDeath(death, 0) }
                .onFailure { Log.d("HomeRelay", "Mirror binder already gone") }
            mirrorBinder = null
            connection?.close()
            connection = null
            pending = null
        }

        private fun bind() {
            val intent = Intent("com.xiaomi.dist.intent.action.HANDOFF_CONTROL")
                .setClassName(MI_LINK, "com.xiaomi.dist.handoff.SysHandoffControlService")
            val service = runCatching { pm.resolveService(intent, 0)?.serviceInfo }.getOrNull() ?: return
            if (!service.enabled || service.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0) return
            if (service.permission != null && app.checkSelfPermission(service.permission) != PackageManager.PERMISSION_GRANTED) return
            val next = Connection()
            if (runCatching { app.bindService(intent, Context.BIND_AUTO_CREATE, serial.asExecutor(), next) }.getOrDefault(false)) {
                connection = next
            }
        }

        private inner class Connection : ServiceConnection {
            var service: IHandoffControlService? = null
            private var registration = 0
            private var listener: IActiveLocalHandoffTaskListener? = null

            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (session !== this@Session || connection !== this) return
                val control = IHandoffControlService.Stub.asInterface(binder) ?: return
                service = control
                val callback = object : IActiveLocalHandoffTaskListener.Stub() {
                    override fun onLocalHandoffTaskUpdate(tasks: Array<out LocalHandoffTask>?) {
                        val callbackSource = this
                        worker.launch {
                            if (listener === callbackSource) updateTasks(tasks)
                        }
                    }
                }
                listener = callback
                registration = runCatching { control.registerActiveLocalHandoffTaskListener(callback) }.getOrDefault(0)
                updateTasks(runCatching { control.queryActiveLocalHandoffTask() }.getOrNull())
            }

            private fun updateTasks(tasks: Array<out LocalHandoffTask>?) {
                direct = tasks.orEmpty().mapNotNull { task -> runCatching { task.toRelayTask() }.getOrNull() }
                publish()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (session !== this@Session || connection !== this) return
                registration = 0
                service = null
                listener = null
                direct = emptyList()
                pending?.takeIf { it.taskId != null }?.let { finish(it, false) }
                publish()
            }

            override fun onBindingDied(name: ComponentName) {
                if (session !== this@Session || connection !== this) return
                onServiceDisconnected(name)
                close()
                connection = null
                bind()
            }

            override fun onNullBinding(name: ComponentName) {
                if (connection !== this) return
                close()
                connection = null
            }

            fun close() {
                listener = null
                if (registration > 0) {
                    runCatching { service?.unregisterActiveLocalHandoffTaskListener(registration) }
                        .onFailure { Log.d("HomeRelay", "MiLink listener already removed") }
                }
                runCatching { app.unbindService(this) }
                    .onFailure { Log.d("HomeRelay", "MiLink connection already released") }
                service = null
            }
        }

        private fun metadata(extras: Bundle): Bundle? {
            if (!hasMeta) return null
            extras.putInt("deviceType", 0)
            return runCatching { resolver.call(APP_META, "getAppInfo", null, extras) }.getOrNull()
        }

        private fun LocalHandoffTask.toRelayTask(): RelayTask? {
            val remote = device ?: return null
            val meta = metadata(Bundle().apply { putInt("appId", appId) }) ?: return null
            val pkg = meta.getString("androidPackageName")?.takeIf { it.isNotBlank() } ?: return null
            val local = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            if (!tablet && !supportsAppLink && local == null) return null
            val title = local?.loadLabel(pm)?.toString() ?: meta.getString("name").orEmpty()
            val kind = when (remote.type) {
                1 -> RelayDevice.Phone
                2 -> RelayDevice.Tablet
                4 -> RelayDevice.Computer
                else -> RelayDevice.Unknown
            }
            return RelayTask(id, pkg, title.ifBlank { pkg }, remote.id, remote.name, kind, lastActive,
                iconUri = meta.getString("iconUri"))
        }

        private fun call(method: String, uri: Uri? = null, extras: Bundle = Bundle()): Bundle? {
            if (!hasMirror) return null
            if (uri != null) extras.putParcelable("uri", uri)
            return runCatching { resolver.call(MIRROR, method, null, extras) }.getOrNull()
        }

        private fun readDisabled() {
            val response = call("getDisableRelayIconData", disable)
            disabled = if (response?.getBoolean("value") == true)
                response.getStringArrayList("remoteDeviceIdList").orEmpty().toSet() else null
            publish()
        }

        private fun readMirror() {
            if (mirrorBinder == null) {
                val alive = call("getAliveBinder")?.getBinder("binder")
                if (alive != null) {
                    alive.linkToDeath(death, 0)
                    mirrorBinder = alive
                }
            }
            val shown = call("get", visible)?.getString("value")?.toIntOrNull()
            val list = if (shown == 0) emptyList() else {
                val response = call("getUpdateIconList", update)
                if (response != null && response.containsKey("result_get_update_icon_list_first")) {
                    listOfNotNull(response.getBundle("result_get_update_icon_list_first"),
                        response.getBundle("result_get_update_icon_list_second"))
                } else listOfNotNull(call("getUpdateIcon", update))
            }
            pinDevices.clear()
            mirror = list.mapNotNull { runCatching { mirrorTask(it) }.getOrNull() }
            publish()
        }

        private fun mirrorTask(item: Bundle): RelayTask? {
            val pkg = item.getString("value")?.takeIf { it.isNotBlank() } ?: return null
            val bitmap = item.getParcelable("icon", Bitmap::class.java) ?: return null
            val device = item.getString("remote_device_id").orEmpty()
            if (device.isNotBlank() && item.getBoolean("remote_support_pin")) pinDevices.add(device)
            val local = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            if (!tablet && local == null) return null
            val meta = metadata(Bundle().apply { putString("androidPackageName", pkg) })
            if (local != null && connection != null && item.getBoolean("remote_support_handoff") &&
                meta?.getBoolean("supportHandoff", true) == true) {
                val client = ComponentName(pkg, "com.xiaomi.dist.handoff.sdk.HandoffClientService")
                @Suppress("DEPRECATION")
                val sdk = runCatching {
                    pm.getServiceInfo(client, PackageManager.GET_META_DATA).metaData
                        ?.get("com.xiaomi.dist.handoff.metadata.SDK_VERSION")?.toString()?.toIntOrNull()
                }.getOrNull()
                if (sdk != null && sdk >= 15_000_000) return null
            }
            val kind = when (item.getInt("remote_device_type")) {
                1 -> RelayDevice.Computer
                2 -> RelayDevice.Tablet
                3 -> RelayDevice.Phone
                else -> if (tablet) RelayDevice.Phone else RelayDevice.Tablet
            }
            val title = local?.loadLabel(pm)?.toString() ?: item.getString("description").orEmpty()
            return RelayTask(null, pkg, title.ifBlank { pkg }, device,
                item.getString("remote_device_name").orEmpty(), kind, System.currentTimeMillis(), bitmap,
                iconUri = meta?.getString("iconUri"), supportsPin = device in pinDevices)
        }

        private fun publish() {
            val subScreen = if (mirror.isNotEmpty() && direct.isNotEmpty())
                call("getSubScreenPackageList")?.getStringArrayList("value").orEmpty().toSet() else emptySet()
            val first = mirror.firstOrNull()?.deviceId.orEmpty()
            val preferMirror = first.isNotEmpty() && direct.isNotEmpty() &&
                call("getShowMirrorType", extras = Bundle().apply { putString("id", first) })?.getInt("value") == 2
            current.value = mergeRelayTasks(direct, mirror, subScreen, preferMirror, disabled).map {
                if (!it.supportsPin && it.deviceId in pinDevices) it.copy(supportsPin = true) else it
            }
        }

        fun transfer(task: RelayTask) {
            val now = SystemClock.elapsedRealtime()
            if (pending != null || now - clickedAt < 500) return
            clickedAt = now
            pending = task
            runCatching {
                if (task.taskId != null) {
                    val callback = object : IRelayCallBack.Stub() {
                        override fun onRelayError(code: Int) {
                            worker.launch { if (clickedAt == now) finish(task, false) }
                        }
                        override fun onRelayComplete(type: Int) {
                            worker.launch { if (clickedAt == now) finish(task, true) }
                        }
                    }
                    requireNotNull(connection?.service).startTransferSessionToLocal(task.taskId, callback)
                } else {
                    val extras = Bundle().apply { putString("extra", task.packageName) }
                    resolver.call(MIRROR, "performRelayIconClick", null, extras)
                }
            }.onFailure { finish(task, false) }
            worker.launch {
                delay(5_000)
                if (clickedAt == now && pending === task) pending = null
            }
        }

        private fun finish(task: RelayTask, success: Boolean) {
            if (pending !== task || session !== this) return
            pending = null
            if (!success) app.toast(R.string.relay_unavailable)
        }
    }
}
