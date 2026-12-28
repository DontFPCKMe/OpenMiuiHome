package com.miui.home.model.core.russia

import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import com.miui.home.model.core.CategoryProvider
import com.miui.home.provider.HomeProvider

class AppStatusProvider : CategoryProvider() {
    override val status = true
}

class SearchWidgetReplaceProvider : HomeProvider() {
    private val signingCertificate = "ACA405DED8B25CB2E8C6DA69425D2B4307D087C1276FC06AD5942731CCC51DBA".hexToByteArray()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val result = Bundle().apply { putInt("result_code", 90) }
        if (method != "canReplaceWidget" && method != "doReplaceWidget") return result
        val caller = callingPackage ?: return result
        if (caller != "com.yandex.searchapp" && caller != "com.yandex.browser") return result
        if (!app.packageManager.hasSigningCertificate(caller, signingCertificate, PackageManager.CERT_INPUT_SHA256)) {
            return result
        }
        val name = extras?.getString("providerName")
        val token = Binder.clearCallingIdentity()
        try {
            val code = runCatching { app.quickSearchWidgets.replace(name, checkOnly = method == "canReplaceWidget") }
                .getOrDefault(90)
            result.putInt("result_code", code)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        return result
    }
}
