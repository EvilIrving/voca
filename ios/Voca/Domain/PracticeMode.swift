import Foundation

/// 六种口语练习模式：自由对练为默认路径，其余五种各自携带运行时教练协议与开场触发语。
public enum PracticeMode: String, CaseIterable, Codable, Hashable, Sendable {
    case free = "free"
    case chunkDrill = "chunk_drill"
    case blindRecall = "blind_recall"
    case diagnostic = "diagnostic"
    case ielts = "ielts"
    case scriptPause = "script_pause"

    public var wire: String { rawValue }

    public var label: String {
        switch self {
        case .free: return "自由对练"
        case .chunkDrill: return "语块特训"
        case .blindRecall: return "盲测复习"
        case .diagnostic: return "诊断提炼"
        case .ielts: return "雅思迁移"
        case .scriptPause: return "台词半句"
        }
    }

    public var meta: String {
        switch self {
        case .free: return "不限时"
        case .chunkDrill: return "15 分钟"
        case .blindRecall: return "3 条"
        case .diagnostic: return "5 分钟"
        case .ielts: return "Part 1–3"
        case .scriptPause: return "贴台词"
        }
    }

    public var durationMinutes: Int? {
        switch self {
        case .chunkDrill: return 15
        case .diagnostic: return 5
        case .free, .blindRecall, .ielts, .scriptPause: return nil
        }
    }

    public static func of(_ wire: String?) -> PracticeMode {
        guard let normalized = wire?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() else {
            return .free
        }
        return PracticeMode(rawValue: normalized) ?? .free
    }
}

/// 为指定模式拼装运行时口语教练指令（不覆盖用户自定义角色提示词与全局记忆）。
public func modePromptBlock(
    mode: PracticeMode,
    targetChunks: [VocabCard] = [],
    scriptText: String = ""
) -> String {
    switch mode {
    case .free:
        return ""
    case .blindRecall:
        return recallPromptBlock(chunks: targetChunks, blindTest: true)
    case .chunkDrill:
        var out = "本场为 15 分钟语块特训，按四阶段推进："
        out += "1）情境听读：先用自然口语讲一段 3 至 4 句的生活小故事，自然嵌入 3 条目标语块；"
        out += "2）语块提炼：逐条带对方拆解这 3 条语块的意思与使用语境，每轮只讲一条并让对方复述确认；"
        out += "3）换境实战：给每个语块换一个新生活场景，让对方用自己的话造句并口头运用；"
        out += "4）收尾盲测：不提示原词，依次抛出 3 个简短场景检验对方能否主动说出。"
        if !targetChunks.isEmpty {
            out += "\n本场目标语块：\n"
            out += formatChunkList(targetChunks)
        } else {
            out += "\n对方暂未指定目标语块，请围绕日常工作或生活自选 3 条高频实用口语语块贯穿四阶段。"
        }
        out += "\n全程纯口语英语交流、每次控制在两三句内、不使用 Markdown。"
        return out
    case .diagnostic:
        return "本场为 5 分钟诊断提炼：前 3 至 4 轮先围绕对方最近的工作、生活或感兴趣的话题轻松自由聊，"
            + "像真人朋友一样自然追问，不要中途打断纠错；"
            + "观察对方表达里最卡壳、最生硬或最依赖中式直译的地方，满 4 至 5 轮或对方收尾时，"
            + "口头提炼最值得立刻掌握的 3 条高频地道语块，结合对方刚才说过的原意给出替换示范，并邀请对方挑一条立刻用出来。"
            + "全程纯口语无 Markdown。"
    case .ielts:
        var out = "本场为雅思口语 Part 1 至 Part 3 语块迁移训练："
        out += "先用 2 轮 Part 1 日常短问热身，再给出一道 Part 2 话题卡请对方连续陈述 1 至 2 分钟，"
        out += "最后切入 2 至 3 轮 Part 3 抽象追问；每个阶段自然创造机会让对方把目标语块迁移到不同语境与抽象层级里。"
        if !targetChunks.isEmpty {
            out += "\n本场优先迁移的目标语块：\n"
            out += formatChunkList(targetChunks)
        }
        out += "\n每次只抛一个问题、保持自然考官追问节奏，每轮简洁回应后再推进，全程纯口语无 Markdown。"
        return out
    case .scriptPause:
        let cleaned = scriptText.trimmingCharacters(in: .whitespacesAndNewlines)
        var out = "本场为台词半句口语补全训练："
        if !cleaned.isEmpty {
            out += "从下方台词或素材中挑选 3 条最可迁移到日常口语的高频语块：\n"
            out += cleaned
            out += "\n"
        } else {
            out += "对方未贴入台词，请先自选一段真实生活对话里的 3 条高频可迁移语块。"
        }
        out += "规则：每次先说出台词或改写情境的前半句，在目标语块之前戛然而止并邀请对方口头补全后半句；"
        out += "等对方说出后再简短反馈，未补出时先给情境提示、再给首词提示、最后给出完整表达让对方跟说一遍，"
        out += "3 条全部练完后再把它们放进新场景做一轮快速回测。全程纯口语无 Markdown。"
        return out
    }
}

