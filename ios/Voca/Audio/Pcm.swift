import Foundation

/// 音频格式转换纯逻辑：短整型与小端字节互转、线性重采样、WAV 封头/剥头与 Base64 编解码。
public enum Pcm {
    /// 采集与上行评测采样率（16 kHz 单声道 16 位）。
    public static let uplinkRate: Int = 16_000

    /// 播放与下行合成采样率（24 kHz 单声道 16 位）。
    public static let downlinkRate: Int = 24_000

    /// 16 kHz 单声道 16 位 PCM 每毫秒字节数（16000 * 2 / 1000 = 32）。
    public static let pcmBytesPerMilli: Int = 32

    /// 24 kHz 单声道 16 位 PCM 每毫秒字节数（24000 * 2 / 1000 = 48）。
    public static let downlinkBytesPerMilli: Int = 48

    public static let wavHeaderBytes: Int = 44

    private static let minSample: Int = -32_768
    private static let maxSample: Int = 32_767

    /// 有符号 16 位采样数组转小端序字节。
    public static func shortsToBytes(_ samples: [Int16]) -> Data {
        guard !samples.isEmpty else { return Data() }
        var bytes = [UInt8](repeating: 0, count: samples.count * 2)
        for i in samples.indices {
            let v = Int(samples[i])
            bytes[i * 2] = UInt8(truncatingIfNeeded: v & 0xFF)
            bytes[i * 2 + 1] = UInt8(truncatingIfNeeded: (v >> 8) & 0xFF)
        }
        return Data(bytes)
    }

    /// 小端序字节转有符号 16 位采样数组（多余的奇数字节自动丢弃）。
    public static func bytesToShorts(_ bytes: Data) -> [Int16] {
        let count = bytes.count / 2
        guard count > 0 else { return [] }
        return bytes.withUnsafeBytes { raw -> [Int16] in
            let ptr = raw.bindMemory(to: UInt8.self)
            var out = [Int16](repeating: 0, count: count)
            for i in 0..<count {
                let low = UInt16(ptr[i * 2])
                let high = UInt16(ptr[i * 2 + 1]) << 8
                out[i] = Int16(bitPattern: low | high)
            }
            return out
        }
    }

    /// 线性插值重采样：320 采样从 16 kHz 升到 24 kHz 恰好得 480 采样。
    public static func resample(_ samples: [Int16], fromRate: Int, toRate: Int) -> [Int16] {
        precondition(fromRate > 0 && toRate > 0, "采样率必须为正")
        if samples.isEmpty || fromRate == toRate { return samples }
        let outCount = Int(Int64(samples.count) * Int64(toRate) / Int64(fromRate))
        guard outCount > 0 else { return [] }
        var out = [Int16](repeating: 0, count: outCount)
        let lastIdx = samples.count - 1
        for i in 0..<outCount {
            let position = Double(i) * Double(fromRate) / Double(toRate)
            let index = Int(position)
            let fraction = position - Double(index)
            let left = Double(samples[min(index, lastIdx)])
            let right = index + 1 < samples.count ? Double(samples[index + 1]) : left
            let value = Int((left + (right - left) * fraction).rounded())
            out[i] = Int16(max(minSample, min(maxSample, value)))
        }
        return out
    }

    public static func resampleToDownlink(_ samples: [Int16]) -> [Int16] {
        resample(samples, fromRate: uplinkRate, toRate: downlinkRate)
    }

    public static func uplinkFrameToDownlink(_ frame: [Int16]) -> Data {
        shortsToBytes(resampleToDownlink(frame))
    }

    /// 16 kHz 裸 PCM 字节升采样为 24 kHz 裸 PCM 字节，用于落盘给 24 kHz 播放器复听。
    public static func uplinkBytesToDownlink(_ pcm16k: Data) -> Data {
        guard pcm16k.count >= 2 else { return Data() }
        return shortsToBytes(resampleToDownlink(bytesToShorts(pcm16k)))
    }

