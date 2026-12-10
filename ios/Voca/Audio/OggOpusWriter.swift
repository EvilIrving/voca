import AVFoundation
import AudioToolbox
import Foundation

/// 纯 Swift RFC 3533 / RFC 7845 OGG/Opus 容器封包器（与 Android OggOpusWriter 逐字节一致）：
/// CRC-32 采用 OGG 规范多项式 0x04C11DB7，初值 0、不反射、末尾不取反。
public final class OggOpusWriter {
    public static let serial: UInt32 = 0x7061726C
    public static let vendor: String = "voca"

    private static let magicPage: [UInt8] = Array("OggS".utf8)
    private static let magicHead: [UInt8] = Array("OpusHead".utf8)
    private static let magicTags: [UInt8] = Array("OpusTags".utf8)

    private static let pageHeaderBytes: Int = 27
    private static let maxSegments: Int = 255
    private static let flagNone: UInt8 = 0x00
    private static let flagContinued: UInt8 = 0x01
    private static let flagBos: UInt8 = 0x02
    private static let flagEos: UInt8 = 0x04
    private static let noGranule: UInt64 = UInt64(bitPattern: -1)

    private static let crcTable: [UInt32] = {
        var table = [UInt32](repeating: 0, count: 256)
        for index in 0..<256 {
            var reg = UInt32(index) << 24
            for _ in 0..<8 {
                if (reg & 0x8000_0000) != 0 {
                    reg = (reg << 1) ^ 0x04C1_1DB7
                } else {
                    reg = reg << 1
                }
            }
            table[index] = reg
        }
        return table
    }()

    private let writeSink: (Data) throws -> Void
    private let flushSink: () throws -> Void
    private let channels: Int
    private let inputRate: Int
    private let preSkip: Int

    private var sequence: UInt32 = 0
    private var lastGranule: UInt64 = 0
    private var headersWritten: Bool = false

    public init(
        channels: Int = 1,
        inputRate: Int = 48_000,
        preSkip: Int = 0,
        write: @escaping (Data) throws -> Void,
        flush: @escaping () throws -> Void = {}
    ) {
        self.channels = channels
        self.inputRate = inputRate
        self.preSkip = preSkip
        self.writeSink = write
        self.flushSink = flush
    }

    public convenience init(
        fileHandle: FileHandle,
        channels: Int = 1,
        inputRate: Int = 48_000,
        preSkip: Int = 0
    ) {
        self.init(
            channels: channels,
            inputRate: inputRate,
            preSkip: preSkip,
            write: { data in try fileHandle.write(contentsOf: data) },
            flush: { try? fileHandle.synchronize() }
        )
    }

    public func writeHeaders() throws {
        guard !headersWritten else { return }
        headersWritten = true

        var head = [UInt8](repeating: 0, count: 19)
        for i in 0..<8 { head[i] = Self.magicHead[i] }
        head[8] = 1 // version
        head[9] = UInt8(truncatingIfNeeded: channels)
        Self.putUInt16LE(&head, offset: 10, UInt16(truncatingIfNeeded: preSkip))
        Self.putUInt32LE(&head, offset: 12, UInt32(truncatingIfNeeded: inputRate))
        Self.putUInt16LE(&head, offset: 16, 0) // output gain
        head[18] = 0 // channel mapping family
        try writePage(headerType: Self.flagBos, granule: 0, body: head, lacing: [UInt8(head.count)])

        let vendorBytes = Array(Self.vendor.utf8)
        var tags = [UInt8](repeating: 0, count: 8 + 4 + vendorBytes.count + 4)
        for i in 0..<8 { tags[i] = Self.magicTags[i] }
        Self.putUInt32LE(&tags, offset: 8, UInt32(vendorBytes.count))
        for i in vendorBytes.indices { tags[12 + i] = vendorBytes[i] }
        Self.putUInt32LE(&tags, offset: 12 + vendorBytes.count, 0) // user comment list length
        try writePage(headerType: Self.flagNone, granule: 0, body: tags, lacing: [UInt8(tags.count)])
    }

