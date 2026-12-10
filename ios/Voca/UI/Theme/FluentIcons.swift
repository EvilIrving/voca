// 由 tools/gen-ios-icons.mjs 从微软 Fluent System Icons 真实路径生成，改动请回到脚本。
import CoreGraphics
import Foundation
import SwiftUI

public struct IconSpec: Sendable {
    public let width: CGFloat
    public let height: CGFloat
    public let pathData: String

    public init(width: CGFloat, height: CGFloat, pathData: String) {
        self.width = width
        self.height = height
        self.pathData = pathData
    }
}

/// 完整纯 Swift SVG path 解析器：支持全部 20 条 SVG 1.1 指令（M/m/L/l/H/h/V/v/C/c/S/s/Q/q/T/t/A/a/Z/z），
/// 涵盖紧凑浮点、压缩弧线标志位与 W3C F.6.5 椭圆弧转三次贝塞尔曲线。
public enum SVGPathParser {

    public static func parseCGPath(_ data: String) -> CGPath {
        let path = CGMutablePath()
        var scanner = Scanner(data)

        var current = CGPoint.zero
        var subpathStart = CGPoint.zero
        var lastCubicControl: CGPoint? = nil
        var lastQuadControl: CGPoint? = nil
        var command: UInt8 = 0
        var hasCurrent = false

        while true {
            scanner.skipSeparators()
            guard let peek = scanner.peekByte() else { break }

            if isCommandByte(peek) {
                command = peek
                scanner.advance()
            } else if command == 0 {
                break
            }

            switch command {
            case UInt8(ascii: "M"), UInt8(ascii: "m"):
                let relative = (command == UInt8(ascii: "m"))
                guard let x = scanner.readNumber(), let y = scanner.readNumber() else {
                    command = 0
                    continue
                }
                let target = (relative && hasCurrent)
                    ? CGPoint(x: current.x + x, y: current.y + y)
                    : CGPoint(x: x, y: y)
                path.move(to: target)
                current = target
                subpathStart = target
                hasCurrent = true
                lastCubicControl = nil
                lastQuadControl = nil
                // SVG 规范：M/m 后续隐式坐标对按 L/l 处理。
                command = relative ? UInt8(ascii: "l") : UInt8(ascii: "L")

            case UInt8(ascii: "L"), UInt8(ascii: "l"):
                let relative = (command == UInt8(ascii: "l"))
                guard let x = scanner.readNumber(), let y = scanner.readNumber() else {
                    command = 0
                    continue
                }
                let target = relative ? CGPoint(x: current.x + x, y: current.y + y) : CGPoint(x: x, y: y)
                path.addLine(to: target)
                current = target
                hasCurrent = true
                lastCubicControl = nil
                lastQuadControl = nil

            case UInt8(ascii: "H"), UInt8(ascii: "h"):
                let relative = (command == UInt8(ascii: "h"))
                guard let x = scanner.readNumber() else {
                    command = 0
                    continue
                }
                let target = CGPoint(x: relative ? current.x + x : x, y: current.y)
                path.addLine(to: target)
                current = target
                hasCurrent = true
                lastCubicControl = nil
                lastQuadControl = nil

            case UInt8(ascii: "V"), UInt8(ascii: "v"):
                let relative = (command == UInt8(ascii: "v"))
                guard let y = scanner.readNumber() else {
                    command = 0
                    continue
                }
                let target = CGPoint(x: current.x, y: relative ? current.y + y : y)
                path.addLine(to: target)
                current = target
                hasCurrent = true
                lastCubicControl = nil
                lastQuadControl = nil

            case UInt8(ascii: "C"), UInt8(ascii: "c"):
                let relative = (command == UInt8(ascii: "c"))
                guard
                    let x1 = scanner.readNumber(), let y1 = scanner.readNumber(),
                    let x2 = scanner.readNumber(), let y2 = scanner.readNumber(),
                    let x = scanner.readNumber(), let y = scanner.readNumber()
                else {
                    command = 0
                    continue
                }
                let base = relative ? current : .zero
                let cp1 = CGPoint(x: base.x + x1, y: base.y + y1)
                let cp2 = CGPoint(x: base.x + x2, y: base.y + y2)
                let end = CGPoint(x: base.x + x, y: base.y + y)
                path.addCurve(to: end, control1: cp1, control2: cp2)
                current = end
                hasCurrent = true
                lastCubicControl = cp2
                lastQuadControl = nil

            case UInt8(ascii: "S"), UInt8(ascii: "s"):
                let relative = (command == UInt8(ascii: "s"))
                guard
                    let x2 = scanner.readNumber(), let y2 = scanner.readNumber(),
                    let x = scanner.readNumber(), let y = scanner.readNumber()
                else {
                    command = 0
                    continue
                }
                let base = relative ? current : .zero
                let cp1: CGPoint
                if let prev = lastCubicControl {
                    cp1 = CGPoint(x: 2 * current.x - prev.x, y: 2 * current.y - prev.y)
                } else {
                    cp1 = current
                }
                let cp2 = CGPoint(x: base.x + x2, y: base.y + y2)
                let end = CGPoint(x: base.x + x, y: base.y + y)
                path.addCurve(to: end, control1: cp1, control2: cp2)
                current = end
                hasCurrent = true
                lastCubicControl = cp2
                lastQuadControl = nil

            case UInt8(ascii: "Q"), UInt8(ascii: "q"):
                let relative = (command == UInt8(ascii: "q"))
                guard
                    let x1 = scanner.readNumber(), let y1 = scanner.readNumber(),
                    let x = scanner.readNumber(), let y = scanner.readNumber()
                else {
                    command = 0
                    continue
                }
                let base = relative ? current : .zero
                let cp = CGPoint(x: base.x + x1, y: base.y + y1)
                let end = CGPoint(x: base.x + x, y: base.y + y)
                path.addQuadCurve(to: end, control: cp)
                current = end
                hasCurrent = true
                lastQuadControl = cp
                lastCubicControl = nil

            case UInt8(ascii: "T"), UInt8(ascii: "t"):
                let relative = (command == UInt8(ascii: "t"))
                guard let x = scanner.readNumber(), let y = scanner.readNumber() else {
                    command = 0
                    continue
                }
                let base = relative ? current : .zero
                let cp: CGPoint
                if let prev = lastQuadControl {
                    cp = CGPoint(x: 2 * current.x - prev.x, y: 2 * current.y - prev.y)
                } else {
                    cp = current
                }
                let end = CGPoint(x: base.x + x, y: base.y + y)
                path.addQuadCurve(to: end, control: cp)
                current = end
                hasCurrent = true
                lastQuadControl = cp
                lastCubicControl = nil

            case UInt8(ascii: "A"), UInt8(ascii: "a"):
                let relative = (command == UInt8(ascii: "a"))
                guard
                    let rx = scanner.readNumber(),
                    let ry = scanner.readNumber(),
                    let xAxisRotation = scanner.readNumber(),
                    let largeArc = scanner.readFlag(),
                    let sweep = scanner.readFlag(),
                    let x = scanner.readNumber(),
                    let y = scanner.readNumber()
                else {
                    command = 0
                    continue
                }
                let end = relative ? CGPoint(x: current.x + x, y: current.y + y) : CGPoint(x: x, y: y)
                addArc(
                    to: path,
                    from: current,
                    to: end,
                    rx: abs(rx),
                    ry: abs(ry),
                    xAxisRotationDeg: xAxisRotation,
                    largeArc: largeArc,
                    sweep: sweep
                )
                current = end
                hasCurrent = true
                lastCubicControl = nil
                lastQuadControl = nil

            case UInt8(ascii: "Z"), UInt8(ascii: "z"):
                path.closeSubpath()
                current = subpathStart
                lastCubicControl = nil
                lastQuadControl = nil
                command = 0

            default:
                command = 0
            }
        }

        return path.copy() ?? path
    }

    public static func path(from data: String, viewBox: CGSize, in rect: CGRect) -> Path {
        let base = parseCGPath(data)
        return scale(cgPath: base, viewBox: viewBox, into: rect)
    }

    public static func scale(cgPath: CGPath, viewBox: CGSize, into rect: CGRect) -> Path {
        guard viewBox.width > 0, viewBox.height > 0, rect.width > 0, rect.height > 0 else {
            return Path()
        }
        let sx = rect.width / viewBox.width
        let sy = rect.height / viewBox.height
        let scale = min(sx, sy)
        let dx = rect.minX + (rect.width - viewBox.width * scale) * 0.5
        let dy = rect.minY + (rect.height - viewBox.height * scale) * 0.5
        var transform = CGAffineTransform(translationX: dx, y: dy).scaledBy(x: scale, y: scale)
        if let transformed = cgPath.copy(using: &transform) {
            return Path(transformed)
        }
        return Path(cgPath)
    }

    private static func isCommandByte(_ b: UInt8) -> Bool {
        switch b {
        case UInt8(ascii: "M"), UInt8(ascii: "m"),
             UInt8(ascii: "L"), UInt8(ascii: "l"),
             UInt8(ascii: "H"), UInt8(ascii: "h"),
             UInt8(ascii: "V"), UInt8(ascii: "v"),
             UInt8(ascii: "C"), UInt8(ascii: "c"),
             UInt8(ascii: "S"), UInt8(ascii: "s"),
             UInt8(ascii: "Q"), UInt8(ascii: "q"),
             UInt8(ascii: "T"), UInt8(ascii: "t"),
             UInt8(ascii: "A"), UInt8(ascii: "a"),
             UInt8(ascii: "Z"), UInt8(ascii: "z"):
            return true
        default:
            return false
        }
    }

