package com.miui.home.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.WindowManager
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.model.ItemType
import com.miui.home.model.parsedIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val BLUR = "background_blur_enable"
private const val STYLE = "material_style"

internal enum class WidgetMaterial(val style: Int) {
    Off(-1), Classic(0), Glass(1);

    val enabled get() = this != Off
    val glass get() = this == Glass

    fun options(supported: Boolean, into: Bundle = Bundle()): Bundle = into.apply {
        putBoolean(BLUR, supported && enabled)
        putInt(STYLE, if (supported) style else Off.style)
    }
}

/** The background blur switch and the OS 4 material selector are independent. */
internal class WidgetMaterials(private val app: HomeApplication) {
    private val resolver = app.contentResolver
    private val windows = app.getSystemService(WindowManager::class.java)
    private val current = MutableStateFlow(read())
    val material = current.asStateFlow()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    private fun read(): WidgetMaterial {
        if (BuildConfig.FLAVOR != "system") return WidgetMaterial.Glass
        if (Settings.Secure.getInt(resolver, BLUR, 1) != 1 || windows?.isCrossWindowBlurEnabled == false) {
            return WidgetMaterial.Off
        }
        return when (Settings.Secure.getInt(resolver, STYLE, 0)) {
            -1 -> WidgetMaterial.Off
            1 -> WidgetMaterial.Glass
            else -> WidgetMaterial.Classic
        }
    }

    fun start() {
        resolver.registerContentObserver(Settings.Secure.getUriFor(BLUR), false, observer)
        resolver.registerContentObserver(Settings.Secure.getUriFor(STYLE), false, observer)
        windows?.addCrossWindowBlurEnabledListener(app.mainExecutor) { refresh() }
        refresh()
    }

    private fun refresh() {
        val next = read()
        if (next == current.value) return
        current.value = next
        app.scope.launch {
            val manager = AppWidgetManager.getInstance(app)
            val ids = runCatching { app.widgetHost.appWidgetIds }.getOrNull() ?: return@launch
            val fromPicker = app.state.value?.workspace?.items.orEmpty().filter {
                it.type == ItemType.WIDGET && it.parsedIntent()?.getBooleanExtra("widget_support_blur", false) == true
            }.mapTo(mutableSetOf()) { it.widgetId }
            for (id in ids) {
                if (current.value != next) break
                runCatching {
                    val info = manager.getAppWidgetInfo(id) ?: return@runCatching
                    val meta = info.miuiMetadata(app)
                    if (meta != null || id in fromPicker) {
                        sync(id, info, id in fromPicker || meta?.getBoolean("supportBackgroundBlur") == true)
                    }
                }.onFailure { android.util.Log.w("HomeWidgets", "Cannot refresh widget material for $id", it) }
            }
        }
    }

    fun sync(id: Int, info: AppWidgetProviderInfo, supportsBlur: Boolean) {
        val manager = AppWidgetManager.getInstance(app)
        val active = if (supportsBlur) current.value else WidgetMaterial.Off
        val options = manager.getAppWidgetOptions(id)
        if (options.getBoolean(BLUR) == active.enabled && options.getInt(STYLE, Int.MIN_VALUE) == active.style) return
        manager.updateAppWidgetOptions(id, active.options(supportsBlur))
        if (info.profile == Process.myUserHandle()) {
            app.sendBroadcast(Intent("miui.appwidget.action.APPWIDGET_UPDATE")
                .setComponent(info.provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id)))
        }
    }
}
