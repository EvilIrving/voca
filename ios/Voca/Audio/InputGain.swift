import Foundation

/// 语音门控自动增益 + tanh 软限幅（与 Android InputGain 数值与包络完全一致）：
/// 1. 连续三帧最小值过滤单帧机壳撞击，追踪已建立的说话电平 `speechPeakRms`；
/// 2. 低于说话包络 20% 的句间停顿不更新参照窗，冻结增益防止底噪爬坡；
/// 3. 持续高出旧参照 2.5 倍时清空旧环境声窗口，并配合快衰减步进防止开口首音节削波。
public final class InputGain {
    public static let targetRmsDb: Double = -20.0
    public static let targetRms: Double = 32_768.0 * pow(10.0, targetRmsDb / 20.0)

    public static let maxGainDb: Double = 30.0
    public static let maxGain: Double = pow(10.0, maxGainDb / 20.0)

    public static let windowFrames: Int = 150 // 20 ms * 150 = 3 s
    public static let referencePercentile: Double = 0.5
    public static let minFrames: Int = 5
    public static let floorRms: Double = 6.0

    public static let sustainedFrames: Int = 3
    public static let pauseGateRatio: Double = 0.20
    public static let speechBreakoutRatio: Double = 2.5
    public static let peakDecay: Double = 0.9992

    public static let upStepDb: Double = 1.0
    public static let downStepDb: Double = 12.0

    public static let knee: Double = 32_767.0 * 0.5
    public static let ceiling: Double = 32_767.0 * 0.88

    public private(set) var gain: Double = 1.0
    public private(set) var peakIn: Int = 0
    public private(set) var peakOut: Int = 0

    private var window = [Double](repeating: 0, count: InputGain.windowFrames)
    private var scratch = [Double](repeating: 0, count: InputGain.windowFrames)
    private var recent = [Double](repeating: 0, count: InputGain.sustainedFrames)
    private var recentFilled: Int = 0
    private var recentCursor: Int = 0
    private var filled: Int = 0
    private var cursor: Int = 0
    private var speechPeakRms: Double = 0.0

    public init() {}

    /// 原地乘增益并按 tanh 软限幅折回 16 位有符号范围。
    public func apply(_ frame: inout [Int16]) {
        guard !frame.isEmpty else { return }
        var sum = 0.0
        var peak = 0
        for sample in frame {
            let value = Int(sample)
            sum += Double(value) * Double(value)
            let mag = abs(value)
            if mag > peak { peak = mag }
        }
        if peak > peakIn { peakIn = peak }

        let frameRms = sqrt(sum / Double(frame.count))
        let sustainedRms = recordRecent(frameRms)

        speechPeakRms = max(sustainedRms, speechPeakRms * Self.peakDecay)

        if filled >= Self.minFrames && sustainedRms >= Self.floorRms {
            let currentRef = percentile()
            if currentRef > 0.0 && sustainedRms > currentRef * Self.speechBreakoutRatio {
                for i in 0..<Self.minFrames { window[i] = sustainedRms }
                filled = Self.minFrames
                cursor = Self.minFrames % Self.windowFrames
            }
        }

        let gateThreshold = max(Self.floorRms, speechPeakRms * Self.pauseGateRatio)
        if frameRms >= gateThreshold {
            window[cursor] = frameRms
            cursor = (cursor + 1) % Self.windowFrames
            if filled < Self.windowFrames { filled += 1 }
        }

        step(target: targetGain(frameRms: frameRms))
        let scale = gain
        for i in frame.indices {
            let shaped = limit(Double(frame[i]) * scale)
            frame[i] = Int16(shaped)
            let mag = abs(shaped)
            if mag > peakOut { peakOut = mag }
        }
    }

    public func describe() -> String {
        let db = 20.0 * log10(max(gain, 1.0))
        return String(format: "gain=%.1fdB peakIn=%d peakOut=%d", db, peakIn, peakOut)
    }

    private func recordRecent(_ frameRms: Double) -> Double {
        recent[recentCursor] = frameRms
        recentCursor = (recentCursor + 1) % Self.sustainedFrames
        if recentFilled < Self.sustainedFrames { recentFilled += 1 }
        if recentFilled < Self.sustainedFrames { return 0.0 }
        var minimum = recent[0]
        for i in 1..<Self.sustainedFrames {
            if recent[i] < minimum { minimum = recent[i] }
        }
        return minimum
    }

    private func targetGain(frameRms: Double) -> Double {
        let refTarget: Double
        if filled < Self.minFrames {
            refTarget = gain
        } else {
            let level = percentile()
            refTarget = level < Self.floorRms ? 1.0 : min(Self.maxGain, max(1.0, Self.targetRms / level))
        }
        if frameRms > Self.floorRms && frameRms * gain > Self.targetRms * 2.0 {
            let safe = min(Self.maxGain, max(1.0, Self.targetRms / frameRms))
            return min(refTarget, safe)
        }
        return refTarget
    }

    private func percentile() -> Double {
        let size = filled
        for i in 0..<size { scratch[i] = window[i] }
        scratch[0..<size].sort()
        let idx = Int(Double(size - 1) * Self.referencePercentile)
        return scratch[idx]
    }

    private func step(target: Double) {
        let current = 20.0 * log10(max(gain, 1.0))
        let wanted = 20.0 * log10(max(target, 1.0))
        let delta = wanted - current
        let applied = delta >= 0.0 ? min(Self.upStepDb, delta) : max(-Self.downStepDb, delta)
        let next = current + applied
        gain = min(Self.maxGain, max(1.0, pow(10.0, next / 20.0)))
    }

    private func limit(_ value: Double) -> Int {
        let mag = abs(value)
        let shaped: Double
        if mag <= Self.knee {
            shaped = mag
        } else {
            shaped = Self.knee + (Self.ceiling - Self.knee) * tanh((mag - Self.knee) / (Self.ceiling - Self.knee))
        }
        let signed = value < 0 ? -shaped : shaped
        return max(Int(Int16.min), min(Int(Int16.max), Int(signed.rounded())))
    }
}
