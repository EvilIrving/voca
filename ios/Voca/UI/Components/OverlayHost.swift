import SwiftUI

// MARK: - 模态弹窗协议与控制器

public enum VocaModal: Identifiable {
    case confirm(ConfirmSpec)
    case textEditor(TextEditorSpec)
    case blockingNotice(BlockingNoticeSpec)
    case document(DocumentSpec)
    case feedback(FeedbackSpec)

    public var id: UUID {
        switch self {
        case .confirm(let s): return s.id
        case .textEditor(let s): return s.id
        case .blockingNotice(let s): return s.id
        case .document(let s): return s.id
        case .feedback(let s): return s.id
        }
    }

    public struct ConfirmSpec: Identifiable {
        public let id: UUID
        public let title: String
        public let body: String
        public let confirmLabel: String
        public let cancelLabel: String
        public let destructive: Bool
        public var busy: Bool
        public let onConfirm: () -> Void

        public init(
            id: UUID = UUID(),
            title: String,
            body: String = "",
            confirmLabel: String,
            cancelLabel: String = "取消",
            destructive: Bool = false,
            busy: Bool = false,
            onConfirm: @escaping () -> Void
        ) {
            self.id = id
            self.title = title
            self.body = body
            self.confirmLabel = confirmLabel
            self.cancelLabel = cancelLabel
            self.destructive = destructive
            self.busy = busy
            self.onConfirm = onConfirm
        }
    }

    public struct TextEditorSpec: Identifiable {
        public let id: UUID
        public let title: String
        public let initialText: String
        public let placeholder: String
        public let singleLine: Bool
        public let maxLength: Int
        public let confirmLabel: String
        public let cancelLabel: String
        public let secondaryLabel: String?
        public let onSecondary: (() -> String)?
        public let onConfirm: (String) -> Void

        public init(
            id: UUID = UUID(),
            title: String,
            initialText: String,
            placeholder: String = "",
            singleLine: Bool = false,
            maxLength: Int = Int.max,
            confirmLabel: String = "保存",
            cancelLabel: String = "取消",
            secondaryLabel: String? = nil,
            onSecondary: (() -> String)? = nil,
            onConfirm: @escaping (String) -> Void
        ) {
            self.id = id
            self.title = title
            self.initialText = initialText
            self.placeholder = placeholder
            self.singleLine = singleLine
            self.maxLength = maxLength
            self.confirmLabel = confirmLabel
            self.cancelLabel = cancelLabel
            self.secondaryLabel = secondaryLabel
            self.onSecondary = onSecondary
            self.onConfirm = onConfirm
        }
    }

    public struct BlockingNoticeSpec: Identifiable {
        public let id: UUID
        public let title: String
        public let body: String
        public let actionLabel: String?
        public let onAction: (() -> Void)?

        public init(
            id: UUID = UUID(),
            title: String,
            body: String,
            actionLabel: String? = nil,
            onAction: (() -> Void)? = nil
        ) {
            self.id = id
            self.title = title
            self.body = body
            self.actionLabel = actionLabel
            self.onAction = onAction
        }
    }

    public struct DocumentSpec: Identifiable {
        public let id: UUID
        public let title: String
        public let body: String
        public let confirmLabel: String

        public init(
            id: UUID = UUID(),
            title: String,
            body: String,
            confirmLabel: String = "知道了"
        ) {
            self.id = id
            self.title = title
            self.body = body
            self.confirmLabel = confirmLabel
        }
    }

    public struct FeedbackSpec: Identifiable {
        public let id: UUID
        public var busy: Bool
        public let onSubmit: (_ message: String, _ contact: String, _ includeLog: Bool) -> Void

        public init(
            id: UUID = UUID(),
            busy: Bool = false,
            onSubmit: @escaping (_ message: String, _ contact: String, _ includeLog: Bool) -> Void
        ) {
            self.id = id
            self.busy = busy
            self.onSubmit = onSubmit
        }
    }
}

/// 互斥模态弹窗控制器：同一时刻仅挂载一枚弹窗，强阻断公告不可被普通弹窗抢占。
@MainActor
public final class OverlayController: ObservableObject {
    @Published public private(set) var activeModal: VocaModal?

    public init() {}

    public func show(_ modal: VocaModal) {
        if case .blockingNotice = activeModal {
            if case .blockingNotice = modal {
                activeModal = modal
            }
            return
        }
        activeModal = modal
    }

    public func dismiss() {
        activeModal = nil
    }

    @discardableResult
    public func requestDismiss() -> Bool {
        guard let current = activeModal, Self.isUserDismissible(current) else {
            return false
        }
        activeModal = nil
        return true
    }

