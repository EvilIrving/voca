import Foundation

public struct AsrSpec: Hashable, Sendable {
    public let vendor: AsrVendor
    public let label: String
    public let supportsOpus: Bool
    public let maxAudioSec: Int
    public let requiredFields: [String]

    public init(
        vendor: AsrVendor,
        label: String,
        supportsOpus: Bool,
        maxAudioSec: Int,
        requiredFields: [String]
    ) {
        self.vendor = vendor
        self.label = label
        self.supportsOpus = supportsOpus
        self.maxAudioSec = maxAudioSec
        self.requiredFields = requiredFields
    }
}

public struct TtsSpec: Hashable, Sendable {
    public let vendor: TtsVendor
    public let label: String
    public let streaming: Bool
    public let sampleRateHz: Int
    public let requiredFields: [String]

    public init(
        vendor: TtsVendor,
        label: String,
        streaming: Bool,
        sampleRateHz: Int,
        requiredFields: [String]
    ) {
        self.vendor = vendor
        self.label = label
        self.streaming = streaming
        self.sampleRateHz = sampleRateHz
        self.requiredFields = requiredFields
    }
}

public struct AssessorSpec: Hashable, Sendable {
    public let provider: AssessorProvider
    public let label: String
    public let requiresReferenceText: Bool
    public let maxAudioSec: Int
    public let supportsIpa: Bool
    public let requiredFields: [String]

    public init(
        provider: AssessorProvider,
        label: String,
        requiresReferenceText: Bool,
        maxAudioSec: Int,
        supportsIpa: Bool,
        requiredFields: [String]
    ) {
        self.provider = provider
        self.label = label
        self.requiresReferenceText = requiresReferenceText
        self.maxAudioSec = maxAudioSec
        self.supportsIpa = supportsIpa
        self.requiredFields = requiredFields
    }
}

public struct TextSpec: Hashable, Sendable {
    public let id: String
    public let label: String
    public let supportsJsonMode: Bool
    public let custom: Bool
    public let requiredFields: [String]

    public init(
        id: String,
        label: String,
        supportsJsonMode: Bool,
        custom: Bool,
        requiredFields: [String]
    ) {
        self.id = id
        self.label = label
        self.supportsJsonMode = supportsJsonMode
        self.custom = custom
        self.requiredFields = requiredFields
    }
}

/// 四组供应商的统一能力注册表：集中描述协议能力、音频上限与必填凭据字段。
public enum ProviderRegistry {
    public static let singleTurnMaxAudioSec = 300
    public static let downlinkSampleRateHz = 24_000

    public static let allText: [TextSpec] = [
        TextSpec(id: "deepseek", label: "DeepSeek", supportsJsonMode: true, custom: false, requiredFields: ["apiKey"]),
        TextSpec(id: "qwen", label: "千问", supportsJsonMode: true, custom: false, requiredFields: ["apiKey"]),
        TextSpec(id: "gemini", label: "Gemini", supportsJsonMode: true, custom: false, requiredFields: ["apiKey"]),
        TextSpec(id: "openai", label: "OpenAI", supportsJsonMode: true, custom: false, requiredFields: ["apiKey"]),
        TextSpec(id: "kimi", label: "Kimi", supportsJsonMode: true, custom: false, requiredFields: ["apiKey"]),
        TextSpec(id: "glm", label: "GLM", supportsJsonMode: true, custom: false, requiredFields: ["apiKey"]),
        TextSpec(id: "custom", label: "自定义端点", supportsJsonMode: true, custom: true, requiredFields: ["apiKey", "endpoint"]),
    ]

    private static let textById: [String: TextSpec] = Dictionary(uniqueKeysWithValues: allText.map { ($0.id, $0) })

    public static let allAsr: [AsrSpec] = AsrVendor.allCases.map(asr)
    public static let allTts: [TtsSpec] = TtsVendor.allCases.map(tts)
    public static let allAssessor: [AssessorSpec] = AssessorProvider.allCases.map(assessor)

    public static func asr(_ vendor: AsrVendor) -> AsrSpec {
        let supportsOpus: Bool
        switch vendor {
        case .qwen, .doubao, .gemini:
            supportsOpus = true
        case .tencent, .openAi:
            supportsOpus = false
        }
        return AsrSpec(
            vendor: vendor,
            label: vendor.label,
            supportsOpus: supportsOpus,
            maxAudioSec: singleTurnMaxAudioSec,
            requiredFields: vendor.fields.map(\.key)
        )
    }

