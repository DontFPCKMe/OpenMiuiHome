package com.miui.home.recents

import android.app.KeyguardManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.model.isLauncherTablet
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class TaskFocus(val index: Int, val taskId: Int? = null, val launch: Boolean = false) {
    fun resolve(ids: List<Int>): TaskFocus {
        if (ids.isEmpty()) return this
        val position = ids.indexOf(taskId).takeIf { it >= 0 } ?: index.coerceIn(ids.indices)
        return copy(index = position, taskId = ids[position])
    }

    fun move(key: Int, reverse: Boolean, count: Int, columns: Int, rtl: Boolean, padGrid: Boolean = false): TaskFocus {
        if (count < 2 || launch) return this
        val horizontal = if (rtl) -1 else 1
        if (padGrid && key != KeyEvent.KEYCODE_TAB) {
            val target = when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> index + 2 * horizontal
                KeyEvent.KEYCODE_DPAD_RIGHT -> index - 2 * horizontal
                KeyEvent.KEYCODE_DPAD_UP -> index - index % 2
                KeyEvent.KEYCODE_DPAD_DOWN -> index + 1 - index % 2
                else -> return this
            }
            return if (target in 0 until count) TaskFocus(target) else this
        }
        // The horizontal carousel starts with the newest task on the right.
        val step = when (key) {
            KeyEvent.KEYCODE_TAB -> if (reverse) -1 else 1
            KeyEvent.KEYCODE_DPAD_LEFT -> if (columns == 1) horizontal else -horizontal
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (columns == 1) -horizontal else horizontal
            KeyEvent.KEYCODE_DPAD_UP -> -columns
            KeyEvent.KEYCODE_DPAD_DOWN -> columns
            else -> return this
        }
        val target = index + step
        val next = if (key == KeyEvent.KEYCODE_TAB) Math.floorMod(target, count) else target.coerceIn(0, count - 1)
        return TaskFocus(next)
    }
}

/** SystemUI's alt-tab callbacks and the keyboard event stream can describe the same transition. */
internal class RecentsKeyboard(private val app: HomeApplication) {
    private val main = Handler(Looper.getMainLooper())
    private val manager = app.getSystemService(InputManager::class.java)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val tablet = app.isLauncherTablet()
    private var show: (() -> Unit)? = null
    private var listener: Any? = null
    private var timer: Job? = null
    private var quickSwitch: Job? = null
    private var pressedAt = -1L
    private var releasedAt = -1L
    private var fromHome = false
    private var lastDown = -1L
    private var lastKey = KeyEvent.KEYCODE_UNKNOWN
    private var ids = emptyList<Int>()
    private var columns = 1
    private var padGrid = false
    private var rtl = false
    var focus by mutableStateOf<TaskFocus?>(null)
        private set

    val suppressToggle get() = tablet && releasedAt >= 0L && SystemClock.uptimeMillis() - releasedAt < 1000L

