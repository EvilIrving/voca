import Foundation

/// 输入条五档手势态：草稿输入是文字模式，不在本状态机内。
public enum VoicePhase: Hashable, Sendable {
    case idle
    case holding
    case locked
    case paused
    case cancelling
}

/// 手指位移（pt），向左与向上取正值，未动方向为 0。
public struct VoiceShift: Hashable, Sendable {
    public static let none = VoiceShift()

    public let left: CGFloat
    public let up: CGFloat

    public init(left: CGFloat = 0, up: CGFloat = 0) {
        self.left = left
        self.up = up
    }
}

/// 输入条手势唯一一份阈值与曲线定义，与 Android `VoiceGesture` 和画板 164:2 严格一致。
public enum VoiceGesture {
    public static let holdMs: Int64 = 190
    public static let doubleTouchMs: Int64 = 400
    public static let cancelSpanRatio: CGFloat = 0.35
    public static let cancelSpanMax: CGFloat = 140
    public static let cancelSpanDefault: CGFloat = 126
    public static let lockSpan: CGFloat = 96
    public static let lockableProgress: CGFloat = 0.7
    public static let releaseCancelBelow: CGFloat = 0.45
    public static let shrinkFloor: CGFloat = 0.7
    public static let maxHandsFreeMs: Int64 = 300_000
    public static let lastWarningMs: Int64 = 30_000
    public static let orbCancelDistance: CGFloat = 68

    private static let followFactor: CGFloat = 0.3
    private static let levelFollowFactor: CGFloat = 0.1

    public static func cancelSpan(bandWidth: CGFloat) -> CGFloat {
        min(bandWidth * cancelSpanRatio, cancelSpanMax)
    }

    public static func handsFreeProgress(elapsedMs: Int64) -> CGFloat {
        let raw = CGFloat(elapsedMs) / CGFloat(maxHandsFreeMs)
        return max(0, min(1, raw))
    }

    public static func inLastWarning(elapsedMs: Int64) -> Bool {
        elapsedMs >= (maxHandsFreeMs - lastWarningMs)
    }

    public static func startsRecordingAfter(heldMs: Int64) -> Bool {
        heldMs >= holdMs
    }

    public static func pressGap(atMs: Int64, lastPressAtMs: Int64) -> Int64 {
        lastPressAtMs == Int64.min ? Int64.max : (atMs - lastPressAtMs)
    }

    public static func ignoredAsDoubleTouch(gapMs: Int64) -> Bool {
        gapMs >= 0 && gapMs < doubleTouchMs
    }

    public static func cancelProgress(left: CGFloat, span: CGFloat = cancelSpanDefault) -> CGFloat {
        max(0, min(1, 1 - left / span))
    }

    public static func cancelsOnRelease(progress: CGFloat) -> Bool {
        progress < releaseCancelBelow
    }

    public static func cancelsWhileDragging(left: CGFloat, span: CGFloat = cancelSpanDefault) -> Bool {
        left >= span
    }

    public static func locksOnRelease(up: CGFloat, progress: CGFloat) -> Bool {
        up >= lockSpan && progress >= lockableProgress
    }

    public static func locksWhileDragging(up: CGFloat, progress: CGFloat) -> Bool {
        up >= lockSpan && progress >= lockableProgress
    }

    public static func lockProgress(up: CGFloat) -> CGFloat {
        max(0, min(1, up / lockSpan))
    }

    public static func circleScale(progress: CGFloat) -> CGFloat {
        max(shrinkFloor, min(1, shrinkFloor + (1 - shrinkFloor) * progress))
    }

    public static func hintAlpha(progress: CGFloat) -> CGFloat {
        max(0, min(1, progress))
    }

    public static func follow(current: CGFloat, target: CGFloat) -> CGFloat {
        max(0, current * (1 - followFactor) + target * followFactor)
    }

    public static func smoothLevel(current: CGFloat, input: CGFloat) -> CGFloat {
        current * (1 - levelFollowFactor) + input * levelFollowFactor
    }
}

/// 录音计时：分、两位数秒、逗号、十分位（如 0:04,6）。
public func formatBarClock(_ ms: Int64) -> String {
    let clamped = max(0, ms)
    let total = clamped / 1_000
    return String(format: "%d:%02d,%d", Int(total / 60), Int(total % 60), Int((clamped % 1_000) / 100))
}

