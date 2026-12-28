package com.miui.home.ui

import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.AppEntry
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.packageName
import com.miui.home.model.parsedIntent
import com.miui.home.widget.DeliveryData
import com.miui.home.widget.HostedWidget
import com.miui.home.widget.Suggestion
import com.miui.home.widget.SystemMamlWidget
import com.miui.home.widget.ThemeWidget
import com.miui.home.widget.Weather
import com.miui.home.widget.WeatherCard
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun SuggestionWidget(
    ui: Interactions, item: Item, now: LocalDateTime, weather: Weather?, modifier: Modifier,
) {
    val state = ui.launcherState
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycle.isAtLeast(Lifecycle.State.STARTED) && item.cell.screen == ui.activePage &&
        (item.onDesktop || state.stackTop(item.cell.container)?.id == item.id)
    val service = ui.home.serviceDelivery
    val catalog by ui.home.catalog.collectAsStateWithLifecycle()
    val medium = item.spanX >= 4
    var data by remember(item.id, item.spanX, item.spanY) { mutableStateOf(DeliveryData()) }
    LaunchedEffect(service, item.id, item.spanX, item.spanY, visible) {
        if (visible) service.observe(item.spanX, item.spanY).collect { data = it }
    }
    val apps = remember(catalog, state.hidden, state.workspace, item.cell.screen, medium, data) {
        val hidden = catalog.hidden(state)
        val available = catalog.entries.filter { it.user == Process.myUserHandle() && it.key.key !in hidden }
            .associateBy(AppEntry::packageName)
        val excluded = state.workspace.items.asSequence().filter {
            it.inDock || it.onDesktop && it.cell.screen == item.cell.screen && it.type == ItemType.APP
        }.mapNotNull(Item::packageName).toSet()
        data.recommendations(medium, available.keys, excluded).map { available.getValue(it.packageName) to it }
    }
    BoxWithConstraints(modifier) {
        val radius = workspaceRadius(item, maxWidth, maxHeight)
        val unit = ui.geometry.unit / ui.geometry.density
        if (medium) {
            val edge = maxWidth * (10f / 344f)
            val gridWidth = maxWidth * (160f / 344f)
            WorkspaceGlass(Modifier.fillMaxSize(), radius) {
                if (data.cards.isEmpty()) {
                    SuggestionGrid(ui, item, apps, 5, Modifier.fillMaxSize())
                } else {
                    Row(Modifier.fillMaxSize().padding(edge)) {
                        SuggestionCarousel(ui, item, data.cards, now, weather, (radius - edge).coerceAtLeast(0.dp),
                            Modifier.weight(1f).fillMaxHeight(), gutter = edge * 2, visible = visible)
                        SuggestionGrid(ui, item, apps, 3, Modifier.width(gridWidth).fillMaxHeight())
                    }
                }
            }
        } else if (data.cards.isEmpty()) {
            WorkspaceGlass(Modifier.fillMaxSize(), radius) {
                SuggestionGrid(ui, item, apps, 2, Modifier.fillMaxSize().padding((15 * unit).dp))
            }
        } else {
            // ServiceDeliveryRuleEngine already puts the app-suggest MAML in the 2x2 carousel.
            SuggestionCarousel(ui, item, data.cards, now, weather, radius, Modifier.fillMaxSize(),
                gutter = 0.dp, visible = visible)
        }
    }
}

