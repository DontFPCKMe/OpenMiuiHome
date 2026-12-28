package com.miui.home.widget

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

internal data class Keyframe(val time: Long, val value: Float, val easing: String = "")

internal fun interpolate(frames: List<Keyframe>, elapsed: Long, repeat: Boolean): Float {
    if (frames.isEmpty()) return 0f
    val end = frames.last().time
    val position = if (repeat && end > 0 && elapsed > 0) elapsed % end else elapsed
    if (position <= frames.first().time) return frames.first().value
    val next = frames.indexOfFirst { it.time > position }
    if (next < 1) return frames.last().value
    val from = frames[next - 1]
    val to = frames[next]
    val t = (position - from.time).toFloat() / (to.time - from.time)
    val phase = when (from.easing.lowercase()) {
        "sineeasein" -> 1f - cos(PI * t / 2).toFloat()
        "sineeaseout" -> sin(PI * t / 2).toFloat()
        "sineeaseinout" -> .5f - .5f * cos(PI * t).toFloat()
        "quadeasein" -> t * t
        "quadeaseout" -> 1f - (1f - t).pow(2)
        "quadeaseinout" -> if (t < .5f) 2 * t * t else 1f - (-2f * t + 2f).pow(2) / 2
        "cubiceasein" -> t.pow(3)
        "cubiceaseout" -> 1f - (1f - t).pow(3)
        "cubiceaseinout" -> if (t < .5f) 4 * t.pow(3) else 1f - (-2f * t + 2f).pow(3) / 2
        "quarteasein" -> t.pow(4)
        "quarteaseout" -> 1f - (1f - t).pow(4)
        "quinteaseout" -> 1f - (1f - t).pow(5)
        "expoeaseout" -> 1f - 2f.pow(-10f * t)
        else -> t
    }
    return from.value + (to.value - from.value) * phase
}