/// 简洁分秒计时：M:SS（如 0:07、2:41）。
public func formatClockShort(_ ms: Int64) -> String {
    let total = max(0, ms / 1_000)
    return String(format: "%d:%02d", Int(total / 60), Int(total % 60))
}

public enum VoiceGestureEvent: Hashable, Sendable {
    case down(atMs: Int64)
    case held(atMs: Int64)
    case move(left: CGFloat, up: CGFloat, leftSpeed: CGFloat, upSpeed: CGFloat, span: CGFloat = VoiceGesture.cancelSpanDefault)
    case up(leftSpeed: CGFloat, upSpeed: CGFloat, span: CGFloat = VoiceGesture.cancelSpanDefault, tapStartsHandsFree: Bool = false, outsideOrb: Bool = false)
    case send
    case toText
    case cancel
    case pause
    case resume
    case turnEnded
}

public enum VoiceGestureAction: Hashable, Sendable {
    case startRecording
    case stageCancel(Bool)
    case finish(cancelled: Bool)
    case transcribeToDraft
    case openDraft
}

public struct VoiceGestureState: Hashable, Sendable {
    public var phase: VoicePhase
    public var pressed: Bool
    public var pressedAtMs: Int64
    public var lastPressAtMs: Int64
    public var raw: VoiceShift
    public var shift: VoiceShift
    public var cancelStaged: Bool

    public var cancelling: Bool {
        phase == .cancelling || cancelStaged
    }

    public init(
        phase: VoicePhase = .idle,
        pressed: Bool = false,
        pressedAtMs: Int64 = 0,
        lastPressAtMs: Int64 = Int64.min,
        raw: VoiceShift = .none,
        shift: VoiceShift = .none,
        cancelStaged: Bool = false
    ) {
        self.phase = phase
        self.pressed = pressed
        self.pressedAtMs = pressedAtMs
        self.lastPressAtMs = lastPressAtMs
        self.raw = raw
        self.shift = shift
        self.cancelStaged = cancelStaged
    }

    public func reduce(_ event: VoiceGestureEvent) -> VoiceGestureReduction {
        switch event {
        case .down(let atMs):
            return handleDown(atMs: atMs)
        case .held(let atMs):
            return handleHeld(atMs: atMs)
        case .move(let left, let up, _, _, let span):
            return handleMove(left: left, up: up, span: span)
        case .up(_, _, let span, let tapStartsHandsFree, let outsideOrb):
            return handleUp(span: span, tapStartsHandsFree: tapStartsHandsFree, outsideOrb: outsideOrb)
        case .send:
            return handleFinish(cancelled: false)
        case .toText:
            return handleToText()
        case .cancel:
            return handleFinish(cancelled: true)
        case .pause:
            guard phase == .locked else { return VoiceGestureReduction(state: self) }
            var next = self
            next.phase = .paused
            next.pressed = false
            return VoiceGestureReduction(state: next)
        case .resume:
            guard phase == .paused else { return VoiceGestureReduction(state: self) }
            var next = self
            next.phase = .locked
            return VoiceGestureReduction(state: next)
        case .turnEnded:
            guard phase != .idle else { return VoiceGestureReduction(state: self) }
            return VoiceGestureReduction(state: VoiceGestureState(lastPressAtMs: lastPressAtMs))
        }
    }

    private func handleDown(atMs: Int64) -> VoiceGestureReduction {
        if pressed { return VoiceGestureReduction(state: self) }
        let usable = phase == .idle && !VoiceGesture.ignoredAsDoubleTouch(gapMs: VoiceGesture.pressGap(atMs: atMs, lastPressAtMs: lastPressAtMs))
        var next = self
        next.pressed = usable
        next.pressedAtMs = atMs
        next.lastPressAtMs = atMs
        next.raw = .none
        next.shift = .none
        next.cancelStaged = false
        return VoiceGestureReduction(state: next)
    }

    private func handleHeld(atMs: Int64) -> VoiceGestureReduction {
        guard pressed, phase == .idle, VoiceGesture.startsRecordingAfter(heldMs: atMs - pressedAtMs) else {
            return VoiceGestureReduction(state: self)
        }
        var next = self
        next.phase = .holding
        return VoiceGestureReduction(state: next, actions: [.startRecording])
    }

