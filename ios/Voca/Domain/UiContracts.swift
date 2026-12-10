import Foundation

public enum ChatPhase: String, Sendable, Equatable {
    case idle
    case recording
    case transcribing
    case thinking
    case speaking
}

public struct VoicePreview: Sendable, Equatable {
    public let durationMs: Int64
    public let progress: Double
    public let playing: Bool
    public let waveform: [UInt8]

    public init(
        durationMs: Int64,
        progress: Double = 0,
        playing: Bool = false,
        waveform: [UInt8] = []
    ) {
        self.durationMs = durationMs
        self.progress = progress
        self.playing = playing
        self.waveform = waveform
    }
}

public struct VoiceDraftState: Sendable, Equatable {
    public let turnId: String
    public let durationMs: Int64
    public var text: String
    public var transcribing: Bool
    public let waveform: [UInt8]

    public init(
        turnId: String,
        durationMs: Int64,
        text: String = "",
        transcribing: Bool = true,
        waveform: [UInt8] = []
    ) {
        self.turnId = turnId
        self.durationMs = durationMs
        self.text = text
        self.transcribing = transcribing
        self.waveform = waveform
    }
}

public struct ChatUiState: Sendable, Equatable {
    public var phase: ChatPhase
    public var turns: [Turn]
    public var streamingTurnId: String?
    public var streamingText: String
    public var cancelArmed: Bool
    public var failedReplyTurnId: String?
    public var sessionId: String?
    public var sessionName: String
    public var practiceMode: PracticeMode
    public var targetChunks: [String]
    public var voiceDraft: VoiceDraftState?

    public init(
        phase: ChatPhase = .idle,
        turns: [Turn] = [],
        streamingTurnId: String? = nil,
        streamingText: String = "",
        cancelArmed: Bool = false,
        failedReplyTurnId: String? = nil,
        sessionId: String? = nil,
        sessionName: String = "",
        practiceMode: PracticeMode = .free,
        targetChunks: [String] = [],
        voiceDraft: VoiceDraftState? = nil
    ) {
        self.phase = phase
        self.turns = turns
        self.streamingTurnId = streamingTurnId
        self.streamingText = streamingText
        self.cancelArmed = cancelArmed
        self.failedReplyTurnId = failedReplyTurnId
        self.sessionId = sessionId
        self.sessionName = sessionName
        self.practiceMode = practiceMode
        self.targetChunks = targetChunks
        self.voiceDraft = voiceDraft
    }
}

public struct PlaybackSnapshot: Sendable, Equatable {
    public let playedMs: Int64
    public let enqueuedMs: Int64
    public let audioStreaming: Bool
    public let active: Bool

    public init(
        playedMs: Int64 = 0,
        enqueuedMs: Int64 = 0,
        audioStreaming: Bool = false,
        active: Bool = false
    ) {
        self.playedMs = playedMs
        self.enqueuedMs = enqueuedMs
        self.audioStreaming = audioStreaming
        self.active = active
    }
}

public enum TopupSuccessKind: String, Sendable, Equatable, Hashable {
    case pack
    case subscription
    case autoRenewal
}

public struct TopupSuccessInfo: Sendable, Equatable, Hashable {
    public let addedCredits: Int64
    public let totalCredits: Int64
    public let kind: TopupSuccessKind
    public let detail: String

    public init(
        addedCredits: Int64,
        totalCredits: Int64,
        kind: TopupSuccessKind = .pack,
        detail: String = ""
    ) {
        self.addedCredits = addedCredits
        self.totalCredits = totalCredits
        self.kind = kind
        self.detail = detail
    }
}

public enum PurchaseStage: Sendable, Equatable {
    case idle
    case requestingStoreKit(productId: String)
    case verifyingServer(productId: String)
    case restoring

    public var isActive: Bool {
        self != .idle
    }

    public var isVerifyingServer: Bool {
        if case .verifyingServer = self { return true }
        return false
    }
}

public struct PendingAppleSettlement: Sendable, Equatable {
    public let transactionId: String
    public let originalTransactionId: String
    public let productId: String
    public let jwsRepresentation: String
    public let renewalJws: String?
    public let failureMessage: String?