    public func updateBusy(_ busy: Bool) {
        switch activeModal {
        case .confirm(var spec):
            guard spec.busy != busy else { return }
            spec.busy = busy
            activeModal = .confirm(spec)
        case .feedback(var spec):
            guard spec.busy != busy else { return }
            spec.busy = busy
            activeModal = .feedback(spec)
        default:
            break
        }
    }

    public static func isUserDismissible(_ modal: VocaModal) -> Bool {
        switch modal {
        case .blockingNotice: return false
        case .confirm(let spec): return !spec.busy
        case .textEditor: return true
        case .document: return true
        case .feedback(let spec): return !spec.busy
        }
    }
}

// MARK: - 顶部轻提示与撤销胶囊宿主

public struct VocaNoticeHost: View {
    public let item: NoticeItem?
    public let onDismiss: (Int64) -> Void
    public let onAction: (Int64) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var carried: NoticeItem?

    public init(
        item: NoticeItem?,
        onDismiss: @escaping (Int64) -> Void,
        onAction: @escaping (Int64) -> Void
    ) {
        self.item = item
        self.onDismiss = onDismiss
        self.onAction = onAction
    }

    public var body: some View {
        let shown = item ?? carried
        let visible = item != nil

        VStack {
            if visible, let notice = shown {
                Group {
                    if notice.hasAction {
                        ActionNoticeCapsule(
                            item: notice,
                            onDismiss: { onDismiss(notice.id) },
                            onAction: { onAction(notice.id) }
                        )
                    } else {
                        PlainNoticeCapsule(
                            item: notice,
                            onDismiss: { onDismiss(notice.id) }
                        )
                    }
                }
                .padding(.top, 10)
                .padding(.horizontal, Spacing.screen)
                .zIndex(1)
                .transition(.move(edge: .top).combined(with: .opacity))
            }
            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .allowsHitTesting(visible)
        .animation(VocaMotion.resolve(VocaMotion.toast, reducedMotion: reduceMotion), value: item?.id)
        .onChange(of: item?.id) { _, _ in
            if let item { carried = item }
        }
        .task(id: item?.id) {
            guard let active = item, active.durationMs > 0 else { return }
            try? await Task.sleep(nanoseconds: UInt64(active.durationMs) * 1_000_000)
            guard !Task.isCancelled else { return }
            onDismiss(active.id)
        }
    }
}

private struct PlainNoticeCapsule: View {
    let item: NoticeItem
    let onDismiss: () -> Void

    var body: some View {
        Button(action: onDismiss) {
            Text(item.message)
                .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text1)
                .lineLimit(2)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
        }
        .buttonStyle(
            NightPressableStyle(
                resting: Palette.s3,
                pressing: Palette.s2,
                cornerRadius: Radius.pill,
                borderColor: Palette.strokeSoft
            )
        )
        .shadow(color: Palette.shade, radius: 8, x: 0, y: 2)
    }
}

private struct ActionNoticeCapsule: View {
    let item: NoticeItem
    let onDismiss: () -> Void
    let onAction: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Text(item.message)
                .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text1)
                .lineLimit(2)
                .onTapGesture(perform: onDismiss)

            Spacer(minLength: 4)

            Button(action: onAction) {
                Text(item.actionLabel ?? "")
                    .font(Font(VocaFonts.inter(size: 13, weight: 700, opsz: 16)))
                    .foregroundStyle(Palette.bg)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
            }
            .buttonStyle(
                NightPressableStyle(
                    resting: Palette.lime,
                    pressing: Palette.lime.opacity(0.85),
                    cornerRadius: Radius.pill
                )
            )
        }
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 8)
        .frame(minWidth: 240, maxWidth: 328)
        .background(Capsule().fill(Palette.s3))
        .overlay(Capsule().strokeBorder(Palette.strokeSoft, lineWidth: 1))
        .shadow(color: Palette.shade, radius: 8, x: 0, y: 2)
    }
}

// MARK: - 模态弹窗宿主

public struct VocaOverlayHost: View {
    @ObservedObject public var controller: OverlayController
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var carried: VocaModal?

    public init(controller: OverlayController) {
        self.controller = controller
    }