    private func handleMove(left: CGFloat, up: CGFloat, span: CGFloat) -> VoiceGestureReduction {
        guard pressed, phase != .idle else { return VoiceGestureReduction(state: self) }
        let nextRaw = VoiceShift(left: max(0, left), up: max(0, up))
        let followed = VoiceShift(
            left: VoiceGesture.follow(current: shift.left, target: nextRaw.left),
            up: VoiceGesture.follow(current: shift.up, target: nextRaw.up)
        )
        if phase != .holding {
            var next = self
            next.raw = nextRaw
            next.shift = followed
            return VoiceGestureReduction(state: next)
        }
        let progress = VoiceGesture.cancelProgress(left: nextRaw.left, span: span)
        let lockNow = VoiceGesture.locksWhileDragging(up: nextRaw.up, progress: progress)
        let cancelNow = !lockNow && VoiceGesture.cancelsWhileDragging(left: nextRaw.left, span: span)
        let staged = !lockNow && VoiceGesture.cancelsOnRelease(progress: progress)

        var next = self
        next.raw = nextRaw
        next.shift = followed
        if lockNow {
            next.phase = .locked
            next.cancelStaged = false
        } else if cancelNow {
            next.phase = .cancelling
            next.cancelStaged = true
        } else {
            next.cancelStaged = staged
        }

        var actions: [VoiceGestureAction] = []
        if !cancelNow && staged != cancelStaged {
            actions.append(.stageCancel(staged))
        }
        if cancelNow {
            actions.append(.finish(cancelled: true))
        }
        return VoiceGestureReduction(state: next, actions: actions)
    }

    private func handleUp(span: CGFloat, tapStartsHandsFree: Bool, outsideOrb: Bool) -> VoiceGestureReduction {
        guard pressed else { return VoiceGestureReduction(state: self) }
        var released = self
        released.pressed = false
        released.raw = .none
        released.shift = .none

        switch phase {
        case .idle:
            if tapStartsHandsFree {
                released.phase = .locked
                return VoiceGestureReduction(state: released, actions: [.startRecording])
            } else {
                return VoiceGestureReduction(state: released, actions: [.openDraft])
            }
        case .holding:
            let progress = VoiceGesture.cancelProgress(left: raw.left, span: span)
            let lock = !outsideOrb && VoiceGesture.locksOnRelease(up: raw.up, progress: progress)
            let cancel = outsideOrb || (!lock && VoiceGesture.cancelsOnRelease(progress: progress))
            released.cancelStaged = false
            if lock {
                released.phase = .locked
                return VoiceGestureReduction(
                    state: released,
                    actions: cancelStaged ? [.stageCancel(false)] : []
                )
            } else if cancel {
                released.phase = .idle
                return VoiceGestureReduction(state: released, actions: [.finish(cancelled: true)])
            } else {
                released.phase = .idle
                return VoiceGestureReduction(state: released, actions: [.finish(cancelled: false)])
            }
        case .cancelling:
            released.phase = .idle
            released.cancelStaged = false
            return VoiceGestureReduction(state: released)
        case .locked, .paused:
            return VoiceGestureReduction(state: released)
        }
    }

    private func handleToText() -> VoiceGestureReduction {
        guard phase == .locked || phase == .paused else { return VoiceGestureReduction(state: self) }
        var next = self
        next.phase = .idle
        next.pressed = false
        next.cancelStaged = false
        next.raw = .none
        next.shift = .none
        return VoiceGestureReduction(state: next, actions: [.transcribeToDraft])
    }

    private func handleFinish(cancelled: Bool) -> VoiceGestureReduction {
        guard phase == .locked || phase == .paused else { return VoiceGestureReduction(state: self) }
        var next = self
        next.phase = .idle
        next.pressed = false
        next.cancelStaged = false
        next.raw = .none
        next.shift = .none
        return VoiceGestureReduction(state: next, actions: [.finish(cancelled: cancelled)])
    }
}

public struct VoiceGestureReduction: Hashable, Sendable {
    public let state: VoiceGestureState
    public let actions: [VoiceGestureAction]

    public init(state: VoiceGestureState, actions: [VoiceGestureAction] = []) {
        self.state = state
        self.actions = actions
    }
}
