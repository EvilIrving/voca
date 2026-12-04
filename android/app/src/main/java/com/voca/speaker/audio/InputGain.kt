package com.voca.speaker.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 输入增益：把贴嘴轻声说出的句子拉回工作电平，同时在长停顿思考时不放大底噪。
 *
 * 核心约束来自 VOICE_RECOGNITION 真机实测：设备底噪约为 -50 dBFS（RMS ~98），
 * 正常说话在 RMS 600~3000 之间。若把停顿期间的环境声无条件塞进三秒参照窗，
 * 停顿超过一秒半就会把增益推到 +30 dB，恢复开口时前一秒半全部撞软限幅削波。
 *
 * 因此参照窗采用语音门控 + 非对称包络：
 * 1. 用连续三帧最小值过滤单帧机壳撞击，追踪已建立的说话电平 [speechPeakRms]；
 * 2. 明显低于已建立说话电平的停顿帧（低于 20%）不进入参照窗，增益在停顿期间冻结；
 * 3. 若先录了环境声后开口说话，持续高出旧参照 2.5 倍时立即清空旧底噪窗口，
 *    同时单帧即将撞膝点时以快衰减步进下压，避免开口前几百毫秒被削波。
 */
class InputGain {

    /** 当前增益倍数，收尾时 DebugProbe 会读它。 */
    var gain: Double = 1.0
        private set

    /** 整段里见过的输入峰值，与输出峰值一起说明增益有没有把信号放大到出界。 */
    var peakIn: Int = 0
        private set

    var peakOut: Int = 0
        private set

    private val window = DoubleArray(WindowFrames)
    private val scratch = DoubleArray(WindowFrames)
    private val recent = DoubleArray(SustainedFrames)
    private var recentFilled = 0
    private var recentCursor = 0
    private var filled = 0
    private var cursor = 0
    private var speechPeakRms = 0.0

    /** 原地乘增益并按软限幅折回十六位。 */
    fun apply(frame: ShortArray) {
        if (frame.isEmpty()) return
        var sum = 0.0
        var peak = 0
        for (sample in frame) {
            val value = sample.toInt()
            sum += value.toDouble() * value
            val magnitude = abs(value)
            if (magnitude > peak) peak = magnitude
        }
        if (peak > peakIn) peakIn = peak

        val frameRms = sqrt(sum / frame.size)
        val sustainedRms = recordRecent(frameRms)

        // 连续三帧最小值高于历史峰值才抬升说话包络，单帧敲击不会污染说话电平。
        speechPeakRms = max(sustainedRms, speechPeakRms * PeakDecay)

        // 说话电平明显高于旧环境声窗口时立刻清空陈旧底噪，并用已确认的持续语音填充参照，避免再等五帧。
        if (filled >= MinFrames && sustainedRms >= FloorRms) {
            val currentRef = percentile()
            if (currentRef > 0.0 && sustainedRms > currentRef * SpeechBreakoutRatio) {
                for (i in 0 until MinFrames) window[i] = sustainedRms
                filled = MinFrames
                cursor = MinFrames % WindowFrames
            }
        }

        // 仅在信号高于底线且处于已建立说话电平的 20% 以上时更新参照窗；停顿期跳过，冻结增益。
        val gateThreshold = max(FloorRms, speechPeakRms * PauseGateRatio)
        if (frameRms >= gateThreshold) {
            window[cursor] = frameRms
            cursor = (cursor + 1) % WindowFrames
            if (filled < WindowFrames) filled++
        }

        step(target(frameRms))
        val scale = gain
        for (index in frame.indices) {
            val value = limit(frame[index] * scale)
            frame[index] = value.toShort()
            val magnitude = abs(value)
            if (magnitude > peakOut) peakOut = magnitude
        }
    }

    private fun recordRecent(frameRms: Double): Double {
        recent[recentCursor] = frameRms
        recentCursor = (recentCursor + 1) % SustainedFrames
        if (recentFilled < SustainedFrames) recentFilled++
        if (recentFilled < SustainedFrames) return 0.0
        var minimum = recent[0]
        for (i in 1 until SustainedFrames) {
            if (recent[i] < minimum) minimum = recent[i]
        }
        return minimum
    }

