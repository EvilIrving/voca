import SwiftUI

/// F1「我」页面：连续打卡、26×7 练习热力墙、四项真数、托管额度横幅以及设置与全局记忆入口。
public struct ProfileScreen: View {
    public let checkIn: CheckInWeeks
    public let sessions: [SessionRecord]
    public let vocab: [VocabCard]
    public let settings: AppSettings
    public let billing: HostedBillingState
    public let memoryUpdatedAt: Int64
    public let onDismiss: () -> Void
    public let onOpenTopup: () -> Void
    public let onOpenSettings: () -> Void
    public let onOpenMemory: () -> Void
    public let onOpenLogin: () -> Void

    public init(
        checkIn: CheckInWeeks,
        sessions: [SessionRecord],
        vocab: [VocabCard],
        settings: AppSettings,
        billing: HostedBillingState = HostedBillingState(),
        memoryUpdatedAt: Int64 = 0,
        onDismiss: @escaping () -> Void,
        onOpenTopup: @escaping () -> Void,
        onOpenSettings: @escaping () -> Void,
        onOpenMemory: @escaping () -> Void,
        onOpenLogin: @escaping () -> Void
    ) {
        self.checkIn = checkIn
        self.sessions = sessions
        self.vocab = vocab
        self.settings = settings
        self.billing = billing
        self.memoryUpdatedAt = memoryUpdatedAt
        self.onDismiss = onDismiss
        self.onOpenTopup = onOpenTopup
        self.onOpenSettings = onOpenSettings
        self.onOpenMemory = onOpenMemory
        self.onOpenLogin = onOpenLogin
    }

    public var body: some View {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let streak = checkIn.currentStreakDays(now: nowMs)
        let totalHours = checkIn.totalHoursFormatted()
        let totalRounds = sessions.reduce(0) { $0 + $1.rounds }
        let pronScores = sessions.compactMap(\.pronunciationAvg)
        let avgPronunciation = pronScores.isEmpty
            ? "—"
            : "\(Int((Double(pronScores.reduce(0, +)) / Double(pronScores.count)).rounded()))"
        let masteredCount = vocab.filter { $0.mastery == .mastered }.count
        let memoryLabel = formatMemoryTimestamp(updatedAtMs: memoryUpdatedAt, nowMs: nowMs)

        NightAmbientCanvas(topGlowColor: Palette.amber, topGlowAlpha: 0.22) {
            VStack(spacing: 0) {
                NightTopBar(kind: .back, onLeadingClick: onDismiss)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 0) {
                        Spacer().frame(height: 6)

                        HStack(spacing: 10) {
                            FluentIconView(FluentIcons.fire, size: 44, tint: Palette.amber)
                            Text("\(streak)")
                                .vocaStyle(VocaType.nightMetric)
                            Text("天")
                                .font(Font(VocaFonts.inter(size: 18, weight: 700, opsz: 16)))
                                .foregroundStyle(Palette.text3)
                        }

                        Spacer().frame(height: 22)

                        ProfileHeatmap(checkIn: checkIn)

                        Spacer().frame(height: 16)

                        VStack(spacing: 10) {
                            HStack(spacing: 10) {
                                StatTile(value: totalHours, label: "小时", valueColor: Palette.text1)
                                StatTile(value: "\(totalRounds)", label: "回合", valueColor: Palette.text1)
                            }
                            HStack(spacing: 10) {
                                StatTile(value: avgPronunciation, label: "平均发音", valueColor: Palette.pink)
                                StatTile(value: "\(masteredCount)", label: "主动语块", valueColor: Palette.lime)
                            }
                        }

                        Spacer().frame(height: 16)

                        CreditsBanner(
                            signedIn: settings.hosted.signedIn,
                            credits: settings.hosted.credits,
                            estimatedMinutes: settings.hosted.estimatedMinutes,
                            billing: billing,
                            onTopup: onOpenTopup,
                            onLogin: onOpenLogin
                        )

                        Spacer().frame(height: 14)

                        ProfileNavRow(
                            icon: FluentIcons.settings,
                            label: "设置",
                            value: nil,
                            onTap: onOpenSettings
                        )
                        ProfileNavRow(
                            icon: FluentIcons.brain,
                            label: "全局记忆",
                            value: memoryLabel,
                            onTap: onOpenMemory
                        )

                        Spacer().frame(height: 24)
                    }
                    .padding(.horizontal, 24)
                }
            }
        }
    }
}

// MARK: - 26×7 交互式练习热力图

private struct ProfileHeatmap: View {
    let checkIn: CheckInWeeks

    @State private var picked: (col: Int, row: Int)?
    @State private var containerWidth: CGFloat = 342

