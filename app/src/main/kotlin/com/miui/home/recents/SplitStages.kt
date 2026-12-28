package com.miui.home.recents

import android.app.ActivityManager
import android.graphics.Rect
import android.os.Binder
import android.os.Bundle
import android.os.Parcel
import kotlin.math.roundToInt

/** Display-space bounds from SoSc. In states 0 and 1 Home occupies the other stage. */
internal data class SplitStage(
    val root: Rect,
    val bounds: Rect,
    val position: Int,
    val taskId: Int?,
    val minimized: Boolean,
    val resizing: Boolean,
) {
    val stacked get() = bounds.height() < root.height() && bounds.width() == root.width()

    companion object {
        fun from(
            root: Rect, first: Rect, second: Rect, state: Int, taskId: Int?,
            minimized: Boolean, edge: Int, size: Int, resizing: Boolean,
        ): SplitStage? {
            if (state !in 0..1 || root.isEmpty) return null
            val free = if (state == 0) second else first
            val home = if (minimized && size > 0) Rect(root).apply {
                when (edge) {
                    0 -> left += size
                    1 -> top += size
                    2 -> right -= size
                    3 -> bottom -= size
                    else -> set(free)
                }
            } else Rect(free)
            if (!home.intersect(root) || home == root) return null
            return SplitStage(root, home, 1 - state, taskId, minimized, resizing)
        }
    }
}

internal data class SplitPair(
    val root: Rect,
    val first: Rect,
    val second: Rect,
    val firstTask: Int?,
    val secondTask: Int?,
    val minimizedSize: Int,
) {
    fun touchRegion(x: Float): Int {
        if (first.right > second.left || first.isEmpty || second.isEmpty) return 2
        return when {
            x < first.left + first.width() * .86f -> 0
            x > second.left + second.width() * .14f -> 1
            else -> 2
        }
    }
}

internal class SplitSwipe(val pair: SplitPair, val region: Int) {
    val single get() = region == 0 || region == 1
    val closingId get() = if (region == 0) pair.firstTask else pair.secondTask
    val closingBounds get() = if (region == 0) pair.first else pair.second

    // A portrait single-side exit leaves the surviving app in the narrow rail.
    // Shell sends the final bounds after the swipe has already started settling.
    fun recentsBounds(): Rect {
        if (!single) return pair.root
        if (pair.root.width() >= pair.root.height()) return closingBounds
        val splitGap = pair.second.left - pair.first.right
        val remaining = pair.minimizedSize.takeIf { it in 1 until pair.root.width() / 2 }
            ?: (pair.root.width() * .1f + splitGap * .5f).roundToInt()
        return Rect(pair.root).apply {
            if (region == 0) right -= remaining else left += remaining
        }
    }

    fun prediction(goal: SwipeUpTransition.Destination): Int = when {
        goal == SwipeUpTransition.Destination.APP -> 2
        single -> 1 - region
        goal == SwipeUpTransition.Destination.HOME -> -3
        else -> -1
    }
}

/** The original SoSc listener and the multitasking listener use different transaction numbers. */
internal class SplitStages(
    private val multitasking: Boolean,
    private val update: (SplitStages, SplitStage?, SplitPair?, Int, Boolean) -> Unit,
) : Binder(if (multitasking) MULTITASK_LISTENER else SPLIT_LISTENER) {
    private var resizing = false
    private var previous: SplitStage? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(if (multitasking) MULTITASK_LISTENER else SPLIT_LISTENER)
        if (multitasking && (code == 14 || code == 15)) {
            val event = data.readInt()
            val extras = data.readTypedObject(Bundle.CREATOR) ?: return true
            if (code == 14 && event != 0) return true
            val state = if (code == 14) extras.getInt("PreState", -1) else event
            val finished = extras.getBoolean("IsTransitionFinished", true)
            if (state == -1 && !finished && previous != null) return true
            readLayout(state, extras, code == 14 || !finished)
            return true
        }
        val operation = if (multitasking) code else code - 2
        if (operation == 3) {
            resizing = data.readBoolean()
            previous?.let { stage -> update(this, stage.copy(resizing = resizing), null, 1 - stage.position, true) }
            return true
        }
        if (operation != 1 && operation != 2) return true
        val root = data.readTypedObject(Rect.CREATOR) ?: Rect()
        val first = data.readTypedObject(Rect.CREATOR) ?: Rect()
        val second = data.readTypedObject(Rect.CREATOR) ?: Rect()
        val state = data.readInt()
        val prediction = operation == 2
        var leftId: Int? = null
        var rightId: Int? = null
        if (prediction) {
            resizing = data.readBoolean()
        } else {
            leftId = data.readTypedObject(ActivityManager.RunningTaskInfo.CREATOR)?.taskId
            rightId = data.readTypedObject(ActivityManager.RunningTaskInfo.CREATOR)?.taskId
        }
        val minimized = data.readBoolean()
        val edge = data.readInt()
        val size = data.readInt()
        dispatch(root, first, second, state, leftId, rightId, minimized, edge, size, prediction)
        return true
    }

    private fun readLayout(state: Int, extras: Bundle, prediction: Boolean) {
        val root = extras.getParcelable("RootBounds", Rect::class.java) ?: return
        val first = extras.getParcelable("LeftOrTopBounds", Rect::class.java) ?: Rect()
        val second = extras.getParcelable("RightOrBottomBounds", Rect::class.java) ?: Rect()
        val left = extras.getParcelable("LeftOrTopTopTaskInfo", ActivityManager.RunningTaskInfo::class.java)
        val right = extras.getParcelable("RightOrBottomTopTaskInfo", ActivityManager.RunningTaskInfo::class.java)
        dispatch(root, first, second, state, left?.taskId, right?.taskId, extras.getBoolean("Minimized"),
            extras.getInt("mMinimizedPostion", -1), extras.getInt("MinimizedSize"), prediction)
    }

    private fun dispatch(
        root: Rect, first: Rect, second: Rect, state: Int, leftId: Int?, rightId: Int?,
        minimized: Boolean, edge: Int, size: Int, prediction: Boolean,
    ) {
        val occupied = (if (state == 0) leftId else rightId) ?: previous?.takeIf { it.position == 1 - state }?.taskId
        val stage = SplitStage.from(root, first, second, state, occupied, minimized, edge, size, resizing)
        if (state in 0..1 && stage == null) return
        previous = stage
        val pair = if (state == 2 && !root.isEmpty && !first.isEmpty && !second.isEmpty) {
            SplitPair(root, first, second, leftId, rightId, size)
        } else null
        update(this, stage, pair, state, prediction)
    }

    private companion object {
        const val SPLIT_LISTENER = "com.android.wm.shell.sosc.ISoScSplitScreenListener"
        const val MULTITASK_LISTENER = "com.android.wm.shell.multitasking.common.IMultiTaskingStateChangeListener"
    }
}