    /// 裸 16 位 PCM 封装成带 44 字节 RIFF/WAVE 头的标准 WAV 数据。
    public static func wavBytes(
        pcm: Data,
        sampleRate: Int = uplinkRate,
        channels: Int = 1
    ) -> Data {
        let dataSize = pcm.count
        let byteRate = sampleRate * channels * 2
        let blockAlign = channels * 2
        var out = [UInt8](repeating: 0, count: wavHeaderBytes + dataSize)
        writeAscii(&out, offset: 0, "RIFF")
        writeUInt32LE(&out, offset: 4, UInt32(truncatingIfNeeded: 36 + dataSize))
        writeAscii(&out, offset: 8, "WAVE")
        writeAscii(&out, offset: 12, "fmt ")
        writeUInt32LE(&out, offset: 16, 16)
        writeUInt16LE(&out, offset: 20, 1) // PCM
        writeUInt16LE(&out, offset: 22, UInt16(truncatingIfNeeded: channels))
        writeUInt32LE(&out, offset: 24, UInt32(truncatingIfNeeded: sampleRate))
        writeUInt32LE(&out, offset: 28, UInt32(truncatingIfNeeded: byteRate))
        writeUInt16LE(&out, offset: 32, UInt16(truncatingIfNeeded: blockAlign))
        writeUInt16LE(&out, offset: 34, 16)
        writeAscii(&out, offset: 36, "data")
        writeUInt32LE(&out, offset: 40, UInt32(truncatingIfNeeded: dataSize))
        if dataSize > 0 {
            pcm.withUnsafeBytes { raw in
                guard let base = raw.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                for i in 0..<dataSize {
                    out[wavHeaderBytes + i] = base[i]
                }
            }
        }
        return Data(out)
    }

    /// 剥离 RIFF/WAVE 头并返回 16 位单声道 PCM；非 WAV 数据原样返回（对齐为偶数字节）。
    public static func stripWavHeader(_ bytes: Data) -> Data {
        if let extracted = extractWavPcm(bytes) {
            return extracted
        }
        let even = bytes.count & ~1
        return even == bytes.count ? bytes : bytes.prefix(even)
    }

    /// 严格解析 RIFF/WAVE 容器并归一化为播放链路需要的 16 位单声道 PCM；
    /// 逐块扫描兼容 fmt 与 data 之间的 LIST/fact 等扩展子块。
    public static func extractWavPcm(_ data: Data) -> Data? {
        let bytes = Array(data)
        guard bytes.count >= wavHeaderBytes else { return nil }
        guard matchAscii(bytes, offset: 0, "RIFF"), matchAscii(bytes, offset: 8, "WAVE") else {
            return nil
        }

        var hasFmt = false
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1
        var dataStart = -1
        var dataLen = -1

        var offset = 12
        while offset + 8 <= bytes.count {
            let chunkSize = Int64(readUInt32LE(bytes, offset: offset + 4))
            let chunkStart = offset + 8
            let available = Int64(bytes.count - chunkStart)
            if matchAscii(bytes, offset: offset, "fmt ") {
                guard chunkSize >= 16, available >= 16 else { return nil }
                audioFormat = Int(readUInt16LE(bytes, offset: chunkStart))
                channels = Int(readUInt16LE(bytes, offset: chunkStart + 2))
                sampleRate = Int(readUInt32LE(bytes, offset: chunkStart + 4))
                bitsPerSample = Int(readUInt16LE(bytes, offset: chunkStart + 14))
                hasFmt = true
            } else if matchAscii(bytes, offset: offset, "data") {
                dataStart = chunkStart
                dataLen = Int(min(chunkSize, available))
            }
            let padded = chunkSize + (chunkSize & 1)
            if padded > available { break }
            offset = chunkStart + Int(padded)
        }

        guard hasFmt, dataStart >= 0 else { return nil }
        guard audioFormat == 1, bitsPerSample == 16, (channels == 1 || channels == 2), sampleRate > 0 else {
            return nil
        }
        guard dataLen > 0 else { return Data() }

        let mono: Data
        if channels == 2 {
            let frameBytes = dataLen - (dataLen % 4)
            guard frameBytes > 0 else { return Data() }
            mono = downmixStereo16(bytes, offset: dataStart, frameBytes: frameBytes)
        } else {
            let evenBytes = dataLen & ~1
            guard evenBytes > 0 else { return Data() }
            mono = Data(bytes[dataStart..<(dataStart + evenBytes)])
        }
        return sampleRate == uplinkRate ? uplinkBytesToDownlink(mono) : mono
    }

