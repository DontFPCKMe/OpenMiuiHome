package com.miui.home.isolate.provision

import android.app.Service
import android.content.Intent
import android.os.RemoteCallbackList
import com.android.settings.aidl.ISetupWizard
import com.android.settings.aidl.ISetupWizardCallback
import com.miui.home.home
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SetupWizardCompletedService : Service() {
    private val callbacks = RemoteCallbackList<ISetupWizardCallback>()
    private val binder = object : ISetupWizard.Stub() {
        override fun sendMessage(message: String?) {
            when (message) {
                "setupWizardCompleted" -> home.initialize()
                "launcherFinishLoading" -> home.scope.launch {
                    home.state.filterNotNull().first()
                    val count = callbacks.beginBroadcast()
                    try {
                        repeat(count) { index ->
                            runCatching { callbacks.getBroadcastItem(index).onMessageReceived("notifyLauncherReady") }
                                .onFailure { android.util.Log.d("HomeSetup", "Setup callback disconnected") }
                        }
                    } finally {
                        callbacks.finishBroadcast()
                    }
                }
            }
        }

        override fun registerCallback(callback: ISetupWizardCallback?) {
            callback?.let { callbacks.register(it) }
        }

        override fun unregisterCallback(callback: ISetupWizardCallback?) {
            callback?.let { callbacks.unregister(it) }
        }
    }

    override fun onBind(intent: Intent) = binder.asBinder()

    override fun onDestroy() {
        callbacks.kill()
        super.onDestroy()
    }
}
