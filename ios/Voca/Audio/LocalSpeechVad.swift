import Accelerate
import Foundation

public struct VadDecision: Hashable, Sendable {
    public let vadSpeechMs: Int64
    public let loudSpeechMs: Int64
    public let hasSpeech: Bool

    public init(vadSpeechMs: Int64, loudSpeechMs: Int64, hasSpeech: Bool) {
        self.vadSpeechMs = vadSpeechMs
        self.loudSpeechMs = loudSpeechMs
        self.hasSpeech = hasSpeech
    }
}

/// 纯 Swift + Accelerate（vDSP 512 点实数 FFT）本地人声检测器：
/// 对 `SpeechGate.normalize(pcm:)` 产生的 32 ms（512 采样 @ 16 kHz）窗口计算四维声学特征：
/// 1. 语音频带（300–3400 Hz）能量占比；
/// 2. 谱平坦度（Wiener 熵：区分有共振峰的浊音与宽带白噪/按键声）；
/// 3. 基频谐波周期性（80–400 Hz 自相关峰值）；
/// 4. 过零率（ZCR）与窗内 RMS 门限。
/// 输出每窗 0...1 概率送入 `SpeechGate.longestSpeechMs`，并结合 `SpeechGate.longestLoudMs` 兜底判定。
public final class LocalSpeechVad: @unchecked Sendable {
    private static let n: Int = SpeechGate.windowSamples // 512
    private static let log2N: vDSP_Length = 9            // 2^9 = 512
    private static let halfN: Int = n / 2                // 256
    private static let sampleRate: Float = Float(SpeechGate.sampleRate) // 16000
    // 频率分辨率 = 16000 / 512 = 31.25 Hz/bin -> 300 Hz ≈ bin 10, 3400 Hz ≈ bin 109
    private static let speechBinLow: Int = 10
    private static let speechBinHigh: Int = 109
    // 基频 80–400 Hz -> lag = 16000/400 = 40 ... 16000/80 = 200
    private static let minPitchLag: Int = 40
    private static let maxPitchLag: Int = 200

    private let lock = NSLock()
    private let fftSetup: FFTSetup?
    private let hannWindow: [Float]

    public init() {
        self.fftSetup = vDSP_create_fftsetup(Self.log2N, FFTRadix(kFFTRadix2))
        var window = [Float](repeating: 0, count: Self.n)
        vDSP_hann_window(&window, vDSP_Length(Self.n), Int32(vDSP_HANN_NORM))
        self.hannWindow = window
    }

    deinit {
        if let setup = fftSetup {
            vDSP_destroy_fftsetup(setup)
        }
    }

    /// 计算每帧 512 采样窗口的人声概率序列（0...1）。
    public func probabilities(pcm16k: [Int16]) -> [Float] {
        let normalized = SpeechGate.normalize(pcm: pcm16k)
        let windowCount = normalized.count / Self.n
        guard windowCount > 0 else { return [] }

        lock.lock()
        defer { lock.unlock() }

        guard let setup = fftSetup else {
            return energyFallbackProbabilities(normalized: normalized, windowCount: windowCount)
        }

        var probs = [Float](repeating: 0, count: windowCount)
        var windowed = [Float](repeating: 0, count: Self.n)
        var real = [Float](repeating: 0, count: Self.halfN)
        var imag = [Float](repeating: 0, count: Self.halfN)
        var power = [Float](repeating: 0, count: Self.halfN)

        for w in 0..<windowCount {
            let offset = w * Self.n
            let slice = Array(normalized[offset..<(offset + Self.n)])

            // 1. 窗内 RMS 门限（归一化目标 -20 dBFS = 0.1 RMS；低于 -44 dBFS 视为静默）
            var rms: Float = 0
            vDSP_rmsqv(slice, 1, &rms, vDSP_Length(Self.n))
            if rms < 0.006 {
                probs[w] = 0
                continue
            }
            let rmsScore = clamp01((rms - 0.008) / 0.045)

            // 2. 过零率（人声元音/辅音通常落在 0.02..0.32）
            var zc = 0
            for i in 1..<Self.n {
                if (slice[i] >= 0) != (slice[i - 1] >= 0) { zc += 1 }
            }
            let zcr = Float(zc) / Float(Self.n - 1)
            let zcrScore: Float
            if zcr < 0.01 || zcr > 0.55 {
                zcrScore = 0.15
            } else if zcr <= 0.30 {
                zcrScore = 1.0
            } else {
                zcrScore = clamp01(1.0 - (zcr - 0.30) / 0.25)
            }

            // 3. 加 Hann 窗并做 512 点实数 FFT
            vDSP_vmul(slice, 1, hannWindow, 1, &windowed, 1, vDSP_Length(Self.n))
            real.withUnsafeMutableBufferPointer { rBuf in
                imag.withUnsafeMutableBufferPointer { iBuf in
                    var split = DSPSplitComplex(realp: rBuf.baseAddress!, imagp: iBuf.baseAddress!)
                    windowed.withUnsafeBytes { raw in
                        let complexPtr = raw.bindMemory(to: DSPComplex.self)
                        vDSP_ctoz(complexPtr.baseAddress!, 2, &split, 1, vDSP_Length(Self.halfN))
                    }
                    vDSP_fft_zrip(setup, &split, 1, Self.log2N, FFTDirection(FFT_FORWARD))
                    vDSP_zvmags(&split, 1, &power, 1, vDSP_Length(Self.halfN))
                }
            }

            // 语音频带（300–3400 Hz）能量占比与谱平坦度（Wiener 熵）
            var totalPower: Float = 1e-12
            var speechPower: Float = 0
            var logSum: Double = 0
            let speechBins = Self.speechBinHigh - Self.speechBinLow + 1
            for bin in 1..<Self.halfN {
                let p = max(power[bin], 1e-12)
                totalPower += p
                if bin >= Self.speechBinLow && bin <= Self.speechBinHigh {
                    speechPower += p
                    logSum += log(Double(p))
                }
            }
            let bandRatio = speechPower / totalPower
            let bandScore = clamp01((bandRatio - 0.25) / 0.45)

            let arithMean = Double(speechPower) / Double(speechBins)
            let geomMean = exp(logSum / Double(speechBins))
            let flatness = Float(arithMean > 1e-12 ? min(1.0, geomMean / arithMean) : 1.0)
            // 浊音共振峰谱平坦度低（<0.35），白噪/按键宽带冲击谱平坦度高（>0.65）
            let tonalityScore = clamp01((0.68 - flatness) / 0.48)

            // 4. 自相关基频谐波性（80–400 Hz）
            let harmonicity = pitchHarmonicity(slice)
            let pitchScore = clamp01((harmonicity - 0.18) / 0.42)

            // 综合特征得分（保持对轻声与清辅音友好，同时抑制纯底噪与单次敲击）
            let acoustic = 0.34 * bandScore + 0.28 * tonalityScore + 0.24 * pitchScore + 0.14 * zcrScore
            let combined = rmsScore * (0.20 + 0.80 * acoustic)
            probs[w] = clamp01(combined)
        }

        // 三点轻度平滑，减少单个清辅音窗掉坑
        if probs.count >= 3 {
            var smoothed = probs
            for i in 1..<(probs.count - 1) {
                smoothed[i] = 0.2 * probs[i - 1] + 0.6 * probs[i] + 0.2 * probs[i + 1]
            }
            return smoothed
        }
        return probs
    }

