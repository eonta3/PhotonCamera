package com.hinnka.mycamera.camera

import kotlin.math.abs

private class Rig {
    val focus = CineFocus()
    var time = 0L
    var lens = "main"
    val ui get() = focus.ui
    fun tick(ms: Int = 20, paused: Boolean = false, manual: Boolean = ui.active, actual: Float? = ui.position ?: 0.3f) {
        time += ms
        focus.frame(time, lens, actual, manual, moving = false, isPaused = paused)
    }
    fun action(a: CineAction) = focus.command(a, time)
    fun setMarks() {
        tick()
        action(CineAction.Seek(0.2f))
        action(CineAction.Mark(true))
        action(CineAction.Seek(0.8f))
        action(CineAction.Mark(false))
        check(ui.ready)
    }
    fun approach(forward: Boolean = true) {
        action(CineAction.Play(forward))
        check(ui.mode == CineMode.POSITIONING)
        repeat(60) {
            tick()
            if (ui.mode == CineMode.PULL) return
        }
        error("No confirmed starting position")
    }
    fun expectPosition(value: Float, tolerance: Float = 0.0001f) {
        check(abs(checkNotNull(ui.position) - value) < tolerance) { "Expected $value at $time ms, got $ui" }
    }
}

private fun verifyPulls() {
    for (fps in listOf(24, 30, 50, 60)) for (forward in listOf(true, false)) for (ease in listOf(true, false)) {
        val rig = Rig()
        rig.setMarks()
        rig.action(CineAction.Configure { it.copy(ease = ease) })
        rig.approach(forward)
        val start = rig.time
        var last = checkNotNull(rig.ui.position)
        for (i in 1..(2 * fps)) {
            val ms = i * 1000 / fps
            rig.tick((start + ms - rig.time).toInt())
            val t = ms / 2000f
            val k = if (ease) t * t * (3 - 2 * t) else t
            rig.expectPosition(if (forward) 0.2f + 0.6f * k else 0.8f - 0.6f * k)
            val current = checkNotNull(rig.ui.position)
            check(if (forward) current >= last else current <= last)
            last = current
        }
        check(rig.ui.mode == CineMode.SETTLING)
        repeat(6) { rig.tick() }
        check(rig.ui.mode == CineMode.HOLD)
        rig.expectPosition(if (forward) 0.8f else 0.2f)
    }
    println("PASS 16 timed pulls, both directions, linear and ease, 24/30/50/60 fps")
}

private fun verifyControls() = with(Rig()) {
    tick(actual = null)
    check(!ui.available)
    action(CineAction.Continuous)
    check(!ui.active)
    setMarks()
    action(CineAction.Configure { it.copy(holdEnd = false, durationMs = 500) })
    approach()
    tick(250)
    expectPosition(0.5f)
    tick(4000, paused = true)
    tick()
    expectPosition(0.5f)
    tick(250)
    repeat(6) { tick() }
    check(!ui.active)
    approach(false)
    tick(150)
    action(CineAction.Stop)
    val stopped = checkNotNull(ui.position)
    tick(600)
    expectPosition(stopped)
    action(CineAction.Restore)
    check(!ui.active && ui.ready)
    approach()
    lens = "tele"
    tick()
    check(!ui.active && ui.pointA == null && ui.pointB == null)
    action(CineAction.Seek(-1f))
    expectPosition(0f)
    action(CineAction.Seek(2f))
    expectPosition(1f)
    repeat(120) { tick(manual = false, actual = 0.1f) }
    check(!ui.active && ui.problem == CineProblem.LENS)
    action(CineAction.Continuous)
    tick(3200)
    check(!ui.active && ui.problem == CineProblem.PREVIEW)
    println("PASS unavailable lens, pause, restore, stop, lens switch, clamping, missing lens/preview feedback")
}

private fun verifyContrast() {
    val flat = CineSample.measure(IntArray(4096) { 0x707070 }, 64)
    val edges = CineSample.measure(IntArray(4096) { if (it % 2 == 0) 0xffffff else 0 }, 64)
    check(flat.sharpness == 0f && edges.sharpness > 0.1f)
    val rig = Rig()
    rig.tick()
    rig.action(CineAction.Continuous)
    var peak = 0.60f
    fun simulate(ms: Int, blank: Boolean = false) {
        repeat(ms / 20) {
            rig.tick()
            if (rig.time % 100 == 0L) {
                val position = checkNotNull(rig.ui.position)
                val score = 1f / (1f + 80f * (position - peak) * (position - peak))
                rig.focus.sample(if (blank) flat else CineSample(score, FloatArray(16)), rig.time)
            }
        }
    }
    simulate(400)
    rig.expectPosition(0.30f)
    simulate(6500)
    rig.expectPosition(peak, 0.06f)
    val locked = checkNotNull(rig.ui.position)
    peak = 0.2f
    simulate(200)
    peak = 0.60f
    simulate(800)
    rig.expectPosition(locked)
    peak = 0.28f
    simulate(7500)
    rig.expectPosition(peak, 0.06f)
    val last = checkNotNull(rig.ui.position)
    simulate(3000, blank = true)
    rig.expectPosition(last)
    check(rig.ui.mode == CineMode.CONTINUOUS)
    println("PASS image metric, delayed response, transient rejection, near/far tracking, low texture hold")
}

fun main() {
    verifyPulls()
    verifyControls()
    verifyContrast()
}