    fun connect(open: () -> Unit) {
        show = open
        if (listener != null) return
        runCatching {
            val handler = Class.forName("android.hardware.input.InputManager\$KeyGestureEventHandler")
            val type = Class.forName("android.hardware.input.KeyGestureEvent")
            val recent = type.getField("KEY_GESTURE_TYPE_RECENT_APPS").getInt(null)
            val complete = type.getField("ACTION_GESTURE_COMPLETE").getInt(null)
            val code = type.getMethod("getKeyGestureType")
            val action = type.getMethod("getAction")
            val display = type.getMethod("getDisplayId")
            val cancelled = type.getMethod("isCancelled")
            val callback = Proxy.newProxyInstance(app.classLoader, arrayOf(handler)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "RecentAppsGesture"
                    "isKeyGestureSupported" -> args?.firstOrNull() == recent
                    "handleKeyGestureEvent" -> {
                        val event = args?.firstOrNull()
                        val accept = event != null && code.invoke(event) == recent && action.invoke(event) == complete &&
                            (display.invoke(event) as Int) <= Display.DEFAULT_DISPLAY && cancelled.invoke(event) == false
                        if (BuildConfig.DEBUG) Log.d(TAG, "Received recent gesture, accepted=$accept")
                        if (accept) main.post { if (listener === proxy) begin() }
                        accept
                    }
                    else -> null
                }
            }
            val register = InputManager::class.java.methods.first { it.name == "registerKeyGestureEventHandler" }
            if (register.parameterCount == 2) register.invoke(manager, listOf(recent), callback)
            else register.invoke(manager, callback)
            listener = callback
        }.onFailure { Log.d(TAG, "Using overview callbacks for keyboard switching") }
    }

    fun disconnect() {
        cancel()
        show = null
        listener?.let { handler ->
            runCatching {
                InputManager::class.java.methods.first { it.name == "unregisterKeyGestureEventHandler" }.invoke(manager, handler)
            }.onFailure { Log.w(TAG, "Cannot unregister the recent apps gesture", it) }
        }
        listener = null
    }

    fun begin(): Boolean {
        if (!tablet || show == null || keyguard.isKeyguardLocked) return false
        if (BuildConfig.DEBUG) Log.d(TAG, "Show, held=${pressedAt >= 0L}")
        if (pressedAt >= 0L || focus != null) return true
        pressedAt = SystemClock.uptimeMillis()
        fromHome = app.visible.value || app.overview.value
        timer = app.scope.launch(Dispatchers.Main.immediate) {
            delay(HOLD)
            if (pressedAt >= 0L) enter()
        }
        return true
    }

    private fun enter() {
        timer = null
        if (BuildConfig.DEBUG) Log.d(TAG, "Enter, fromHome=$fromHome")
        focus = TaskFocus(if (fromHome) 0 else 1)
        if (!app.overview.value) show?.invoke()
    }

    fun release(): Boolean {
        if (pressedAt < 0L) return false
        releasedAt = SystemClock.uptimeMillis()
        val quick = releasedAt - pressedAt < HOLD && focus == null
        if (BuildConfig.DEBUG) Log.d(TAG, "Release, quick=$quick index=${focus?.index}")
        pressedAt = -1L
        timer?.cancel()
        timer = null
        if (keyguard.isKeyguardLocked) {
            cancel()
        } else if (quick) {
            quickSwitch(fromHome)
        } else {
            if (focus == null) enter()
            focus = focus?.copy(launch = true)
        }
        return true
    }

    private fun quickSwitch(home: Boolean) {
        quickSwitch?.cancel()
        quickSwitch = app.scope.launch(Dispatchers.Main.immediate) {
            val repository = TaskRepository(app)
            try {
                val target = repository.tasks().getOrNull(if (home) 0 else 1) ?: return@launch
                if (keyguard.isKeyguardLocked || show == null) return@launch
                if (app.transitions.gestures?.reopenCard(target.id) != true) repository.open(target)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Unable to switch recent tasks", error)
            } finally {
                repository.release()
            }
        }
    }

    fun onKeyEvent(event: KeyEvent): Boolean {
        if (!tablet) return false
        if (event.keyCode == KeyEvent.KEYCODE_ALT_LEFT || event.keyCode == KeyEvent.KEYCODE_ALT_RIGHT) {
            return event.action == KeyEvent.ACTION_UP && release()
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return false
        val tab = event.keyCode == KeyEvent.KEYCODE_TAB && event.isAltPressed
        if (BuildConfig.DEBUG && tab) Log.d(TAG, "Received tab")
        if (focus == null) return tab && begin()
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            cancel()
            app.overviewMotion.close()
            app.overview.value = false
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_ENTER) return release()
        if (!tab && event.keyCode !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) return false
        if (lastKey == event.keyCode && event.eventTime - lastDown in 0 until 100L) return true
        lastKey = event.keyCode
        lastDown = event.eventTime
        focus = focus?.move(event.keyCode, event.isShiftPressed, ids.size, columns, rtl, padGrid)?.resolve(ids)
        if (BuildConfig.DEBUG) Log.d(TAG, "Focus, index=${focus?.index}")
        return true
    }

    fun update(entries: List<Int>, columns: Int, rtl: Boolean, padGrid: Boolean) {
        ids = entries
        this.columns = columns
        this.rtl = rtl
        this.padGrid = padGrid
        focus = focus?.resolve(ids)
    }

    fun cancel() {
        if (BuildConfig.DEBUG && (pressedAt >= 0L || focus != null)) Log.d(TAG, "Reset")
        timer?.cancel()
        quickSwitch?.cancel()
        timer = null
        quickSwitch = null
        pressedAt = -1L
        lastKey = KeyEvent.KEYCODE_UNKNOWN
        focus = null
        ids = emptyList()
    }

    private companion object {
        const val TAG = "HomeKeyboard"
        const val HOLD = 200L
    }
}