    public func writePacket(_ packet: Data, granulePosition: Int64) throws {
        let bytes = Array(packet)
        lastGranule = UInt64(bitPattern: granulePosition)
        let segments = bytes.count / 255 + 1
        var segmentIndex = 0
        var offset = 0
        var continued = false

        while segmentIndex < segments {
            let take = min(segments - segmentIndex, Self.maxSegments)
            var lacing = [UInt8](repeating: 0, count: take)
            var bodySize = 0
            for slot in 0..<take {
                let value = min(255, bytes.count - offset)
                lacing[slot] = UInt8(value)
                offset += value
                bodySize += value
            }
            let body = Array(bytes[(offset - bodySize)..<offset])
            let endsPacket = segmentIndex + take >= segments
            try writePage(
                headerType: continued ? Self.flagContinued : Self.flagNone,
                granule: endsPacket ? lastGranule : Self.noGranule,
                body: body,
                lacing: lacing
            )
            segmentIndex += take
            continued = !endsPacket
        }
    }

    public func finish() throws {
        try writePage(headerType: Self.flagEos, granule: lastGranule, body: [], lacing: [])
        try flushSink()
    }

    private func writePage(headerType: UInt8, granule: UInt64, body: [UInt8], lacing: [UInt8]) throws {
        var page = [UInt8](repeating: 0, count: Self.pageHeaderBytes + lacing.count + body.count)
        for i in 0..<4 { page[i] = Self.magicPage[i] }
        page[4] = 0
        page[5] = headerType
        Self.putUInt64LE(&page, offset: 6, granule)
        Self.putUInt32LE(&page, offset: 14, Self.serial)
        Self.putUInt32LE(&page, offset: 18, sequence)
        Self.putUInt32LE(&page, offset: 22, 0)
        page[26] = UInt8(lacing.count)
        for i in lacing.indices { page[Self.pageHeaderBytes + i] = lacing[i] }
        let bodyBase = Self.pageHeaderBytes + lacing.count
        for i in body.indices { page[bodyBase + i] = body[i] }

        Self.putUInt32LE(&page, offset: 22, Self.crc32(page))
        try writeSink(Data(page))
        sequence &+= 1
    }

    public static func crc32(_ bytes: [UInt8]) -> UInt32 {
        var value: UInt32 = 0
        let table = crcTable
        for b in bytes {
            let idx = Int(((value >> 24) ^ UInt32(b)) & 0xFF)
            value = (value << 8) ^ table[idx]
        }
        return value
    }

    private static func putUInt16LE(_ dst: inout [UInt8], offset: Int, _ value: UInt16) {
        dst[offset] = UInt8(value & 0xFF)
        dst[offset + 1] = UInt8((value >> 8) & 0xFF)
    }

    private static func putUInt32LE(_ dst: inout [UInt8], offset: Int, _ value: UInt32) {
        dst[offset] = UInt8(value & 0xFF)
        dst[offset + 1] = UInt8((value >> 8) & 0xFF)
        dst[offset + 2] = UInt8((value >> 16) & 0xFF)
        dst[offset + 3] = UInt8((value >> 24) & 0xFF)
    }

    private static func putUInt64LE(_ dst: inout [UInt8], offset: Int, _ value: UInt64) {
        for i in 0..<8 {
            dst[offset + i] = UInt8((value >> (i * 8)) & 0xFF)
        }
    }
}

/// CoreAudio 原生 Opus 编码器（48 kHz 单声道 32 kbps VBR，20 ms / 960 采样每包）：
/// 若当前设备或模拟器缺少 Opus 编码器，初始化返回 nil，上层自动降级为仅保留 16 kHz WAV 上行。
public final class OpusEncoder {
    public static let sampleRate: Double = 48_000
    public static let channels: AVAudioChannelCount = 1
    public static let frameSamples: Int = 960 // 20 ms @ 48 kHz
    public static let bitRate: Int = 32_000

