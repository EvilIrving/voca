import SwiftUI

// MARK: - 通用流式折行布局

/// 自适应折行流式布局：供动作条、词级发音热力图、语块胶囊与供应商选项胶囊共用。
public struct FlowLayout: Layout {
    public let horizontalSpacing: CGFloat
    public let verticalSpacing: CGFloat
    public let rowAlignment: VerticalAlignment

    public init(
        horizontalSpacing: CGFloat = 8,
        verticalSpacing: CGFloat = 8,
        rowAlignment: VerticalAlignment = .center
    ) {
        self.horizontalSpacing = horizontalSpacing
        self.verticalSpacing = verticalSpacing
        self.rowAlignment = rowAlignment
    }

    public func sizeThatFits(
        proposal: ProposedViewSize,
        subviews: Subviews,
        cache: inout ()
    ) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        let rows = computeRows(maxWidth: maxWidth, subviews: subviews)
        var totalHeight: CGFloat = 0
        var widest: CGFloat = 0
        for (idx, row) in rows.enumerated() {
            if idx > 0 { totalHeight += verticalSpacing }
            totalHeight += row.height
            widest = max(widest, row.width)
        }
        return CGSize(width: proposal.width ?? widest, height: totalHeight)
    }

    public func placeSubviews(
        in bounds: CGRect,
        proposal: ProposedViewSize,
        subviews: Subviews,
        cache: inout ()
    ) {
        let rows = computeRows(maxWidth: bounds.width, subviews: subviews)
        var y = bounds.minY
        for row in rows {
            var x = bounds.minX
            for item in row.items {
                let yOffset: CGFloat
                switch rowAlignment {
                case .top:
                    yOffset = 0
                case .bottom:
                    yOffset = row.height - item.size.height
                default:
                    yOffset = (row.height - item.size.height) * 0.5
                }
                subviews[item.index].place(
                    at: CGPoint(x: x, y: y + yOffset),
                    anchor: .topLeading,
                    proposal: ProposedViewSize(item.size)
                )
                x += item.size.width + horizontalSpacing
            }
            y += row.height + verticalSpacing
        }
    }

    private struct RowItem {
        let index: Int
        let size: CGSize
    }

    private struct Row {
        var items: [RowItem] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func computeRows(maxWidth: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var current = Row()
        let itemProposal = ProposedViewSize(width: maxWidth.isFinite ? maxWidth : nil, height: nil)

        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(itemProposal)
            let candidateWidth = current.items.isEmpty
                ? size.width
                : (current.width + horizontalSpacing + size.width)
            if !current.items.isEmpty && candidateWidth > maxWidth {
                rows.append(current)
                current = Row()
            }
            if !current.items.isEmpty {
                current.width += horizontalSpacing
            }
            current.items.append(RowItem(index: index, size: size))
            current.width += size.width
            current.height = max(current.height, size.height)
        }
        if !current.items.isEmpty {
            rows.append(current)
        }
        return rows
    }
}

// MARK: - 消息动作条

/// 动作条六枚固定指令，顺序保持恒定。
public enum MessageCommand: Hashable, Sendable {
    case speak
    case translate
    case save
    case copy
    case retry
    case delete
}

public struct MessageAction: Identifiable, Hashable, Sendable {
    public let command: MessageCommand
    public let icon: FluentIcon
    public let label: String
    public let enabled: Bool

    public var id: MessageCommand { command }

    public init(
        command: MessageCommand,
        icon: FluentIcon,
        label: String,
        enabled: Bool = true
    ) {
        self.command = command
        self.icon = icon
        self.label = label
        self.enabled = enabled
    }
}

public struct MessageActionsState: Hashable, Sendable {
    public let text: String
    public let saved: Bool
    public let expanded: Bool
    public let translating: Bool
    public let retryable: Bool

    public init(
        text: String = "",
        saved: Bool = false,
        expanded: Bool = false,
        translating: Bool = false,
        retryable: Bool = false
    ) {
        self.text = text
        self.saved = saved
        self.expanded = expanded
        self.translating = translating
        self.retryable = retryable
    }
}