    public static func tts(_ vendor: TtsVendor) -> TtsSpec {
        let streaming: Bool
        switch vendor {
        case .qwen, .doubao, .tencent, .openAi:
            streaming = true
        case .gemini, .azure:
            streaming = false
        }
        return TtsSpec(
            vendor: vendor,
            label: vendor.label,
            streaming: streaming,
            sampleRateHz: downlinkSampleRateHz,
            requiredFields: vendor.fields.map(\.key)
        )
    }

    public static func assessor(_ provider: AssessorProvider) -> AssessorSpec {
        switch provider {
        case .none:
            return AssessorSpec(
                provider: provider,
                label: provider.label,
                requiresReferenceText: false,
                maxAudioSec: 0,
                supportsIpa: false,
                requiredFields: []
            )
        case .azure:
            return AssessorSpec(
                provider: provider,
                label: provider.label,
                requiresReferenceText: false,
                maxAudioSec: 30,
                supportsIpa: true,
                requiredFields: provider.fields.map(\.key)
            )
        case .tencent:
            return AssessorSpec(
                provider: provider,
                label: provider.label,
                requiresReferenceText: false,
                maxAudioSec: 60,
                supportsIpa: true,
                requiredFields: provider.fields.map(\.key)
            )
        case .xfyun:
            return AssessorSpec(
                provider: provider,
                label: provider.label,
                requiresReferenceText: true,
                maxAudioSec: singleTurnMaxAudioSec,
                supportsIpa: false,
                requiredFields: provider.fields.map(\.key)
            )
        }
    }

    public static func text(_ id: String) -> TextSpec? {
        textById[id]
    }
}

/// 语音合成静态音色目录：按合成供应商分档，全部选用经接口核实可用的音色。
public enum TtsVoiceCatalog {
    public static func voices(_ vendor: TtsVendor) -> [VoiceOption] {
        switch vendor {
        case .qwen: return qwenVoices
        case .doubao: return doubaoVoices
        case .tencent: return tencentVoices
        case .gemini: return geminiVoices
        case .openAi: return openAiVoices
        case .azure: return azureVoices
        }
    }

    public static func defaultId(_ vendor: TtsVendor) -> String {
        let list = voices(vendor)
        return list.first(where: \.isDefault)?.id ?? list[0].id
    }

    public static func isKnown(_ vendor: TtsVendor, _ id: String) -> Bool {
        voices(vendor).contains { $0.id == id }
    }

    public static func resolve(_ vendor: TtsVendor, _ id: String?) -> String {
        let raw = id?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return isKnown(vendor, raw) ? raw : defaultId(vendor)
    }

    public static func displayName(_ vendor: TtsVendor, _ id: String) -> String {
        voices(vendor).first { $0.id == id }?.name ?? id
    }

    private static let qwenGroup = "Qwen-Audio 3.1"
    private static let qwenVoices: [VoiceOption] = [
        VoiceOption(id: "longanhuan_v3.1", style: "女声 · 中英双语，明亮自然", name: "龙安环", isDefault: true, group: qwenGroup),
        VoiceOption(id: "longanlingxin_v3.1", style: "女声 · 中英双语，温和亲切", name: "龙安灵心", group: qwenGroup),
        VoiceOption(id: "xunanchuan_v3.1", style: "男声 · 中英双语，沉稳自然", name: "许南川", group: qwenGroup),
        VoiceOption(id: "longanyang_v3.1", style: "男声 · 中英双语，阳光清爽", name: "龙安洋", group: qwenGroup),
    ]

    private static let doubaoGroup = "Seed-TTS 3.0"
    private static let doubaoVoices: [VoiceOption] = [
        VoiceOption(id: "multi_female_lisa_v3_uranus_bigtts", style: "美式女声 · 陪聊口语，自然地道", name: "Lisa", isDefault: true, group: doubaoGroup),
        VoiceOption(id: "multi_male_tim_v3_uranus_bigtts", style: "美式男声 · 陪聊口语，自然地道", name: "Tim", group: doubaoGroup),
        VoiceOption(id: "multi_female_stokie_v3_uranus_bigtts", style: "英式女声 · 陪聊口语，清晰纯正", name: "Stokie", group: doubaoGroup),
        VoiceOption(id: "multi_female_xiaohe_taiwan_v3_uranus_bigtts", style: "女声 · 中英双语，温柔陪伴", name: "小何", group: doubaoGroup),
        VoiceOption(id: "multi_male_m191_v3_uranus_bigtts", style: "男声 · 中英双语，沉稳清晰", name: "云舟", group: doubaoGroup),
    ]

    private static let tencentGroup = "超自然大模型 2.0"
    private static let tencentVoices: [VoiceOption] = [
        VoiceOption(id: "402000", style: "聊天女声 · 中英双语，自然口语", name: "云晓芙", isDefault: true, group: tencentGroup),
        VoiceOption(id: "402001", style: "温柔女声 · 中英双语，甜美陪伴", name: "云小团", group: tencentGroup),
        VoiceOption(id: "402002", style: "磁性男声 · 中英双语，沉稳交流", name: "云大围", group: tencentGroup),
    ]

