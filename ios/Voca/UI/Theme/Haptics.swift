import UIKit

/// 轻量 iOS 触感反馈：仅用于明确的物理节点（按住收音、锁定免手持、取消预警与操作确认）。
@MainActor
public enum Haptics {
    private static let lightImpact = UIImpactFeedbackGenerator(style: .light)
    private static let mediumImpact = UIImpactFeedbackGenerator(style: .medium)
    private static let rigidImpact = UIImpactFeedbackGenerator(style: .rigid)
    private static let selectionGenerator = UISelectionFeedbackGenerator()
    private static let notificationGenerator = UINotificationFeedbackGenerator()

    public static func prepare() {
        lightImpact.prepare()
        mediumImpact.prepare()
        selectionGenerator.prepare()
    }

    public static func light() {
        lightImpact.impactOccurred()
    }

    public static func medium() {
        mediumImpact.impactOccurred()
    }

    public static func rigid() {
        rigidImpact.impactOccurred()
    }

    public static func selection() {
        selectionGenerator.selectionChanged()
    }

    public static func success() {
        notificationGenerator.notificationOccurred(.success)
    }

    public static func warning() {
        notificationGenerator.notificationOccurred(.warning)
    }

    public static func error() {
        notificationGenerator.notificationOccurred(.error)
    }
}
