package com.miui.home.recents

import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/** A single predictive-back session, from the edge crossing touch slop until up or cancel. */
class BackNavigation(private val resources: Resources) {
    private val adapterType = Class.forName("android.window.BackAnimationAdapter")
    private val observerType = Class.forName("android.os.RemoteCallback")
    private val listenerType = Class.forName("android.os.RemoteCallback\$OnResultListener")
    private val motionType = Class.forName("android.window.BackMotionEvent")
    private val motion = motionType.constructors.first { it.parameterCount in 6..7 }
    private val callbackType = Class.forName("android.window.IOnBackInvokedCallback")
    private val progress = callbackType.getMethod("onBackProgressed", motionType)
    private val trigger = runCatching { callbackType.getMethod("setTriggerBack", Boolean::class.javaPrimitiveType) }.getOrNull()
    private val linearThreshold = resources.getIdentifier("navigation_edge_action_progress_threshold", "dimen", "android")
    private val progressFactor = resources.getIdentifier("back_progress_non_linear_factor", "dimen", "android")
    private val manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
    private val start = Class.forName("android.app.IActivityTaskManager").getMethod("startBackNavigation",
        observerType, adapterType)

    private var destination: Any? = null
    private var callback: Any? = null
    private var fromRight = false
    private var startX = 0f
    private var startY = 0f
    private var width = 1f
    private var linear = 1f
    private var factor = 0f
    private var triggered = false
    private var cancelled = AtomicBoolean(false)

    fun begin(x: Float, y: Float, right: Boolean, displayWidth: Int) {
        if (destination != null) finish(false)
        fromRight = right
        startX = x
        startY = y
        width = displayWidth.coerceAtLeast(1).toFloat()
        linear = if (linearThreshold == 0) width else resources.getDimension(linearThreshold).coerceIn(0f, width)
        factor = if (progressFactor == 0) .2f else resources.getFloat(progressFactor).coerceIn(0f, 1f)
        triggered = false
        val cancellation = AtomicBoolean(false)
        cancelled = cancellation
        runCatching {
            val listener = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(listenerType)) { _, method, _ ->
                if (method.name == "onResult") cancellation.set(true)
                null
            }
            val observer = observerType.getConstructor(listenerType).newInstance(listener)
            val adapter = adapterType.getConstructor(Class.forName("android.window.IBackAnimationRunner"))
                .newInstance(null as Any?)
            // The launcher draws its own edge indicator and app return transition.
            adapterType.getMethod("updateSupportedAnimators", ArrayList::class.java).invoke(adapter, arrayListOf<Int>())
            if (Build.VERSION.SDK_INT >= 37) adapterType.getField("mOriginDisplayId").setInt(adapter, 0)
            val info = start.invoke(manager, observer, adapter) ?: return
            destination = info
            val target = info.javaClass.getMethod("getOnBackInvokedCallback").invoke(info) ?: return
            callback = target
            callbackType.getMethod("onBackStarted", motionType).invoke(target, event(x, y, 0f, false))
        }.onFailure {
            Log.w(TAG, "Back navigation unavailable", it)
            finish(false)
        }
    }

    private fun event(x: Float, y: Float, fraction: Float, commit: Boolean): Any {
        val edge = if (fromRight) 1 else 0
        val time = SystemClock.uptimeMillis()
        return if (motion.parameterCount == 6) motion.newInstance(x, y, time, fraction, commit, edge)
        else motion.newInstance(x, y, time, fraction, commit, edge, null)
    }

    fun move(x: Float, y: Float, commit: Boolean) {
        val target = callback ?: return
        if (cancelled.get()) return
        val distance = if (fromRight) startX - x else x - startX
        val fraction = predictiveBackProgress(distance, width, linear, factor)
        runCatching {
            if (triggered != commit) {
                trigger?.invoke(target, commit)
                triggered = commit
            }
            progress.invoke(target, event(x, y, fraction, commit))
        }.onFailure { finish(false) }
    }

    fun finish(commit: Boolean): Boolean {
        val info = destination ?: return false
        val target = callback
        destination = null
        callback = null
        val invoke = commit && !cancelled.get() && target != null
        var delivered = false
        try {
            if (target != null) {
                if (!invoke && !cancelled.get()) {
                    // BackProgressAnimator reuses the last event's touch point
                    // on every return frame, including the frame at zero.
                    runCatching { progress.invoke(target, event(startX, startY, 0f, false)) }
                        .onFailure { Log.d(TAG, "Back target detached during cancellation") }
                }
                val method = if (invoke) "onBackInvoked" else "onBackCancelled"
                callbackType.getMethod(method).invoke(target)
                delivered = invoke
            }
        } catch (error: ReflectiveOperationException) {
            Log.w(TAG, "Back destination changed", error)
        } finally {
            runCatching {
                info.javaClass.getMethod("onBackNavigationFinished", java.lang.Boolean.TYPE).invoke(info, delivered)
            }.onFailure { Log.w(TAG, "Back cleanup failed", it) }
        }
        return delivered || cancelled.get()
    }

    private companion object {
        const val TAG = "HomeGestures"
    }
}
