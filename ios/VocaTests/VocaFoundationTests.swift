import XCTest
@testable import Voca

final class VocaFoundationTests: XCTestCase {

    func testAllFluentIconsParseCleanly() {
        XCTAssertEqual(FluentIcon.allCases.count, 71)
        for icon in FluentIcon.allCases {
            let cgPath = icon.cgPath
            XCTAssertFalse(cgPath.isEmpty, "Icon \(icon.rawValue) parsed to empty path")
            let bounds = cgPath.boundingBoxOfPath
            XCTAssertTrue(bounds.origin.x.isFinite && bounds.origin.y.isFinite, "Icon \(icon.rawValue) has non-finite origin")
            XCTAssertTrue(bounds.width > 0 && bounds.height > 0, "Icon \(icon.rawValue) has zero area")
            XCTAssertLessThanOrEqual(bounds.maxX, icon.viewBox.width + 2.0, "Icon \(icon.rawValue) exceeds viewBox width")
            XCTAssertLessThanOrEqual(bounds.maxY, icon.viewBox.height + 2.0, "Icon \(icon.rawValue) exceeds viewBox height")
        }
        XCTAssertEqual(FluentIcons.apple, .apple)
        XCTAssertEqual(FluentIcons.send, .send)
    }

    func testMotionPhysicsEquations() {
        XCTAssertEqual(VocaMotion.settleCrit(elapsed: 0, duration: 0.34), 0, accuracy: 1e-6)
        XCTAssertGreaterThan(VocaMotion.settleCrit(elapsed: 0.34, duration: 0.34), 0.98)
        XCTAssertEqual(VocaMotion.dampingRatio(bounce: 0.0), 1.0, accuracy: 1e-6)
        XCTAssertEqual(VocaMotion.dampingRatio(bounce: 0.22), 0.78, accuracy: 1e-6)
        XCTAssertEqual(VocaMotion.stiffness(durationSec: 0.34), 341.5, accuracy: 0.2)
    }

    func testBundledCoreLexiconLoadsAndDiagnoses() {
        let lexicon = CoreLexicon.loadBundled(bundle: Bundle(for: VocaFoundationTests.self))
        let mainLexicon = lexicon.isEmpty ? CoreLexicon.loadBundled(bundle: .main) : lexicon
        XCTAssertEqual(mainLexicon.entries.count, 3_743)

        let texts = [
            "I think working from home makes people more productive because they can organize their schedule better.",
            "However, sometimes communication becomes difficult when everyone lives in different time zones.",
            "We need to analyze the situation and find a reasonable solution for the whole team.",
        ]
        let profile = mainLexicon.diagnose(texts)
        XCTAssertTrue(profile.enoughData)
        XCTAssertTrue(profile.activeWords.contains("organise") || profile.activeWords.contains("organize"))
        XCTAssertNotNil(lexiconProfileSummary(profile))
    }

    func testVocabRecallInflectionMatching() {
        XCTAssertTrue(containsChunk(text: "We finally wrapped up the project yesterday.", chunk: "wrap up"))
        XCTAssertTrue(containsChunk(text: "She is making up her mind right now.", chunk: "make up"))
        XCTAssertTrue(containsChunk(text: "He tried out the new cafe.", chunk: "try out"))
        XCTAssertFalse(containsChunk(text: "Hello world from Swift", chunk: "word"))
    }

    func testSentenceDiffHighlightsChanges() {
        let diff = diffSentence(original: "I very like this coffee", rewrite: "I really like this coffee")
        XCTAssertTrue(diff.hasDiff)
        XCTAssertTrue(diff.original.contains(where: { $0.text == "very" && $0.mark == .changed }))
        XCTAssertTrue(diff.rewrite.contains(where: { $0.text == "really" && $0.mark == .changed }))
    }

    func testSpeechGateDropAndNormalize() {
        var tone = [Int16](repeating: 0, count: 16_000)
        for i in 0..<tone.count {
            tone[i] = Int16(sin(Double(i) * 0.1) * 500.0)
        }
        let normalized = SpeechGate.normalize(pcm: tone)
        XCTAssertEqual(normalized.count, tone.count)
        let peak = normalized.map { abs($0) }.max() ?? 0
        XCTAssertGreaterThan(peak, 0.05)

        let probs = [Float](repeating: 0.8, count: 12) // 12 * 32ms = 384ms
        XCTAssertEqual(SpeechGate.longestSpeechMs(probabilities: probs), 384)
        XCTAssertFalse(SpeechGate.shouldDrop(384))
        XCTAssertTrue(SpeechGate.shouldDrop(256))
    }

    func testTurnFlowLifecycle() {
        var state = TurnFlowState()
        let r1 = TurnFlow.reduce(state: state, event: .pressStart, nowMs: 1000)
        state = r1.state
        guard case .recording(let userId) = state.phase else {
            return XCTFail("Expected recording phase")
        }
        let r2 = TurnFlow.reduce(state: state, event: .commitRecording, nowMs: 2000)
        state = r2.state
        XCTAssertEqual(state.phase, .transcribing(userTurnId: userId))

        let r3 = TurnFlow.reduce(
            state: state,
            event: .transcribed(userTurnId: userId, text: "How is it going?", audioPath: "/tmp/a.wav", durationMs: 2200),
            nowMs: 3000
        )
        state = r3.state
        guard case .responding(let uId, let echoId) = state.phase else {
            return XCTFail("Expected responding phase")
        }
        XCTAssertEqual(uId, userId)
        XCTAssertEqual(state.turns.count, 1)

        let r4 = TurnFlow.reduce(state: state, event: .assistantDelta(echoTurnId: echoId, delta: "Doing great!"), nowMs: 3100)
        state = r4.state
        XCTAssertEqual(state.turns.count, 2)
        XCTAssertEqual(state.turns.last?.text, "Doing great!")

        let r5 = TurnFlow.reduce(state: state, event: .replyComplete(echoTurnId: echoId), nowMs: 3500)
        XCTAssertEqual(r5.state.phase, .idle)
        XCTAssertTrue(r5.effects.contains(where: { if case .persist(_, true) = $0 { return true }; return false }))
    }

