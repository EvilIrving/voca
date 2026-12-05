package com.voca.speaker.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun `extractWavPcm 剥离标准 44 字节 24kHz WAV 头返回原样 PCM`() {
        val payload = Pcm.shortsToBytes(shortArrayOf(120, -340, 1024, -2048))
        val wav = Pcm.wavBytes(payload, sampleRate = Pcm.DOWNLINK_RATE, channels = 1)

        val extracted = Pcm.extractWavPcm(wav)

        assertArrayEquals(payload, extracted)
    }

    @Test
    fun `extractWavPcm 自动把 16kHz WAV 升采样为 24kHz PCM`() {
        val pcm16k = Pcm.shortsToBytes(ShortArray(320) { 1_500 })
        val wav16k = Pcm.wavBytes(pcm16k, sampleRate = Pcm.UPLINK_RATE, channels = 1)

        val extracted = Pcm.extractWavPcm(wav16k)!!

        assertEquals(960, extracted.size)
        assertTrue(Pcm.bytesToShorts(extracted).all { it == 1_500.toShort() })
    }

    @Test
    fun `extractWavPcm 跳过前置 LIST 与 fact 元数据子块定位 data`() {
        val pcm = Pcm.shortsToBytes(shortArrayOf(500, -500, 1_200, -1_200))
        val wav = buildWavWithExtraChunks(
            sampleRate = Pcm.DOWNLINK_RATE,
            channels = 1,
            extraChunks = listOf(
                "LIST" to byteArrayOf(1, 2, 3, 4, 5), // 奇数长度带 1 字节 RIFF 对齐补零
                "fact" to byteArrayOf(4, 0, 0, 0),
            ),
            pcm = pcm,
        )

        val extracted = Pcm.extractWavPcm(wav)

        assertArrayEquals(pcm, extracted)
    }

    @Test
    fun `extractWavPcm 把双声道 16 位 WAV 混音为单声道`() {
        val stereo = Pcm.shortsToBytes(shortArrayOf(1_000, 3_000, -2_000, -4_000))
        val wav = Pcm.wavBytes(stereo, sampleRate = Pcm.DOWNLINK_RATE, channels = 2)

        val extracted = Pcm.extractWavPcm(wav)!!

        assertArrayEquals(shortArrayOf(2_000, -3_000), Pcm.bytesToShorts(extracted))
    }

    @Test
    fun `extractWavPcm 对裸 PCM 或残缺头返回 null`() {
        val rawPcm = Pcm.shortsToBytes(ShortArray(64) { it.toShort() })
        assertNull(Pcm.extractWavPcm(rawPcm))
        assertNull(Pcm.extractWavPcm(byteArrayOf(0x52, 0x49, 0x46, 0x46)))
    }

    private fun buildWavWithExtraChunks(
        sampleRate: Int,
        channels: Int,
        extraChunks: List<Pair<String, ByteArray>>,
        pcm: ByteArray,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeShortLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        fun writeIntLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }
        val extraSize = extraChunks.sumOf { (_, data) -> 8 + data.size + (data.size and 1) }
        writeAscii("RIFF")
        writeIntLe(36 + extraSize + pcm.size)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLe(16)
        writeShortLe(1)
        writeShortLe(channels)
        writeIntLe(sampleRate)
        writeIntLe(sampleRate * channels * 2)
        writeShortLe(channels * 2)
        writeShortLe(16)
        for ((id, data) in extraChunks) {
            writeAscii(id)
            writeIntLe(data.size)
            out.write(data)
            if (data.size % 2 == 1) out.write(0)
        }
        writeAscii("data")
        writeIntLe(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }
}
