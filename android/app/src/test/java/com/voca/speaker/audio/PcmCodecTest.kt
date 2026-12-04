package com.voca.speaker.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmCodecTest {

    @Test
    fun `16k 字节升采样到 24k 字节长度按比例换算`() {
        val pcm16k = Pcm.shortsToBytes(ShortArray(320) { 1_000 })

        val pcm24k = Pcm.uplinkBytesToDownlink(pcm16k)

        assertEquals(960, pcm24k.size)
        assertTrue(Pcm.bytesToShorts(pcm24k).all { it == 1_000.toShort() })
    }

    @Test
    fun `WAV 封头格式符合 RIFF WAVE PCM16 规范`() {
        val payload = ByteArray(640) { (it and 0x7F).toByte() }
        val wav = Pcm.wavBytes(payload, sampleRate = 16_000, channels = 1)

        assertEquals(44 + payload.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("fmt ", String(wav, 12, 4))
        assertEquals("data", String(wav, 36, 4))
        // Sample rate 16000 little-endian at offset 24..27
        val rate = (wav[24].toInt() and 0xFF) or
            ((wav[25].toInt() and 0xFF) shl 8) or
            ((wav[26].toInt() and 0xFF) shl 16) or
            ((wav[27].toInt() and 0xFF) shl 24)
        assertEquals(16_000, rate)
        assertArrayEquals(payload, wav.copyOfRange(44, wav.size))
    }
}
