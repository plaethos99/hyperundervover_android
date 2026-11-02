package com.hearopilot.app.domain.assist

/**
 * The desktop app's voice detection (AutoVoiceHelper.js), used when the Silero model cannot load.
 * A frame is silent when its peak is under 150, checking every 10th sample. 800 ms of silence
 * ends an utterance; anything under 560 ms is dropped.
 *
 * Not thread-safe; drive it from one thread.
 */
class EnergySegmenter(private val sampleRate: Int = 16_000) {

    private val buffer = ArrayList<ShortArray>()
    private var bufferedSamples = 0
    private var silentSamples = 0
    private var hadSpeech = false

    /** Feeds one frame. Returns a finished utterance when this frame ended one. */
    fun accept(frame: ShortArray): FloatArray? {
        val silent = isSilent(frame)
        if (silent) {
            silentSamples += frame.size
            if (hadSpeech) add(frame)
        } else {
            hadSpeech = true
            silentSamples = 0
            add(frame)
        }
        if (bufferedSamples >= samplesFor(MAX_MILLIS)) return close()
        if (hadSpeech && silentSamples >= samplesFor(END_SILENCE_MILLIS)) {
            return if (bufferedSamples >= samplesFor(MIN_SPEECH_MILLIS)) close() else { reset(); null }
        }
        return null
    }

    /** Closes the utterance in progress (Answer or Done pressed mid-sentence). */
    fun flush(): FloatArray? =
        if (hadSpeech && bufferedSamples >= samplesFor(MIN_FLUSH_MILLIS)) close() else { reset(); null }

    private fun add(frame: ShortArray) {
        buffer += frame.copyOf()
        bufferedSamples += frame.size
    }

    private fun close(): FloatArray {
        val out = FloatArray(bufferedSamples)
        var i = 0
        for (frame in buffer) for (sample in frame) out[i++] = sample / 32768f
        reset()
        return out
    }

    private fun reset() {
        buffer.clear()
        bufferedSamples = 0
        silentSamples = 0
        hadSpeech = false
    }

    private fun samplesFor(millis: Int) = sampleRate * millis / 1000

    companion object {
        const val SILENCE_PEAK = 150
        const val END_SILENCE_MILLIS = 800
        const val MIN_SPEECH_MILLIS = 560
        const val MIN_FLUSH_MILLIS = 400
        const val MAX_MILLIS = 30_000

        fun isSilent(frame: ShortArray): Boolean {
            var peak = 0
            var i = 0
            while (i < frame.size) {
                val value = kotlin.math.abs(frame[i].toInt())
                if (value > peak) peak = value
                i += 10
            }
            return peak < SILENCE_PEAK
        }
    }
}