    var body: some View {
        let cols = CheckInWeeks.columns
        let rows = CheckInWeeks.rows
        let gap: CGFloat = 3
        let cell = max(4, (containerWidth - gap * CGFloat(cols - 1)) / CGFloat(cols))
        let step = cell + gap
        let totalHeight = cell * CGFloat(rows) + gap * CGFloat(rows - 1)

        VStack(alignment: .leading, spacing: 8) {
            Canvas { context, _ in
                for (col, days) in checkIn.weeks.enumerated() {
                    for (row, day) in days.enumerated() {
                        let rect = CGRect(
                            x: CGFloat(col) * step,
                            y: CGFloat(row) * step,
                            width: cell,
                            height: cell
                        )
                        let levelIdx = max(0, min(Palette.heat.count - 1, day.level.rawValue))
                        context.fill(
                            Path(roundedRect: rect, cornerRadius: 2.5),
                            with: .color(Palette.heat[levelIdx])
                        )
                    }
                }

                if let picked {
                    let ring: CGFloat = 1.5
                    let rect = CGRect(
                        x: CGFloat(picked.col) * step - ring * 0.5,
                        y: CGFloat(picked.row) * step - ring * 0.5,
                        width: cell + ring,
                        height: cell + ring
                    )
                    context.stroke(
                        Path(roundedRect: rect, cornerRadius: 3),
                        with: .color(Palette.text1),
                        lineWidth: ring
                    )
                }
            }
            .frame(maxWidth: .infinity)
            .frame(height: totalHeight)
            .contentShape(Rectangle())
            .onGeometryChange(for: CGFloat.self) { proxy in
                proxy.size.width
            } action: { newWidth in
                if newWidth > 0 { containerWidth = newWidth }
            }
            .gesture(
                SpatialTapGesture()
                    .onEnded { value in
                        let col = Int(value.location.x / step)
                        let row = Int(value.location.y / step)
                        guard col >= 0, col < checkIn.weeks.count,
                              row >= 0, row < checkIn.weeks[col].count else { return }
                        Haptics.selection()
                        if let cur = picked, cur.col == col && cur.row == row {
                            picked = nil
                        } else {
                            picked = (col, row)
                        }
                    }
            )

            if let picked,
               picked.col < checkIn.weeks.count,
               picked.row < checkIn.weeks[picked.col].count {
                Text(checkIn.weeks[picked.col][picked.row].readout())
                    .vocaStyle(VocaType.mono.withColor(Palette.text2))
            }
        }
    }
}

private struct StatTile: View {
    let value: String
    let label: String
    let valueColor: Color

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 22, style: .continuous)
        VStack(alignment: .leading, spacing: 2) {
            Text(value)
                .vocaStyle(
                    VocaType.nightMetric.copy(size: 28, lineHeight: 34, tracking: -0.56, color: valueColor)
                )
                .lineLimit(1)
                .truncationMode(.tail)
            Text(label)
                .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text3)
                .lineLimit(1)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(Palette.s1))
    }
}

private struct CreditsBanner: View {
    let signedIn: Bool
    let credits: Int64
    let estimatedMinutes: Int64
    let billing: HostedBillingState
    let onTopup: () -> Void
    let onLogin: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        let activeSub = billing.subscription?.isLive == true ? billing.subscription : nil

        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    if signedIn {
                        Text(formatNightCredits(credits))
                            .vocaStyle(
                                VocaType.nightMetric.copy(size: 26, lineHeight: 32, tracking: -0.52, color: Palette.lime)
                            )
                            .lineLimit(1)
                            .truncationMode(.tail)
                        Text("Credits · ≈ \(estimatedMinutes) 分钟")
                            .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.text3)
                            .lineLimit(1)
                    } else {
                        Text("Voca 账号")
                            .vocaStyle(VocaType.nightHeading.copy(size: 18, color: Palette.text1))
                            .lineLimit(1)
                        Text("未登录")
                            .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.text3)
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                NightButton(
                    label: signedIn ? "订阅" : "登录",
                    kind: .primary,
                    size: .medium,
                    action: signedIn ? onTopup : onLogin
                )
            }

            if signedIn, let activeSub {
                let planName = activeSub.planName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? "连续月卡"
                    : activeSub.planName
                let subLabel: String = {
                    if activeSub.cancelAtPeriodEnd {
                        return "\(planName) · 待取消"
                    }
                    if activeSub.currentPeriodEndSec > 0 {
                        return "\(planName) · \(formatShortMonthDay(activeSub.currentPeriodEndSec)) 续费"
                    }
                    return planName
                }()
                NightPill(
                    label: subLabel,
                    fill: Palette.s2,
                    contentColor: activeSub.cancelAtPeriodEnd ? Palette.amber : Palette.lime,
                    height: 24,
                    horizontalPadding: 10,
                    fontSize: 11,
                    fontWeight: 700,
                    onTap: onTopup
                )
            }
        }
        .padding(.leading, 18)
        .padding(.trailing, 16)
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(Palette.lime.opacity(0.08)))
        .overlay(shape.strokeBorder(Palette.lime.opacity(0.40), lineWidth: 1))
    }
}

private struct ProfileNavRow: View {
    let icon: FluentIcon
    let label: String
    let value: String?
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 12) {
                ZStack {
                    Circle().fill(Palette.s3)
                    FluentIconView(icon, size: 18, tint: Palette.text2)
                }
                .frame(width: 36, height: 36)

                Text(label)
                    .font(Font(VocaFonts.inter(size: 15, weight: 500, opsz: 16)))
                    .foregroundStyle(Palette.text1)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)

                if let value, !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text(value)
                        .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                        .foregroundStyle(Palette.text3)
                        .lineLimit(1)
                }

                FluentIconView(FluentIcons.chevR, size: 18, tint: Palette.text4)
            }
            .padding(.horizontal, 4)
            .frame(maxWidth: .infinity)
            .frame(height: 56)
            .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .buttonStyle(.plain)
    }
}