    // W3C SVG 1.1 F.6.5 / F.6.6 端点参数转圆心参数，再分段转为三次贝塞尔曲线。
    private static func addArc(
        to path: CGMutablePath,
        from start: CGPoint,
        to end: CGPoint,
        rx rawRx: CGFloat,
        ry rawRy: CGFloat,
        xAxisRotationDeg: CGFloat,
        largeArc: Bool,
        sweep: Bool
    ) {
        if abs(start.x - end.x) < 1e-6 && abs(start.y - end.y) < 1e-6 {
            return
        }
        if rawRx < 1e-6 || rawRy < 1e-6 {
            path.addLine(to: end)
            return
        }

        let phi = Double(xAxisRotationDeg) * .pi / 180.0
        let cosPhi = cos(phi)
        let sinPhi = sin(phi)

        let dx2 = Double(start.x - end.x) * 0.5
        let dy2 = Double(start.y - end.y) * 0.5
        let x1p = cosPhi * dx2 + sinPhi * dy2
        let y1p = -sinPhi * dx2 + cosPhi * dy2

        var rx = Double(rawRx)
        var ry = Double(rawRy)
        let x1pSq = x1p * x1p
        let y1pSq = y1p * y1p
        var rxSq = rx * rx
        var rySq = ry * ry

        let lambda = x1pSq / rxSq + y1pSq / rySq
        if lambda > 1.0 {
            let root = sqrt(lambda)
            rx *= root
            ry *= root
            rxSq = rx * rx
            rySq = ry * ry
        }

        let num = max(0.0, rxSq * rySq - rxSq * y1pSq - rySq * x1pSq)
        let den = rxSq * y1pSq + rySq * x1pSq
        let factor = (den > 1e-12 ? sqrt(num / den) : 0.0) * (largeArc == sweep ? -1.0 : 1.0)
        let cxp = factor * (rx * y1p / ry)
        let cyp = factor * (-ry * x1p / rx)

        let mx = Double(start.x + end.x) * 0.5
        let my = Double(start.y + end.y) * 0.5
        let cx = cosPhi * cxp - sinPhi * cyp + mx
        let cy = sinPhi * cxp + cosPhi * cyp + my

        let ux = (x1p - cxp) / rx
        let uy = (y1p - cyp) / ry
        let vx = (-x1p - cxp) / rx
        let vy = (-y1p - cyp) / ry

        let theta1 = vectorAngle(ux: 1.0, uy: 0.0, vx: ux, vy: uy)
        var deltaTheta = vectorAngle(ux: ux, uy: uy, vx: vx, vy: vy)
        if !sweep && deltaTheta > 0 {
            deltaTheta -= 2.0 * .pi
        } else if sweep && deltaTheta < 0 {
            deltaTheta += 2.0 * .pi
        }

        let segments = max(1, Int(ceil(abs(deltaTheta) / (.pi * 0.5))))
        let step = deltaTheta / Double(segments)
        let alpha = (4.0 / 3.0) * tan(step * 0.25)

        var angle = theta1
        for _ in 0..<segments {
            let nextAngle = angle + step
            let cosA = cos(angle)
            let sinA = sin(angle)
            let cosB = cos(nextAngle)
            let sinB = sin(nextAngle)

            let p1x = cosA - alpha * sinA
            let p1y = sinA + alpha * cosA
            let p2x = cosB + alpha * sinB
            let p2y = sinB - alpha * cosB

            let cp1 = CGPoint(
                x: cx + cosPhi * rx * p1x - sinPhi * ry * p1y,
                y: cy + sinPhi * rx * p1x + cosPhi * ry * p1y
            )
            let cp2 = CGPoint(
                x: cx + cosPhi * rx * p2x - sinPhi * ry * p2y,
                y: cy + sinPhi * rx * p2x + cosPhi * ry * p2y
            )
            let target = CGPoint(
                x: cx + cosPhi * rx * cosB - sinPhi * ry * sinB,
                y: cy + sinPhi * rx * cosB + cosPhi * ry * sinB
            )
            path.addCurve(to: target, control1: cp1, control2: cp2)
            angle = nextAngle
        }
    }

    private static func vectorAngle(ux: Double, uy: Double, vx: Double, vy: Double) -> Double {
        let dot = ux * vx + uy * vy
        let len = sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
        let cosVal = len > 1e-12 ? max(-1.0, min(1.0, dot / len)) : 1.0
        let sign = (ux * vy - uy * vx) < 0 ? -1.0 : 1.0
        return sign * acos(cosVal)
    }

    private struct Scanner {
        private let bytes: [UInt8]
        private var index: Int = 0

        init(_ string: String) {
            self.bytes = Array(string.utf8)
        }

        mutating func skipSeparators() {
            while index < bytes.count {
                let b = bytes[index]
                if b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D || b == UInt8(ascii: ",") {
                    index += 1
                } else {
                    break
                }
            }
        }

        func peekByte() -> UInt8? {
            index < bytes.count ? bytes[index] : nil
        }

        mutating func advance() {
            if index < bytes.count { index += 1 }
        }

        mutating func readFlag() -> Bool? {
            skipSeparators()
            guard index < bytes.count else { return nil }
            let b = bytes[index]
            if b == UInt8(ascii: "0") {
                index += 1
                return false
            }
            if b == UInt8(ascii: "1") {
                index += 1
                return true
            }
            return nil
        }

        mutating func readNumber() -> CGFloat? {
            skipSeparators()
            let start = index
            guard index < bytes.count else { return nil }

            if bytes[index] == UInt8(ascii: "+") || bytes[index] == UInt8(ascii: "-") {
                index += 1
            }

            var hasDigits = false
            while index < bytes.count && bytes[index] >= UInt8(ascii: "0") && bytes[index] <= UInt8(ascii: "9") {
                hasDigits = true
                index += 1
            }

            if index < bytes.count && bytes[index] == UInt8(ascii: ".") {
                index += 1
                while index < bytes.count && bytes[index] >= UInt8(ascii: "0") && bytes[index] <= UInt8(ascii: "9") {
                    hasDigits = true
                    index += 1
                }
            }

            guard hasDigits else {
                index = start
                return nil
            }

            if index < bytes.count && (bytes[index] == UInt8(ascii: "e") || bytes[index] == UInt8(ascii: "E")) {
                let expMark = index
                index += 1
                if index < bytes.count && (bytes[index] == UInt8(ascii: "+") || bytes[index] == UInt8(ascii: "-")) {
                    index += 1
                }
                var hasExpDigits = false
                while index < bytes.count && bytes[index] >= UInt8(ascii: "0") && bytes[index] <= UInt8(ascii: "9") {
                    hasExpDigits = true
                    index += 1
                }
                if !hasExpDigits {
                    index = expMark
                }
            }

            guard let str = String(bytes: bytes[start..<index], encoding: .utf8),
                  let val = Double(str) else {
                return nil
            }
            return CGFloat(val)
        }
    }
}

public enum FluentIcon: String, CaseIterable, Hashable, Sendable {
    case send = "send"
    case lockOpen = "lockOpen"
    case settings = "settings"
    case mic = "mic"
    case speaker = "speaker"
    case translate = "translate"
    case bookmark = "bookmark"
    case bulb = "bulb"
    case dismiss = "dismiss"
    case chevRight = "chevRight"
    case chevDown = "chevDown"
    case book = "book"
    case search = "search"
    case play = "play"
    case pause = "pause"
    case sync = "sync"
    case copy = "copy"
    case delete = "delete"
    case checkMark = "checkMark"
    case arrowLeft = "arrowLeft"
    case chevUp = "chevUp"
    case edit = "edit"
    case chatAdd = "chatAdd"
    case check = "check"
    case plug = "plug"
    case moreHorizontal = "moreHorizontal"
    case add = "add"
    case retry = "retry"
    case back = "back"
    case next = "next"
    case up = "up"
    case out = "out"
    case brain = "brain"
    case chats = "chats"
    case okc = "okc"
    case chevD = "chevD"
    case chevR = "chevR"
    case cloud = "cloud"
    case trend = "trend"
    case eye = "eye"
    case fire = "fire"
    case flash = "flash"
    case gift = "gift"
    case globe = "globe"
    case ielts = "ielts"
    case headphones = "headphones"
    case history = "history"
    case key = "key"
    case keyboard = "keyboard"
    case layer = "layer"
    case lightbulb = "lightbulb"
    case menu = "menu"
    case lock = "lock"
    case unlock = "unlock"
    case mail = "mail"
    case more = "more"
    case person = "person"
    case scan = "scan"
    case shield = "shield"
    case signout = "signout"
    case sparkle = "sparkle"
    case star = "star"
    case stop = "stop"
    case target = "target"
    case timer = "timer"
    case trophy = "trophy"
    case clip = "clip"
    case wallet = "wallet"
    case warning = "warning"
    case offline = "offline"
    case apple = "apple"

