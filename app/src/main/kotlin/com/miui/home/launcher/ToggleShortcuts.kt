package com.miui.home.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import android.graphics.drawable.Drawable
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.parsedIntent
import com.miui.home.model.toIconBitmap
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val TOGGLE_ACTION = "com.miui.action.TOGGLE_SHURTCUT"

internal fun Item.toggleId(): Int? {
    if (type != ItemType.SHORTCUT || intent?.contains(TOGGLE_ACTION) != true) return null
    return parsedIntent()?.takeIf { it.action == TOGGLE_ACTION }
        ?.getIntExtra("ToggleId", -1)?.takeIf { it > 0 }
}

internal class ToggleImage(val bitmap: Bitmap, val themed: Boolean)

/** MIUI's toggle manager supplies the themed foreground and live state. */
internal class ToggleShortcuts(private val context: Context) {
    val revision = MutableStateFlow(0)
    private val type = runCatching { Class.forName("miui.app.ToggleManager") }.getOrNull()
    private val manager = runCatching {
        type?.getMethod("createInstance", Context::class.java)?.invoke(null, context)
    }.getOrNull()

    private val canBroadcast = context.checkSelfPermission("com.android.SystemUI.permission.TIGGER_TOGGLE") ==
        PackageManager.PERMISSION_GRANTED
    @Volatile private var torchOn: Boolean? = null
    private val camera by lazy { context.getSystemService(CameraManager::class.java) }
    private val flashCamera by lazy {
        camera.cameraIdList.firstOrNull { id ->
            val info = camera.getCameraCharacteristics(id)
            info[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true &&
                info[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
        }
    }

    init {
        val instance = manager
        if (instance != null) runCatching {
            val listener = Class.forName("miui.app.ToggleManager\$OnToggleChangedListener")
            val proxy = Proxy.newProxyInstance(context.classLoader, arrayOf(listener)) { self, method, args ->
                when (method.name) {
                    "OnToggleChanged" -> revision.update { it + 1 }
                    "equals" -> self === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(self)
                    "toString" -> "Launcher toggles"
                    else -> null
                }
            }
            instance.javaClass.getMethod("setOnToggleChangedListener", listener).invoke(instance, proxy)
        }.onFailure { Log.w("HomeToggles", "Toggle notifications unavailable", it) }
        if (!canBroadcast && context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
            runCatching {
                camera.registerTorchCallback(context.mainExecutor, object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        if (cameraId == flashCamera && torchOn != enabled) {
                            torchOn = enabled
                            revision.update { it + 1 }
                        }
                    }
                })
            }.onFailure { Log.w("HomeToggles", "Torch notifications unavailable", it) }
        }
    }

    private fun themedImage(id: Int): Bitmap? {
        val key = when (id) {
            1 -> "data"
            2 -> "bluetooth"
            9 -> "flight_mode"
            10 -> "lock"
            11 -> "torch"
            15 -> "wifi"
            24 -> "wifi_ap"
            else -> return null
        }
        val state = if (id == 11) torchOn else null
        val enabled = state ?: runCatching { type?.getMethod("getStatus", Integer.TYPE)?.invoke(null, id) == true }
            .getOrDefault(false)
        val suffix = if (enabled) "_on" else if (id == 10) "" else "_off"
        val file = "status_bar_toggle_$key$suffix.png"
        val icon = runCatching {
            Class.forName("miui.content.res.IconCustomizer").getMethod("getRawIconDrawable", String::class.java)
                .invoke(null, file) as? Drawable
        }.getOrNull()
        return icon?.toIconBitmap() ?: BitmapFactory.decodeFile("/product/media/theme/miui_mod_icons/$file")
    }

    fun image(id: Int): ToggleImage? {
        themedImage(id)?.let { return ToggleImage(it, true) }
        val api = type ?: return null
        return runCatching {
            val icon = api.getMethod("getImageDrawable", Integer.TYPE, Context::class.java)
                .invoke(null, id, context) as Drawable
            api.getMethod("initDrawable", Integer.TYPE, Drawable::class.java).invoke(null, id, icon)
            ToggleImage(icon.toIconBitmap(), false)
        }.getOrNull()
    }

    fun trigger(id: Int) {
        if (canBroadcast) {
            context.sendBroadcast(Intent("com.miui.app.ExtraStatusBarManager.action_TRIGGER_TOGGLE")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("com.miui.app.ExtraStatusBarManager.extra_TOGGLE_ID", id))
        } else if (id == 11) {
            camera.setTorchMode(requireNotNull(flashCamera), torchOn != true)
        } else {
            val instance = requireNotNull(manager)
            instance.javaClass.getMethod("performToggle", Integer.TYPE).invoke(instance, id)
        }
    }
}