    public static func encodeBase64(_ data: Data) -> String {
        data.base64EncodedString()
    }

    /// 兼容含换行折行的 Base64 字符串解码。
    public static func decodeBase64(_ text: String) -> Data {
        Data(base64Encoded: text, options: .ignoreUnknownCharacters) ?? Data()
    }

    // MARK: - Private helpers

    private static func downmixStereo16(_ src: [UInt8], offset: Int, frameBytes: Int) -> Data {
        let frames = frameBytes / 4
        var out = [UInt8](repeating: 0, count: frames * 2)
        for i in 0..<frames {
            let base = offset + i * 4
            let left = Int(readInt16LE(src, offset: base))
            let right = Int(readInt16LE(src, offset: base + 2))
            let avg = max(minSample, min(maxSample, (left + right) / 2))
            writeUInt16LE(&out, offset: i * 2, UInt16(bitPattern: Int16(avg)))
        }
        return Data(out)
    }

    private static func matchAscii(_ src: [UInt8], offset: Int, _ text: String) -> Bool {
        let utf8 = Array(text.utf8)
        guard offset + utf8.count <= src.count else { return false }
        for i in utf8.indices {
            if src[offset + i] != utf8[i] { return false }
        }
        return true
    }

    private static func readInt16LE(_ src: [UInt8], offset: Int) -> Int16 {
        Int16(bitPattern: readUInt16LE(src, offset: offset))
    }

    private static func readUInt16LE(_ src: [UInt8], offset: Int) -> UInt16 {
        UInt16(src[offset]) | (UInt16(src[offset + 1]) << 8)
    }

    private static func readUInt32LE(_ src: [UInt8], offset: Int) -> UInt32 {
        UInt32(src[offset])
            | (UInt32(src[offset + 1]) << 8)
            | (UInt32(src[offset + 2]) << 16)
            | (UInt32(src[offset + 3]) << 24)
    }

    private static func writeAscii(_ dst: inout [UInt8], offset: Int, _ text: String) {
        let utf8 = Array(text.utf8)
        for i in utf8.indices {
            dst[offset + i] = utf8[i]
        }
    }

    private static func writeUInt16LE(_ dst: inout [UInt8], offset: Int, _ value: UInt16) {
        dst[offset] = UInt8(value & 0xFF)
        dst[offset + 1] = UInt8((value >> 8) & 0xFF)
    }

    private static func writeUInt32LE(_ dst: inout [UInt8], offset: Int, _ value: UInt32) {
        dst[offset] = UInt8(value & 0xFF)
        dst[offset + 1] = UInt8((value >> 8) & 0xFF)
        dst[offset + 2] = UInt8((value >> 16) & 0xFF)
        dst[offset + 3] = UInt8((value >> 24) & 0xFF)
    }
}

/// 流式 16 位 PCM 字节对齐器：跨分块暂存悬空的奇数字节，防止下游解码错位产生爆音。
public struct PcmByteAligner: Sendable {
    private var trailingByte: UInt8?

    public init() {}

    public mutating func align(_ chunk: Data) -> Data {
        guard !chunk.isEmpty else { return Data() }
        var combined: Data
        if let carry = trailingByte {
            combined = Data(capacity: chunk.count + 1)
            combined.append(carry)
            combined.append(chunk)
            trailingByte = nil
        } else {
            combined = chunk
        }
        if (combined.count & 1) == 1 {
            trailingByte = combined.removeLast()
        }
        return combined
    }

    public mutating func reset() {
        trailingByte = nil
    }
}