    public var spec: IconSpec {
        switch self {
        case .send: return IconSpec(width: 24, height: 24, pathData: "m12.81 12.2-7.53 1.25a.5.5 0 0 0-.38.32l-2.6 6.96a.75.75 0 0 0 1.03.94l18-9a.75.75 0 0 0 0-1.34l-18-9a.75.75 0 0 0-1.03.94l2.6 6.96a.5.5 0 0 0 .38.32l7.53 1.25a.2.2 0 0 1 0 .4")
        case .lockOpen: return IconSpec(width: 20, height: 20, pathData: "M10 13a1 1 0 1 0 0-2 1 1 0 0 0 0 2Zm5-11a2 2 0 0 0-2 2v2h1a3 3 0 0 1 3 3v6a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V9a3 3 0 0 1 3-3h6V4a3 3 0 1 1 6 0v.5a.5.5 0 0 1-1 0V4a2 2 0 0 0-2-2Zm-1 5H6a2 2 0 0 0-2 2v6c0 1.1.9 2 2 2h8a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2Z")
        case .settings: return IconSpec(width: 24, height: 24, pathData: "M12.01 2.25q1.11.01 2.18.25c.32.07.55.33.59.65l.17 1.53a1.38 1.38 0 0 0 1.92 1.11l1.4-.61c.3-.13.64-.06.85.17a10 10 0 0 1 2.2 3.8c.1.3 0 .63-.26.82l-1.25.92a1.38 1.38 0 0 0 0 2.22l1.25.92c.26.19.36.52.27.82a10 10 0 0 1-2.2 3.8.75.75 0 0 1-.85.17l-1.4-.62a1.38 1.38 0 0 0-1.93 1.12l-.17 1.52a.75.75 0 0 1-.58.65 9.5 9.5 0 0 1-4.4 0 .75.75 0 0 1-.57-.65l-.17-1.52a1.38 1.38 0 0 0-1.93-1.11l-1.4.62a.75.75 0 0 1-.85-.18 10 10 0 0 1-2.2-3.8c-.1-.3 0-.63.26-.82l1.25-.92a1.38 1.38 0 0 0 0-2.22l-1.24-.92a.75.75 0 0 1-.28-.82 10 10 0 0 1 2.2-3.8c.23-.23.57-.3.86-.17l1.4.62c.4.17.86.15 1.25-.08.38-.22.63-.6.68-1.04l.17-1.53a.75.75 0 0 1 .58-.65q1.08-.24 2.2-.25m0 1.5q-.67 0-1.35.12l-.11.97a2.9 2.9 0 0 1-4.03 2.33l-.9-.4A8 8 0 0 0 4.29 9.1l.8.59a2.88 2.88 0 0 1 0 4.64l-.8.59a8 8 0 0 0 1.35 2.32l.9-.4a2.88 2.88 0 0 1 4.02 2.32l.1.99q1.35.22 2.7 0l.1-.99a2.88 2.88 0 0 1 4.02-2.32l.9.4a8 8 0 0 0 1.35-2.32l-.8-.59a2.88 2.88 0 0 1 0-4.64l.8-.59a8 8 0 0 0-1.35-2.32l-.9.4q-.55.24-1.15.24c-1.47 0-2.7-1.1-2.86-2.57l-.11-.97q-.68-.11-1.34-.12M12 8.25a3.75 3.75 0 1 1 0 7.5 3.75 3.75 0 0 1 0-7.5m0 1.5a2.25 2.25 0 1 0 0 4.5 2.25 2.25 0 0 0 0-4.5")
        case .mic: return IconSpec(width: 24, height: 24, pathData: "M18.25 11c.38 0 .7.28.74.65l.01.1v.5a6.75 6.75 0 0 1-6.25 6.73v2.27a.75.75 0 0 1-1.5.1v-2.37A6.75 6.75 0 0 1 5 12.48v-.73a.75.75 0 0 1 1.5-.1v.6a5.25 5.25 0 0 0 5.03 5.25h.72a5.25 5.25 0 0 0 5.25-5.03v-.72c0-.41.34-.75.75-.75M12 2a4 4 0 0 1 4 4v6a4 4 0 0 1-8 0V6a4 4 0 0 1 4-4")
        case .speaker: return IconSpec(width: 24, height: 24, pathData: "M15 4.25v15.5a1.25 1.25 0 0 1-2.08.93l-4.5-4a.8.8 0 0 0-.49-.18H4.25C3.01 16.5 2 15.49 2 14.25v-4.5C2 8.5 3 7.5 4.25 7.5h3.68q.28 0 .5-.19l4.49-4c.8-.71 2.08-.14 2.08.94m4 1.65a.75.75 0 0 1 1.04.15 10 10 0 0 1 0 11.9.75.75 0 0 1-1.2-.9 8.5 8.5 0 0 0 0-10.1.75.75 0 0 1 .15-1.05m-1.86 2.47a.75.75 0 0 1 1.02.3 7 7 0 0 1 0 6.66.75.75 0 0 1-1.32-.72 5.5 5.5 0 0 0 0-5.22.75.75 0 0 1 .3-1.02")
        case .translate: return IconSpec(width: 24, height: 24, pathData: "M3.39 6a6 6 0 0 1 4.57-.47 3.3 3.3 0 0 1 2.24 1.94c.3.75.3 1.54.3 1.99v5.79a.75.75 0 0 1-1.5 0v-.3l-.4.22a6 6 0 0 1-3.75.76 3.5 3.5 0 0 1-2.8-2.95 3.4 3.4 0 0 1 1.9-3.7 7 7 0 0 1 4.12-.42q.51.1.92.2a3 3 0 0 0-.18-1.03c-.17-.42-.5-.83-1.27-1.06-1.7-.5-3.03.12-3.43.34A.75.75 0 0 1 3.39 6m4.42 4.33a5.3 5.3 0 0 0-3.21.3c-.9.43-1.21 1.28-1.07 2.1.14.86.74 1.57 1.58 1.73.94.17 1.95-.17 2.79-.61a8 8 0 0 0 1.1-.7v-2.51q-.45-.16-1.2-.3m8.68-3.3c.39.14.6.56.47.96q-.13.42-.27.94c.95-.1 1.87-.23 2.64-.41a.75.75 0 1 1 .34 1.46c-.97.23-2.15.4-3.34.48q-.16.83-.25 1.5a6 6 0 0 1 1.67-.24.75.75 0 0 1 1.5.03v.22a4.04 4.04 0 0 1 2.35 5.55 5 5 0 0 1-2.83 2.43.75.75 0 0 1-.54-1.4 3.5 3.5 0 0 0 2.02-1.68c.3-.64.32-1.34.1-1.95a2.6 2.6 0 0 0-1.28-1.4 7.6 7.6 0 0 1-2.29 4.04l.17.43a.75.75 0 1 1-1.42.48q-.63.33-1.24.47c-.72.15-1.56.1-2.13-.49-.87-.88-.82-2.27-.2-3.44a6 6 0 0 1 2.53-2.41q.09-.93.3-2.06-.99.01-1.84-.04a.75.75 0 0 1 .1-1.5q.95.06 2.07.03c.11-.48.27-1.07.42-1.52.13-.39.55-.6.95-.47m-2.06 7.38a4 4 0 0 0-1.15 1.3c-.44.84-.29 1.45-.05 1.7.06.05.26.17.74.06q.52-.11.98-.37a8 8 0 0 1-.52-2.69m1.75 1.66a7 7 0 0 0 1.42-2.85 5 5 0 0 0-1.67.37 9 9 0 0 0 .25 2.48")
        case .bookmark: return IconSpec(width: 24, height: 24, pathData: "M6.2 21.85a.75.75 0 0 1-1.2-.6v-15C5 4.45 6.46 3 8.25 3h7.5C17.55 3 19 4.46 19 6.25v15c0 .6-.7.96-1.19.6l-5.8-4.18zm11.3-15.6c0-.97-.78-1.75-1.75-1.75h-7.5c-.96 0-1.75.78-1.75 1.75v13.53l5.06-3.64a.75.75 0 0 1 .88 0l5.06 3.64z")
        case .bulb: return IconSpec(width: 20, height: 20, pathData: "M10 2c3.31 0 6 2.6 6 5.8q-.01 2.53-2.2 4.6a1 1 0 0 0-.15.2l-.02.09-.94 3.92a1.8 1.8 0 0 1-1.67 1.38l-.15.01H9.13c-.82 0-1.54-.52-1.78-1.26l-.04-.14-.93-3.91a.6.6 0 0 0-.17-.3A6.3 6.3 0 0 1 4 8.04L4 7.8v-.2A5.9 5.9 0 0 1 10 2m2.05 13h-4.1l.32 1.33.03.1c.1.3.38.52.71.56l.12.01h1.81a.9.9 0 0 0 .75-.53l.03-.1zM10 3a4.9 4.9 0 0 0-4.98 4.41L5 7.63V8q.08 1.95 1.9 3.67.27.27.4.64l.05.15.37 1.54h4.57l.38-1.61.05-.16q.13-.32.39-.56Q15 9.87 15 7.8A4.9 4.9 0 0 0 10 3")
        case .dismiss: return IconSpec(width: 24, height: 24, pathData: "m4.4 4.55.07-.08a.75.75 0 0 1 .98-.07l.08.07L12 10.94l6.47-6.47a.75.75 0 1 1 1.06 1.06L13.06 12l6.47 6.47c.27.27.3.68.07.98l-.07.08a.75.75 0 0 1-.98.07l-.08-.07L12 13.06l-6.47 6.47a.75.75 0 0 1-1.06-1.06L10.94 12 4.47 5.53a.75.75 0 0 1-.07-.98l.07-.08z")
        case .chevRight: return IconSpec(width: 20, height: 20, pathData: "M7.65 4.15c.2-.2.5-.2.7 0l5.49 5.46c.21.22.21.57 0 .78l-5.49 5.47a.5.5 0 0 1-.7-.71L12.8 10 7.65 4.85a.5.5 0 0 1 0-.7")
        case .chevDown: return IconSpec(width: 20, height: 20, pathData: "M15.85 7.65c.2.2.2.5 0 .7l-5.46 5.49a.55.55 0 0 1-.78 0L4.15 8.35a.5.5 0 1 1 .7-.7L10 12.8l5.15-5.16c.2-.2.5-.2.7 0")
        case .book: return IconSpec(width: 24, height: 24, pathData: "M7 6a1 1 0 0 1 1-1h8a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1zm1.5 1.5h7v-1h-7zM4 4.5A2.5 2.5 0 0 1 6.5 2H18a2.5 2.5 0 0 1 2.5 2.5v14.25c0 .41-.34.75-.75.75H5.5a1 1 0 0 0 1 1h13.25a.75.75 0 0 1 0 1.5H6.5A2.5 2.5 0 0 1 4 19.5zM5.5 18H19V4.5a1 1 0 0 0-1-1H6.5a1 1 0 0 0-1 1z")
        case .search: return IconSpec(width: 24, height: 24, pathData: "M16.1 17.16a8 8 0 1 1 1.06-1.06l4.62 4.62a.75.75 0 1 1-1.06 1.06zM17.5 11a6.5 6.5 0 1 0-13 0 6.5 6.5 0 0 0 13 0")
        case .play: return IconSpec(width: 24, height: 24, pathData: "M5 5.27c0-1.7 1.83-2.79 3.33-1.97l12.36 6.72a2.25 2.25 0 0 1 0 3.96L8.33 20.7A2.25 2.25 0 0 1 5 18.73z")
        case .pause: return IconSpec(width: 24, height: 24, pathData: "M5.75 3C4.78 3 4 3.78 4 4.75v14.5c0 .97.78 1.75 1.75 1.75h3.5c.96 0 1.75-.78 1.75-1.75V4.75C11 3.78 10.2 3 9.25 3zm9 0C13.78 3 13 3.78 13 4.75v14.5c0 .97.78 1.75 1.75 1.75h3.5c.96 0 1.75-.78 1.75-1.75V4.75C20 3.78 19.2 3 18.25 3z")
        case .sync: return IconSpec(width: 24, height: 24, pathData: "M16.25 5.18c-.25.33-.19.8.14 1.05a7.24 7.24 0 0 1-3.6 12.98l.68-.68a.75.75 0 0 0-.98-1.13l-.08.07-2 2a.75.75 0 0 0-.07.98l.07.08 2 2a.75.75 0 0 0 1.13-.98l-.07-.08-.75-.75A8.75 8.75 0 0 0 17.3 5.04a.75.75 0 0 0-1.05.14m-5.72-3.71c-.3.3-.3.77 0 1.06l.75.75a8.75 8.75 0 0 0-4.85 15.47.75.75 0 1 0 .96-1.16A7.23 7.23 0 0 1 11.2 4.8l-.68.68a.75.75 0 1 0 1.06 1.06l2-2c.3-.3.3-.77 0-1.06l-2-2a.75.75 0 0 0-1.06 0")
        case .copy: return IconSpec(width: 24, height: 24, pathData: "M8.5 8.5H5.25c-.97 0-1.75.78-1.75 1.75v8.5c0 .97.78 1.75 1.75 1.75h6c.97 0 1.75-.78 1.75-1.75V18h1.5v.75c0 1.8-1.46 3.25-3.25 3.25h-6A3.25 3.25 0 0 1 2 18.75v-8.5C2 8.45 3.46 7 5.25 7H8.5zM18.75 2C20.55 2 22 3.46 22 5.25v8.5c0 1.8-1.46 3.25-3.25 3.25h-6a3.25 3.25 0 0 1-3.25-3.25v-8.5C9.5 3.45 10.96 2 12.75 2zm-6 1.5c-.97 0-1.75.78-1.75 1.75v8.5c0 .97.78 1.75 1.75 1.75h6c.97 0 1.75-.78 1.75-1.75v-8.5c0-.97-.78-1.75-1.75-1.75z")
        case .delete: return IconSpec(width: 24, height: 24, pathData: "M10 5h4a2 2 0 1 0-4 0M8.5 5a3.5 3.5 0 1 1 7 0h5.75a.75.75 0 0 1 0 1.5h-1.32l-1.17 12.11A3.75 3.75 0 0 1 15.03 22H8.97a3.75 3.75 0 0 1-3.73-3.39L4.07 6.5H2.75a.75.75 0 0 1 0-1.5zm2 4.75a.75.75 0 0 0-1.5 0v7.5a.75.75 0 0 0 1.5 0zM14.25 9c.41 0 .75.34.75.75v7.5a.75.75 0 0 1-1.5 0v-7.5c0-.41.34-.75.75-.75m-7.52 9.47a2.25 2.25 0 0 0 2.24 2.03h6.06c1.15 0 2.12-.88 2.24-2.03L18.42 6.5H5.58z")
        case .checkMark: return IconSpec(width: 20, height: 20, pathData: "M3.37 10.17a.5.5 0 0 0-.74.66l4 4.5c.19.22.52.23.72.02l10.5-10.5a.5.5 0 0 0-.7-.7L7.02 14.27l-3.65-4.1Z")
        case .arrowLeft: return IconSpec(width: 20, height: 20, pathData: "M9.16 16.87a.5.5 0 1 0 .67-.74L3.67 10.5H17.5a.5.5 0 0 0 0-1H3.67l6.16-5.63a.5.5 0 0 0-.67-.74L2.24 9.44a.75.75 0 0 0 0 1.11l6.92 6.32Z")
        case .chevUp: return IconSpec(width: 20, height: 20, pathData: "M4.15 12.35a.5.5 0 0 1 0-.7L9.6 6.16a.55.55 0 0 1 .78 0l5.46 5.49a.5.5 0 0 1-.7.7L10 7.2l-5.15 5.16a.5.5 0 0 1-.7 0Z")
        case .edit: return IconSpec(width: 24, height: 24, pathData: "M20.95 3.05a3.6 3.6 0 0 0-5.06 0L3.94 15c-.4.4-.7.92-.82 1.48l-1.1 4.6a.75.75 0 0 0 .9.9l4.6-1.1A3 3 0 0 0 9 20.07L20.95 8.11a3.6 3.6 0 0 0 0-5.06m-4 1.06a2.08 2.08 0 1 1 2.94 2.94l-.89.89L16.06 5zM15 6.06 17.94 9l-10 10a1.6 1.6 0 0 1-.76.43l-3.42.8.82-3.4q.1-.45.42-.77z")
        case .chatAdd: return IconSpec(width: 24, height: 24, pathData: "M12.75 7.75a.75.75 0 0 0-1.5 0v3.5h-3.5a.75.75 0 0 0 0 1.5h3.5v3.5a.75.75 0 0 0 1.5 0v-3.5h3.5a.75.75 0 0 0 0-1.5h-3.5v-3.5ZM22 12a10 10 0 1 0-18.89 4.6l-1.06 3.82a1.25 1.25 0 0 0 1.54 1.54l3.82-1.07A10 10 0 0 0 22 12ZM3.5 12a8.5 8.5 0 1 1 4.37 7.43l-.27-.15-3.99 1.11 1.11-3.98-.15-.27A8.46 8.46 0 0 1 3.5 12Z")
        case .check: return IconSpec(width: 24, height: 24, pathData: "M4.53 12.97a.75.75 0 0 0-1.06 1.06l4.5 4.5c.3.3.77.3 1.06 0l11-11a.75.75 0 0 0-1.06-1.06L8.5 16.94z")
        case .plug: return IconSpec(width: 24, height: 24, pathData: "M19.49 5.57a5.97 5.97 0 0 1-1.9 8.96c-.64.35-1.42.14-1.94-.38l-5.8-5.8c-.52-.52-.73-1.3-.38-1.95a6 6 0 0 1 8.96-1.89l2.29-2.29a.75.75 0 1 1 1.06 1.06zm-2.02 7.26a4.5 4.5 0 1 0-6.3-6.3c-.27.35-.19.83.12 1.14l5.04 5.04c.31.3.8.39 1.14.12M3.28 21.78l2.3-2.29a5.97 5.97 0 0 0 8.95-1.9c.35-.64.14-1.42-.38-1.94l-5.8-5.8c-.52-.52-1.3-.73-1.95-.38a6 6 0 0 0-1.89 8.96l-2.29 2.29a.75.75 0 1 0 1.06 1.06m4.39-10.49 5.04 5.04c.3.31.39.8.12 1.14a4.5 4.5 0 1 1-6.3-6.3c.35-.27.83-.19 1.14.12")
        case .moreHorizontal: return IconSpec(width: 20, height: 20, pathData: "M6.5 10a1.5 1.5 0 1 1-3 0 1.5 1.5 0 0 1 3 0m5 0a1.5 1.5 0 1 1-3 0 1.5 1.5 0 0 1 3 0m3.5 1.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3")
        case .add: return IconSpec(width: 24, height: 24, pathData: "M12 3.25c.41 0 .75.34.75.75v7.25H20a.75.75 0 0 1 0 1.5h-7.25V20a.75.75 0 0 1-1.5 0v-7.25H4a.75.75 0 0 1 0-1.5h7.25V4c0-.41.34-.75.75-.75")
        case .retry: return IconSpec(width: 24, height: 24, pathData: "M12 4.5a7.5 7.5 0 1 1-7.42 6.4c.07-.46-.26-.9-.72-.9-.37 0-.7.26-.76.62Q3 11.3 3 12a9 9 0 1 0 3-6.7V4.24a.75.75 0 0 0-1.5 0v3c0 .41.34.75.75.75h3a.75.75 0 0 0 0-1.5H6.9a7.5 7.5 0 0 1 5.1-2")
        case .back: return IconSpec(width: 24, height: 24, pathData: "M10.73 19.8a.75.75 0 0 0 1.04-1.1l-6.25-5.95h14.73a.75.75 0 0 0 0-1.5H5.52l6.25-5.95a.75.75 0 0 0-1.04-1.1l-7.42 7.08a1 1 0 0 0 0 1.44z")
        case .next: return IconSpec(width: 24, height: 24, pathData: "M13.27 4.2a.75.75 0 0 0-1.04 1.1l6.25 5.95H3.75a.75.75 0 0 0 0 1.5h14.73l-6.25 5.95a.75.75 0 0 0 1.04 1.1l7.42-7.08a1 1 0 0 0 0-1.44z")
        case .up: return IconSpec(width: 24, height: 24, pathData: "M4.28 10.3a1 1 0 0 0 1.43 1.4L11 6.33V20a1 1 0 1 0 2 0V6.33l5.28 5.37a1 1 0 0 0 1.43-1.4l-6.82-6.93c-.5-.5-1.3-.5-1.78 0z")
        case .out: return IconSpec(width: 24, height: 24, pathData: "M10.75 3a.75.75 0 0 0 0 1.5h7.67L3.22 19.7a.76.76 0 1 0 1.08 1.08l15.2-15.2v7.67a.75.75 0 0 0 1.5 0v-9.5a.75.75 0 0 0-.75-.75z")
        case .brain: return IconSpec(width: 24, height: 24, pathData: "M14.5 2c1.64 0 3 1.22 3.22 2.8a3.88 3.88 0 0 1 2.08 6.63A4 4 0 0 1 22 15v.25a4 4 0 0 1-3.37 3.95A3.75 3.75 0 0 1 12 20.5a3.75 3.75 0 0 1-6.63-1.3A4 4 0 0 1 2 15.25V15a4 4 0 0 1 2.2-3.57 3.86 3.86 0 0 1 2.08-6.64A3.25 3.25 0 0 1 12 3.17C12.6 2.46 13.5 2 14.5 2m-5 1.5c-.97 0-1.75.78-1.75 1.75v.25c0 .41-.34.75-.75.75h-.12a2.37 2.37 0 1 0 0 4.75H7c1.16 0 2.12.89 2.24 2.02l.01.23v.4a2 2 0 1 1-1.5 0v-.48A.75.75 0 0 0 7 12.5H6A2.5 2.5 0 0 0 3.5 15v.25a2.5 2.5 0 0 0 2.5 2.5c.34 0 .63.23.72.54l.03.14a2.26 2.26 0 0 0 4.5-.18v-9h-.9a2 2 0 1 1 0-1.5h.9v-2.5c0-.97-.78-1.75-1.75-1.75m8.23 9a2 2 0 0 1-.98.85v.9c0 1.24-1 2.25-2.25 2.25h-1.75v1.75a2.26 2.26 0 0 0 4.5.18l.03-.14c.1-.31.38-.54.72-.54a2.5 2.5 0 0 0 2.5-2.5V15a2.5 2.5 0 0 0-2.5-2.5zM8.5 15a.5.5 0 1 0 0 1 .5.5 0 0 0 0-1m6-11.5c-.96 0-1.75.78-1.75 1.74V15h1.75c.41 0 .75-.34.75-.75v-.9a2 2 0 1 1 2.65-2.48 2.37 2.37 0 0 0-.77-4.62H17a.75.75 0 0 1-.75-.75v-.25c0-.97-.78-1.75-1.75-1.75M16 11a.5.5 0 1 0 0 1 .5.5 0 0 0 0-1M8.5 8a.5.5 0 1 0 0 1 .5.5 0 0 0 0-1")
        case .chats: return IconSpec(width: 24, height: 24, pathData: "M9.56 3a7.5 7.5 0 0 0-6.8 10.67l-.72 2.84c-.23.92.59 1.75 1.5 1.53l2.93-.7q1.44.64 3.1.66a7.5 7.5 0 0 0 0-15m-6 7.5a6 6 0 1 1 3.33 5.37l-.24-.12-.27.07-2.78.66.69-2.7.07-.28-.13-.25a6 6 0 0 1-.67-2.75m11 10.5a7.5 7.5 0 0 1-5.1-2 8 8 0 0 0 2.18-.26 6 6 0 0 0 5.6.13l.24-.12.26.07c.92.22 1.96.44 2.74.6-.18-.74-.41-1.75-.64-2.64l-.07-.28.13-.25a5.97 5.97 0 0 0-2.09-7.8 8 8 0 0 0-.8-2.04 7.5 7.5 0 0 1 4.35 10.26l.67 2.8c.2.9-.57 1.7-1.47 1.5-.72-.15-1.87-.39-2.91-.63q-1.43.64-3.09.66")
        case .okc: return IconSpec(width: 24, height: 24, pathData: "M12 2a10 10 0 1 1 0 20 10 10 0 0 1 0-20m3.22 6.97-4.47 4.47-1.97-1.97a.75.75 0 0 0-1.06 1.06l2.5 2.5c.3.3.77.3 1.06 0l5-5a.75.75 0 1 0-1.06-1.06")
        case .chevD: return IconSpec(width: 24, height: 24, pathData: "M4.22 8.47c.3-.3.77-.3 1.06 0L12 15.19l6.72-6.72a.75.75 0 1 1 1.06 1.06l-7.25 7.25c-.3.3-.77.3-1.06 0L4.22 9.53a.75.75 0 0 1 0-1.06")
        case .chevR: return IconSpec(width: 24, height: 24, pathData: "M8.47 4.22c-.3.3-.3.77 0 1.06L15.19 12l-6.72 6.72a.75.75 0 1 0 1.06 1.06l7.25-7.25c.3-.3.3-.77 0-1.06L9.53 4.22a.75.75 0 0 0-1.06 0")
        case .cloud: return IconSpec(width: 24, height: 24, pathData: "M12 5.5a4.5 4.5 0 0 0-4.5 4.29.75.75 0 0 1-.74.71H6.5a3 3 0 1 0 0 6h11a3 3 0 1 0 0-6h-.26a.75.75 0 0 1-.74-.71A4.5 4.5 0 0 0 12 5.5M6.08 9.02a6 6 0 0 1 11.84 0A4.5 4.5 0 0 1 17.5 18h-11a4.5 4.5 0 0 1-.42-8.98")
        case .trend: return IconSpec(width: 24, height: 24, pathData: "M4.5 3.75a.75.75 0 0 0-1.5 0v14C3 19.55 4.46 21 6.25 21h14a.75.75 0 0 0 0-1.5h-14c-.97 0-1.75-.78-1.75-1.75zM14.75 6a.75.75 0 0 0 0 1.5h3.19l-4.69 4.69-1.97-1.97a.75.75 0 0 0-1.06 0l-3.75 3.75a.75.75 0 1 0 1.06 1.06l3.22-3.22 1.97 1.97c.3.3.77.3 1.06 0L19 8.56v3.2a.75.75 0 0 0 1.5 0V6.75a.75.75 0 0 0-.75-.75z")
        case .eye: return IconSpec(width: 24, height: 24, pathData: "M12 9a4 4 0 1 1 0 8 4 4 0 0 1 0-8m0 1.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5m0-5a10 10 0 0 1 9.7 7.56.75.75 0 1 1-1.45.37 8.5 8.5 0 0 0-16.5 0 .75.75 0 0 1-1.45-.36A10 10 0 0 1 12 5.5")
        case .fire: return IconSpec(width: 24, height: 24, pathData: "M6.16 9.32zl-.01.02-.13.1q-.11.1-.3.3c-.24.24-.55.62-.83 1.12a7 7 0 0 0-.8 4.55c.27 2 1.1 3.67 2.53 4.83C8.02 21.4 9.94 22 12.25 22c2.39 0 4.3-.9 5.55-2.43a8.4 8.4 0 0 0 1.68-5.86c-.13-2.18-1.31-3.83-2.36-5.29l-.3-.42C15.68 6.4 14.78 4.9 15 2.83a.75.75 0 0 0-.75-.83q-.59.02-1.24.3-.67.27-1.37.8a7 7 0 0 0-2.35 3.15c-.49 1.4-.24 2.74.12 3.71.24.64-.02 1.27-.4 1.46a.7.7 0 0 1-.93-.31l-.81-1.54a.75.75 0 0 0-1.11-.25")
        case .flash: return IconSpec(width: 24, height: 24, pathData: "M7.43 2.83C7.6 2.33 8.07 2 8.6 2h6.46c.85 0 1.45.84 1.18 1.65L14.8 8h3.96c1.1 0 1.67 1.33.9 2.12L8.59 21.54c-1.06 1.08-2.88.1-2.55-1.38l1.27-5.66-1.56-.01c-1.21 0-2.05-1.2-1.65-2.34z")
        case .gift: return IconSpec(width: 24, height: 24, pathData: "M14.5 2a3.25 3.25 0 0 1 2.74 5h2.51c.69 0 1.25.56 1.25 1.25v3.5c0 .6-.43 1.1-1 1.22v5.78a3.25 3.25 0 0 1-3.07 3.24l-.18.01h-9.5a3.25 3.25 0 0 1-3.24-3.07L4 18.75v-5.77c-.57-.12-1-.63-1-1.23v-3.5C3 7.56 3.56 7 4.25 7h2.51q-.5-.76-.51-1.75A3.25 3.25 0 0 1 12 3.17C12.6 2.46 13.5 2 14.5 2m-3.25 11H5.5v5.75c0 .92.7 1.67 1.6 1.74l.15.01h4zm7.25 0h-5.75v7.5h4c.92 0 1.67-.7 1.74-1.6l.01-.15zm-7.25-4.5H4.5v3h6.75zm8.25 3v-3h-6.75v3zm-5-8c-.97 0-1.75.78-1.75 1.75V7h1.89a1.75 1.75 0 0 0-.14-3.5m-5 0A1.75 1.75 0 0 0 9.36 7h1.89V5.1c-.08-.9-.83-1.61-1.75-1.61")
        case .globe: return IconSpec(width: 24, height: 24, pathData: "M12 2a10 10 0 1 1 0 20 10 10 0 0 1 0-20m2.94 14.5H9.06c.65 2.41 1.79 4 2.94 4s2.29-1.59 2.94-4m-7.43 0H4.79a8.5 8.5 0 0 0 4.09 3.41q-.79-1.25-1.27-3.02zm11.7 0H16.5c-.32 1.33-.79 2.5-1.37 3.41a8.5 8.5 0 0 0 3.9-3.13zM7.1 10H3.74v.02a8.5 8.5 0 0 0 .3 4.98h3.18a20 20 0 0 1-.13-5m8.3 0H8.6a19 19 0 0 0 .14 5h6.52a19 19 0 0 0 .14-5m4.87 0h-3.35a21 21 0 0 1-.13 5h3.18a8.5 8.5 0 0 0 .3-5M8.88 4.09h-.02a8.5 8.5 0 0 0-4.61 4.4l3.05.01c.31-1.75.86-3.28 1.58-4.41m3.12-.6-.12.01c-1.26.12-2.48 2.12-3.05 5h6.34c-.56-2.87-1.78-4.87-3.04-5zm3.12.6.1.17A13 13 0 0 1 16.7 8.5h3.05a8.5 8.5 0 0 0-4.34-4.29z")
        case .ielts: return IconSpec(width: 24, height: 24, pathData: "M9.9 3.7a3.9 3.9 0 0 1 4.2 0l8.05 5.17a.75.75 0 0 1 .01 1.26L19 12.19v5.56q0 .25-.15.45l-.01.02-.11.13q-.11.14-.32.33c-.28.27-.7.62-1.25.96A9.7 9.7 0 0 1 12 21a9.7 9.7 0 0 1-5.16-1.36 7 7 0 0 1-1.69-1.44 1 1 0 0 1-.15-.45V12.2l-2-1.3v5.36a.75.75 0 1 1-1.5 0V9.5q.02-.42.36-.64zm4.22 11.68a3.9 3.9 0 0 1-4.24 0l-3.38-2.2v4.29l.13.13q.31.32 1 .76A8 8 0 0 0 12 19.5a8 8 0 0 0 4.37-1.14 6 6 0 0 0 1.13-.89v-4.3zm-.84-10.42c-.78-.5-1.78-.5-2.56 0L3.63 9.51l7.07 4.62c.79.51 1.81.51 2.6 0l7.07-4.62z")
        case .headphones: return IconSpec(width: 24, height: 24, pathData: "M22 12v7a3 3 0 0 1-2.82 3H16a1 1 0 0 1-1-.88V15a1 1 0 0 1 .88-1h4.62v-2a8.5 8.5 0 0 0-17 0v2H8a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H5a3 3 0 0 1-3-3v-7a10 10 0 1 1 20 0v7zM7.5 15.5h-4V19c0 .83.67 1.5 1.5 1.5h2.5zm13 0h-4v5H19c.78 0 1.42-.6 1.5-1.36V15.5")
        case .history: return IconSpec(width: 24, height: 24, pathData: "M12 4.5a7.5 7.5 0 1 1-7.42 6.4c.07-.46-.26-.9-.72-.9-.37 0-.7.26-.76.62Q3 11.3 3 12a9 9 0 1 0 3-6.7V4.24a.75.75 0 0 0-1.5 0v3c0 .41.34.75.75.75h3a.75.75 0 0 0 0-1.5H6.9a7.5 7.5 0 0 1 5.1-2m.5 3.25a.75.75 0 0 0-1.5 0v4.5c0 .41.34.75.75.75h3a.75.75 0 0 0 0-1.5H12.5z")
        case .key: return IconSpec(width: 24, height: 24, pathData: "M18.25 7a1.25 1.25 0 1 1-2.5 0 1.25 1.25 0 0 1 2.5 0M15.5 2.05A6.55 6.55 0 0 0 9.06 9.7q.02.16-.07.25l-6.24 6.23c-.51.52-.8 1.22-.8 1.95v2.17c0 .97.78 1.75 1.75 1.75h2.5c.97 0 1.75-.78 1.75-1.75v-1.25H9.7c.69 0 1.25-.56 1.25-1.25v-1.75h1.75c.67 0 1.22-.54 1.25-1.2q.75.19 1.55.2a6.55 6.55 0 0 0 6.55-6.55 6.47 6.47 0 0 0-6.55-6.45M10.45 8.6a5.05 5.05 0 0 1 5.05-5.05c2.8 0 5.05 2.18 5.05 4.95a5.05 5.05 0 0 1-7.06 4.61.75.75 0 0 0-1.04.69v.75H10.7c-.7 0-1.25.56-1.25 1.25v1.75H7.7c-.7 0-1.25.56-1.25 1.25v1.5c0 .14-.11.25-.25.25H3.7a.25.25 0 0 1-.25-.25v-2.17q0-.51.37-.89l6.23-6.23c.42-.42.58-1 .49-1.57q-.1-.45-.1-.84")
        case .keyboard: return IconSpec(width: 24, height: 24, pathData: "M19.75 5C20.99 5 22 6 22 7.25v9.5C22 18 20.99 19 19.75 19H4.25C3.01 19 2 18 2 16.75v-9.5C2 6.01 3 5 4.25 5zm0 1.5H4.25a.75.75 0 0 0-.75.75v9.5c0 .42.34.75.75.75h15.5c.41 0 .75-.33.75-.75v-9.5a.75.75 0 0 0-.75-.75m-13 8h10.5a.75.75 0 0 1 .1 1.5H6.75a.75.75 0 0 1-.1-1.5zh10.5zM16.5 11a1 1 0 1 1 0 2 1 1 0 0 1 0-2m-6 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2m-3 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2m6 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2M6 8a1 1 0 1 1 0 2 1 1 0 0 1 0-2m3 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2m3 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2m3 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2m3 0a1 1 0 1 1 0 2 1 1 0 0 1 0-2")
        case .layer: return IconSpec(width: 24, height: 24, pathData: "M20.03 12.2a2 2 0 0 1-.58.59l-6.05 4.08a2.5 2.5 0 0 1-2.8 0L4.55 12.8a2 2 0 0 1-.78-2.29l6.84 4.56c.79.52 1.8.56 2.62.1l.16-.1 6.84-4.56a2 2 0 0 1-.2 1.7m.2 1.55a2 2 0 0 1-.78 2.29l-6.05 4.08a2.5 2.5 0 0 1-2.8 0l-6.05-4.08a2 2 0 0 1-.78-2.29l6.84 4.56c.79.52 1.8.56 2.62.1l.16-.1zM13.39 3.42l6.36 4.25a1 1 0 0 1 0 1.66l-6.36 4.25a2.5 2.5 0 0 1-2.78 0L4.25 9.33a1 1 0 0 1 0-1.66l6.36-4.25a2.5 2.5 0 0 1 2.78 0m-1.83 1.19-.11.06L5.7 8.5l5.74 3.83a1 1 0 0 0 .99.06l.11-.06L18.3 8.5l-5.74-3.83a1 1 0 0 0-.99-.06")
        case .lightbulb: return IconSpec(width: 24, height: 24, pathData: "M12 2c4 0 7.25 3.25 7.25 7.25q-.01 3.15-2.66 5.74a1 1 0 0 0-.18.27l-.03.1-1.13 4.9a2.25 2.25 0 0 1-2.02 1.73l-.17.01h-2.12c-.99 0-1.85-.65-2.14-1.58l-.05-.16-1.13-4.9a1 1 0 0 0-.2-.37q-2.53-2.47-2.66-5.44l-.01-.3v-.24a7.25 7.25 0 0 1 7.25-7m2.12 16.5H9.88l.33 1.42c.07.3.33.53.63.57l.1.01h2.12c.31 0 .59-.2.7-.48l.03-.1zM12 3.5a5.75 5.75 0 0 0-5.75 5.53v.5q.1 2.34 2.21 4.39.4.4.57.93l.05.17.46 1.98h4.92l.46-1.98q.12-.54.5-.97l.12-.13q2.1-2.05 2.2-4.4l.01-.27v-.22A5.75 5.75 0 0 0 12 3.5")
        case .menu: return IconSpec(width: 24, height: 24, pathData: "M2.75 18h18.5a.75.75 0 0 1 .1 1.5H2.75a.75.75 0 0 1-.1-1.5zh18.5zm0-6.5h18.5a.75.75 0 0 1 .1 1.5H2.75a.75.75 0 0 1-.1-1.5zh18.5zm0-6.5h18.5a.75.75 0 0 1 .1 1.5H2.75a.75.75 0 0 1-.1-1.49zh18.5z")
        case .lock: return IconSpec(width: 24, height: 24, pathData: "M12 1a5 5 0 0 1 5 5v2.01c1.68.13 3 1.53 3 3.24v7.5c0 1.8-1.46 3.25-3.25 3.25h-9.5A3.25 3.25 0 0 1 4 18.75v-7.5a3.25 3.25 0 0 1 3-3.24V6a5 5 0 0 1 5-5M7.25 9.5c-.97 0-1.75.78-1.75 1.75v7.5c0 .97.78 1.75 1.75 1.75h9.5c.97 0 1.75-.78 1.75-1.75v-7.5c0-.97-.78-1.75-1.75-1.75zM12 13.75a1.25 1.25 0 1 1 0 2.5 1.25 1.25 0 0 1 0-2.5M12 2.5A3.5 3.5 0 0 0 8.5 6v2h7V6A3.5 3.5 0 0 0 12 2.5")
        case .unlock: return IconSpec(width: 24, height: 24, pathData: "M18.75 1a4.75 4.75 0 0 1 4.75 4.75v.5a.75.75 0 0 1-1.5 0v-.5a3.25 3.25 0 0 0-6.5 0V8h1.25C18.55 8 20 9.46 20 11.25v7.5c0 1.8-1.46 3.25-3.25 3.25h-9.5A3.25 3.25 0 0 1 4 18.75v-7.5C4 9.45 5.46 8 7.25 8H14V5.75A4.75 4.75 0 0 1 18.75 1M7.25 9.5c-.97 0-1.75.78-1.75 1.75v7.5c0 .97.78 1.75 1.75 1.75h9.5c.97 0 1.75-.78 1.75-1.75v-7.5c0-.97-.78-1.75-1.75-1.75zM12 13.75a1.25 1.25 0 1 1 0 2.5 1.25 1.25 0 0 1 0-2.5")
        case .mail: return IconSpec(width: 24, height: 24, pathData: "M5.25 4h13.5a3.25 3.25 0 0 1 3.24 3.07l.01.18v9.5a3.25 3.25 0 0 1-3.07 3.24l-.18.01H5.25a3.25 3.25 0 0 1-3.24-3.07L2 16.75v-9.5a3.25 3.25 0 0 1 3.07-3.24zh13.5zM20.5 9.37l-8.15 4.3q-.3.14-.6.04l-.1-.05L3.5 9.37v7.38c0 .92.7 1.67 1.6 1.74l.15.01h13.5c.92 0 1.67-.7 1.74-1.6l.01-.15zM18.75 5.5H5.25c-.92 0-1.67.7-1.74 1.6l-.01.15v.43l8.5 4.47 8.5-4.47v-.43c0-.92-.7-1.67-1.6-1.74z")
        case .more: return IconSpec(width: 24, height: 24, pathData: "M7.75 12a1.75 1.75 0 1 1-3.5 0 1.75 1.75 0 0 1 3.5 0m6 0a1.75 1.75 0 1 1-3.5 0 1.75 1.75 0 0 1 3.5 0M18 13.75a1.75 1.75 0 1 0 0-3.5 1.75 1.75 0 0 0 0 3.5")
        case .person: return IconSpec(width: 24, height: 24, pathData: "M17.75 14C19 14 20 15 20 16.25v.57c0 .9-.32 1.76-.9 2.44Q16.74 22.01 12 22q-4.74.01-7.1-2.74a3.8 3.8 0 0 1-.9-2.43v-.58C4 15 5.01 14 6.25 14zm0 1.5H6.25a.75.75 0 0 0-.75.75v.58c0 .53.2 1.05.54 1.46C7.3 19.76 9.26 20.5 12 20.5q4.09 0 5.96-2.21c.35-.41.54-.93.54-1.47v-.57a.75.75 0 0 0-.75-.75M12 2a5 5 0 1 1 0 10 5 5 0 0 1 0-10m0 1.5a3.5 3.5 0 1 0 0 7 3.5 3.5 0 0 0 0-7")
        case .scan: return IconSpec(width: 24, height: 24, pathData: "M5.25 3.5c-.97 0-1.75.78-1.75 1.75v3a.75.75 0 0 1-1.5 0v-3C2 3.45 3.46 2 5.25 2h3a.75.75 0 0 1 0 1.5zm0 17c-.97 0-1.75-.78-1.75-1.75v-3a.75.75 0 0 0-1.5 0v3C2 20.55 3.46 22 5.25 22h3a.75.75 0 0 0 0-1.5zM20.5 5.25c0-.97-.78-1.75-1.75-1.75h-3a.75.75 0 0 1 0-1.5h3C20.55 2 22 3.46 22 5.25v3a.75.75 0 0 1-1.5 0zM18.75 20.5c.97 0 1.75-.78 1.75-1.75v-3a.75.75 0 0 1 1.5 0v3c0 1.8-1.46 3.25-3.25 3.25h-3a.75.75 0 0 1 0-1.5zM7.75 7a.75.75 0 0 0 0 1.5h8.5a.75.75 0 0 0 0-1.5zM7 11.75c0-.41.34-.75.75-.75h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1-.75-.75M7.75 15a.75.75 0 0 0 0 1.5h4.5a.75.75 0 0 0 0-1.5z")
        case .shield: return IconSpec(width: 24, height: 24, pathData: "M3 5.75c0-.41.34-.75.75-.75q3.99 0 7.8-2.85c.27-.2.63-.2.9 0Q16.26 5 20.25 5c.41 0 .75.34.75.75V11q0 .5-.04 1a7 7 0 0 0-1.46-.69V6.48a14.4 14.4 0 0 1-7.5-2.8 14.4 14.4 0 0 1-7.5 2.8V11c0 4.15 2.33 7.22 7.13 9.28q.4.84 1 1.52l-.36.15a.8.8 0 0 1-.54 0C5.96 19.68 3 16 3 11zM23 17.5a5.5 5.5 0 1 1-11 0 5.5 5.5 0 0 1 11 0m-2.15-2.35a.5.5 0 0 0-.7 0l-3.65 3.64-1.65-1.64a.5.5 0 0 0-.7.7l2 2c.2.2.5.2.7 0l4-4a.5.5 0 0 0 0-.7")
        case .signout: return IconSpec(width: 24, height: 24, pathData: "M8.5 11.5a1 1 0 1 1 0 2 1 1 0 0 1 0-2M12 4.35V11h7.44l-1.72-1.72a.75.75 0 0 1-.07-.98l.07-.08a.75.75 0 0 1 .98-.07l.08.07 3 3c.26.26.29.68.07.97l-.07.09-3 3a.75.75 0 0 1-1.13-.97l.07-.09 1.71-1.72H12v6.75c0 .47-.42.82-.88.74l-8.5-1.5a.75.75 0 0 1-.62-.74v-12c0-.37.27-.68.63-.74l8.5-1.4c.46-.07.87.28.87.74m-1.5.89-7 1.15v10.73l7 1.24zM13 18.5h.87a.75.75 0 0 0 .65-.75l-.01-4.25H13zm0-8.5V5h.75c.37 0 .69.28.74.65v.1L14.5 10z")
        case .sparkle: return IconSpec(width: 24, height: 24, pathData: "M8.67 15.73q.37.27.83.27a1.4 1.4 0 0 0 1.33-.88l.61-1.86a2.9 2.9 0 0 1 1.82-1.81l1.78-.58a1.44 1.44 0 0 0-.06-2.74l-1.75-.57a2.9 2.9 0 0 1-1.82-1.82l-.58-1.78a1.45 1.45 0 0 0-2.73.02l-.59 1.8a2.9 2.9 0 0 1-1.77 1.78l-1.77.57a1.44 1.44 0 0 0 .01 2.73l1.76.57a2.9 2.9 0 0 1 1.82 1.83l.58 1.77q.15.44.53.7m7.66 5.05q-.29-.2-.4-.55l-.34-1a1.3 1.3 0 0 0-.82-.83l-.99-.32A1.15 1.15 0 0 1 13 17a1.1 1.1 0 0 1 .77-1.08l1-.33a1.3 1.3 0 0 0 .8-.82l.33-.99a1.14 1.14 0 0 1 2.16-.02l.33 1.01a1.3 1.3 0 0 0 .82.82l.99.32a1.14 1.14 0 0 1 .04 2.17l-1.01.33a1.3 1.3 0 0 0-.82.82l-.32.99a1.14 1.14 0 0 1-1.76.56")
        case .star: return IconSpec(width: 24, height: 24, pathData: "M10.79 3.1c.5-1 1.92-1 2.42 0l2.36 4.78 5.27.77c1.1.16 1.55 1.52.75 2.3l-3.82 3.72.9 5.25a1.35 1.35 0 0 1-1.96 1.42L12 18.86l-4.72 2.48a1.35 1.35 0 0 1-1.96-1.42l.9-5.25-3.81-3.72c-.8-.78-.36-2.14.75-2.3l5.27-.77z")
        case .stop: return IconSpec(width: 24, height: 24, pathData: "M4.75 3C3.78 3 3 3.78 3 4.75v14.5c0 .97.78 1.75 1.75 1.75h14.5c.97 0 1.75-.78 1.75-1.75V4.75C21 3.78 20.22 3 19.25 3z")
        case .target: return IconSpec(width: 24, height: 24, pathData: "M12 2q1.82 0 3.42.6l-1.19 1.2a8.51 8.51 0 1 0 5.97 5.97l1.2-1.2Q22 10.2 22 12A10 10 0 1 1 12 2m0 4q.78 0 1.5.19v1.57a4.5 4.5 0 1 0 2.74 2.74h1.57A6.01 6.01 0 1 1 12 6m2 6a2 2 0 1 1-1.22-1.84l1.72-1.72V5.25q0-.31.22-.53l2.5-2.5a.75.75 0 0 1 1.28.53V5.5h2.75a.75.75 0 0 1 .53 1.28l-2.5 2.5a.8.8 0 0 1-.53.22h-3.19l-1.72 1.72q.15.36.16.78m4.44-4 1-1h-1.69a.75.75 0 0 1-.75-.75V4.56l-1 1v2.38l.06.06z")
        case .timer: return IconSpec(width: 24, height: 24, pathData: "M12 5a8.5 8.5 0 1 1 0 17 8.5 8.5 0 0 1 0-17m0 1.5a7 7 0 1 0 0 14 7 7 0 0 0 0-14M12 8c.38 0 .7.28.74.65l.01.1v4.5a.75.75 0 0 1-1.5.1v-4.6c0-.41.34-.75.75-.75m7.15-2.89.08.06 1.16.97a.75.75 0 0 1-.88 1.21l-.08-.06-1.16-.96a.75.75 0 0 1 .88-1.22m-4.9-2.61a.75.75 0 0 1 .1 1.5h-4.6a.75.75 0 0 1-.1-1.5h4.6")
        case .trophy: return IconSpec(width: 24, height: 24, pathData: "M15.25 2c1.16 0 2.12.88 2.24 2h1.27c.92 0 1.67.7 1.74 1.6v3.15a3.25 3.25 0 0 1-3.06 3.24l-.2.01a5.8 5.8 0 0 1-4.74 3.95v1.55h1.75a3.25 3.25 0 0 1 3.25 3.07v.68c0 .38-.28.7-.64.74l-.1.01h-10a.75.75 0 0 1-.75-.65v-.6a3.25 3.25 0 0 1 3.06-3.24l.18-.01H11v-1.55A5.8 5.8 0 0 1 6.27 12h-.02A3.25 3.25 0 0 1 3 8.75v-3C3 4.78 3.78 4 4.75 4H6c.13-1.12 1.08-2 2.24-2zm-1 17h-5c-.83 0-1.52.58-1.7 1.35l-.03.15h8.47A1.75 1.75 0 0 0 14.4 19zm1-15.5h-7a.75.75 0 0 0-.75.75v6a4.25 4.25 0 0 0 8.5 0v-6a.75.75 0 0 0-.75-.75m3.5 2H17.5v4.98c.8-.11 1.43-.76 1.5-1.58V5.75a.3.3 0 0 0-.18-.24zM6 5.5H4.75a.25.25 0 0 0-.25.25v3c0 .88.65 1.61 1.5 1.73z")
        case .clip: return IconSpec(width: 24, height: 24, pathData: "M2 6.25C2 4.45 3.46 3 5.25 3h13.5C20.55 3 22 4.46 22 6.25v11.5c0 1.8-1.46 3.25-3.25 3.25H5.25A3.25 3.25 0 0 1 2 17.75zM5.25 4.5c-.97 0-1.75.78-1.75 1.75v11.5c0 .97.78 1.75 1.75 1.75h13.5c.97 0 1.75-.78 1.75-1.75V6.25c0-.97-.78-1.75-1.75-1.75zM9 9.25v5.5a1 1 0 0 0 1.48.88l5-2.75a1 1 0 0 0 0-1.76l-5-2.75A1 1 0 0 0 9 9.25")
        case .wallet: return IconSpec(width: 24, height: 24, pathData: "M15.5 13.75c0-.41.34-.75.75-.75h2a.75.75 0 0 1 0 1.5h-2a.75.75 0 0 1-.75-.75M3 5h.01c.13-1.12 1.08-2 2.24-2h11.5C17.99 3 19 4 19 5.25v.84a3.25 3.25 0 0 1 2.5 3.16v8.5c0 1.8-1.46 3.25-3.25 3.25h-12A3.25 3.25 0 0 1 3 17.75zm15.25 2.5H4.5v10.25c0 .97.78 1.75 1.75 1.75h12c.97 0 1.75-.78 1.75-1.75v-8.5c0-.97-.78-1.75-1.75-1.75M17.5 6v-.75a.75.75 0 0 0-.75-.75H5.25a.75.75 0 0 0 0 1.5z")
        case .warning: return IconSpec(width: 24, height: 24, pathData: "M9.14 3.7a3.25 3.25 0 0 1 5.72 0l6.74 12.5a3.25 3.25 0 0 1-2.86 4.8H5.25a3.25 3.25 0 0 1-2.86-4.8zM12 15a1 1 0 1 0 0 2 1 1 0 0 0 0-2m0-7.5a.75.75 0 0 0-.75.75v4.5a.75.75 0 0 0 1.5 0v-4.5A.75.75 0 0 0 12 7.5")
        case .offline: return IconSpec(width: 24, height: 24, pathData: "M3.28 2.22a.75.75 0 1 0-1.06 1.06l3.36 3.36a12 12 0 0 0-3.42 3.33.75.75 0 1 0 1.23.85q.58-.84 1.22-1.48.96-.95 2.06-1.6l1.6 1.59a8 8 0 0 0-3.42 3.48.75.75 0 0 0 1.34.67 6.5 6.5 0 0 1 3.2-3.03l1.93 1.93a5.1 5.1 0 0 0-3.94 3 .75.75 0 0 0 1.37.61q.29-.64.75-1.11a3.6 3.6 0 0 1 3.36-.96l7.86 7.86a.75.75 0 0 0 1.06-1.06zm8.3 6.18L13.17 10a6.5 6.5 0 0 1 4.73 3.51.75.75 0 0 0 1.34-.68 8.04 8.04 0 0 0-7.65-4.42m-3.1-3.1 1.23 1.23a10.4 10.4 0 0 1 10.91 4.3.75.75 0 0 0 1.24-.85q-.64-.93-1.41-1.7A12 12 0 0 0 8.49 5.3m4.58 11.14a1.5 1.5 0 1 1-2.12 2.12 1.5 1.5 0 0 1 2.12-2.12")
        case .apple: return IconSpec(width: 24, height: 24, pathData: "M17.05 20.28c-.98.95-2.05.8-3.08.35-1.09-.46-2.09-.48-3.24 0-1.44.62-2.2.44-3.06-.35C2.79 15.25 3.51 7.59 9.05 7.31c1.35.07 2.29.74 3.08.8 1.18-.24 2.31-.93 3.57-.84 1.51.12 2.65.72 3.4 1.8-3.12 1.87-2.38 5.98.48 7.13-.57 1.5-1.31 2.99-2.54 4.09zM12.03 7.25c-.15-2.23 1.66-4.07 3.74-4.25.29 2.58-2.34 4.5-3.74 4.25z")
        }
    }

