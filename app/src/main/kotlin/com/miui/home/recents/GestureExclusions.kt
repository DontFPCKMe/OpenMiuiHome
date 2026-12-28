package com.miui.home.recents

import android.graphics.Region
import android.os.Binder
import android.os.Parcel
import android.util.Log
import android.view.Display

/** Tracks the restricted exclusion region granted by WindowManager on the primary display. */
internal class GestureExclusions : Binder() {
    @Volatile private var excluded: Region? = null
    private var registered = false

    init {
        attachInterface(null, DESCRIPTOR)
    }

    fun update(enable: Boolean) {
        if (registered == enable) return
        runCatching {
            val manager = Class.forName("android.view.WindowManagerGlobal")
                .getMethod("getWindowManagerService").invoke(null)
            val callback = Class.forName("$DESCRIPTOR\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, this)
            val method = if (enable) "registerSystemGestureExclusionListener" else "unregisterSystemGestureExclusionListener"
            Class.forName("android.view.IWindowManager").getMethod(method, Class.forName(DESCRIPTOR), Integer.TYPE)
                .invoke(manager, callback, Display.DEFAULT_DISPLAY)
            registered = enable
        }.onFailure { Log.w("HomeGestures", "Gesture exclusions unavailable", it) }
        if (!enable) excluded = null
    }

    fun contains(x: Float, y: Float) = excluded?.contains(x.toInt(), y.toInt()) == true

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        if (data.readInt() == Display.DEFAULT_DISPLAY) excluded = data.readTypedObject(Region.CREATOR)
        return true
    }

    private companion object {
        const val DESCRIPTOR = "android.view.ISystemGestureExclusionListener"
    }
}
