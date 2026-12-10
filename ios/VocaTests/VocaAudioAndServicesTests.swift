import XCTest
@testable import Voca

final class VocaAudioAndServicesTests: XCTestCase {

    // MARK: - Audio DSP

    func testPcmWavRoundTripAndByteAligner() {
        let samples: [Int16] = [0, 1200, -1200, 32767, -32768, 42]
        let pcm = Pcm.shortsToBytes(samples)
        let wav24 = Pcm.wavBytes(pcm: pcm, sampleRate: Pcm.downlinkRate, channels: 1)
        XCTAssertEqual(wav24.count, pcm.count + 44)
        XCTAssertEqual(String(data: wav24.prefix(4), encoding: .ascii), "RIFF")
        XCTAssertEqual(Pcm.stripWavHeader(wav24), pcm)

        let wav16 = Pcm.wavBytes(pcm: pcm, sampleRate: Pcm.uplinkRate, channels: 1)
        XCTAssertEqual(Pcm.stripWavHeader(wav16), Pcm.uplinkBytesToDownlink(pcm))

        let upsampled = Pcm.uplinkBytesToDownlink(pcm)
        XCTAssertEqual(upsampled.count, samples.count * 3 / 2 * 2)

        var aligner = PcmByteAligner()
        let out1 = aligner.align(Data([0x01, 0x02, 0x03]))
        XCTAssertEqual(out1, Data([0x01, 0x02]))
        let out2 = aligner.align(Data([0x04, 0x05]))
        XCTAssertEqual(out2, Data([0x03, 0x04]))
        let out3 = aligner.align(Data([0x06]))
        XCTAssertEqual(out3, Data([0x05, 0x06]))
    }

    func testResamplerDecimates48kTo16kWithUnityDCGain() {
        let resampler = Resampler()
        let dcFrame = [Int16](repeating: 4_000, count: 960) // 20ms @ 48kHz
        var chunks: [[Int16]] = []
        for _ in 0..<6 {
            chunks.append(contentsOf: resampler.processFrames(dcFrame))
        }
        XCTAssertGreaterThanOrEqual(chunks.count, 5)
        for chunk in chunks {
            XCTAssertEqual(chunk.count, Resampler.uplinkChunkSamples) // 320 samples
        }
        let steady = chunks.last!
        let avg = Double(steady.reduce(0) { $0 + Int($1) }) / Double(steady.count)
        XCTAssertEqual(avg, 4_000.0, accuracy: 25.0)
    }

    func testInputGainSoftLimiterAndBoost() {
        let agc = InputGain()
        var quiet = [Int16](repeating: 150, count: 960)
        for _ in 0..<20 {
            var frame = quiet
            agc.apply(&frame)
            quiet = frame
        }
        XCTAssertGreaterThan(agc.gain, 1.5)

        var hot = [Int16](repeating: 30_000, count: 960)
        agc.apply(&hot)
        let maxAbs = hot.map { abs(Int($0)) }.max() ?? 0
        XCTAssertLessThanOrEqual(maxAbs, Int(InputGain.ceiling.rounded()) + 2)
    }

    func testOggOpusWriterRFC3533AndRFC7845Headers() throws {
        var buffer = Data()
        let writer = OggOpusWriter(write: { data in buffer.append(data) })
        try writer.writeHeaders()
        try writer.writePacket(Data([0xFC, 0xFF, 0xFE]), granulePosition: 960)
        try writer.finish()

        XCTAssertGreaterThan(buffer.count, 100)
        XCTAssertEqual(String(data: buffer.prefix(4), encoding: .ascii), "OggS")
        XCTAssertTrue(buffer.range(of: Data("OpusHead".utf8)) != nil)
        XCTAssertTrue(buffer.range(of: Data("OpusTags".utf8)) != nil)
        XCTAssertEqual(OggOpusWriter.crc32([]), 0)
    }

