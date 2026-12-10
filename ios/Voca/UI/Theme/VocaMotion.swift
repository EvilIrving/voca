import Foundation
import SwiftUI
import UIKit

/// 全应用物理动效参数与解析方程，严格对齐 `gesture-guide` 与 Android `VocaMotion`：
///   ω = 2π / durationSec
///   k = ω²
///   ζ = max(1e-4, 1 - bounce)
///   b = 2·ζ·ω
///
/// 高频导航、抽屉、面板与菜单统一临界阻尼（bounce = 0 -> ζ = 1.0），无多余回弹与视觉疲劳，
/// 仅低频庆祝时刻允许温和欠阻尼回弹；交互松手统一将真实归一化速度传入 `interpolatingSpring`。
public enum VocaMotion {
    public static let navDurationSec: Double = 0.34
    public static let drawerDurationSec: Double = 0.32
    public static let modalDurationSec: Double = 0.38
    public static let dialogDurationSec: Double = 0.28
    public static let popupDurationSec: Double = 0.22
    public static let toastDurationSec: Double = 0.26
    public static let celebrationDurationSec: Double = 0.45
    public static let celebrationBounce: Double = 0.22

    public static let progressThreshold: Double = 0.0005
    public static let horizontalParallaxRatio: CGFloat = 0.28
    public static let horizontalScrimAlpha: Double = 0.32
    public static let modalBackdropScale: CGFloat = 0.96
    public static let modalScrimAlpha: Double = 0.42
    public static let sheetScrimAlpha: Double = 0.52
    public static let dialogStartScale: CGFloat = 0.94
    public static let dialogStartLift: CGFloat = 14
    public static let popupStartScale: CGFloat = 0.94

    /// 自然角频率 ω = 2π / durationSec。
    public static func omega(durationSec: Double) -> Double {
        precondition(durationSec > 0, "durationSec must be positive")
        return (2.0 * Double.pi) / durationSec
    }

    /// 弹簧刚度 k = ω²。
    public static func stiffness(durationSec: Double) -> Double {
        let w = omega(durationSec: durationSec)
        return w * w
    }

    /// 阻尼比 ζ = max(1e-4, 1 - bounce)。
    public static func dampingRatio(bounce: Double) -> Double {
        max(1e-4, 1.0 - bounce)
    }

    /// 阻尼系数 b = 2·ζ·ω（bounce = 0 时即临界阻尼 b_crit = 2√k）。
    public static func damping(durationSec: Double, bounce: Double = 0.0) -> Double {
        2.0 * dampingRatio(bounce: bounce) * omega(durationSec: durationSec)
    }

    /// 临界阻尼零初速精确解析解：1 - e^(-ωt) · (1 + ωt)。
    public static func settleCrit(elapsed: Double, duration: Double) -> Double {
        if elapsed <= 0 { return 0 }
        let u = omega(durationSec: duration) * elapsed
        let value = 1.0 - exp(-u) * (1.0 + u)
        return max(0.0, min(1.0, value))
    }

    /// gesture-guide 非线性橡皮筋阻力映射：(d * 0.55 * R) / (R + 0.55 * d)。
    public static func rubberBand(distance: CGFloat, range: CGFloat) -> CGFloat {
        guard range > 0 else { return 0 }
        let absD = abs(distance)
        guard absD > 0 else { return 0 }
        let mapped = (absD * 0.55 * range) / (range + 0.55 * absD)
        return distance >= 0 ? mapped : -mapped
    }

    /// 将值空间速度 (value/sec) 换算为 SwiftUI `interpolatingSpring` 要求的单位位移初速度：
    /// `initialVelocity = valueVelocity / (target - current)`，正值始终指向目标，负值表示惯性反向超调后折返。
    public static func unitSpringVelocity(
        valueVelocity: Double,
        current: CGFloat,
        target: CGFloat
    ) -> Double {
        let remaining = Double(target - current)
        guard abs(remaining) > 1e-4 else { return 0 }
        let raw = valueVelocity / remaining
        return max(-12.0, min(12.0, raw))
    }

    /// 速度连续插值弹簧：将已按剩余行程归一化的初速度直接交给底层弹簧求解器。
    public static func velocitySpring(
        durationSec: Double,
        bounce: Double = 0.0,
        initialVelocity: Double = 0.0
    ) -> Animation {
        let k = stiffness(durationSec: durationSec)
        let b = damping(durationSec: durationSec, bounce: bounce)
        let clampedV = max(-12.0, min(12.0, initialVelocity))
        return .interpolatingSpring(mass: 1.0, stiffness: k, damping: b, initialVelocity: clampedV)
    }

    // 七档 SwiftUI 物理弹簧预设
    public static let nav = Animation.spring(duration: navDurationSec, bounce: 0.0)
    public static let drawer = Animation.spring(duration: drawerDurationSec, bounce: 0.0)
    public static let modal = Animation.spring(duration: modalDurationSec, bounce: 0.0)
    public static let dialog = Animation.spring(duration: dialogDurationSec, bounce: 0.0)
    public static let popup = Animation.spring(duration: popupDurationSec, bounce: 0.0)
    public static let toast = Animation.spring(duration: toastDurationSec, bounce: 0.0)
    public static let celebration = Animation.spring(duration: celebrationDurationSec, bounce: celebrationBounce)

    /// 兼容非 View 环境读取系统「减弱动态效果」；View 内部优先使用 `@Environment(\.accessibilityReduceMotion)`。
    @MainActor
    public static var prefersReducedMotion: Bool {
        UIAccessibility.isReduceMotionEnabled
    }

    public static func resolve(_ animation: Animation, reducedMotion: Bool) -> Animation? {
        reducedMotion ? nil : animation
    }

    @MainActor
    public static func resolve(_ animation: Animation) -> Animation? {
        UIAccessibility.isReduceMotionEnabled ? nil : animation
    }

    @MainActor
    public static func withMotion(
        _ animation: Animation,
        reducedMotion: Bool? = nil,
        _ body: () -> Void
    ) {
        if reducedMotion ?? UIAccessibility.isReduceMotionEnabled {
            body()
        } else {
            withAnimation(animation, body)
        }
    }

    /// 带逻辑完成回调的物理动画：遵循系统减弱动态设置，避免依赖硬编码休眠清理离场层。
    @MainActor
    public static func withMotionCompletion(
        _ animation: Animation,
        reducedMotion: Bool,
        _ body: () -> Void,
        completion: @escaping @MainActor () -> Void
    ) {
        if reducedMotion {
            body()
            completion()
        } else {
            withAnimation(animation, completionCriteria: .logicallyComplete, body, completion: completion)
        }
    }
}
