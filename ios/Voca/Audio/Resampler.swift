import Foundation

/// 48 kHz -> 16 kHz 整数 3 倍降采样滤波器：
/// 33 抽头 Blackman 窗 sinc 低通（截止 7200 Hz，直流增益归一为 1），避免 8 kHz 以上频段混叠回语音频带。
/// 对称卷积核保持零相位，跨调用保留半窗历史保证分块边界无失真。
public final class Resampler {
    public static let tapCount: Int = 33
    public static let halfWidth: Int = tapCount / 2
    public static let step: Int = 3
    public static let cutoffHz: Double = 7_200.0
    public static let inputRate: Double = 48_000.0
    public static let uplinkChunkSamples: Int = 320 // 20 ms @ 16 kHz

    private static let initialCapacity: Int = 4_096

    /// 预计算的归一化 33 抽头 Blackman-sinc 核。
    private static let kernel: [Float] = {
        var raw = [Double](repeating: 0.0, count: tapCount)
        var total = 0.0
        for index in 0..<tapCount {
            let offset = Double(index - halfWidth)
            let fc = 2.0 * cutoffHz / inputRate
            let ideal = fc * sinc(fc * offset)
            let phase = 2.0 * Double.pi * Double(index) / Double(tapCount - 1)
            let window = 0.42 - 0.5 * cos(phase) + 0.08 * cos(2.0 * phase)
            let v = ideal * window
            raw[index] = v
            total += v
        }
        return raw.map { Float($0 / total) }
    }()

    private static func sinc(_ value: Double) -> Double {
        if value == 0.0 { return 1.0 }
        return sin(Double.pi * value) / (Double.pi * value)
    }

    private var buffer: [Float] = []
    private var count: Int = 0
    private var bufferStart: Int64 = 0
    private var nextOutput: Int64 = 0

    private var carry: [Int16] = [Int16](repeating: 0, count: uplinkChunkSamples)
    private var carryFill: Int = 0

    public init() {
        reset()
    }

    public func reset() {
        buffer = [Float](repeating: 0, count: Self.initialCapacity)
        count = Self.halfWidth
        bufferStart = Int64(-Self.halfWidth)
        nextOutput = 0
        carryFill = 0
    }

    /// 输入 48 kHz 采样，返回本次可完整卷积出的 16 kHz 采样。
    public func process(_ input: [Int16]) -> [Int16] {
        guard !input.isEmpty else { return [] }
        ensureCapacity(count + input.count)
        for index in input.indices {
            buffer[count + index] = Float(input[index])
        }
        count += input.count

        let outCount = producibleCount()
        var outputs = [Int16](repeating: 0, count: outCount)
        let k = Self.kernel
        for slot in 0..<outCount {
            let center = Int(nextOutput - bufferStart)
            var sum: Float = 0
            let base = center - Self.halfWidth
            for tap in 0..<Self.tapCount {
                sum += k[tap] * buffer[base + tap]
            }
            let clamped = max(Int(Int16.min), min(Int(Int16.max), Int(sum.rounded())))
            outputs[slot] = Int16(clamped)
            nextOutput += Int64(Self.step)
        }

        let keepFrom = Int(nextOutput - bufferStart) - Self.halfWidth
        if keepFrom > 0 {
            let remaining = count - keepFrom
            if remaining > 0 {
                for i in 0..<remaining {
                    buffer[i] = buffer[keepFrom + i]
                }
            }
            count = max(0, remaining)
            bufferStart += Int64(keepFrom)
        }
        return outputs
    }

    /// 降采样并按精确 320 采样（20 ms @ 16 kHz）切块输出。
    public func processFrames(_ input: [Int16]) -> [[Int16]] {
        let resampled = process(input)
        guard !resampled.isEmpty else { return [] }
        var frames: [[Int16]] = []
        var read = 0
        while read < resampled.count {
            let take = min(Self.uplinkChunkSamples - carryFill, resampled.count - read)
            for i in 0..<take {
                carry[carryFill + i] = resampled[read + i]
            }
            carryFill += take
            read += take
            if carryFill == Self.uplinkChunkSamples {
                frames.append(carry)
                carryFill = 0
            }
        }
        return frames
    }

    /// 录音收尾时排出 `carry` 与半窗历史残留采样，防止极短单词尾部被切掉 ~20 ms。
    public func flushRemaining() -> [Int16] {
        var out: [Int16] = []
        if carryFill > 0 {
            out.append(contentsOf: carry[0..<carryFill])
            carryFill = 0
        }
        let padZeros = [Int16](repeating: 0, count: Self.halfWidth)
        let tail = process(padZeros)
        if !tail.isEmpty {
            out.append(contentsOf: tail)
        }
        return out
    }

    private func producibleCount() -> Int {
        let center = Int(nextOutput - bufferStart)
        let spare = count - Self.halfWidth - center
        if spare < 0 { return 0 }
        return spare / Self.step + 1
    }

    private func ensureCapacity(_ required: Int) {
        if required <= buffer.count { return }
        var grown = max(Self.initialCapacity, buffer.count)
        while grown < required { grown *= 2 }
        var next = [Float](repeating: 0, count: grown)
        for i in 0..<count { next[i] = buffer[i] }
        buffer = next
    }
}