    public func speechDurationMs(pcm16k: [Int16]) -> Int64 {
        SpeechGate.longestSpeechMs(probabilities: probabilities(pcm16k: pcm16k))
    }

    /// 综合频谱 VAD 连续时长与增益前电平兜底判定本轮是否有效人声。
    public func evaluate(
        pcm16k: [Int16],
        preGainLevels: [Float],
        frameMs: Int64 = 20
    ) -> VadDecision {
        let vadMs = speechDurationMs(pcm16k: pcm16k)
        let loudMs = SpeechGate.longestLoudMs(levels: preGainLevels, frameMs: frameMs)
        let hasSpeech = !SpeechGate.shouldDrop(vadMs) || !SpeechGate.shouldDrop(loudMs)
        return VadDecision(vadSpeechMs: vadMs, loudSpeechMs: loudMs, hasSpeech: hasSpeech)
    }

    public func hasSpeech(
        pcm16k: [Int16],
        preGainLevels: [Float],
        frameMs: Int64 = 20
    ) -> Bool {
        evaluate(pcm16k: pcm16k, preGainLevels: preGainLevels, frameMs: frameMs).hasSpeech
    }

    private func pitchHarmonicity(_ frame: [Float]) -> Float {
        var r0: Float = 0
        vDSP_dotpr(frame, 1, frame, 1, &r0, vDSP_Length(Self.n))
        guard r0 > 1e-8 else { return 0 }

        var best: Float = 0
        // 步进 2 采样扫描 80–400 Hz（80 个点内积，开销极低）
        for lag in stride(from: Self.minPitchLag, through: Self.maxPitchLag, by: 2) {
            let count = Self.n - lag
            var dot: Float = 0
            frame.withUnsafeBufferPointer { buf in
                guard let base = buf.baseAddress else { return }
                vDSP_dotpr(base, 1, base.advanced(by: lag), 1, &dot, vDSP_Length(count))
            }
            let norm = dot / r0
            if norm > best { best = norm }
        }
        return clamp01(best)
    }

    private func energyFallbackProbabilities(normalized: [Float], windowCount: Int) -> [Float] {
        var out = [Float](repeating: 0, count: windowCount)
        for w in 0..<windowCount {
            let offset = w * Self.n
            var rms: Float = 0
            normalized.withUnsafeBufferPointer { buf in
                guard let base = buf.baseAddress else { return }
                vDSP_rmsqv(base.advanced(by: offset), 1, &rms, vDSP_Length(Self.n))
            }
            out[w] = clamp01((rms - 0.012) / 0.05)
        }
        return out
    }

    private func clamp01(_ x: Float) -> Float {
        max(0, min(1, x))
    }
}
