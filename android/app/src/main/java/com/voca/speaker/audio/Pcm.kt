package com.voca.speaker.audio

import java.util.Base64
import kotlin.math.roundToInt

/**
 * 音频格式转换纯逻辑：短整型与小端字节互转、线性重采样、WAV 封头与 Base64 编解码。
 * 不依赖 Android 框架，JVM 单测可直接覆盖。
 */
object Pcm {

    /** 采集与上行评测采样率。 */
    const val UPLINK_RATE = 16_000

    /** 播放与下行合成采样率。 */
    const val DOWNLINK_RATE = 24_000

    /** 小端序在有符号短整型与字节之间互转。 */
    fun shortsToBytes(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val value = samples[i].toInt()
            bytes[i * 2] = (value and 0xFF).toByte()
            bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    fun bytesToShorts(bytes: ByteArray): ShortArray {
        val samples = ShortArray(bytes.size / 2)
        for (i in samples.indices) {
            val low = bytes[i * 2].toInt() and 0xFF
            val high = (bytes[i * 2 + 1].toInt() and 0xFF) shl 8
            samples[i] = (low or high).toShort()
        }
        return samples
    }

    /** 输出长度按输入长度乘目标比取整，320 个采样从 16k 到 24k 正好是 480 个。 */
    fun resample(samples: ShortArray, fromRate: Int, toRate: Int): ShortArray {
        require(fromRate > 0 && toRate > 0) { "采样率必须为正" }
        if (samples.isEmpty() || fromRate == toRate) return samples
        val size = (samples.size.toLong() * toRate / fromRate).toInt()
        val out = ShortArray(size)
        for (i in 0 until size) {
            val position = i.toDouble() * fromRate / toRate
            val index = position.toInt()
            val fraction = position - index
            val left = samples[index].toDouble()
            val right = if (index + 1 < samples.size) samples[index + 1].toDouble() else left
            out[i] = (left + (right - left) * fraction).roundToInt().coerceIn(MIN_SAMPLE, MAX_SAMPLE).toShort()
        }
        return out
    }

    fun resampleToDownlink(samples: ShortArray): ShortArray = resample(samples, UPLINK_RATE, DOWNLINK_RATE)

    fun uplinkFrameToDownlink(frame: ShortArray): ByteArray = shortsToBytes(resampleToDownlink(frame))

    /** 16kHz 裸 PCM 字节升采样为 24kHz 裸 PCM 字节，用于落盘给 24kHz 播放器复听用户原声。 */
    fun uplinkBytesToDownlink(pcm16k: ByteArray): ByteArray {
        if (pcm16k.size < 2) return ByteArray(0)
        return shortsToBytes(resampleToDownlink(bytesToShorts(pcm16k)))
    }

    /** 裸 16 位单声道 PCM 封装成带 44 字节 RIFF/WAVE 头的标准 WAV 字节数组。 */
    fun wavBytes(pcm: ByteArray, sampleRate: Int = UPLINK_RATE, channels: Int = 1): ByteArray {
        val dataSize = pcm.size
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val out = ByteArray(WAV_HEADER_BYTES + dataSize)
        writeAscii(out, 0, "RIFF")
        writeIntLe(out, 4, 36 + dataSize)
        writeAscii(out, 8, "WAVE")
        writeAscii(out, 12, "fmt ")
        writeIntLe(out, 16, 16)
        writeShortLe(out, 20, 1) // PCM
        writeShortLe(out, 22, channels)
        writeIntLe(out, 24, sampleRate)
        writeIntLe(out, 28, byteRate)
        writeShortLe(out, 32, blockAlign)
        writeShortLe(out, 34, 16)
        writeAscii(out, 36, "data")
        writeIntLe(out, 40, dataSize)
        System.arraycopy(pcm, 0, out, WAV_HEADER_BYTES, dataSize)
        return out
    }

    fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** 解码用 MIME 解码器，服务端把行宽折过也能吃下。 */
    fun decodeBase64(text: String): ByteArray = Base64.getMimeDecoder().decode(text)

    private fun writeAscii(dst: ByteArray, offset: Int, text: String) {
        for (i in text.indices) dst[offset + i] = text[i].code.toByte()
    }

    private fun writeShortLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun writeIntLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value shr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value shr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    const val WAV_HEADER_BYTES = 44
    private const val MIN_SAMPLE = -32_768
    private const val MAX_SAMPLE = 32_767
}
