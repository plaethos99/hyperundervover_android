package com.hearopilot.app.domain.audio

/**
 * Merges consecutive VAD speech segments into larger uploads (ported from Meetly's
 * batcher.rs). Groq bills every request as at least 10 seconds, so short segments are
 * combined; [idleFlushMillis] bounds how long finished speech waits when the room goes
 * quiet, and [maxSeconds] caps a single upload.
 *
 * Not thread-safe; drive it from one coroutine.
 */
class SpeechBatcher(
    private val sampleRate: Int = 16_000,
    private val targetSeconds: Float = 10f,
    private val maxSeconds: Float = 30f,
    val idleFlushMillis: Long = 3_000,
    /** Real silence kept between merged segments, so timing stays close to the truth. */
    private val maxGapSeconds: Float = 0.5f
) {
    private var pending: FloatArray? = null
    private var pendingEndMillis = 0L
    private var lastAddedAtMillis = 0L

    val hasPending: Boolean
        get() = pending != null

    /**
     * Adds a speech segment that ended at [endMillis]. Returns batches that are ready to
     * upload (zero, one, or two when the segment overflowed the current batch).
     */
    fun add(samples: FloatArray, endMillis: Long): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()
        val ready = mutableListOf<FloatArray>()
        val current = pending
        if (current == null) {
            pending = samples
        } else if (seconds(current) + seconds(samples) > maxSeconds) {
            ready += current
            pending = samples
        } else {
            val startMillis = endMillis - samples.size * 1000L / sampleRate
            val gapSeconds = ((startMillis - pendingEndMillis) / 1000f).coerceIn(0f, maxGapSeconds)
            val gap = (gapSeconds * sampleRate).toInt()
            pending = FloatArray(current.size + gap + samples.size).also {
                current.copyInto(it)
                samples.copyInto(it, current.size + gap)
            }
        }
        pendingEndMillis = endMillis
        lastAddedAtMillis = endMillis
        pending?.let { batch ->
            if (seconds(batch) >= targetSeconds) {
                ready += batch
                pending = null
            }
        }
        return ready
    }

    /** Returns the pending batch when no speech arrived for [idleFlushMillis]. */
    fun flushIfIdle(nowMillis: Long): FloatArray? =
        if (pending != null && nowMillis - lastAddedAtMillis >= idleFlushMillis) flush() else null

    /** Returns whatever is pending (e.g. when recording stops). */
    fun flush(): FloatArray? = pending.also { pending = null }

    private fun seconds(samples: FloatArray): Float = samples.size.toFloat() / sampleRate
}

/** Encodes mono float samples as a 16-bit PCM WAV file. */
object WavEncoder {
    fun encodePcm16(samples: FloatArray, sampleRate: Int): ByteArray {
        val dataLength = samples.size * 2
        val out = java.nio.ByteBuffer.allocate(44 + dataLength).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + dataLength).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16)
            .putShort(1) // PCM
            .putShort(1) // mono
            .putInt(sampleRate)
            .putInt(sampleRate * 2) // byte rate
            .putShort(2) // block align
            .putShort(16) // bits per sample
        out.put("data".toByteArray()).putInt(dataLength)
        for (sample in samples) {
            out.putShort((sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
        }
        return out.array()
    }
}
