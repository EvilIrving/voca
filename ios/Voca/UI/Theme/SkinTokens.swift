import SwiftUI

public struct SkinId: Equatable, Hashable, Sendable {
    public let wire: String
    public init(_ wire: String) { self.wire = wire }
}

public enum Tone: Sendable {
    case you, coach, accent, pronunciation, grammar, warning, danger
}

public struct RoleColors: Sendable {
    public let canvas: Color
    public let surface: Color
    public let surfaceRaised: Color
    public let surfaceElevated: Color
    public let line: Color
    public let text1: Color
    public let text2: Color
    public let text3: Color
    public let text4: Color
    public let you: Color
    public let youEnd: Color
    public let coach: Color
    public let coachEnd: Color
    public let coachAccent: Color
    public let accent: Color
    public let pronunciation: Color
    public let grammar: Color
    public let danger: Color
    public let warning: Color
    public let onYou: Color
    public let onCoach: Color
    public let onAccent: Color
    public let onDanger: Color
    public let youTint: Color
    public let youTintSoft: Color
    public let coachTint: Color
    public let pronunciationTint: Color
    public let grammarTint: Color
    public let dangerTint: Color
    public let warningTint: Color
    public let accentSoft: Color
    public let strokeSubtle: Color
    public let strokeSoft: Color
    public let strokeMuted: Color
    public let scrim: Color
    public let dockFill: Color
    public let ambient1: Color
    public let ambient2: Color
    public let ambient3: Color
    public let shadowYou: Color
    public let shadowCoach: Color
    public let shadowSound: Color
    public let shadowFloat: Color
    public let heat: [Color]

    public func toneColor(_ tone: Tone) -> Color {
        switch tone {
        case .you: you
        case .coach: coachAccent
        case .accent: accent
        case .pronunciation: pronunciation
        case .grammar: grammar
        case .warning: warning
        case .danger: danger
        }
    }

    public func scoreColor(_ score: Int) -> Color {
        if score >= 85 { return you }
        if score >= 70 { return warning }
        return danger
    }
}

public struct RoleShapes: Sendable {
    public let xs: CGFloat
    public let sm: CGFloat
    public let md: CGFloat
    public let chip: CGFloat
    public let correction: CGFloat
    public let control: CGFloat
    public let bubble: CGFloat
    public let bubbleTail: CGFloat
    public let card: CGFloat
    public let sheet: CGFloat
    public let dock: CGFloat
    public let pill: CGFloat
}

public struct RoleSpace: Sendable {
    public let edge: CGFloat
    public let stack: CGFloat
    public let inline: CGFloat
}

public struct RoleSize: Sendable {
    public let orb: CGFloat
    public let orbLive: CGFloat
    public let dock: CGFloat
}

public struct RoleEffects: Sendable {
    public let isGlow: Bool
    public let glowBlur: CGFloat
    public let coachBlur: CGFloat
    public let floatBlur: CGFloat
    public let glowOffsetY: CGFloat
    public let coachOffsetY: CGFloat
    public let floatOffsetY: CGFloat
}

public struct PressFeedback: Sendable {
    public let dim: Double
    public let scale: CGFloat
    public let sink: CGFloat
}

public struct SkinTokens: Sendable {
    public let id: SkinId
    public let displayName: String
    public let isLight: Bool
    public let colors: RoleColors
    public let shapes: RoleShapes
    public let space: RoleSpace
    public let size: RoleSize
    public let effects: RoleEffects
    public let press: PressFeedback
}

private struct VocaSkinKey: EnvironmentKey {
    static let defaultValue: SkinTokens = SkinRegistry.default
}

public extension EnvironmentValues {
    var vocaSkin: SkinTokens {
        get { self[VocaSkinKey.self] }
        set { self[VocaSkinKey.self] = newValue }
    }
}
