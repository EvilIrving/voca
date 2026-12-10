// 从 tools/figma/fluent-compact.js 与 tools/figma/fluent-night.json 合并生成 iOS SwiftUI 图标源码。
// 用法：node tools/gen-ios-icons.mjs
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const src = readFileSync(resolve(root, "tools/figma/fluent-compact.js"), "utf8");
const json = src.slice(src.indexOf("{"), src.lastIndexOf("}") + 1);
const legacyTable = JSON.parse(json);
const nightTable = JSON.parse(readFileSync(resolve(root, "tools/figma/fluent-night.json"), "utf8"));

const pathOf = (svg) => {
  const m = svg.match(/d="([^"]+)"/);
  if (!m) throw new Error("no path in " + svg);
  return m[1];
};

const esc = (s) => s.replace(/\\/g, "\\\\").replace(/"/g, '\\"');

const merged = new Map();
for (const [name, v] of Object.entries(legacyTable)) {
  const [vw, vh] = v.vb.split(" ").slice(2).map(Number);
  merged.set(name, { name, vw, vh, d: pathOf(v.d) });
}
for (const [name, d] of Object.entries(nightTable)) {
  // 夜光图标统一 24x24 视口，同名图标以夜光画板为准，保留旧名兼容未迁完的调用方。
  merged.set(name, { name, vw: 24, vh: 24, d });
}

// Sign in with Apple 官方按钮与账号入口使用的苹果剪影（24x24 视口）。
merged.set("apple", {
  name: "apple",
  vw: 24,
  vh: 24,
  d: "M17.05 20.28c-.98.95-2.05.8-3.08.35-1.09-.46-2.09-.48-3.24 0-1.44.62-2.2.44-3.06-.35C2.79 15.25 3.51 7.59 9.05 7.31c1.35.07 2.29.74 3.08.8 1.18-.24 2.31-.93 3.57-.84 1.51.12 2.65.72 3.4 1.8-3.12 1.87-2.38 5.98.48 7.13-.57 1.5-1.31 2.99-2.54 4.09zM12.03 7.25c-.15-2.23 1.66-4.07 3.74-4.25.29 2.58-2.34 4.5-3.74 4.25z",
});

const entries = Array.from(merged.values());

const swiftKeywords = new Set([
  "associatedtype", "class", "deinit", "enum", "extension", "fileprivate",
  "func", "import", "init", "inout", "internal", "let", "open", "operator",
  "private", "precedencegroup", "protocol", "public", "rethrows", "static",
  "struct", "subscript", "typealias", "var", "break", "case", "catch",
  "continue", "default", "defer", "do", "else", "fallthrough", "for", "guard",
  "if", "in", "repeat", "return", "throw", "switch", "where", "while", "as",
  "false", "is", "nil", "self", "Self", "super", "throws", "true", "try",
]);

const swiftIdent = (n) => (swiftKeywords.has(n) ? `\`${n}\`` : n);

const enumCases = entries.map((e) => `    case ${swiftIdent(e.name)} = "${e.name}"`).join("\n");

const specsCases = entries
  .map(
    (e) =>
      `        case .${swiftIdent(e.name)}: return IconSpec(width: ${e.vw}, height: ${e.vh}, pathData: "${esc(e.d)}")`,
  )
  .join("\n");

const staticAccessors = entries
  .map((e) => `    public static let ${swiftIdent(e.name)}: FluentIcon = .${swiftIdent(e.name)}`)
  .join("\n");

const out = `// 由 tools/gen-ios-icons.mjs 从微软 Fluent System Icons 真实路径生成，改动请回到脚本。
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
${enumCases}

    public var spec: IconSpec {
        switch self {
${specsCases}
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
${staticAccessors}
}
`;

const target = resolve(root, "ios/Voca/UI/Theme/FluentIcons.swift");
mkdirSync(dirname(target), { recursive: true });
writeFileSync(target, out);
console.log(`wrote ${target} with ${entries.length} icons`);
