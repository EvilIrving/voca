import Foundation

/// 静音闸门：收完音后判断本轮是否有人声。
/// 先抹掉直流并按 90 分位窗 RMS 归一到 -20 dB，再结合人声概率与兜底电平连续时长做判定。
public enum SpeechGate {
    public static let sampleRate: Int = 16_000
    public static let windowSamples: Int = 512
    public static let windowMs: Int64 = Int64(windowSamples) * 1_000 / Int64(sampleRate)
    public static let threshold: Float = 0.5
    public static let minSpeechMs: Int64 = 300
    public static let gapMs: Int64 = 100
    public static let referencePercentile: Double = 0.9
    public static let normalizeLevelDb: Double = -20.0
    public static let headMs: Int64 = 1_500

    private static let fullScale: Double = 32768.0
    private static let silentLevel: Double = 1.0
    private static let floorPercentile: Double = 0.2
    private static let loudOverFloorDb: Double = 8.0
    private static let loudOverFloor: Double = pow(10.0, loudOverFloorDb / 20.0)
    private static let minLoudLevel: Double = 3.0
    private static let loudFrames: Int = 50
    private static let keepMs: Int64 = 1_500

    /// 抹掉直流，按分位电平归一并折成浮点幅度 [-1.0, 1.0)。
    public static func normalize(pcm: [Int16]) -> [Float] {
        var out = Array<Float>(repeating: 0, count: pcm.count)
        let windows = pcm.count / windowSamples
        guard windows > 0 else { return out }

        var sum = 0.0
        for sample in pcm { sum += Double(sample) }
        let mean = sum / Double(pcm.count)

        var levels = Array<Double>(repeating: 0, count: windows)
        for window in 0..<windows {
            var squares = 0.0
            let start = window * windowSamples
            for idx in start..<(start + windowSamples) {
                let value = Double(pcm[idx]) - mean
                squares += value * value
            }
            levels[window] = sqrt(squares / Double(windowSamples))
        }
        levels.sort()
        let refIndex = Int(Double(windows - 1) * referencePercentile)
        let reference = levels[refIndex]
        guard reference >= silentLevel else { return out }

        let gain = fullScale * pow(10.0, normalizeLevelDb / 20.0) / reference
        for idx in pcm.indices {
            let scaled = (Double(pcm[idx]) - mean) * gain
            let clamped = max(-fullScale, min(fullScale - 1.0, scaled))
            out[idx] = Float(clamped / fullScale)
        }
        return out
    }

    /// 最长一段连续人声毫秒数，允许 gapMs 以内的短促换气空档。
    public static func longestSpeechMs(probabilities: [Float]) -> Int64 {
        var best: Int64 = 0
        var run: Int64 = 0
        var gap: Int64 = 0
        for probability in probabilities {
            if probability >= threshold {
                run += windowMs + gap
                gap = 0
                if run > best { best = run }
            } else if run > 0 {
                gap += windowMs
                if gap > gapMs {
                    run = 0
                    gap = 0
                }
            }
        }
        return best
    }

    /// 兜底电平判据：不依赖 VAD 频谱模型，检查是否存在连续高出底噪 8 dB 的持续能量段。
    public static func longestLoudMs(levels: [Float], frameMs: Int64) -> Int64 {
        guard levels.count >= loudFrames, frameMs > 0 else { return 0 }
        let sorted = levels.sorted()
        let floorIdx = min(levels.count - 1, Int(Double(levels.count) * floorPercentile))
        let floor = Double(sorted[floorIdx])
        let thresholdLevel = max(floor * loudOverFloor, minLoudLevel)
        let totalMs = Int64(levels.count) * frameMs
        let from = totalMs > (headMs + keepMs) ? Int(headMs / frameMs) : 0

        var best: Int64 = 0
        var run: Int64 = 0
        for idx in from..<levels.count {
            if Double(levels[idx]) >= thresholdLevel {
                run += frameMs
                if run > best { best = run }
            } else {
                run = 0
            }
        }
        return best
    }

    public static func shouldDrop(_ speechMs: Int64) -> Bool {
        speechMs < minSpeechMs
    }
}