    public var viewBox: CGSize {
        let s = spec
        return CGSize(width: s.width, height: s.height)
    }

    public var cgPath: CGPath {
        FluentIconCache.shared.cgPath(for: self)
    }

    public func path(in rect: CGRect) -> Path {
        SVGPathParser.scale(cgPath: cgPath, viewBox: viewBox, into: rect)
    }
}

private final class FluentIconCache: @unchecked Sendable {
    static let shared = FluentIconCache()
    private let lock = NSLock()
    private var storage: [FluentIcon: CGPath] = [:]

    func cgPath(for icon: FluentIcon) -> CGPath {
        lock.lock()
        if let cached = storage[icon] {
            lock.unlock()
            return cached
        }
        lock.unlock()

        let parsed = SVGPathParser.parseCGPath(icon.spec.pathData)

        lock.lock()
        storage[icon] = parsed
        lock.unlock()
        return parsed
    }
}

public struct FluentIconShape: Shape {
    public let icon: FluentIcon

    public init(_ icon: FluentIcon) {
        self.icon = icon
    }

    public func path(in rect: CGRect) -> Path {
        icon.path(in: rect)
    }
}

public struct FluentIconView: View {
    public let icon: FluentIcon
    public let size: CGFloat
    public let tint: Color

    public init(_ icon: FluentIcon, size: CGFloat = 20, tint: Color = Palette.text1) {
        self.icon = icon
        self.size = size
        self.tint = tint
    }

