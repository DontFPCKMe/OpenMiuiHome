package com.miui.maml

import android.os.Bundle
import com.miui.home.provider.HomeProvider

class MamlProvider : HomeProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "changeLargeIcon" || !trustedCaller()) return null
        app.initialize()
        return Bundle.EMPTY
    }
}