    /**
     * 参照电平拉向 [TargetRms]；若当前帧本身在现有增益下会逼近软限幅膝点，
     * 立即给出不削波的安全上限，配合快衰减保护开口首音节。
     */
    private fun target(frameRms: Double): Double {
        val refTarget = if (filled < MinFrames) {
            gain
        } else {
            val level = percentile()
            if (level < FloorRms) 1.0 else (TargetRms / level).coerceIn(1.0, MaxGain)
        }
        if (frameRms > FloorRms && frameRms * gain > TargetRms * 2.0) {
            val safe = (TargetRms / frameRms).coerceIn(1.0, MaxGain)
            return min(refTarget, safe)
        }
        return refTarget
    }

    /** 窗口里各帧 RMS 的 [ReferencePercentile] 分位，排序在预分配副本上完成，逐帧零分配。 */
    private fun percentile(): Double {
        val size = filled
        System.arraycopy(window, 0, scratch, 0, size)
        java.util.Arrays.sort(scratch, 0, size)
        return scratch[((size - 1) * ReferencePercentile).toInt()]
    }

    /** 非对称步进：上升缓慢避免底噪爬坡，下降迅速防止开口首音节削波。 */
    private fun step(target: Double) {
        val current = 20 * log10(max(gain, 1.0))
        val wanted = 20 * log10(max(target, 1.0))
        val delta = wanted - current
        val applied = if (delta >= 0.0) min(UpStepDb, delta) else max(-DownStepDb, delta)
        val next = current + applied
        gain = 10.0.pow(next / 20).coerceIn(1.0, MaxGain)
    }

    /**
     * 软限幅：半量程以内原样通过，以上按双曲正切压向 [Ceiling]。
     */
    private fun limit(value: Double): Int {
        val magnitude = abs(value)
        val shaped = if (magnitude <= Knee) {
            magnitude
        } else {
            Knee + (Ceiling - Knee) * tanh((magnitude - Knee) / (Ceiling - Knee))
        }
        val signed = if (value < 0) -shaped else shaped
        return signed.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
    }

    fun describe(): String =
        "gain=${String.format("%.1f", 20 * log10(max(gain, 1.0)))}dB " +
            "peakIn=$peakIn peakOut=$peakOut"

    companion object {
        /** 目标电平取负二十分贝满量程，与 [com.voca.speaker.domain.SpeechGate.NormalizeLevelDb] 同一档。 */
        const val TargetRmsDb = -20.0
        val TargetRms: Double = 32_768.0 * 10.0.pow(TargetRmsDb / 20)

        const val MaxGainDb = 30.0
        val MaxGain: Double = 10.0.pow(MaxGainDb / 20)

        /** 二十毫秒一帧，三秒即一百五十帧。 */
        const val WindowFrames = 150
        const val ReferencePercentile = 0.5

        /** 不足五帧（一百毫秒）时参照还没意义，先不动增益。 */
        const val MinFrames = 5

        /** 分位参照低于这个值就当整段没声音，放大只会把量化噪声抬起来。 */
        const val FloorRms = 6.0

        /** 持续帧数（60ms），过滤单帧机壳撞击。 */
        private const val SustainedFrames = 3

        /** 停顿门控比例：低于说话包络 20%（-14dB）视为句间停顿，冻结增益。 */
        private const val PauseGateRatio = 0.20

        /** 说话电平高出旧窗口 2.5 倍以上（+8dB）时清空陈旧环境声窗口。 */
        private const val SpeechBreakoutRatio = 2.5

        /** 说话峰值缓慢衰减，20ms 一帧约 17 秒半衰期，覆盖长思考停顿。 */
        private const val PeakDecay = 0.9992

        /** 缓慢抬升避免静默期泵音，快速下压避免恢复开口削波。 */
        const val UpStepDb = 1.0
        const val DownStepDb = 12.0

        /** 半量程以下按线性走，保证正常音量的句子逐样不变。 */
        const val Knee = 32_767.0 * 0.5

        /** 软限幅的渐近上限，留一成余量给层间的抖动。 */
        const val Ceiling = 32_767.0 * 0.88
    }
}
