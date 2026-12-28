package com.android.systemui.fsgesture

import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.ui.HomeTheme
import com.miui.home.ui.Illustration
import com.miui.home.ui.MotionIllustration
import com.miui.home.ui.drawContinuousRect
import com.miui.home.ui.launcherDensity
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class Lesson(val title: Int, val hint: Int, val description: Int, val art: String) {
    HOME(R.string.gesture_home, R.string.gesture_hint_home, R.string.gesture_home_description, "home"),
    RECENTS(R.string.gesture_recent, R.string.gesture_hint_recent, R.string.gesture_recent_description, "recents"),
    BACK(R.string.gesture_back, R.string.gesture_hint_back, R.string.gesture_back_description, "back"),
    SWITCH(R.string.gesture_quick, R.string.gesture_hint_quick, R.string.gesture_switch_description, "quick_switch"),
}

open class GestureTutorial : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val hidden = Settings.Global.getInt(contentResolver, "hide_gesture_line", 0) == 1
        val requested = intent.getIntExtra("lesson", 0).coerceIn(Lesson.entries.indices)
        setContent {
            HomeTheme(wallpaper = false) {
                var step by rememberSaveable { mutableIntStateOf(requested) }
                CompositionLocalProvider(LocalDensity provides launcherDensity()) {
                    TutorialPage(step, hidden, { step = it }, ::finish)
                }
            }
        }
    }
}

@Composable
private fun TutorialPage(index: Int, hidden: Boolean, select: (Int) -> Unit, close: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.surface)) {
        val landscape = maxWidth > maxHeight
        val height = maxHeight
        val width = minOf(maxWidth * .80f, maxHeight * .51f, 664.dp)
        Icon(MiuixIcons.Symbol.ChevronBackward.toImageVector(), stringResource(R.string.back),
            Modifier.statusBarsPadding().padding(start = 12.dp, top = 6.dp)
                .size(44.dp).clickable { close() }.padding(10.dp), tint = colors.onSurface)
        Crossfade(Lesson.entries[index], modifier = Modifier.fillMaxSize(), animationSpec = tween(200),
            label = "Tutorial") { lesson ->
            val name = "gesture_tutorial_" + lesson.art + if (hidden) "_gesture_line_hidden" else ""
            val preview = Modifier.width(width).aspectRatio(1820f / 1138f).clip(RoundedRectangle(16.dp))
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.align(Alignment.Center).offset(y = height * if (landscape) -.14f else -.19f)) {
                    MotionIllustration(name, preview) { GuideDrawing(lesson, hidden, preview) }
                }
                Column(Modifier.fillMaxWidth().align(Alignment.Center)
                    .offset(y = height * if (landscape) .105f else .06f).padding(horizontal = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(lesson.title), fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = colors.onSurface)
                    val hint = if (hidden && lesson == Lesson.SWITCH) R.string.gesture_switch_hidden else lesson.description
                    Text(stringResource(hint), fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        color = colors.onSurfaceSecondary)
                }
            }
        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding().align(Alignment.BottomCenter)
            .padding(horizontal = 30.dp, vertical = if (landscape) 6.dp else 35.dp)) {
            if (index > 0) StepLink(Lesson.entries[index - 1], false) { select(index - 1) }
            Spacer(Modifier.weight(1f))
            if (index < Lesson.entries.lastIndex) StepLink(Lesson.entries[index + 1], true) { select(index + 1) }
        }
    }
}

@Composable
private fun StepLink(lesson: Lesson, next: Boolean, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.clickable(onClick = onClick).padding(6.dp),
        horizontalAlignment = if (next) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(if (next) R.string.gesture_next else R.string.gesture_previous),
            fontSize = 16.sp, color = if (next) colors.primary else colors.onSurface)
        Text(stringResource(R.string.gesture_lesson_name, stringResource(lesson.title)),
            fontSize = 14.sp, color = colors.onSurfaceVariantActions)
    }
}

@Composable
internal fun GestureIllustration(lesson: Lesson, hidden: Boolean, tablet: Boolean, modifier: Modifier) {
    val mode = if (isSystemInDarkTheme()) "night" else "day"
    val name = if (tablet) when (lesson) {
        Lesson.HOME -> "to_home"
        Lesson.RECENTS -> "to_recents"
        Lesson.BACK -> "back_to_previous"
        Lesson.SWITCH -> "quick_switch_app"
    } else when (lesson) {
        Lesson.SWITCH -> "app_quick_switch"
        Lesson.RECENTS -> "recent"
        else -> lesson.art
    }
    val suffix = if (hidden) "_without_gs_line" else ""
    val icon = if (tablet) "setting_nav_demo/pad_setting_nav_demo_$mode/ic_navigation_bar_guide_pad_$name$suffix.svg"
        else "setting_nav_demo/setting_nav_demo_$mode/navigation_bar_guide_$name$suffix.svg"
    Illustration(icon, modifier, if (tablet) 544 else 256) { GuideDrawing(lesson, hidden, modifier) }
}

@Composable
private fun GuideDrawing(lesson: Lesson, hidden: Boolean, modifier: Modifier) {
    val loop = rememberInfiniteTransition(label = "Gesture")
    val progress by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing)), label = "Path")
    val color = MiuixTheme.colorScheme.primary
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val t = (progress * 1.38f).coerceAtMost(1f)
        val frame = Color(0xFFBDC3D6)
        val body = Color(0xFFDDE0EB)
        drawContinuousRect(frame, radius = minOf(w, h) * .19f, style = Stroke(3.dp.toPx()))
        if (!hidden) drawLine(frame, Offset(w * .35f, h * .96f), Offset(w * .65f, h * .96f), 2.dp.toPx(), StrokeCap.Round)
        val origin = when (lesson) {
            Lesson.BACK -> Offset(w * .05f, h * .53f)
            Lesson.SWITCH -> Offset(w * .18f, h * .90f)
            else -> Offset(w * .5f, h * .92f)
        }
        val distance = when (lesson) {
            Lesson.BACK -> Offset(w * .48f, 0f)
            Lesson.SWITCH -> Offset(w * .64f, 0f)
            Lesson.RECENTS -> Offset(0f, -h * .34f)
            Lesson.HOME -> Offset(0f, -h * .57f)
        }
        val scale = when (lesson) {
            Lesson.RECENTS -> 1f - t * .25f
            Lesson.HOME -> 1f - t * .75f
            else -> 1f
        }
        val card = Size(w * .83f, h * .74f) * scale
        val position = Offset((w - card.width) / 2, (h - card.height) / 2)
        val shift = if (lesson == Lesson.SWITCH) t * w * .9f else 0f
        if (lesson != Lesson.BACK) {
            drawContinuousRect(body, position + Offset(shift, 0f), card, w * .08f)
            if (lesson == Lesson.RECENTS || lesson == Lesson.SWITCH) {
                drawContinuousRect(body, position + Offset(shift - card.width - w * .04f, 0f), card, w * .08f)
            }
        }
        val point = origin + distance * t
        drawLine(color.copy(.2f), origin, point, minOf(w, h) * .14f, StrokeCap.Round)
        drawCircle(color, w * .079f, point)
    }
}
