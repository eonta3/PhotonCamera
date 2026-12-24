package com.hinnka.mycamera.camera

import kotlin.math.abs
import kotlin.math.roundToLong

internal enum class CineMode { NATIVE, CONTINUOUS, HOLD, POSITIONING, PULL, SETTLING }
internal enum class CineProblem { LENS, PREVIEW }

internal data class CineOptions(
    val speed: Int = 35,
    val sensitivity: Int = 40,
    val delayMs: Int = 400,
    val smoothing: Int = 75,
    val durationMs: Int = 2000,
    val ease: Boolean = true,
    val holdEnd: Boolean = true,
)

internal data class CineUi(
    val available: Boolean = false,
    val mode: CineMode = CineMode.NATIVE,
    val options: CineOptions = CineOptions(),
    val pointA: Float? = null,
    val pointB: Float? = null,
    val manualTarget: Pair<Float, Float>? = null,
    val position: Float? = null,
    val progress: Float = 0f,
    val problem: CineProblem? = null,
) {
    val active get() = mode != CineMode.NATIVE
    val pulling get() = mode == CineMode.POSITIONING || mode == CineMode.PULL || mode == CineMode.SETTLING
    val ready get() = available && pointA != null && pointB != null && abs(pointA - pointB) >= 0.001f
}

internal sealed interface CineAction {
    data object Restore : CineAction
    data object Continuous : CineAction
    data object Stop : CineAction
    data class Mark(val a: Boolean) : CineAction
    data class Seek(val position: Float) : CineAction
    data class Play(val forward: Boolean) : CineAction
    data class Target(val point: Pair<Float, Float>?) : CineAction
    data class Configure(val edit: (CineOptions) -> CineOptions) : CineAction
}

/**
 * Camera-thread only. 0 is infinity and 1 is the closest setting of this lens.
 * Lens metadata is feedback, never the timebase. Use monotonic milliseconds so a
 * 2 second pull takes the same time at 24, 30 or 60 fps, including skipped frames.
 */
internal class CineFocus {
    var ui = CineUi()
        private set
    private var lens = ""
    private var measured: Float? = null
    private val contrast = CineContrast()
    private var now = 0L
    private var lastFrame: Long? = null
    private var paused = false
    private var from = 0f
    private var to = 0f
    private var startedAt = 0L
    private var duration = 0L
    private var ease = 0f
    private var rackStart = 0f
    private var rackEnd = 0f
    private var arrivedAt: Long? = null
    private var settledSince: Long? = null
    private var lastSample = 0L
    private var enabledAt = 0L

    fun reset() {
        lens = ""
        measured = null
        lastFrame = null
        paused = false
        ui = CineUi(options = ui.options)
        contrast.reset()
    }

    fun restore(problem: CineProblem? = null) {
        ui = ui.copy(mode = CineMode.NATIVE, position = null, manualTarget = null,
            progress = 0f, problem = problem)
        contrast.reset()
    }

    fun command(action: CineAction, timeMs: Long) {
        if (action is CineAction.Restore) return restore()
        if (!ui.available) return
        if (action is CineAction.Stop && ui.active) {
            hold(ui.position ?: return)
            return
        }
        if (ui.pulling) return
        val current = ui.position ?: measured ?: return
        when (action) {
            is CineAction.Configure -> ui = ui.copy(options = action.edit(ui.options))
            is CineAction.Mark -> {
                ui = if (action.a) ui.copy(pointA = current) else ui.copy(pointB = current)
            }
            is CineAction.Seek -> if (action.position.isFinite()) hold(action.position.coerceIn(0f, 1f))
            is CineAction.Play -> {
                if (!ui.ready) return
                rackStart = (if (action.forward) ui.pointA else ui.pointB) ?: return
                rackEnd = (if (action.forward) ui.pointB else ui.pointA) ?: return
                ui = ui.copy(mode = CineMode.POSITIONING, position = current, manualTarget = null,
                    progress = 0f, problem = null)
                move(rackStart, (abs(current - rackStart) * 700).roundToLong(), 1f)
            }
            CineAction.Continuous -> {
                ui = ui.copy(mode = CineMode.CONTINUOUS, position = current, manualTarget = null,
                    progress = 0f, problem = null)
                enabledAt = timeMs
                lastSample = now
                contrast.reset()
                move(current, 0L, 0f)
            }
            is CineAction.Target -> if (ui.mode == CineMode.CONTINUOUS) {
                ui = ui.copy(manualTarget = action.point)
                enabledAt = timeMs
                lastSample = now
                contrast.reset()
                move(current, 0L, 0f)
            }
            else -> Unit
        }
    }

