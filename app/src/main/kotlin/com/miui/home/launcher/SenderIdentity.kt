package com.miui.home.launcher

import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Build

/**
 * Sender identity is a public framework API starting with Android 14.
 * HyperOS on older releases exposes the sender package on Intent instead.
 */
internal val BroadcastReceiver.sentFromUidCompat: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sentFromUid else -1

internal val BroadcastReceiver.sentFromPackageCompat: String?
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sentFromPackage else null

internal fun miuiIntentSender(intent: Intent): String? =
    runCatching { Intent::class.java.getMethod("getSender").invoke(intent) as? String }
        .getOrNull()?.takeIf(String::isNotBlank)
