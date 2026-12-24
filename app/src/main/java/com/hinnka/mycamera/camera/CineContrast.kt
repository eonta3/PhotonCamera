package com.hinnka.mycamera.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** An observation from the ungraded preview. No image is retained. */
internal data class CineSample(val sharpness: Float, val tiles: FloatArray) {
    fun difference(other: CineSample): Float {
        var delta = 0f
        for (i in tiles.indices) delta += abs(tiles[i] - other.tiles[i])
        return delta / tiles.size
    }

    companion object {
        // The input is scratch space. Convert in place to luma, then compare fine
        // detail separately from the coarse scene layout (to reject brief occlusions).
        fun measure(argb: IntArray, size: Int): CineSample {
            require(size >= 8 && size % 4 == 0 && argb.size >= size * size)
            val tiles = FloatArray(16)
            var sum = 0L
            for (y in 0 until size) for (x in 0 until size) {
                val i = y * size + x
                val c = argb[i]
                val luma = (54 * ((c ushr 16) and 255) + 183 * ((c ushr 8) and 255) +
                    19 * (c and 255)) ushr 8
                argb[i] = luma
                tiles[4 * (y * 4 / size) + x * 4 / size] += luma.toFloat()
                sum += luma
            }
            val mean = sum.toFloat() / (size * size)
            for (i in tiles.indices) tiles[i] = tiles[i] * 16f / (size * size) - mean
            var energy = 0L
            for (y in 1 until size - 1) for (x in 1 until size - 1) {
                val i = y * size + x
                val edge = 4 * argb[i] - argb[i - 1] - argb[i + 1] - argb[i - size] - argb[i + size]
                energy += edge * edge
            }
            val rms = sqrt(energy.toDouble()).toFloat() / (size - 2)
            return CineSample(rms / (mean + 32f), tiles)
        }
    }
}

/**
 * Contrast AF on a normalized lens range. Focus distance in a Camera2 result is
 * the position the lens reached, never an independent estimate of subject depth.
 * Compare settled images on either side, then walk toward increasing contrast.
 */
internal class CineContrast {
    private var reference: CineSample? = null
    private var previous: CineSample? = null
    private var changedSince: Long? = null
    private var best = 0f
    private var peak = 0f
    private var direction = 1
    private var stride = 0f
    private var probes = 0
    private var climbing = false
    private var retryAt = 0L
    private var acquiring = true

    fun reset() {
        reference = null
        previous = null
        changedSince = null
        probes = 0
        retryAt = 0L
        acquiring = true
    }

    // Called only when the previous lens request is visible in the preview.
    fun observe(at: Long, position: Float, image: CineSample, options: CineOptions): Float? {
        val sensitivity = options.sensitivity / 100f
        val threshold = 0.42f - 0.32f * sensitivity
        val score = image.sharpness
        val last = previous
        previous = image
        if (last != null && image.difference(last) > 28f) {
            // A cut or fast pan invalidates both sides of a contrast comparison.
            reset()
            previous = image
            return null
        }
        if (score < 0.006f) {
            // A blank wall offers no direction. Do not sweep the full lens range.
            if (probes > 0) return finish(at, image)
            changedSince = null
            return null
        }
        if (probes == 0) {
            val base = reference
            if (base == null) reference = image
            val changed = acquiring || (base != null &&
                (score < base.sharpness * (1f - threshold) ||
                    image.difference(base) > 8f + threshold * 38f))
            if (!changed || at < retryAt) {
                changedSince = null
                return null
            }
            val start = changedSince ?: at.also { changedSince = it }
            if (at - start < options.delayMs) return null
            best = position
            peak = score
            stride = 0.025f + sensitivity * 0.025f
            if (position + stride > 1f) direction = -1
            if (position - stride < 0f) direction = 1
            probes = 1
            climbing = false
            return (best + direction * stride).coerceIn(0f, 1f)
        }

        val gain = 0.065f - sensitivity * 0.045f
        if (score > peak * (1f + gain)) {
            peak = score
            best = position
            climbing = true
            stride = (stride * 1.55f).coerceAtMost(0.12f)
        } else if (probes == 1) {
            direction = -direction
        } else if (climbing && stride > 0.021f) {
            direction = -direction
            stride *= 0.38f
        } else {
            return finish(at, image)
        }
        val next = (best + direction * stride).coerceIn(0f, 1f)
        if (++probes > 15 || abs(next - best) < 0.003f) return finish(at, image)
        return next
    }

    private fun finish(at: Long, image: CineSample): Float {
        reference = image.copy(sharpness = max(peak, image.sharpness))
        acquiring = false
        changedSince = null
        probes = 0
        retryAt = at + 550L
        return best
    }
}
