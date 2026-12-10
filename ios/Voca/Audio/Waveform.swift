import Foundation

/// 语音消息波形编码：100 根柱子，每根 5 bit，共 500 bit 按高位优先紧密压入 63 字节，
/// 与 Android Waveform 完全互通。
public enum Waveform {
    public static let bars: Int = 100
    public static let packedBytes: Int = 63

    private static let valueBits: Int = 5
    private static let maxValue: Int = 31

    /// 把任意长度的 RMS 序列按比例分段取每段峰值，再按全局峰值缩放到 0...31。
    public static func peaks(rms: [Float], bars count: Int = Waveform.bars) -> [Int] {
        guard count > 0 else { return [] }
        var out = [Int](repeating: 0, count: count)
        guard !rms.isEmpty else { return out }

        var sampled = [Float](repeating: 0, count: count)
        var maxPeak: Float = 0
        for bar in 0..<count {
            let start = Int(Int64(bar) * Int64(rms.count) / Int64(count))
            let end = min(rms.count, Int(Int64(bar + 1) * Int64(rms.count) / Int64(count)))
            var peak: Float = 0
            if end > start {
                for index in start..<end {
                    peak = max(peak, abs(rms[index]))
                }
            } else {
                peak = abs(rms[min(start, rms.count - 1)])
            }
            sampled[bar] = peak
            maxPeak = max(maxPeak, peak)
        }
        guard maxPeak > 0 else { return out }

        for bar in 0..<count {
            let scaled = Int((sampled[bar] / maxPeak * Float(maxValue)).rounded())
            out[bar] = max(0, min(maxValue, scaled))
        }
        return out
    }

    /// 100 根柱子 MSB 优先压进 63 字节（末字节低 4 位补零）。
    public static func pack(_ levels: [Int]) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: packedBytes)
        var bit = 0
        for bar in 0..<bars {
            let value = bar < levels.count ? max(0, min(maxValue, levels[bar])) : 0
            for shift in stride(from: valueBits - 1, through: 0, by: -1) {
                if ((value >> shift) & 1) == 1 {
                    let index = bit >> 3
                    out[index] |= UInt8(1 << (7 - (bit & 7)))
                }
                bit += 1
            }
        }
        return out
    }

    /// 从 63 字节反解为 100 根 0...31 柱子。
    public static func unpack(_ bytes: [UInt8]) -> [Int] {
        var out = [Int](repeating: 0, count: bars)
        var bit = 0
        for bar in 0..<bars {
            var value = 0
            for _ in 0..<valueBits {
                let index = bit >> 3
                let bitVal: Int
                if index < bytes.count {
                    bitVal = Int((bytes[index] >> (7 - (bit & 7))) & 1)
                } else {
                    bitVal = 0
                }
                value = (value << 1) | bitVal
                bit += 1
            }
            out[bar] = value
        }
        return out
    }

    public static func unpack(_ data: Data) -> [Int] {
        unpack(Array(data))
    }
}

/// 一段录完或暂停的语音：持有缓存 OGG 路径、压缩音频、16 kHz PCM 预览数据与 63 字节波形。
public struct VoiceClip: Hashable, Sendable {
    public let fileURL: URL
    public let durationMs: Int64
    public let waveform: [UInt8]
    public let oggData: Data
    public let pcm16k: Data

    public var path: String { fileURL.path }

    public init(
        fileURL: URL,
        durationMs: Int64,
        waveform: [UInt8],
        oggData: Data = Data(),
        pcm16k: Data = Data()
    ) {
        self.fileURL = fileURL
        self.durationMs = durationMs
        self.waveform = waveform
        self.oggData = oggData
        self.pcm16k = pcm16k
    }
}