    func testWaveformPeaksPackUnpackRoundTrip() {
        let rms = (0..<250).map { Float($0 % 50) * 100.0 }
        let peaks = Waveform.peaks(rms: rms, bars: 100)
        XCTAssertEqual(peaks.count, 100)
        let packed = Waveform.pack(peaks)
        XCTAssertEqual(packed.count, Waveform.packedBytes)
        let unpacked = Waveform.unpack(packed)
        XCTAssertEqual(unpacked, peaks)
    }

    func testLocalSpeechVadDistinguishesSilenceFromVoicedSignal() {
        let vad = LocalSpeechVad()
        let silence = [Int16](repeating: 0, count: 16_000)
        XCTAssertFalse(vad.hasSpeech(pcm16k: silence, preGainLevels: []))

        // Synthesize voiced speech-like formant signal (180 Hz F0 + 540 Hz + 1260 Hz harmonics) for 1 second
        var voiced = [Int16](repeating: 0, count: 16_000)
        for i in 0..<voiced.count {
            let t = Double(i) / 16_000.0
            let s = 0.50 * sin(2 * .pi * 180.0 * t)
                + 0.30 * sin(2 * .pi * 540.0 * t)
                + 0.20 * sin(2 * .pi * 1260.0 * t)
            voiced[i] = Int16(max(-32_767, min(32_767, s * 8_000.0)))
        }
        XCTAssertTrue(vad.hasSpeech(pcm16k: voiced, preGainLevels: []))
    }

    // MARK: - Services & Protocols

    func testSentenceSplitterRespectsAbbreviationsAndClauses() {
        let splitter = SentenceSplitter()
        var out: [String] = []
        out.append(contentsOf: splitter.push("Dr. Smith scored 6.5 in the U.S. test. "))
        out.append(contentsOf: splitter.push("That's awesome! What happened next?"))
        if let tail = splitter.flush() {
            out.append(tail)
        }
        XCTAssertEqual(out.count, 3)
        XCTAssertEqual(out[0], "Dr. Smith scored 6.5 in the U.S. test.")
        XCTAssertEqual(out[1], "That's awesome!")
        XCTAssertEqual(out[2], "What happened next?")
    }

    func testProviderFaultPriorityAndHostedMapping() {
        // Key beats Quota even when both words appear
        XCTAssertEqual(ProviderFault.message("Insufficient permission on billing quota"), ProviderFault.key)
        // Quota beats Busy on 429 with quota message
        XCTAssertEqual(ProviderFault.classifyHttp(code: 429, hints: "insufficient_quota exceeded"), ProviderFault.quota)
        // Plain 429 -> Busy
        XCTAssertEqual(ProviderFault.classifyHttp(code: 429, hints: "rate limit reached"), ProviderFault.busy)
        // Hosted 402 -> Quota
        XCTAssertEqual(ProviderFault.hostedStageFault(stage: "语音识别", fallback: ProviderFault.asrFailed, code: 402), "语音识别：\(ProviderFault.quota)")
        XCTAssertEqual(parseHostedSseCredits(": voca-credits=1280"), 1_280)
        XCTAssertNil(parseHostedSseCredits(": keepalive"))
    }