    private fun hold(position: Float) {
        ui = ui.copy(mode = CineMode.HOLD, position = position, manualTarget = null,
            progress = 0f, problem = null)
        move(position, 0L, 0f)
    }

    private fun move(target: Float, ms: Long, smooth: Float) {
        from = requireNotNull(ui.position)
        to = target.coerceIn(0f, 1f)
        duration = ms.coerceAtLeast(0L)
        ease = smooth.coerceIn(0f, 1f)
        startedAt = now
        arrivedAt = null
        settledSince = null
    }

    fun sample(image: CineSample, capturedAtMs: Long) {
        if (ui.mode != CineMode.CONTINUOUS || paused || capturedAtMs < enabledAt) return
        lastSample = now
        val stable = settledSince ?: return
        // Rendering and EIS lookahead can trail the capture result.
        val frame = lastFrame ?: return
        if (now - stable < 100L || capturedAtMs < frame - (now - stable) + 80L) return
        val current = ui.position ?: return
        val options = ui.options
        val goal = contrast.observe(now, current, image, options) ?: return
        val rangePerSecond = 0.12f + 1.38f * options.speed / 100f
        val smooth = options.smoothing / 100f
        val ms = (1000f * abs(goal - current) * (1f + 0.5f * smooth) / rangePerSecond)
            .roundToLong().coerceAtLeast(45L)
        move(goal, ms, smooth)
    }

    fun frame(
        timeMs: Long, lensId: String, actual: Float?, manual: Boolean, moving: Boolean, isPaused: Boolean,
    ) {
        if (lensId != lens) {
            reset()
            lens = lensId
        }
        val delta = lastFrame?.let { (timeMs - it).coerceAtLeast(0L) } ?: 0L
        lastFrame = timeMs
        if (!paused && !isPaused) now += delta
        paused = isPaused
        measured = actual?.takeIf { it.isFinite() && it >= 0f }?.coerceAtMost(1f)
        if (!ui.active) {
            val supported = measured != null
            if (ui.available != supported) ui = ui.copy(available = supported)
            return
        }
        if (paused) {
            settledSince = null
            return
        }
        if (ui.mode == CineMode.CONTINUOUS && now - lastSample > 3000L) {
            return restore(CineProblem.PREVIEW)
        }
        val t = if (duration == 0L) 1f else ((now - startedAt).toFloat() / duration).coerceIn(0f, 1f)
        val shaped = t + (t * t * (3f - 2f * t) - t) * ease
        val position = if (t == 1f) to else from + (to - from) * shaped
        if (ui.position != position || ui.mode == CineMode.PULL) {
            ui = ui.copy(position = position, progress = if (ui.mode == CineMode.PULL) t else ui.progress)
        }
        if (t < 1f) return
        if (ui.mode == CineMode.PULL) ui = ui.copy(mode = CineMode.SETTLING)
        val arrival = arrivedAt ?: now.also { arrivedAt = it }
        val inPlace = manual && !moving && measured?.let { abs(it - to) <= 0.012f } == true
        if (!inPlace) {
            settledSince = null
            if (now - arrival > 1800L) restore(CineProblem.LENS)
            return
        }
        arrivedAt = now
        val stable = settledSince ?: now.also { settledSince = it }
        if (now - stable < 50L) return
        when (ui.mode) {
            CineMode.POSITIONING -> {
                ui = ui.copy(mode = CineMode.PULL)
                move(rackEnd, ui.options.durationMs.toLong(), if (ui.options.ease) 1f else 0f)
            }
            CineMode.SETTLING -> if (ui.options.holdEnd) hold(rackEnd) else restore()
            else -> Unit
        }
    }
}
