package com.miui.home.ui

import android.app.KeyguardManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.Gadget
import com.miui.home.model.Item
import com.miui.home.model.internationalBuild
import com.miui.home.recents.RecentMemory
import com.miui.home.recents.recentMemory
import com.miui.home.widget.GOOGLE_SEARCH
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.Symbol

private fun Context.clearMemory(power: Boolean): Boolean = runCatching {
    if (power) {
        val config = Class.forName("miui.process.ProcessConfig")
        val policy = config.getConstructor(Integer.TYPE).newInstance(2)
        Class.forName("miui.process.ProcessManager").getMethod("kill", config).invoke(null, policy) == true
    } else {
        sendBroadcast(Intent("com.android.systemui.taskmanager.Clear"))
        true
    }
}.onFailure { Log.w("HomeGadget", "Memory cleanup unavailable", it) }.getOrDefault(false)

private fun Context.showClearResult(before: RecentMemory, after: RecentMemory) {
    val released = before.usedMiB - after.usedMiB
    val result = when {
        released <= 0 -> getString(R.string.memory_clear_nothing_result)
        released > 1024 -> getString(R.string.memory_clear_result_giga, released / 1024f)
        else -> getString(R.string.memory_clear_result_mega, released)
    }
    Toast.makeText(this, result, Toast.LENGTH_SHORT).show()
}

@Composable
internal fun MemoryGadget(ui: Interactions, item: Item, modifier: Modifier) {
    val context = ui.activity
    val scope = rememberCoroutineScope()
    val power = item.gadget == Gadget.PowerClear
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED) && ui.activePage == item.cell.screen &&
        (item.onDesktop || ui.launcherState.stackTop(item.cell.container)?.id == item.id)
    var clearing by remember { mutableStateOf(false) }
    val percent = remember { Animatable(0f) }
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(active, clearing) {
        if (active && !clearing) {
            while (true) {
                val memory = withContext(Dispatchers.IO) { context.recentMemory() }
                percent.snapTo(memory.percent.toFloat())
                delay(5000)
            }
        }
    }
    fun clear() {
        if (!active || clearing || ui.editing || context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        clearing = true
        scope.launch {
            try {
                val before = withContext(Dispatchers.IO) { context.recentMemory() }
                if (!withContext(Dispatchers.IO) { context.clearMemory(power) }) {
                    ui.home.toast(R.string.not_available)
                    return@launch
                }
                launch {
                    sweep.snapTo(0f)
                    sweep.animateTo(1f, tween(1000, easing = LinearEasing))
                }
                percent.animateTo(0f, tween(1000, easing = LinearEasing))
                val after = withContext(Dispatchers.IO) { context.recentMemory() }
                percent.animateTo(after.percent.toFloat(), tween(1000, easing = LinearEasing))
                context.showClearResult(before, after)
            } finally {
                clearing = false
            }
        }
    }
    val title = itemTitle(item)
    val label = stringResource(R.string.usage_percent, percent.value.toInt())
    val metrics = ui.geometry
    val size = (metrics.icon / metrics.density).dp
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = title }.pressScale(::clear),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size).background(Color.White, RoundedRectangle(size * (16f / 60))),
            contentAlignment = Alignment.Center) {
            ClearArtwork(power) { sweep.value }
        }
        if (metrics.showMemoryLabel) {
            Spacer(Modifier.height((metrics.labelGap / metrics.density).dp))
            IconLabel(label, metrics.text, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ClearArtwork(power: Boolean, progress: () -> Float) {
    val context = LocalContext.current.applicationContext
    val images by produceState(emptyList<android.graphics.Bitmap>(), power) {
        value = withContext(Dispatchers.IO) {
            val files = if (power) listOf("gadget_power_clear_icon") else
                (0..28).map { "gadget_clear_broom_" + it.toString().padStart(5, '0') }
            files.mapNotNull { FactoryArt.bitmap(context, "gadget/$it.webp", 168) }
        }
    }
    val frames = images
    if (frames.isEmpty()) {
        Symbol(MiuixIcons.Symbol.MemoryFunction, null, Modifier.fillMaxSize(.42f),
            tint = if (power) Color(0xFFFF5D5D) else Color(0xFF00D176))
    } else {
        val image = frames[(progress() * frames.lastIndex).toInt()]
        Image(image.asImageBitmap(), null, Modifier.fillMaxSize())
    }
}

@Composable
internal fun SearchGadget(ui: Interactions, item: Item, modifier: Modifier) {
    if (!internationalBuild) return
    val catalog by ui.home.catalog.collectAsStateWithLifecycle()
    val google = catalog.first(GOOGLE_SEARCH) != null
    val style = item.gadget == Gadget.GoogleSearch
    val label = stringResource(R.string.search)
    val voice = stringResource(R.string.gadget_voice_search)
    val unit = ui.geometry.unit / ui.geometry.density
    fun search(action: String) {
        if (!google || !ui.activity.open(Intent(action).setPackage(GOOGLE_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            ui.showSearch()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxWidth().height((44 * unit).dp).background(Color.White, ContinuousCapsule)
            .semantics { contentDescription = label }.pressScale { search(SearchManager.INTENT_ACTION_GLOBAL_SEARCH) }
            .padding(horizontal = (8 * unit).dp), verticalAlignment = Alignment.CenterVertically) {
            val file = if (style) "gadget_google_search_google_btn_n" else "gadget_common_global_search_icon"
            val size = Modifier.size((36 * unit).dp)
            Illustration("gadget/$file.webp", size) {
                Symbol(MiuixIcons.Symbol.Search, null, size, tint = Color.Gray)
            }
            if (style && google) {
                Spacer(Modifier.weight(1f))
                Box(size.semantics { contentDescription = voice }.pressScale {
                    search(RecognizerIntent.ACTION_WEB_SEARCH)
                }) {
                    Illustration("gadget/gadget_google_search_voice_btn_n.webp", Modifier.fillMaxSize()) {
                        Symbol(MiuixIcons.Symbol.Mic, null, size, tint = Color.Gray)
                    }
                }
            }
        }
    }
}