    func testAnalysisReportParserExtractsJsonAndFallbacksHighlight() {
        let raw = """
        ```json
        {
          "score": 86,
          "note": "表达自然，动词搭配可以更地道。",
          "idiomatic": {"text": "I'm snowed under this week.", "gloss": "我这周忙翻了。"},
          "advanced": {"text": "My schedule is completely packed this week.", "gloss": "我这周日程排满了。"},
          "fixes": [{"original": "very busy", "fixed": "snowed under", "reason": "更贴近日常口语"}],
          "vocab": [
            {"word": "snowed under", "phonetic": "/snoʊd ˈʌndər/", "meaning": "忙得不可开交（口语）", "example": "I'm completely snowed under with deadlines.", "highlight": "missing_span", "register": "口语"}
          ]
        }
        ```
        """
        let parsed = AnalysisReportParser.parseAnalysisReport(raw: raw, original: "I am very busy this week.", turnId: "t1")
        XCTAssertNotNil(parsed)
        XCTAssertEqual(parsed?.review.grammar.score, 86)
        XCTAssertEqual(parsed?.review.grammar.issues.count, 1)
        XCTAssertEqual(parsed?.review.rewrites.count, 2)
        XCTAssertEqual(parsed?.vocab.count, 1)
        XCTAssertEqual(parsed?.vocab[0].meaning, "忙得不可开交")
        XCTAssertEqual(parsed?.vocab[0].highlight, "snowed under")
    }

    func testHostedAccountFaultClassificationIncludesAppleIAPCodes() {
        XCTAssertEqual(HostedAccountClient.classifyAccountFault(status: 409, code: "trial_already_used"), "体验口语仅限首购一次")
        XCTAssertEqual(HostedAccountClient.classifyAccountFault(status: 401, code: "apple_auth_failed"), "Apple 登录校验失败，请重试")
        XCTAssertEqual(HostedAccountClient.classifyAccountFault(status: 400, code: "transaction_revoked"), "该 Apple 购买已撤销或退款")
        XCTAssertEqual(HostedAccountClient.classifyAccountFault(status: 409, code: "transaction_conflict"), "该购买记录已绑定其他账号")
    }

    @MainActor
    func testVocaRouterStackAndDeepLinks() {
        let router = VocaRouter()
        XCTAssertEqual(router.stack, [.chat])
        XCTAssertFalse(router.canPop)

        router.navigate(.profile)
        router.navigate(.topup)
        XCTAssertEqual(router.stack, [.chat, .profile, .topup])
        XCTAssertEqual(VocaRoute.topup.presentation, .horizontal)
        XCTAssertEqual(VocaRoute.blindTest.presentation, .vertical)

        // Navigating to existing route pops back to it (deduplication)
        router.navigate(.profile)
        XCTAssertEqual(router.stack, [.chat, .profile])

        router.handleDeepLink("voca://vocab")
        XCTAssertEqual(router.current, .vocab)

        router.popToRoot()
        XCTAssertEqual(router.stack, [.chat])
    }

    func testSpeechTimingCursorProgress() {
        let text = "Hello world, how are you?"
        let cumulative = SpeechTiming.cumulativeWeights(text)
        let duration = SpeechTiming.estimateDurationMs(totalWeight: cumulative.last ?? 0)
        XCTAssertGreaterThan(duration, 300)
        let mid = SpeechTiming.cursorFor(
            cumulative: cumulative,
            playedMs: duration / 2,
            enqueuedMs: duration,
            audioStreaming: false
        )
        XCTAssertGreaterThan(mid, 1.0)
        XCTAssertLessThan(mid, Float(text.count))
    }

    func testCheckInMergesBlocksAndSplitsMidnight() {
        let tz = TimeZone(identifier: "Asia/Shanghai")!
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = tz
        let start = cal.date(from: DateComponents(year: 2026, month: 12, day: 8, hour: 23, minute: 58))!
        let end = cal.date(from: DateComponents(year: 2026, month: 12, day: 9, hour: 0, minute: 2))!
        let turn = SpokenTurn(endedAt: Int64(end.timeIntervalSince1970 * 1000), durationMs: 4 * 60_000)
        let weeks = buildCheckInWeeks(
            sessions: [PracticeSession(turns: [turn])],
            now: Int64(end.timeIntervalSince1970 * 1000) + 60_000,
            timeZone: tz
        )
        XCTAssertEqual(weeks.weeks.count, CheckInWeeks.columns)
        XCTAssertEqual(weeks.activeDays, 2)
        XCTAssertGreaterThan(start.timeIntervalSince1970, 0)
    }
}