    public init(
        transactionId: String,
        originalTransactionId: String,
        productId: String,
        jwsRepresentation: String,
        renewalJws: String? = nil,
        failureMessage: String? = nil
    ) {
        self.transactionId = transactionId
        self.originalTransactionId = originalTransactionId
        self.productId = productId
        self.jwsRepresentation = jwsRepresentation
        self.renewalJws = renewalJws
        self.failureMessage = failureMessage
    }
}

public struct RemoteConfig: Codable, Sendable, Equatable {
    public let minVersionCode: Int
    public let latestVersionCode: Int
    public let latestVersionName: String
    public let updateUrl: String
    public let maintenanceMessage: String
    public let noticeBanner: String
    public let flags: [String: Bool]

    public init(
        minVersionCode: Int = 1,
        latestVersionCode: Int = 1,
        latestVersionName: String = "1.0.0",
        updateUrl: String = "",
        maintenanceMessage: String = "",
        noticeBanner: String = "",
        flags: [String: Bool] = [:]
    ) {
        self.minVersionCode = minVersionCode
        self.latestVersionCode = latestVersionCode
        self.latestVersionName = latestVersionName
        self.updateUrl = updateUrl
        self.maintenanceMessage = maintenanceMessage
        self.noticeBanner = noticeBanner
        self.flags = flags
    }
}

public enum FeedbackResult: Sendable, Equatable {
    case sent
    case failed(String)
}

public enum UpdateCheckResult: Sendable, Equatable {
    case upToDate(String)
    case available(versionCode: Int, versionName: String, updateUrl: String, force: Bool)
    case failed(String)
}

public struct NoticeItem: Identifiable, Sendable {
    public let id: Int64
    public let message: String
    public let actionLabel: String?
    public let durationMs: Int64
    public let onAction: (@MainActor @Sendable () -> Void)?

    public var hasAction: Bool {
        actionLabel != nil && onAction != nil
    }

    public init(
        id: Int64,
        message: String,
        actionLabel: String? = nil,
        durationMs: Int64 = 2_400,
        onAction: (@MainActor @Sendable () -> Void)? = nil
    ) {
        self.id = id
        self.message = message
        self.actionLabel = actionLabel
        self.durationMs = durationMs
        self.onAction = onAction
    }
}

@MainActor
public final class NoticeCenter: ObservableObject {
    public nonisolated static let defaultDurationMs: Int64 = 2_400
    public nonisolated static let defaultActionDurationMs: Int64 = 5_000

    @Published public private(set) var current: NoticeItem?

    private var nextId: Int64 = 0
    private var pendingPlain: NoticeItem?

    public init() {}

    public func show(_ message: String, durationMs: Int64 = defaultDurationMs) {
        let clean = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        nextId += 1
        let item = NoticeItem(id: nextId, message: clean, durationMs: durationMs)
        if current?.hasAction == true {
            pendingPlain = item
        } else {
            current = item
        }
    }

    public func showAction(
        _ message: String,
        actionLabel: String,
        durationMs: Int64 = defaultActionDurationMs,
        onAction: @escaping @MainActor @Sendable () -> Void
    ) {
        let cleanMessage = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanMessage.isEmpty else { return }
        let cleanLabel = actionLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanLabel.isEmpty else {
            show(cleanMessage, durationMs: durationMs)
            return
        }
        nextId += 1
        current = NoticeItem(
            id: nextId,
            message: cleanMessage,
            actionLabel: cleanLabel,
            durationMs: durationMs,
            onAction: onAction
        )
    }

    public func dismiss(id: Int64? = nil) {
        guard let id else {
            current = nil
            pendingPlain = nil
            return
        }
        guard current?.id == id else { return }
        promotePending()
    }

    public func triggerAction(id: Int64) {
        guard let item = current, item.id == id else { return }
        let action = item.onAction
        promotePending()
        action?()
    }

    private func promotePending() {
        current = pendingPlain
        pendingPlain = nil
    }
}

public enum NightEditorKind: String, Sendable, Hashable {
    case prompt
    case memory

    public var title: String {
        switch self {
        case .prompt: return "系统提示词"
        case .memory: return "全局记忆"
        }
    }
}
