package com.Lilith.FMusic.dango.music

import kotlin.math.abs
import kotlin.math.exp

/** 联动各声道限制峰值，削减增益后逐渐恢复。每次解码独立保存增益包络。 */
internal class SoftLimiter {
    private var gain = 1f
    private var release = 0f
    private var rate = 0

    fun reset() {
        gain = 1f
    }

    fun process(pcm: FloatArray, length: Int, channels: Int, sampleRate: Int) {
        if (sampleRate != rate) {
            rate = sampleRate
            release = 1f - exp(-1f / (0.15f * sampleRate))
        }
        var start = 0
        while (start < length) {
            val end = minOf(start + channels, length)
            var peak = 0f
            for (i in start until end) peak = maxOf(peak, abs(pcm[i]))
            val required = if (peak > CEILING) CEILING / peak else 1f
            gain = minOf(gain + (1f - gain) * release, required)
            for (i in start until end) pcm[i] *= gain
            start = end
        }
    }

    private companion object {
        const val CEILING = 32767f * 0.89f
    }
}