    func testVoiceGestureHoldLockAndCancel() {
        var state = VoiceGestureState()
        state = state.reduce(.down(atMs: 1000)).state
        let held = state.reduce(.held(atMs: 1200))
        state = held.state
        XCTAssertEqual(state.phase, .holding)
        XCTAssertEqual(held.actions, [.startRecording])

        let locked = state.reduce(.move(left: 0, up: VoiceGesture.lockSpan, leftSpeed: 0, upSpeed: 0))
        XCTAssertEqual(locked.state.phase, .locked)

        let sent = locked.state.reduce(.send)
        XCTAssertEqual(sent.state.phase, .idle)
        XCTAssertEqual(sent.actions, [.finish(cancelled: false)])
    }

    func testSessionStoreSQLiteCRUD() async throws {
        let db = try VocaDatabase(path: ":memory:")
        let store = SessionStore(db: db)

        let userTurn = Turn(id: "u1", speaker: .user, text: "Hello there", sessionId: "s1", durationMs: 3200, seq: 1)
        await store.insertTurn(userTurn, createdAt: 10_000)

        let review = Review(
            original: "Hello there",
            grammar: GrammarReview(score: 92, note: "自然"),
            pronunciation: PronunciationReview(score: 88, note: "清晰"),
            rewrites: [Rewrite(register: .idiomatic, text: "Hey there!", gloss: "更随和")]
        )
        let savedReview = await store.saveReview(turnId: "u1", review: review)
        XCTAssertTrue(savedReview)

        let loaded = await store.loadSessionTurns(sessionId: "s1")
        XCTAssertEqual(loaded.count, 1)
        XCTAssertEqual(loaded[0].review?.overallScore, 90)

        let closed = await store.closeSession(id: "s1", startedAt: 9_000, endedAt: 15_000, mode: .chunkDrill)
        XCTAssertEqual(closed?.rounds, 1)
        XCTAssertEqual(closed?.pronunciationAvg, 88)
        XCTAssertEqual(closed?.grammarAvg, 92)
        XCTAssertEqual(closed?.mode, .chunkDrill)

        // 删除轮次后 updateTurn 不得复活
        await store.deleteTurn(turnId: "u1")
        let resurrected = await store.updateTurn(userTurn)
        XCTAssertFalse(resurrected)

        // 生词 NOCASE 去重与掌握度单调递增
        let card = VocabCard(id: "wrap up", word: "Wrap up", phonetic: "/ræp ʌp/", meaning: "收尾（口语）", example: "Let's wrap up.", highlight: "wrap up", repeats: 1)
        await store.recordVocab([card], now: 20_000)
        await store.recordVocabRecall(word: "wrap up", mastery: .mastered, now: 30_000)
        await store.recordVocabRecall(word: "WRAP UP", mastery: .prompted, now: 40_000)
        let vocab = await store.loadVocab()
        XCTAssertEqual(vocab.count, 1)
        XCTAssertEqual(vocab[0].meaning, "收尾")
        XCTAssertEqual(vocab[0].mastery, .mastered)
        XCTAssertEqual(vocab[0].repeats, 3)
    }

    func testDiagLogSecretRedaction() {
        let raw = #"Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abc "api_key":"sk-1234567890abcdef" user@example.com"#
        let clean = DiagLog.sanitizeSecrets(raw)
        XCTAssertFalse(clean.contains("eyJhbGci"))
        XCTAssertFalse(clean.contains("sk-1234567890abcdef"))
        XCTAssertFalse(clean.contains("user@example.com"))
        XCTAssertTrue(clean.contains("u***@example.com"))
    }

    @MainActor
    func testSettingsStoreAndProjection() {
        let suiteName = "cain.com.voca.test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let secrets = InMemorySecretStore()

        let store = SettingsStore(defaults: defaults, secrets: secrets, defaultHostedUrl: "https://voca-api.onecat.work")
        store.update { s in
            var copy = s
            copy.asr = copy.asr.saved(.qwen, key: "sk-test-asr")
            copy.analysis = copy.analysis.amend("deepseek") { creds in
                var c = creds
                c.apiKey = "sk-test-ds"
                c.model = "deepseek-chat"
                return c
            }.select("deepseek")
            return copy
        }

        let reloaded = SettingsStore(defaults: defaults, secrets: secrets, defaultHostedUrl: "https://voca-api.onecat.work")
        XCTAssertEqual(reloaded.settings.asr.resolvedProvider, .qwen)
        XCTAssertEqual(reloaded.settings.asr.qwenApiKey, "sk-test-asr")
        XCTAssertEqual(reloaded.settings.analysis.provider, "deepseek")
        XCTAssertEqual(reloaded.settings.analysis.model, "deepseek-chat")

        let lines = SettingsProjection.providerLines(reloaded.settings)
        XCTAssertTrue(lines.contains(where: { $0.group == .asr && $0.key == "qwen" && $0.active && $0.configured }))
        XCTAssertTrue(lines.contains(where: { $0.group == .text && $0.key == "deepseek" && $0.active && $0.configured }))
    }
}