/// 生成六枚常驻动作：顺序恒定，不随状态增删。
public func messageActions(_ state: MessageActionsState) -> [MessageAction] {
    let hasText = !state.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    return [
        MessageAction(command: .speak, icon: FluentIcons.speaker, label: "朗读"),
        MessageAction(
            command: .translate,
            icon: FluentIcons.translate,
            label: state.expanded ? "收起译文" : "翻译",
            enabled: hasText && !state.translating
        ),
        MessageAction(
            command: .save,
            icon: FluentIcons.bookmark,
            label: state.saved ? "取消收藏" : "收进生词本"
        ),
        MessageAction(
            command: .copy,
            icon: FluentIcons.copy,
            label: "复制原文",
            enabled: hasText
        ),
        MessageAction(
            command: .retry,
            icon: FluentIcons.sync,
            label: "重新分析",
            enabled: state.retryable
        ),
        MessageAction(command: .delete, icon: FluentIcons.delete, label: "删除"),
    ]
}

/// 重新分析只落在紧邻该陪练句前一条用户发言上，避免删轮后错评更早回合。
public func retryTargetOf(turns: [Turn], echoTurnId: String) -> String? {
    guard let index = turns.lastIndex(where: { $0.id == echoTurnId }), index > 0 else {
        return nil
    }
    let user = turns[index - 1]
    guard user.speaker == .user else { return nil }
    let needs = user.analysis == .failed || user.analysis == .none
    return needs ? user.id : nil
}

public enum MessageActionsSpec {
    public static let buttonSize: CGFloat = 32
    public static let iconSize: CGFloat = 17
    public static let gap: CGFloat = 6
    public static let bubbleGap: CGFloat = 6
}

/// 陪练气泡下方常驻动作条：六枚 32pt 夜光圆钮 + 最多两枚 `+ chunk` 快捷入库胶囊。
public struct MessageActionBar: View {
    public let actions: [MessageAction]
    public let reading: Bool
    public let saved: Bool
    public let chunks: [String]
    public let onPick: (MessageCommand) -> Void
    public let onQuickSaveChunk: ((String) -> Void)?

    public init(
        actions: [MessageAction],
        reading: Bool = false,
        saved: Bool = false,
        chunks: [String] = [],
        onPick: @escaping (MessageCommand) -> Void,
        onQuickSaveChunk: ((String) -> Void)? = nil
    ) {
        self.actions = actions
        self.reading = reading
        self.saved = saved
        self.chunks = Array(chunks.prefix(2))
        self.onPick = onPick
        self.onQuickSaveChunk = onQuickSaveChunk
    }

    public var body: some View {
        FlowLayout(horizontalSpacing: MessageActionsSpec.gap, verticalSpacing: 6, rowAlignment: .center) {
            ForEach(actions) { action in
                let activeSpeak = action.command == .speak && reading
                let activeSave = action.command == .save && saved
                let highlighted = activeSpeak || activeSave
                let restingFill: Color = highlighted ? Palette.limeTint : .clear
                let tint: Color = {
                    if highlighted { return Palette.lime }
                    if action.command == .delete { return Palette.text4 }
                    return Palette.text3
                }()

                Button {
                    guard action.enabled else { return }
                    onPick(action.command)
                } label: {
                    FluentIconView(action.icon, size: MessageActionsSpec.iconSize, tint: tint)
                        .frame(width: MessageActionsSpec.buttonSize, height: MessageActionsSpec.buttonSize)
                        .contentShape(Circle())
                }
                .buttonStyle(
                    NightPressableStyle(
                        resting: restingFill,
                        cornerRadius: MessageActionsSpec.buttonSize * 0.5,
                        enabled: action.enabled
                    )
                )
                .disabled(!action.enabled)
                .accessibilityLabel(action.label)
            }

            if let onQuickSaveChunk {
                ForEach(chunks, id: \.self) { chunk in
                    NightScoreChip(kind: .chunk, label: chunk) {
                        onQuickSaveChunk(chunk)
                    }
                }
            }
        }
    }
}
