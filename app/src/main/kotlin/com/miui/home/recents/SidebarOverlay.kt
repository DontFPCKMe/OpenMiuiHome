package com.miui.home.recents

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.miui.home.R
import com.miui.sidebar.ISidebarAnimCallback
import com.miui.sidebar.ISidebarOverlay
import kotlin.math.roundToInt

/** Security Center supplies the sidebar window and the active-app eligibility policy. */
internal class SidebarOverlay(private val service: Service) : ServiceConnection {
    private var remote: ISidebarOverlay? = null
    private var bound = false
    @Volatile private var visible = false
    private val callback = object : ISidebarAnimCallback.Stub() {
        override fun onAnimStarted(animation: Int) {
            visible = animation == 0
        }
    }

    fun connect(enabled: Boolean) {
        if (enabled == bound) return
        if (!enabled) {
            remote = null
            visible = false
            service.unbindService(this)
            bound = false
            return
        }
        val request = Intent(ACTION).setComponent(COMPONENT)
        bound = runCatching { service.bindService(request, this, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "Sidebar service unavailable", it) }.getOrDefault(false)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound || name != COMPONENT) return
        runCatching {
            if (binder.interfaceDescriptor != ISidebarOverlay.DESCRIPTOR) return
            val overlay = ISidebarOverlay.Stub.asInterface(binder)
            overlay.registerAnimCallback(callback)
            remote = overlay
            visible = overlay.isSidebarShowing
        }.onFailure { Log.w(TAG, "Sidebar connection failed", it) }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        remote = null
        visible = false
    }

    override fun onBindingDied(name: ComponentName) {
        if (!bound) return
        connect(false)
        connect(true)
    }

    fun show(right: Boolean, centerY: Float, displayWidth: Int, displayHeight: Int): Boolean {
        val overlay = remote ?: return false
        return runCatching {
            if (overlay.isSidebarShowing || !overlay.canShowSidebar()) return false
            val density = service.resources.displayMetrics.density
            val width = (28 * density).roundToInt()
            val height = (48 * density).roundToInt()
            val top = (centerY.roundToInt() - height / 2).coerceIn(0, (displayHeight - height).coerceAtLeast(0))
            overlay.showSidebar(if (right) displayWidth - width else 0, top, width, height, width / 2)
            visible = true
            true
        }.onFailure { Log.w(TAG, "Cannot display sidebar", it) }.getOrDefault(false)
    }

    fun hide(back: Boolean): Boolean {
        if (!visible) return false
        visible = false
        val overlay = remote ?: return false
        return runCatching {
            if (!overlay.isSidebarShowing) return false
            overlay.hideSidebarWithAnim(if (back) 1 else 0)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val ID = "SecurityCenterGlobalDock"
        private const val TAG = "HomeSidebar"
        private const val ACTION = "com.miui.gamebooster.service.DockWindowService"
        private val COMPONENT = ComponentName("com.miui.securitycenter", "com.miui.gamebooster.service.DockWindowManagerService")

        fun action(context: Context): NavAction? = runCatching {
            val info = context.packageManager.getServiceInfo(COMPONENT, 0)
            if (!info.exported || !info.enabled) return null
            NavAction(ID, context.getString(R.string.nav_sidebar), NavTrigger.EDGE_HOLD, COMPONENT, ACTION, emptyMap())
        }.getOrNull()
    }
}
