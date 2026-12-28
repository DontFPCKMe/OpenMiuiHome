package com.miui.home.recents

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import android.view.Display
import com.android.wm.shell.multitasking.miuidesktopmode.IMiuiDesktopMode
import com.miui.home.HomeApplication
import com.miui.home.model.AppEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Workbench uses the desktop controller exported by the current Shell session. */
internal class DesktopWindows(private val app: HomeApplication) {
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val activeStacks = MutableStateFlow(emptyMap<Pair<String, Int>, Int>())
    val running = activeStacks.asStateFlow()
    private var controller: IMiuiDesktopMode? = null
    private var watching = false
    private var eluded = false
    private var requested = false
    private var registration: Any? = null
    private val manager by lazy { Class.forName("miui.app.MiuiFreeFormManager") }
    private val callback by lazy { Class.forName("miui.app.IFreeformCallback") }

    private val events = object : Binder("miui.app.IFreeformCallback") {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface("miui.app.IFreeformCallback")
            // A fresh stack snapshot also covers callbacks queued during Shell reconnection.
            refresh()
            return true
        }
    }

    fun connect(params: Bundle?) {
        val binder = params?.getBinder("extra_shell_miui_desktop_mode")
        worker.launch {
            if (binder == controller?.asBinder()) return@launch
            controller = IMiuiDesktopMode.Stub.asInterface(binder)
            if (com.miui.home.BuildConfig.DEBUG) Log.d("HomeDesktop", "Shell attached=${controller != null}")
            eluded = false
            if (watching) {
                refresh()
                applyVisibility()
            }
        }
    }

    fun observe(enabled: Boolean) {
        worker.launch {
            if (watching == enabled) return@launch
            watching = enabled
            runCatching {
                if (enabled) {
                    val stub = Class.forName("miui.app.IFreeformCallback\$Stub")
                    val proxy = stub.getMethod("asInterface", IBinder::class.java).invoke(null, events)
                    manager.getMethod("registerFreeformCallback", callback).invoke(null, proxy)
                    registration = proxy
                } else {
                    registration?.let { manager.getMethod("unregisterFreeformCallback", callback).invoke(null, it) }
                    registration = null
                }
            }.onFailure { Log.d("HomeDesktop", "Freeform callbacks unavailable") }
            if (enabled) refresh() else {
                requested = false
                applyVisibility()
                activeStacks.value = emptyMap()
            }
        }
    }

    fun refresh() {
        worker.launch {
            if (!watching) return@launch
            activeStacks.value = runCatching {
                val stacks = manager.getMethod("getAllFreeFormStackInfosOnDisplay", Integer.TYPE)
                    .invoke(null, Display.DEFAULT_DISPLAY) as? List<*>
                buildMap {
                    for (stack in stacks.orEmpty()) {
                        val type = stack?.javaClass ?: continue
                        if (type.getMethod("isInFreeFormMode").invoke(stack) != true ||
                            type.getField("inPinMode").getBoolean(stack)) continue
                        val name = type.getField("packageName").get(stack) as? String ?: continue
                        val user = type.getField("userId").getInt(stack)
                        putIfAbsent(name to user, type.getField("stackId").getInt(stack))
                    }
                }
            }.onFailure { Log.d("HomeDesktop", "Freeform list unavailable: ${it.javaClass.simpleName}") }
                .getOrDefault(emptyMap())
        }
    }

    fun cover(visible: Boolean) {
        worker.launch {
            requested = visible
            applyVisibility()
        }
    }

    private fun applyVisibility() {
        val remote = controller ?: return
        val hide = watching && requested
        if (hide == eluded) return
        runCatching {
            if (hide) remote.freeformToElude() else {
                runCatching { remote.freeformEludeToShowIfNeed(false) }.onFailure { remote.freeformEludeToShow() }
            }
            eluded = hide
        }.onFailure { Log.d("HomeDesktop", "Desktop session changed") }
    }

    fun hideOrLaunch(entry: AppEntry, launch: () -> Unit) {
        val key = entry.packageName to entry.userId
        val id = running.value[key]
        if (id == null) {
            launch()
            return
        }
        worker.launch {
            val remote = controller
            val hidden = remote != null && watching && activeStacks.value[key] == id &&
                runCatching { remote.hideDesktopApps(intArrayOf(id)) }.isSuccess
            if (com.miui.home.BuildConfig.DEBUG) Log.d("HomeDesktop", "Hide existing task: $hidden")
            if (!hidden) app.mainExecutor.execute(launch)
        }
    }

    fun returnToDesktop() {
        worker.launch {
            if (watching && app.state.value?.laptop == true) {
                runCatching { controller?.freeformKillAll() }
                    .onFailure { Log.d("HomeDesktop", "Unable to close desktop windows") }
            }
        }
    }
}