@Composable
private fun SuggestionGrid(
    ui: Interactions, item: Item, apps: List<Pair<AppEntry, Suggestion>>, columns: Int, modifier: Modifier,
) {
    val rows = if (columns == 3) 3 else 2
    val unit = ui.geometry.unit / ui.geometry.density
    BoxWithConstraints(modifier) {
        val hGap = when (columns) {
            2 -> 15f
            3 -> 14f
            else -> 12f
        } * unit
        val vGap = if (columns == 2) 11.5f * unit else 7 * unit
        val inset = if (columns == 5) (24 * unit).dp else 0.dp
        val gapX = hGap.dp
        val gapY = vGap.dp
        val column = (maxWidth - inset * 2 - gapX * (columns - 1)) / columns
        val row = (maxHeight - inset * 2 - gapY * (rows - 1)) / rows
        val side = minOf(row, column).coerceAtLeast(0.dp)
        apps.forEachIndexed { i, (entry, suggestion) ->
            key(entry.key) {
                val x = inset + (column + gapX) * (i % columns) + (column - side) / 2
                val y = inset + (row + gapY) * (i / columns) + (row - side) / 2
                AppIcon(entry, side, Modifier.offset(x, y).semantics { contentDescription = entry.title }.pressScale {
                    if (!ui.editing) {
                        val link = suggestion.actionUrl?.let { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }
                        val target = link?.setPackage(entry.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ?: Intent.makeMainActivity(entry.key.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ui.openWidget(item, entry.packageName, target)
                    }
                }, dynamic = false)
            }
        }
    }
}

@Composable
private fun SuggestionCarousel(
    ui: Interactions, owner: Item, cards: List<Item>, now: LocalDateTime, weather: Weather?,
    radius: Dp, modifier: Modifier, gutter: Dp, visible: Boolean,
) {
    val count = cards.size
    if (count == 0) return
    val pager = rememberPagerState { count }
    var show by remember { mutableStateOf(true) }
    val moving = pager.isScrollInProgress
    val compact = gutter == 0.dp
    LaunchedEffect(visible, moving, count) {
        if (!visible) return@LaunchedEffect
        show = true
        if (compact && !moving) {
            delay(3000)
            show = false
        }
    }
    val opacity by animateFloatAsState(if (show) 1f else 0f, tween(180), label = "Suggestion indicator")
    val description = stringResource(R.string.carousel_switch)
    Box(modifier) {
        VerticalPager(pager, Modifier.fillMaxSize().padding(end = gutter)
            .clip(RoundedRectangle(radius)).semantics { if (count > 1) contentDescription = description },
            userScrollEnabled = !ui.editing && visible && count > 1) { page ->
            val card = cards.getOrNull(page) ?: return@VerticalPager
            key(card.intent, card.provider) {
                val member = remember(card, owner) {
                    val weatherId = owner.parsedIntent()?.getIntExtra("service_delivery_weather_local_id", 0) ?: 0
                    card.copy(id = owner.id, cell = owner.cell,
                        widgetId = if (weatherId > 0 && card.isWeather()) weatherId else owner.widgetId)
                }
                val active = visible && page == pager.currentPage
                val box = Modifier.fillMaxSize().clip(RoundedRectangle(radius))
                if (card.type == ItemType.WIDGET) {
                    DeliveredAppWidget(ui, member, box, active)
                } else {
                    val bounds = ui.geometry.desktopBounds(member, true)
                    val content = box.layout { measurable, constraints ->
                        val outerWidth = constraints.maxWidth
                        val outerHeight = constraints.maxHeight
                        val w = bounds.width.roundToInt().coerceAtLeast(1)
                        val h = bounds.height.roundToInt().coerceAtLeast(1)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(outerWidth, outerHeight) {
                            placeable.placeWithLayer(0, 0) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = outerWidth.toFloat() / w
                                scaleY = outerHeight.toFloat() / h
                            }
                        }
                    }
                    val scale = if (compact) 1f else (bounds.height - gutter.value * ui.geometry.density) / bounds.height
                    SystemMamlWidget(ui, member, content, pageVisible = active,
                        corner = radius / scale.coerceIn(.1f, 1f)) { fallback, loading ->
                        if (member.isWeather()) {
                            WeatherCard(weather, fallback.pressScale { ui.openWidget(owner, "com.miui.weather2") })
                        } else if (!loading) ThemeWidget(ui, member, now, weather, fallback)
                    }
                }
            }
        }
        if (count > 1) {
            val unit = ui.geometry.unit / ui.geometry.density
            val width = if (compact) (25 * unit).dp else gutter
            Canvas(Modifier.align(Alignment.CenterEnd).width(width).fillMaxHeight().graphicsLayer { alpha = opacity }) {
                val dot = (2.5f * unit).dp.toPx().coerceAtMost(size.height / (count * 4))
                val step = dot * 3.7f
                val active = pager.currentPage + pager.currentPageOffsetFraction
                repeat(count) { index ->
                    val center = Offset(center.x, center.y + step * (index - (count - 1) / 2f))
                    val weight = (1f - kotlin.math.abs(index - active)).coerceIn(0f, 1f)
                    drawCircle(Color.White.copy(.18f + .82f * weight), dot, center)
                    drawCircle(Color.White.copy(.52f), dot, center, style = Stroke(dot * .13f))
                }
            }
        }
    }
}

@Composable
private fun DeliveredAppWidget(ui: Interactions, item: Item, modifier: Modifier, active: Boolean) {
    val service = ui.home.serviceDelivery
    val host = service.host
    DisposableEffect(host) {
        host.attach()
        onDispose { host.detach() }
    }
    val bound by produceState<Item?>(null, item, host) {
        var attached: Item? = null
        try {
            withContext(Dispatchers.IO) {
                attached = runCatching { service.bind(item) }.onFailure {
                    Log.w("HomeDelivery", "Binding the suggested widget failed", it)
                }.getOrNull()
            }
            value = attached
            awaitCancellation()
        } finally {
            attached?.let { widget ->
                withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { service.release(widget.widgetId) }
                        .onFailure { Log.w("HomeDelivery", "Releasing the suggested widget failed", it) }
                }
            }
        }
    }
    BoxWithConstraints(modifier) {
        bound?.let { HostedWidget(it, ui.activity.widgets, maxWidth, maxHeight, Modifier.fillMaxSize(), active, host, ui.geometry) }
    }
}