    public init(icon: FluentIcon, size: CGFloat = 20, tint: Color = Palette.text1) {
        self.icon = icon
        self.size = size
        self.tint = tint
    }

    public var body: some View {
        FluentIconShape(icon)
            .fill(tint, style: FillStyle(eoFill: false, antialiased: true))
            .frame(width: size, height: size)
    }
}

public enum FluentIcons {
    public static let send: FluentIcon = .send
    public static let lockOpen: FluentIcon = .lockOpen
    public static let settings: FluentIcon = .settings
    public static let mic: FluentIcon = .mic
    public static let speaker: FluentIcon = .speaker
    public static let translate: FluentIcon = .translate
    public static let bookmark: FluentIcon = .bookmark
    public static let bulb: FluentIcon = .bulb
    public static let dismiss: FluentIcon = .dismiss
    public static let chevRight: FluentIcon = .chevRight
    public static let chevDown: FluentIcon = .chevDown
    public static let book: FluentIcon = .book
    public static let search: FluentIcon = .search
    public static let play: FluentIcon = .play
    public static let pause: FluentIcon = .pause
    public static let sync: FluentIcon = .sync
    public static let copy: FluentIcon = .copy
    public static let delete: FluentIcon = .delete
    public static let checkMark: FluentIcon = .checkMark
    public static let arrowLeft: FluentIcon = .arrowLeft
    public static let chevUp: FluentIcon = .chevUp
    public static let edit: FluentIcon = .edit
    public static let chatAdd: FluentIcon = .chatAdd
    public static let check: FluentIcon = .check
    public static let plug: FluentIcon = .plug
    public static let moreHorizontal: FluentIcon = .moreHorizontal
    public static let add: FluentIcon = .add
    public static let retry: FluentIcon = .retry
    public static let back: FluentIcon = .back
    public static let next: FluentIcon = .next
    public static let up: FluentIcon = .up
    public static let out: FluentIcon = .out
    public static let brain: FluentIcon = .brain
    public static let chats: FluentIcon = .chats
    public static let okc: FluentIcon = .okc
    public static let chevD: FluentIcon = .chevD
    public static let chevR: FluentIcon = .chevR
    public static let cloud: FluentIcon = .cloud
    public static let trend: FluentIcon = .trend
    public static let eye: FluentIcon = .eye
    public static let fire: FluentIcon = .fire
    public static let flash: FluentIcon = .flash
    public static let gift: FluentIcon = .gift
    public static let globe: FluentIcon = .globe
    public static let ielts: FluentIcon = .ielts
    public static let headphones: FluentIcon = .headphones
    public static let history: FluentIcon = .history
    public static let key: FluentIcon = .key
    public static let keyboard: FluentIcon = .keyboard
    public static let layer: FluentIcon = .layer
    public static let lightbulb: FluentIcon = .lightbulb
    public static let menu: FluentIcon = .menu
    public static let lock: FluentIcon = .lock
    public static let unlock: FluentIcon = .unlock
    public static let mail: FluentIcon = .mail
    public static let more: FluentIcon = .more
    public static let person: FluentIcon = .person
    public static let scan: FluentIcon = .scan
    public static let shield: FluentIcon = .shield
    public static let signout: FluentIcon = .signout
    public static let sparkle: FluentIcon = .sparkle
    public static let star: FluentIcon = .star
    public static let stop: FluentIcon = .stop
    public static let target: FluentIcon = .target
    public static let timer: FluentIcon = .timer
    public static let trophy: FluentIcon = .trophy
    public static let clip: FluentIcon = .clip
    public static let wallet: FluentIcon = .wallet
    public static let warning: FluentIcon = .warning
    public static let offline: FluentIcon = .offline
    public static let apple: FluentIcon = .apple
}
