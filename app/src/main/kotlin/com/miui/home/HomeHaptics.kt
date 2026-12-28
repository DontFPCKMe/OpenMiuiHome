package com.miui.home

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import androidx.core.content.getSystemService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Home's input monitor has no attached view during bottom-edge gestures. */
internal class HomeHaptics(private val app: HomeApplication) {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val vendor by lazy { runCatching { Motor(app) }.getOrNull() }
    private val vibrator by lazy { app.getSystemService<VibratorManager>()?.defaultVibrator }
    private val touch = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)

    // HapticFeedbackCompat supplies distinct effects for the two motor generations.
    enum class Effect(val current: Int, val linear: Int, val fallback: Int) {
        RECENTS(0, 0, VibrationEffect.EFFECT_CLICK),
        CLEAR(213, 90, VibrationEffect.EFFECT_HEAVY_CLICK),
        EDIT(1, 1, VibrationEffect.EFFECT_DOUBLE_CLICK),
        SELECT(4, 4, VibrationEffect.EFFECT_TICK),
        SECTION(5, 5, VibrationEffect.EFFECT_TICK),
        HOLD(0, 0, VibrationEffect.EFFECT_CLICK),
        LIGHT(-1, -1, VibrationEffect.EFFECT_TICK),
    }

    @Suppress("DEPRECATION")
    fun play(effect: Effect) {
        app.scope.launch(dispatcher) {
            if (Settings.System.getInt(app.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) {
                return@launch
            }
            if (effect.current >= 0 && runCatching { vendor?.play(effect) }.getOrNull() == true) return@launch
            runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(effect.fallback), touch) }
                .onFailure { android.util.Log.d("HomeHaptics", "Touch feedback unavailable") }
        }
    }

    private class Motor(context: Context) {
        private val type = Class.forName("miui.util.HapticFeedbackUtil")
        private val helper = type.getConstructor(Context::class.java, java.lang.Boolean.TYPE).newInstance(context, true)
        private val perform = type.getMethod("performExtHapticFeedback", Integer.TYPE)
        private val version2 = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, "sys.haptic.version") == "2.0"
        }.getOrDefault(false)

        fun play(effect: Effect): Boolean =
            perform.invoke(helper, if (version2) effect.current else effect.linear) == true
    }
}
