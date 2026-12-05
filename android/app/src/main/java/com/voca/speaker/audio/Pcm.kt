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

    /**
     * 剥离 RIFF/WAVE 容器头并归一化为播放链路需要的 16 位单声道 PCM；
     * 供应商常在 fmt 与 data 之间夹带 LIST/fact 子块，必须逐块扫描而不能写死 44 字节偏移。
     */
    fun extractWavPcm(bytes: ByteArray): ByteArray? {
        if (bytes.size < WAV_HEADER_BYTES) return null
        if (!matchAscii(bytes, 0, "RIFF") || !matchAscii(bytes, 8, "WAVE")) return null

        var hasFmt = false
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1
        var dataStart = -1
        var dataLen = -1

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkSize = readUIntLe(bytes, offset + 4)
            val chunkStart = offset + 8
            val available = (bytes.size - chunkStart).toLong()
            when {
                matchAscii(bytes, offset, "fmt ") -> {
                    if (chunkSize < 16L || available < 16L) return null
                    audioFormat = readUShortLe(bytes, chunkStart)
                    channels = readUShortLe(bytes, chunkStart + 2)
                    sampleRate = readUIntLe(bytes, chunkStart + 4).toInt()
                    bitsPerSample = readUShortLe(bytes, chunkStart + 14)
                    hasFmt = true
                }
                matchAscii(bytes, offset, "data") -> {
                    dataStart = chunkStart
                    dataLen = minOf(chunkSize, available).toInt()
                }
            }
            val padded = chunkSize + (chunkSize and 1L)
            if (padded > available) break
            offset = (chunkStart + padded).toInt()
        }

        if (!hasFmt || dataStart < 0) return null
        if (audioFormat != 1 || bitsPerSample != 16 || (channels != 1 && channels != 2) || sampleRate <= 0) {
            return null
        }
        if (dataLen <= 0) return ByteArray(0)

        val mono = if (channels == 2) {
            val frameBytes = dataLen - (dataLen % 4)
            if (frameBytes <= 0) return ByteArray(0)
            downmixStereo16(bytes, dataStart, frameBytes)
        } else {
            val evenBytes = dataLen and 1.inv()
            if (evenBytes <= 0) return ByteArray(0)
            bytes.copyOfRange(dataStart, dataStart + evenBytes)
        }
        return if (sampleRate == UPLINK_RATE) uplinkBytesToDownlink(mono) else mono
    }

    fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** 解码用 MIME 解码器，服务端把行宽折过也能吃下。 */
    fun decodeBase64(text: String): ByteArray = Base64.getMimeDecoder().decode(text)

    private fun downmixStereo16(src: ByteArray, offset: Int, frameBytes: Int): ByteArray {
        val frames = frameBytes / 4
        val out = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val base = offset + i * 4
            val left = readShortLe(src, base).toInt()
            val right = readShortLe(src, base + 2).toInt()
            val avg = ((left + right) / 2).coerceIn(MIN_SAMPLE, MAX_SAMPLE)
            writeShortLe(out, i * 2, avg)
        }
        return out
    }

    private fun matchAscii(src: ByteArray, offset: Int, text: String): Boolean {
        if (offset + text.length > src.size) return false
        for (i in text.indices) {
            if (src[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun readShortLe(src: ByteArray, offset: Int): Short {
        val low = src[offset].toInt() and 0xFF
        val high = (src[offset + 1].toInt() and 0xFF) shl 8
        return (low or high).toShort()
    }

    private fun readUShortLe(src: ByteArray, offset: Int): Int {
        val low = src[offset].toInt() and 0xFF
        val high = (src[offset + 1].toInt() and 0xFF) shl 8
        return low or high
    }

    private fun readUIntLe(src: ByteArray, offset: Int): Long {
        val b0 = src[offset].toLong() and 0xFFL
        val b1 = (src[offset + 1].toLong() and 0xFFL) shl 8
        val b2 = (src[offset + 2].toLong() and 0xFFL) shl 16
        val b3 = (src[offset + 3].toLong() and 0xFFL) shl 24
        return b0 or b1 or b2 or b3
    }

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
