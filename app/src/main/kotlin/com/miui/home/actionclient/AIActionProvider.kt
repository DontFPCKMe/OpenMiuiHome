package com.miui.home.actionclient

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import com.miui.home.model.Preference
import com.miui.home.provider.HomeProvider
import com.miui.home.settings.MiuiHomeSettingActivity
import com.miui.home.settings.assistantSettings
import org.json.JSONObject

class AIActionProvider : HomeProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "execute_action" || extras == null || callingPackage != "com.xiaomi.aicr") return null
        if (app.checkCallingPermission("hyperos.permission.READ_AIACTION") != PackageManager.PERMISSION_GRANTED) return null
        val token = Binder.clearCallingIdentity()
        try {
            val output = JSONObject()
            val status = runCatching { execute(extras, output) }.getOrDefault(-1)
            output.put("status", status)
            notifyResult(extras, output)
            return Bundle().apply {
                putString("target_out", JSONObject().put("status", status).put("target_code", 0).toString())
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun execute(request: Bundle, output: JSONObject): Int {
        val type = request.getString("type") ?: return -1
        val prefix = "urn:aiot-spec-v3:com.mi.phones:action:[com.miui.home/miuihome/"
        if (!type.startsWith(prefix) || !type.endsWith("]:0:1.0")) return -1
        val action = type.removePrefix(prefix).removeSuffix("]:0:1.0")
        if (action == "settings-open") return show(Intent(app, MiuiHomeSettingActivity::class.java))
        val settings = app.assistantSettings() ?: return -1
        return when (action) {
            "PA-settings-open" -> show(settings)
            "PA-toggle" -> {
                val input = JSONObject(request.getString("in") ?: return -1)
                val desired = input.getBoolean("enable")
                var status = 0
                val state = app.change { current ->
                    if (current.enabled(Preference.ASSISTANT) == desired) {
                        status = if (desired) -11 else -12
                        current
                    } else current.setting(Preference.ASSISTANT, desired.toString()) ?: current
                }
                output.put("result", state.enabled(Preference.ASSISTANT))
                status
            }
            "PA-query" -> {
                output.put("result", app.load().enabled(Preference.ASSISTANT))
                0
            }
            else -> -1
        }
    }

    @Suppress("DEPRECATION")
    private fun show(request: Intent): Int {
        val expected: ComponentName = request.resolveActivity(app.packageManager) ?: return -1
        val current = app.getSystemService(ActivityManager::class.java).getRunningTasks(1).firstOrNull()?.topActivity
        if (expected == current) return -10
        app.startActivity(request.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return 0
    }

    private fun notifyResult(request: Bundle, result: JSONObject) {
        val id = request.getString("action_request_id")?.takeIf { it.isNotBlank() } ?: return
        val callback = request.getString("action_callback_uri")?.let(Uri::parse) ?: return
        if (callback.scheme != "content") return
        val response = Bundle().apply {
            putInt("target_code", 0)
            putString("target_response_id", id)
            putString("target_out", result.toString())
        }
        runCatching { app.contentResolver.call(callback, "action_result", null, response) }
            .onFailure { Log.w("HomeActions", "Action callback unavailable", it) }
    }
}