    public var body: some View {
        let modal = controller.activeModal
        let shown = modal ?? carried
        let visible = modal != nil

        ZStack {
            if visible, let current = shown {
                let dismissible = OverlayController.isUserDismissible(current)
                Color.black.opacity(0.58)
                    .ignoresSafeArea()
                    .onTapGesture {
                        if dismissible {
                            controller.requestDismiss()
                        }
                    }
                    .zIndex(0)
                    .transition(.opacity)

                modalCard(for: current)
                    .padding(.horizontal, Spacing.screen)
                    .padding(.vertical, 20)
                    .zIndex(1)
                    .transition(
                        .asymmetric(
                            insertion: .scale(scale: VocaMotion.dialogStartScale)
                                .combined(with: .offset(y: VocaMotion.dialogStartLift))
                                .combined(with: .opacity),
                            removal: .scale(scale: VocaMotion.dialogStartScale)
                                .combined(with: .opacity)
                        )
                    )
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .animation(VocaMotion.resolve(VocaMotion.dialog, reducedMotion: reduceMotion), value: modal?.id)
        .onChange(of: modal?.id) { _, _ in
            if let modal { carried = modal }
        }
    }

    @ViewBuilder
    private func modalCard(for modal: VocaModal) -> some View {
        let maxCardWidth: CGFloat = {
            switch modal {
            case .textEditor(let s): return s.singleLine ? 300 : 320
            case .document, .feedback: return 320
            case .confirm, .blockingNotice: return 300
            }
        }()
        let shape = RoundedRectangle(cornerRadius: Radius.sheet, style: .continuous)

        Group {
            switch modal {
            case .confirm(let spec):
                ConfirmModalContent(spec: spec) {
                    controller.requestDismiss()
                }
            case .textEditor(let spec):
                TextEditorModalContent(
                    spec: spec,
                    onCancel: { controller.requestDismiss() },
                    onSubmit: { edited in
                        controller.dismiss()
                        spec.onConfirm(edited)
                    }
                )
            case .blockingNotice(let spec):
                BlockingNoticeModalContent(spec: spec)
            case .document(let spec):
                DocumentModalContent(spec: spec) {
                    controller.requestDismiss()
                }
            case .feedback(let spec):
                FeedbackModalContent(spec: spec) {
                    controller.requestDismiss()
                }
            }
        }
        .frame(maxWidth: maxCardWidth)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(Palette.strokeSoft, lineWidth: 1))
        .clipShape(shape)
        .shadow(color: Palette.shade, radius: 16, x: 0, y: 4)
    }
}

private struct ConfirmModalContent: View {
    let spec: VocaModal.ConfirmSpec
    let onDismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(spec.title)
                .vocaStyle(VocaType.display)
            if !spec.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Spacer().frame(height: 8)
                Text(spec.body)
                    .vocaStyle(VocaType.ui)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer().frame(height: 16)
            HStack(spacing: 8) {
                NightButton(
                    label: spec.cancelLabel,
                    kind: .secondary,
                    size: .medium,
                    enabled: !spec.busy,
                    fullWidth: true,
                    action: onDismiss
                )
                NightButton(
                    label: spec.confirmLabel,
                    kind: spec.destructive ? .danger : .primary,
                    size: .medium,
                    enabled: !spec.busy,
                    busy: spec.busy,
                    fullWidth: true,
                    action: spec.onConfirm
                )
            }
        }
        .padding(Spacing.screen)
    }
}

private struct TextEditorModalContent: View {
    let spec: VocaModal.TextEditorSpec
    let onCancel: () -> Void
    let onSubmit: (String) -> Void

    @State private var text: String

    init(
        spec: VocaModal.TextEditorSpec,
        onCancel: @escaping () -> Void,
        onSubmit: @escaping (String) -> Void
    ) {
        self.spec = spec
        self.onCancel = onCancel
        self.onSubmit = onSubmit
        self._text = State(initialValue: clampModalText(spec.initialText, maxLength: spec.maxLength))
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text(spec.title)
                    .vocaStyle(VocaType.display)
                Spacer().frame(height: 14)

                if spec.singleLine {
                    NightField(
                        text: Binding(
                            get: { text },
                            set: { text = clampModalText($0, maxLength: spec.maxLength) }
                        ),
                        placeholder: spec.placeholder,
                        singleLine: true,
                        submitLabel: .done,
                        onSubmit: { onSubmit(text) }
                    )
                } else {
                    ZStack(alignment: .topLeading) {
                        if text.isEmpty && !spec.placeholder.isEmpty {
                            Text(spec.placeholder)
                                .vocaStyle(VocaType.promptProse.withColor(Palette.text4))
                                .padding(.horizontal, 14)
                                .padding(.vertical, 12)
                                .allowsHitTesting(false)
                        }
                        TextEditor(
                            text: Binding(
                                get: { text },
                                set: { text = clampModalText($0, maxLength: spec.maxLength) }
                            )
                        )
                        .font(VocaType.promptProse.font)
                        .foregroundStyle(Palette.text1)
                        .tint(Palette.lime)
                        .scrollContentBackground(.hidden)
                        .padding(8)
                    }
                    .frame(minHeight: 160, maxHeight: 240)
                    .background(
                        RoundedRectangle(cornerRadius: Radius.control, style: .continuous)
                            .fill(Palette.s2)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.control, style: .continuous)
                            .strokeBorder(Palette.strokeSoft, lineWidth: 1)
                    )
                }

