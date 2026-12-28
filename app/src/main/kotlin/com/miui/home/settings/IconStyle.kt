package com.miui.home.settings

import android.content.Context
import android.content.Intent
import android.os.Process
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.Catalog
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.ui.AppIcon
import com.miui.home.ui.IconLabel
import com.miui.home.ui.Illustration
import com.miui.home.ui.LocalHomeInk
import com.miui.home.ui.LocalPanelBackdrop
import com.miui.home.ui.PreferenceRow
import com.miui.home.ui.PreferencesGroup
import com.miui.home.ui.ToggleSetting
import com.miui.home.ui.wallpaperImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.DropdownArrowEndAction
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPopup
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val ICON_THEMES = "theme://zhuti.xiaomi.com/transfer?path=componentLocal&category=Icon&custom=true&showButton=true&miref=home&miback=true"

internal fun Context.currentIconStyle(): String {
    val theme = Uri.parse("content://com.android.thememanager.theme_provider")
    return runCatching { contentResolver.call(theme, "getUsingIconInfo", null, null)?.getString("iconTitle") }
        .getOrNull()?.takeIf(String::isNotBlank) ?: getString(R.string.default_style)
}

internal class IconColorMenu(private val app: HomeApplication) {
    private val choices = linkedMapOf(
        0 to R.string.icon_default_color,
        0xFFD8E1FC.toInt() to R.string.drawer_blue,
        0xFFB5F2C8.toInt() to R.string.drawer_green,
        0xFFE4DEFC.toInt() to R.string.drawer_purple,
        0xFFF9DEBB.toInt() to R.string.icon_brown,
    )
    private var bounds by mutableStateOf(Rect.Zero)
    private var expanded by mutableStateOf(false)

    @Composable
    fun Preference() {
        BasicComponent(
            title = stringResource(R.string.icon_background_color),
            summary = stringResource(R.string.icon_background_summary),
            endActions = {
                val ink = MiuixTheme.colorScheme.onSurfaceVariantActions
                Row(Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }.alpha(if (expanded) 0f else 1f),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(choices[app.apps.iconBackground] ?: R.string.icon_default_color),
                        modifier = Modifier.padding(end = 8.dp), style = MiuixTheme.textStyles.body2, color = ink)
                    DropdownArrowEndAction(ink)
                }
            },
            onClick = { expanded = true },
        )
    }

    @Composable
    fun Popup() {
        if (bounds.isEmpty) return
        Box(Modifier.fillMaxSize()) {
            GlassDropdownPopup(
                show = expanded,
                onDismissRequest = { expanded = false },
                anchorBounds = bounds.translate(0f, with(LocalDensity.current) { -8.dp.toPx() }),
                backdrop = LocalPanelBackdrop.current,
                sizing = GlassPopupSizing(minWidth = 200.dp, maxWidth = 200.dp),
            ) {
                val selected = app.apps.iconBackground.takeIf { it in choices } ?: 0
                for ((color, label) in choices) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        GlassPopupItem(
                            text = stringResource(label),
                            selected = color == selected,
                            modifier = Modifier.padding(start = 32.dp),
                            onClick = {
                                expanded = false
                                if (color != selected) app.scope.launch {
                                    if (!app.setIconBackground(color)) app.toast(R.string.save_failed)
                                }
                            },
                        )
                        val dot = Modifier.padding(start = 20.dp).size(24.dp)
                        if (color == 0) {
                            Illustration("monochrome_default.png", dot) {
                                Spacer(dot.background(Brush.sweepGradient(choices.keys.drop(1).map { Color(it) }),
                                    ContinuousCapsule))
                            }
                        } else Spacer(dot.background(Color(color), ContinuousCapsule))
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsScreen.IconStyle(state: HomeState, catalog: Catalog) {
    val normal = state.defaultScale
    val current = state.iconScale
    val wallpaper = wallpaperImage()
    val columns = state.workspace.grid.columns
    val entries = remember(catalog, state.hidden, columns) {
        catalog.entries.filter { it.user == Process.myUserHandle() && it.key.key !in state.hidden }.take(columns * 3)
    }
    val captions = state.get(Preference.NO_WORD) != "all"
    val style by remember(this) {
        flow { emit(currentIconStyle()) }.flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(
        initialValue = stringResource(R.string.default_style), minActiveState = Lifecycle.State.RESUMED
    )
    var progress by remember(current, columns) { mutableFloatStateOf(state.iconProgress) }
    val scale = state.iconScaleAt(progress)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(if (state.simple) 1f else 1.125f * columns / 4f).clip(RoundedRectangle(20.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF436DFF), Color(0xFF5BBBFA))))) {
            if (wallpaper != null) Image(wallpaper, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
            val cell = maxWidth * .936f / columns
            val size = if (state.simple) cell * .52f else cell * (scale / normal) * .69f
            val label = with(LocalDensity.current) { (if (state.simple) 20.dp else 12.dp).toPx() }
            CompositionLocalProvider(LocalHomeInk provides Color.White) {
                entries.forEachIndexed { index, entry ->
                    val centerX = maxWidth / 2 + cell * (index % columns - (columns - 1) / 2f)
                    val centerY = maxHeight * ((if (captions) .164f else .195f) + index / columns * .31f)
                    AppIcon(entry, size, Modifier.offset(centerX - size / 2, centerY - size / 2))
                    if (captions) IconLabel(entry.title, label, Modifier.offset(centerX - cell / 2, centerY + size / 2 + 3.dp).width(cell))
                }
            }
        }
        PreferencesGroup {
            PreferenceRow(stringResource(R.string.theme_icons), style) {
                launchSettings(Intent(Intent.ACTION_VIEW, Uri.parse(ICON_THEMES)).setPackage("com.android.thememanager"))
            }
        }
        if (!state.simple) PreferencesGroup {
            SliderPreference(
                title = stringResource(R.string.icon_settings),
                value = progress,
                onValueChange = { progress = it },
                keyPoints = listOf(.5f),
                magnetThreshold = .05f,
                showKeyPoints = true,
                bottomAction = { Spacer(Modifier.height(8.dp)) },
                onValueChangeFinished = { home.set(Preference.SCALE, state.iconScaleAt(progress).toString()) },
            )
        }
        if (BuildConfig.FLAVOR == "standalone") PreferencesGroup {
            ToggleSetting(state, Preference.BADGES, R.string.notification_badges)
            PreferenceRow(stringResource(R.string.notification_access)) {
                launchSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
    }
}