    private let inputFormat: AVAudioFormat
    private let outputFormat: AVAudioFormat
    private let converter: AVAudioConverter
    private let maxPacketBytes: Int
    public let preSkip: Int

    public init?() {
        guard let pcmFormat = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: Self.sampleRate,
            channels: Self.channels,
            interleaved: false
        ) else {
            return nil
        }

        var asbd = AudioStreamBasicDescription(
            mSampleRate: Self.sampleRate,
            mFormatID: kAudioFormatOpus,
            mFormatFlags: 0,
            mBytesPerPacket: 0,
            mFramesPerPacket: UInt32(Self.frameSamples),
            mBytesPerFrame: 0,
            mChannelsPerFrame: Self.channels,
            mBitsPerChannel: 0,
            mReserved: 0
        )
        guard let opusFormat = AVAudioFormat(streamDescription: &asbd),
              let conv = AVAudioConverter(from: pcmFormat, to: opusFormat) else {
            return nil
        }
        conv.bitRate = Self.bitRate
        conv.bitRateStrategy = AVAudioBitRateStrategy_Variable

        self.inputFormat = pcmFormat
        self.outputFormat = opusFormat
        self.converter = conv
        self.maxPacketBytes = max(1_275, conv.maximumOutputPacketSize)
        self.preSkip = Int(conv.primeInfo.leadingFrames)
    }

    /// 编码一帧 48 kHz Int16 采样（推荐 960 采样），返回生成的 0..N 个 Opus 数据包。
    public func encode(pcm48k: [Int16]) -> [Data] {
        guard !pcm48k.isEmpty else { return [] }
        guard let inputBuffer = AVAudioPCMBuffer(
            pcmFormat: inputFormat,
            frameCapacity: AVAudioFrameCount(pcm48k.count)
        ) else {
            return []
        }
        inputBuffer.frameLength = AVAudioFrameCount(pcm48k.count)
        if let dst = inputBuffer.floatChannelData?[0] {
            let invScale: Float = 1.0 / 32_768.0
            for i in pcm48k.indices {
                dst[i] = Float(pcm48k[i]) * invScale
            }
        }
        return runConvert(inputBuffer: inputBuffer, endOfStream: false)
    }

    /// 通知编码器结束输入，抽干残留的 Opus 包。
    public func flush() -> [Data] {
        runConvert(inputBuffer: nil, endOfStream: true)
    }

    public func reset() {
        converter.reset()
    }

    private func runConvert(inputBuffer: AVAudioPCMBuffer?, endOfStream: Bool) -> [Data] {
        var packets: [Data] = []
        var consumed = inputBuffer == nil

        while true {
            let outBuffer = AVAudioCompressedBuffer(
                format: outputFormat,
                packetCapacity: 8,
                maximumPacketSize: maxPacketBytes
            )
            var convertError: NSError?
            let status = converter.convert(to: outBuffer, error: &convertError) { _, outStatus in
                if !consumed, let buf = inputBuffer {
                    consumed = true
                    outStatus.pointee = .haveData
                    return buf
                }
                outStatus.pointee = endOfStream ? .endOfStream : .noDataNow
                return nil
            }

            if outBuffer.packetCount > 0 {
                let rawBase = outBuffer.data.assumingMemoryBound(to: UInt8.self)
                if let descs = outBuffer.packetDescriptions {
                    for i in 0..<Int(outBuffer.packetCount) {
                        let desc = descs[i]
                        let start = Int(desc.mStartOffset)
                        let len = Int(desc.mDataByteSize)
                        if len > 0 {
                            packets.append(Data(bytes: rawBase.advanced(by: start), count: len))
                        }
                    }
                } else if outBuffer.byteLength > 0 {
                    packets.append(Data(bytes: rawBase, count: Int(outBuffer.byteLength)))
                }
            }

            if status == .error || convertError != nil {
                break
            }
            if status == .endOfStream || status == .inputRanDry || outBuffer.packetCount == 0 {
                break
            }
        }
        return packets
    }
}