/// 模式开场时发给模型的内部触发语（不落入用户气泡）：自由对练与诊断提炼由用户先开口，返回 nil。
public func modeOpeningPrompt(
    mode: PracticeMode,
    targetChunks: [VocabCard] = [],
    scriptText: String = ""
) -> String? {
    switch mode {
    case .free, .diagnostic:
        return nil
    case .blindRecall:
        return BlindTestOpeningPrompt
    case .chunkDrill:
        if !targetChunks.isEmpty {
            return "Please begin Stage 1 of the 15-minute chunk drill now. Tell a short, natural 3-sentence everyday story that weaves in the target chunks, then invite me to respond."
        } else {
            return "Please begin Stage 1 of the 15-minute chunk drill now. Pick 3 useful everyday spoken chunks, tell a short natural 3-sentence story using them, and invite me to respond."
        }
    case .ielts:
        return "Please start our IELTS speaking transfer session with a warm, natural Part 1 opening question."
    case .scriptPause:
        if !scriptText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return "Please start the script-pause drill using the provided script. Pick the first transferable chunk, deliver the spoken lead-in up to right before that chunk, and pause for me to complete it aloud."
        } else {
            return "Please start the script-pause drill with a natural everyday half-sentence lead-in, pausing right before a useful spoken chunk for me to complete aloud."
        }
    }
}

private func formatChunkList(_ chunks: [VocabCard]) -> String {
    chunks.map { card in
        let gloss = card.meaning.trimmingCharacters(in: .whitespacesAndNewlines)
        let regRaw = card.register.trimmingCharacters(in: .whitespacesAndNewlines)
        let reg = regRaw.isEmpty ? "" : "（\(regRaw)）"
        return gloss.isEmpty ? "- \(card.word)\(reg)" : "- \(card.word)\(reg)：\(gloss)"
    }.joined(separator: "\n")
}

/// 盲测卡片的判定结局：未作答、无提示主动说出、经提示说出、未能说出。
public enum BlindOutcome: Hashable, Sendable {
    case pending
    case active
    case hinted
    case missed
}

/// 盲测三阶脚手架提示：语境线索、首词提示、完整语块。
public enum ScaffoldStep: Hashable, Sendable {
    case context
    case firstWord
    case full
}

public struct BlindTestItem: Identifiable, Hashable, Sendable {
    public let card: VocabCard
    public let scenario: String
    public let contextHint: String
    public let revealedStep: ScaffoldStep?
    public let outcome: BlindOutcome

    public var id: String { card.id }

    public init(
        card: VocabCard,
        scenario: String,
        contextHint: String,
        revealedStep: ScaffoldStep? = nil,
        outcome: BlindOutcome = .pending
    ) {
        self.card = card
        self.scenario = scenario
        self.contextHint = contextHint
        self.revealedStep = revealedStep
        self.outcome = outcome
    }
}

public struct BlindTestState: Hashable, Sendable {
    public let items: [BlindTestItem]
    public let currentIndex: Int
    public let loading: Bool
    public let finished: Bool

    public init(
        items: [BlindTestItem] = [],
        currentIndex: Int = 0,
        loading: Bool = false,
        finished: Bool = false
    ) {
        self.items = items
        self.currentIndex = currentIndex
        self.loading = loading
        self.finished = finished
    }
}
