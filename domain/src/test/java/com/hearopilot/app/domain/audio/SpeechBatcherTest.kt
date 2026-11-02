package com.hearopilot.app.domain.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SpeechBatcherTest {

    private val rate = 16_000
    private fun speech(seconds: Float) = FloatArray((seconds * rate).toInt()) { 0.5f }

    @Test
    fun `short segments are merged until the target length`() {
        val batcher = SpeechBatcher(sampleRate = rate, targetSeconds = 10f)
        assertTrue(batcher.add(speech(4f), endMillis = 4_000).isEmpty())
        assertTrue(batcher.add(speech(4f), endMillis = 8_000).isEmpty())
        val ready = batcher.add(speech(4f), endMillis = 12_000)
        assertEquals(1, ready.size)
        assertEquals(12 * rate, ready[0].size) // back-to-back segments: no gap inserted
        assertTrue(!batcher.hasPending)
    }

    @Test
    fun `silence between segments is kept up to the max gap`() {
        val batcher = SpeechBatcher(sampleRate = rate, targetSeconds = 100f, maxGapSeconds = 0.5f)
        batcher.add(speech(1f), endMillis = 1_000)
        batcher.add(speech(1f), endMillis = 2_200) // started at 1_200: 0.2 s gap
        batcher.add(speech(1f), endMillis = 8_000) // started at 7_000: 4.8 s gap, capped at 0.5 s
        val batch = batcher.flush()!!
        assertEquals(3 * rate + (0.2f * rate).toInt() + (0.5f * rate).toInt(), batch.size)
        assertEquals(0f, batch[rate + 10]) // inside the first gap
    }

    @Test
    fun `overflowing the max length starts a new batch`() {
        val batcher = SpeechBatcher(sampleRate = rate, targetSeconds = 25f, maxSeconds = 30f)
        batcher.add(speech(20f), endMillis = 20_000)
        val ready = batcher.add(speech(15f), endMillis = 35_000)
        assertEquals(listOf(20 * rate), ready.map { it.size })
        assertEquals(15 * rate, batcher.flush()!!.size)
    }

    @Test
    fun `idle flush waits for quiet`() {
        val batcher = SpeechBatcher(sampleRate = rate, idleFlushMillis = 3_000)
        batcher.add(speech(2f), endMillis = 10_000)
        assertNull(batcher.flushIfIdle(12_000))
        assertEquals(2 * rate, batcher.flushIfIdle(13_000)!!.size)
        assertNull(batcher.flushIfIdle(20_000))
        assertNull(batcher.flush())
    }

    @Test
    fun `wav header matches payload`() {
        val wav = WavEncoder.encodePcm16(floatArrayOf(0f, 1f, -1f, 0.5f), 16_000)
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(36 + 8, buf.getInt(4))
        assertEquals(16_000, buf.getInt(24))
        assertEquals(8, buf.getInt(40))
        assertEquals(44 + 8, wav.size)
        assertEquals(Short.MAX_VALUE, buf.getShort(46))
        assertEquals((-Short.MAX_VALUE).toShort(), buf.getShort(48))
    }
}