                if let secondaryLabel = spec.secondaryLabel, let onSecondary = spec.onSecondary {
                    Spacer().frame(height: 10)
                    Button {
                        text = clampModalText(onSecondary(), maxLength: spec.maxLength)
                    } label: {
                        Text(secondaryLabel)
                            .vocaStyle(VocaType.uiStrongClay)
                            .padding(.vertical, 6)
                            .padding(.horizontal, 4)
                    }
                    .buttonStyle(.plain)
                }

                Spacer().frame(height: 16)
                HStack(spacing: 8) {
                    NightButton(
                        label: spec.cancelLabel,
                        kind: .secondary,
                        size: .medium,
                        fullWidth: true,
                        action: onCancel
                    )
                    NightButton(
                        label: spec.confirmLabel,
                        kind: .primary,
                        size: .medium,
                        fullWidth: true,
                        action: { onSubmit(text) }
                    )
                }
            }
            .padding(Spacing.screen)
        }
        .frame(maxHeight: 540)
    }
}

private struct BlockingNoticeModalContent: View {
    let spec: VocaModal.BlockingNoticeSpec

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(spec.title)
                .vocaStyle(VocaType.display)
            if !spec.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Spacer().frame(height: 10)
                Text(spec.body)
                    .vocaStyle(VocaType.ui)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let actionLabel = spec.actionLabel, let onAction = spec.onAction {
                Spacer().frame(height: 18)
                NightButton(
                    label: actionLabel,
                    kind: .primary,
                    size: .medium,
                    fullWidth: true,
                    action: onAction
                )
            }
        }
        .padding(Spacing.screen)
    }
}

private struct DocumentModalContent: View {
    let spec: VocaModal.DocumentSpec
    let onDismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(spec.title)
                .vocaStyle(VocaType.display)
            if !spec.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Spacer().frame(height: 12)
                ScrollView {
                    Text(spec.body)
                        .vocaStyle(VocaType.promptProse)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(maxHeight: 380)
            }
            Spacer().frame(height: 16)
            NightButton(
                label: spec.confirmLabel,
                kind: .primary,
                size: .medium,
                fullWidth: true,
                action: onDismiss
            )
        }
        .padding(Spacing.screen)
    }
}

private struct FeedbackModalContent: View {
    let spec: VocaModal.FeedbackSpec
    let onCancel: () -> Void

    @State private var message = ""
    @State private var contact = ""
    @State private var includeLog = true

    private var canSubmit: Bool {
        !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !spec.busy
    }

    private func submit() {
        guard canSubmit else { return }
        spec.onSubmit(
            message.trimmingCharacters(in: .whitespacesAndNewlines),
            contact.trimmingCharacters(in: .whitespacesAndNewlines),
            includeLog
        )
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text("意见反馈")
                    .vocaStyle(VocaType.display)
                Spacer().frame(height: 14)

                NightField(
                    text: $message,
                    placeholder: "描述遇到的问题或建议",
                    singleLine: false,
                    minHeight: 112,
                    autocapitalization: .sentences,
                    enabled: !spec.busy
                )

                Spacer().frame(height: 10)

                NightField(
                    text: $contact,
                    placeholder: "邮箱或联系方式（选填）",
                    singleLine: true,
                    keyboardType: .emailAddress,
                    submitLabel: .done,
                    enabled: !spec.busy,
                    onSubmit: submit
                )

                Spacer().frame(height: 10)

                Button {
                    guard !spec.busy else { return }
                    includeLog.toggle()
                } label: {
                    HStack(spacing: 10) {
                        ZStack {
                            RoundedRectangle(cornerRadius: 5, style: .continuous)
                                .fill(includeLog ? Palette.lime : Color.clear)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 5, style: .continuous)
                                        .strokeBorder(includeLog ? Color.clear : Palette.s3, lineWidth: 1)
                                )
                            if includeLog {
                                FluentIconView(FluentIcons.checkMark, size: 12, tint: Palette.bg)
                            }
                        }
                        .frame(width: 18, height: 18)

                        Text("附带诊断日志")
                            .vocaStyle(VocaType.uiInk)
                        Spacer()
                    }
                    .padding(.horizontal, 4)
                    .padding(.vertical, 10)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(spec.busy)

                Spacer().frame(height: 16)

                HStack(spacing: 8) {
                    NightButton(
                        label: "取消",
                        kind: .secondary,
                        size: .medium,
                        enabled: !spec.busy,
                        fullWidth: true,
                        action: onCancel
                    )
                    NightButton(
                        label: spec.busy ? "提交中…" : "提交",
                        kind: .primary,
                        size: .medium,
                        enabled: canSubmit,
                        busy: spec.busy,
                        fullWidth: true,
                        action: submit
                    )
                }
            }
            .padding(Spacing.screen)
        }
        .frame(maxHeight: 560)
    }
}

private func clampModalText(_ text: String, maxLength: Int) -> String {
    guard maxLength > 0 else { return "" }
    if text.count <= maxLength { return text }
    return String(text.prefix(maxLength))
}
