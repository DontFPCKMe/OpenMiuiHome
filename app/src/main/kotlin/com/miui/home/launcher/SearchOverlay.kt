package com.miui.home.launcher

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.miui.home.BuildConfig
import com.miui.home.home

internal const val SEARCH_PACKAGE = "com.android.quicksearchbox"

internal class SearchOverlay(launcher: Launcher, private val localSearch: () -> Unit) :
    LauncherOverlayConnection(launcher, SEARCH_PACKAGE) {
    var active by mutableStateOf(false)
        private set
    private var pending = false
    private val backup = Runnable { openActivityIfPending() }
    private val losses = ArrayDeque<Long>()
    private var disabledUntil = 0L
    private val systemSupportsWindow by lazy {
        val version = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("getInt", String::class.java, Integer.TYPE)
                .invoke(null, "ro.mi.os.version.code", 0) as Int
        }.getOrDefault(0)
        version >= 3 && launcher.getSystemService(ActivityManager::class.java)?.isLowRamDevice == false
    }

    private fun supportsWindow(): Boolean {
        if (!launcher.primary || BuildConfig.FLAVOR != "system" || !systemSupportsWindow ||
            launcher.isInMultiWindowMode || SystemClock.elapsedRealtime() < disabledUntil) return false
        val resolver = launcher.contentResolver
        if (Settings.System.getInt(resolver, "key_open_from_home_down_overlay", 1) == 0) return false
        return runCatching {
            val info = launcher.packageManager.getApplicationInfo(SEARCH_PACKAGE, PackageManager.GET_META_DATA)
            info.enabled && info.metaData?.getBoolean("supportOpenByWindow") == true
        }.getOrDefault(false)
    }

    fun resume() {
        state(3)
        if (Settings.System.getInt(launcher.contentResolver, "key_is_search_support_keep_alive", 0) == 1 &&
            supportsWindow()) connect()
    }

    fun pause() {
        cancelPending()
        state(1)
    }

    fun open() {
        if (active || pending) return
        launcher.home.transitions.finishIconReturns()
        pending = true
        if (!supportsWindow() || !connect(boost = true)) {
            openActivityIfPending()
            return
        }
        // OpenSearchUtil starts one activity backup even while the service is reconnecting.
        launcher.window.decorView.postDelayed(backup, 1_000)
        if (ready) onReady()
    }

    override fun onReady() {
        if (pending && !send { openOverlay(1) }) openActivityIfPending()
    }

    override fun onProgress(progress: Float, finished: Boolean) {
        if (finished) {
            active = progress >= .5f
            if (active) cancelPending()
        }
    }

    private fun cancelPending() {
        if (!pending) return
        pending = false
        launcher.window.decorView.removeCallbacks(backup)
    }

    private fun openActivityIfPending() {
        if (!pending) return
        cancelPending()
        if (active || launcher.isDestroyed || !launcher.hasWindowFocus() || launcher.home.overview.value) return
        openFromDock()
    }

    fun openFromDock() {
        val intent = Intent(Intent.ACTION_SEARCH, Uri.parse("qsb://query?ref=home_down"))
            .setPackage(SEARCH_PACKAGE)
            .putExtra("search_bar_target", "")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (!launcher.open(intent)) localSearch()
    }

    override fun onConnectionLost() {
        val now = SystemClock.elapsedRealtime()
        losses.addLast(now)
        while (losses.isNotEmpty() && now - losses.first() > 180_000L) losses.removeFirst()
        if (losses.size >= 10) {
            disabledUntil = now + 86_400_000L
            release()
        }
        openActivityIfPending()
    }

    override fun reconnect() {
        if (supportsWindow()) connect()
    }

    override fun reset() {
        active = false
    }

    fun handleHomeIntent(intent: Intent): Boolean {
        if (!active && !pending) return false
        cancelPending()
        return send { onNewIntent(intent) }
    }

    fun close() {
        if (!active && !pending) return
        cancelPending()
        send { closeOverlay(1) }
    }
}
