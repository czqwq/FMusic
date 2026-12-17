package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.music.AudioDecoder
import kotlin.math.abs

/** Source-text offsets stay valid across window resizes. All times are in unscaled media milliseconds. */
internal class ReadAlongTimeline(val text: String, val duration: Long) {
    private val weight = IntArray(text.length + 1)
    private val boundaries = mutableListOf(0)

    init {
        var sentenceEnd = false
        var spoken = false
        for (i in text.indices) {
            val c = text[i]
            val stop = c in "。！？!?…；;"
            val closing = c in "”’」』）》】"
            if (spoken && sentenceEnd && !stop && !closing && !c.isWhitespace()) {
                boundaries.add(i)
                spoken = false
                sentenceEnd = false
            }
            // A comma briefly interrupts speech. Quotes and surrogate tails take no extra time.
            val units = when {
                c == '\n' -> 16
                c.isWhitespace() || c.isLowSurrogate() || closing || c in "“‘「『（《【" -> 0
                stop -> if (sentenceEnd) 0 else 14
                c in "、，,：:." -> 10
                c in 'a'..'z' || c in 'A'..'Z' -> 4
                else -> 10
            }
            weight[i + 1] = weight[i] + units
            if (stop || c == '\n') sentenceEnd = spoken
            else if (units > 0) spoken = true
        }
        boundaries.add(text.length)
    }

    // Interpolate only inside a phrase. During its trailing silence keep the last word highlighted.
    private data class Cue(val from: Int, val until: Int, val start: Long, val end: Long, val spokenEnd: Int = until)
    private var cues = listOf(Cue(0, text.length, 0, duration))
    val aligned get() = cues.size > 1

    fun offsetAt(ms: Long): Int {
        if (text.isEmpty() || duration <= 0) return -1
        val index = cues.binarySearch { it.start.compareTo(ms) }
        val cue = cues[if (index >= 0) index else (-index - 2).coerceAtLeast(0)]
        if (ms < cue.start) return -1
        if (ms >= cue.end) return cue.until - 1
        val units = weight[cue.spokenEnd] - weight[cue.from]
        val target = weight[cue.from] + (ms - cue.start) * units / (cue.end - cue.start)
        var lo = cue.from
        var hi = cue.spokenEnd
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (weight[mid] <= target) lo = mid else hi = mid
        }
        return lo
    }

    private data class Speech(val start: Long, val end: Long)

    /** Decode in bounded windows, never retaining PCM or touching the playback decoder. */
    private fun speech(bytes: ByteArray, active: () -> Boolean): List<Speech> {
        val spans = mutableListOf<Speech>()
        var start = -1L
        var end = 0L
        var samples = 0L
        var inWindow = 0
        var energy = 0L
        var rate = 0
        AudioDecoder.open(bytes).use { decoder ->
            while (active()) {
                val frame = decoder.read() ?: break
                val sampleRate = frame.rate * frame.channels
                if (rate == 0) rate = sampleRate
                if (rate != sampleRate || rate < 8000 || frame.length <= 0) return emptyList()
                val window = rate / 50 // 20 ms
                for (i in 0 until frame.length) {
                    val v = frame.samples[i].toInt()
                    energy += v * v
                    samples++
                    if (++inWindow < window) continue
                    inWindow = 0
                    val now = samples * 1000 / rate
                    if (energy > 100L * 100 * window) {
                        if (start < 0) start = now - 20
                        end = now
                    } else if (start >= 0 && now - end >= 420) {
                        if (end - start >= 80) spans.add(Speech(start, end))
                        start = -1
                    }
                    energy = 0
                }
            }
        }
        if (!active() || rate == 0 || abs(samples * 1000 / rate - duration) > maxOf(300L, duration / 100)) {
            return emptyList()
        }
        if (start >= 0 && end - start >= 80) spans.add(Speech(start, end))
        return spans
    }

    /**
     * Match consecutive sentences to consecutive speech spans. A narrator may read the chapter
     * title first, split a sentence at a pause, or read several short paragraphs in one breath.
     * Minimize the total timing error so one unmatched pause cannot shift the rest of the chapter.
     */
    fun align(bytes: ByteArray, active: () -> Boolean): ReadAlongTimeline {
        val n = boundaries.lastIndex
        if (n < 2 || duration <= 0 || !active()) return this
        val spans = speech(bytes, active)
        val m = spans.size
        if (m < 2 || m * 3 < n || n * 3 < m || n.toLong() * m > 1_000_000) return this

        val units = IntArray(n + 1)
        val spokenEnd = IntArray(n + 1)
        for (i in 1..n) {
            var end = boundaries[i]
            val start = boundaries[i - 1]
            while (end > start && text[end - 1] in "。！？!?…；;\n\r ”’」』）》】") end--
            spokenEnd[i] = maxOf(start + 1, end)
            units[i] = units[i - 1] + maxOf(10, weight[end] - weight[start])
        }
        val voiced = LongArray(m + 1)
        for (j in 1..m) voiced[j] = voiced[j - 1] + spans[j - 1].end - spans[j - 1].start
        val msPerUnit = voiced[m].toDouble() / units[n]
        val cost = Array(n + 1) { DoubleArray(m + 1) { Double.POSITIVE_INFINITY } }
        val path = Array(n + 1) { ByteArray(m + 1) }
        cost[0][0] = 0.0
        // Optional spoken heading, absent from the reader's body.
        for (j in 1..minOf(2, m - 1)) if (spans[j].start <= 15000) cost[0][j] = 1.5 * j

        for (i in 1..n) {
            if (!active()) return this
            for (j in 1..m) {
                // One-to-many or many-to-one. A positive step consumes sentences, a negative one spans.
                for (step in -minOf(j, 6)..minOf(i, 6)) {
                    if (step == 0 || step == -1) continue
                    val a = i - maxOf(1, step)
                    val b = j - maxOf(1, -step)
                    val previous = cost[a][b]
                    if (!previous.isFinite()) continue
                    val expected = (units[i] - units[a]) * msPerUnit
                    val actual = voiced[j] - voiced[b]
                    val error = (actual - expected) / (300 + expected * 0.16)
                    val score = previous + error * error + 1.8 * (abs(step) - 1)
                    if (score < cost[i][j]) {
                        cost[i][j] = score
                        path[i][j] = step.toByte()
                    }
                }
            }
        }
        if (cost[n][m] > 2.5 * n) return this
        val result = mutableListOf<Cue>()
        var i = n
        var j = m
        while (i > 0) {
            val step = path[i][j].toInt()
            val a = i - maxOf(1, step)
            val b = j - maxOf(1, -step)
            result.add(Cue(boundaries[a], boundaries[i], spans[b].start, spans[j - 1].end, spokenEnd[i]))
            i = a
            j = b
        }
        if (result.size >= 2) cues = result.asReversed()
        return this
    }
}