    private static let geminiGroup = "预置音色"
    private static let geminiVoices: [VoiceOption] = [
        VoiceOption(id: "Aoede", style: "轻快", isDefault: true, group: geminiGroup),
        VoiceOption(id: "Zephyr", style: "明亮", group: geminiGroup),
        VoiceOption(id: "Puck", style: "活泼", group: geminiGroup),
        VoiceOption(id: "Charon", style: "稳重", group: geminiGroup),
        VoiceOption(id: "Kore", style: "坚定", group: geminiGroup),
        VoiceOption(id: "Fenrir", style: "激昂", group: geminiGroup),
        VoiceOption(id: "Leda", style: "年轻", group: geminiGroup),
        VoiceOption(id: "Orus", style: "坚定", group: geminiGroup),
        VoiceOption(id: "Callirrhoe", style: "随和", group: geminiGroup),
        VoiceOption(id: "Autonoe", style: "明亮", group: geminiGroup),
        VoiceOption(id: "Enceladus", style: "气声", group: geminiGroup),
        VoiceOption(id: "Iapetus", style: "清晰", group: geminiGroup),
        VoiceOption(id: "Umbriel", style: "随和", group: geminiGroup),
        VoiceOption(id: "Algieba", style: "顺滑", group: geminiGroup),
        VoiceOption(id: "Despina", style: "顺滑", group: geminiGroup),
        VoiceOption(id: "Erinome", style: "清晰", group: geminiGroup),
        VoiceOption(id: "Algenib", style: "沙哑", group: geminiGroup),
        VoiceOption(id: "Rasalgethi", style: "信息型", group: geminiGroup),
        VoiceOption(id: "Laomedeia", style: "活泼", group: geminiGroup),
        VoiceOption(id: "Achernar", style: "柔和", group: geminiGroup),
        VoiceOption(id: "Alnilam", style: "坚定", group: geminiGroup),
        VoiceOption(id: "Schedar", style: "平稳", group: geminiGroup),
        VoiceOption(id: "Gacrux", style: "成熟", group: geminiGroup),
        VoiceOption(id: "Pulcherrima", style: "外向", group: geminiGroup),
        VoiceOption(id: "Achird", style: "友好", group: geminiGroup),
        VoiceOption(id: "Zubenelgenubi", style: "随性", group: geminiGroup),
        VoiceOption(id: "Vindemiatrix", style: "温柔", group: geminiGroup),
        VoiceOption(id: "Sadachbia", style: "生动", group: geminiGroup),
        VoiceOption(id: "Sadaltager", style: "博学", group: geminiGroup),
        VoiceOption(id: "Sulafat", style: "温暖", group: geminiGroup),
    ]

    private static let openAiGroup = "内置音色"
    private static let openAiVoices: [VoiceOption] = [
        VoiceOption(id: "alloy", style: "中性", isDefault: true, group: openAiGroup),
        VoiceOption(id: "ash", style: "沉稳", group: openAiGroup),
        VoiceOption(id: "ballad", style: "叙事", group: openAiGroup),
        VoiceOption(id: "coral", style: "明亮", group: openAiGroup),
        VoiceOption(id: "echo", style: "低沉", group: openAiGroup),
        VoiceOption(id: "sage", style: "温和", group: openAiGroup),
        VoiceOption(id: "shimmer", style: "轻软", group: openAiGroup),
        VoiceOption(id: "verse", style: "亲切", group: openAiGroup),
        VoiceOption(id: "marin", style: "自然", group: openAiGroup),
        VoiceOption(id: "cedar", style: "厚实", group: openAiGroup),
    ]

    private static let azureGroup = "DragonHD 高清神经音色"
    private static let azureVoices: [VoiceOption] = [
        VoiceOption(id: "en-US-Ava:DragonHDLatestNeural", style: "美式女声 · 大模型高清，自然情感", name: "Ava", isDefault: true, group: azureGroup),
        VoiceOption(id: "en-US-Andrew:DragonHDLatestNeural", style: "美式男声 · 大模型高清，温暖自然", name: "Andrew", group: azureGroup),
        VoiceOption(id: "en-US-Emma:DragonHDLatestNeural", style: "美式女声 · 大模型高清，明快清晰", name: "Emma", group: azureGroup),
        VoiceOption(id: "en-US-Brian:DragonHDLatestNeural", style: "美式男声 · 大模型高清，沉稳亲切", name: "Brian", group: azureGroup),
    ]
}
