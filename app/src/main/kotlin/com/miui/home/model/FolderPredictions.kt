package com.miui.home.model

import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.miui.apppredict.IAppPredict
import com.miui.apppredict.IAppPredictCallBack
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun predictionKey(folder: Long) = "key_enable_app_predict_button_view_$folder"

internal fun HomeState.predicts(folder: Item) =
    folder.isFolder && folder.type != ItemType.FOLDER && preferences[predictionKey(folder.id)] == "1"

internal data class PredictionKey(val packageName: String, val cloned: Boolean)

internal fun folderPreviewOrder(
    folderId: Long,
    members: List<Item>,
    ranks: Map<PredictionKey, Int>,
    key: (Item) -> PredictionKey?,
): List<Item> {
    // A predicted preview uses the model's insertion order for unranked apps.
    // Members loaded before their parent are attached after its other children.
    return members.sortedWith(compareBy<Item> { ranks[key(it)] ?: Int.MAX_VALUE }
        .thenBy { it.id < folderId }.thenBy { it.id })
}

internal class FolderPredictions(private val app: HomeApplication) : ServiceConnection {
    private val current = MutableStateFlow<Map<PredictionKey, Int>>(emptyMap())
    val ranks = current.asStateFlow()
    private var listening = false
    private var bound = false
    private val display = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) refresh()
        }
    }
    private var service: IAppPredict? = null
    private val callback = object : IAppPredictCallBack.Stub() {
        override fun loadAppList(result: String?) {
            val items = runCatching { JSONObject(result.orEmpty()).optJSONArray("app_list") }.getOrNull() ?: return
            val order = buildMap {
                for (index in 0 until items.length()) {
                    val row = items.optJSONObject(index) ?: continue
                    val name = row.optString("package_name")
                    if (name.isNotBlank()) put(PredictionKey(name, row.optBoolean("is_xspace")), index)
                }
            }
            app.mainExecutor.execute { if (bound) current.value = order }
        }
    }

    fun activate() {
        if (BuildConfig.FLAVOR != "system" || listening) return
        app.registerReceiver(display, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
        listening = true
    }

    private fun connect() {
        val intent = Intent().setClassName("com.miui.securitycenter", "com.miui.apppredict.service.AiService")
        bound = runCatching { app.bindService(intent, this, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound) return
        service = IAppPredict.Stub.asInterface(binder)
        refresh()
    }

    fun refresh() {
        if (!listening) return
        if (!bound) return connect()
        val target = service ?: return
        app.scope.launch {
            runCatching {
                target.register(app.packageName)
                target.getAppPredictList(app.packageName, callback)
            }.onFailure { Log.w("HomeFolders", "Prediction service unavailable", it) }
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        service = null
    }

    fun release() {
        if (listening) app.unregisterReceiver(display)
        listening = false
        if (bound) app.unbindService(this)
        service = null
        bound = false
        current.value = emptyMap()
    }
}
