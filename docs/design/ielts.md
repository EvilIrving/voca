# 雅思口语陪练

雅思模式是 Voca 面向雅思考生的口语陪练，目标是在考前两三个月里每天开口、摆脱背稿、把真实经历沉淀成可迁移的语块，并用对齐官方四项标准的诊断驱动下一次练习。它不是模考产品：英国文化教育协会的 SpeakUp 已经覆盖考场流程还原、四项评分与十四项子维度报告，Voca 把它当作对标与借鉴对象，在日常高频训练、个人语料、跨题迁移、Part 3 追问与低单次成本上做出差异。本文件同时是需求与开发文档，界面以 Figma 设计稿为准，架构以本文为准。

## 考生与问题

中国大陆学术类考生 2025–2026 年度总分均分 5.9，阅读 6.2、听力 5.9、写作 5.8、口语 5.5，口语是中日韩越四国共同的最低单项，各学段口语均分停在 5.2 至 5.7。校招岗位里要求 6.5 的占比最高，达到 45%。83% 的考生在备考中用过 AI 工具，最集中的抱怨是批改不准、容易依赖、建议答案高度模板化。大陆自 2026 年 9 月 1 日起全面机考，单科重考须在 60 天内完成，定价 1400 元，弱项单科集中训练的需求随之上升。

口语题库每年 1 月、5 月、9 月换季，单季换题 30% 至 40%，2026 年 9 至 12 月一季约 118 题。Part 2 命题在 2026 年明显转向：视角偏离常规（无趣的地点、喜欢拜访却不愿居住的房子），限定条件更细（通过自学掌握新技能的朋友），并引入商业、法律、广告、河流湖泊等公共议题；新一季偏向小时候讨厌的果蔬、失物招领、街头市场这类具体生活细节。这些变化共同压缩了通用模板的可用空间。

评分四项各占 25%。6 分到 7 分的分水岭在自然度：流利度看停顿源自构思还是找词，词汇看搭配与改述，语法看句式多样且错误不妨碍交流，发音看意群、重音与语调能否清晰传递语义，而不是消除口音。考官对背诵痕迹越来越敏感，Part 3 的临场追问正是筛掉背稿的环节。

## 产品形态

雅思模式挂在新建会话面板的「雅思口语」入口下，分专项陪练与整场串练两条轨道，两条轨道共用题库、语料库、评测与记忆。

专项陪练是每天的主场。它保留 Voca 的手动回合、构思停顿与中英混说：考生用自己的经历回答，卡住就直接说中文，教练顺着细节追问而不纠错打断。每段讲完自己经历的回答在复盘时被提炼成个人故事，归入人物、地点、物品、事件四类，并配 1 至 3 个对准目标分数的语块。专项陪练可以单独练某个 Part，也可以从语料库进入跨题迁移。

整场串练严格还原考场节奏：Part 1 四到五分钟快问快答，Part 2 一分钟草稿准备加两分钟连续独白，Part 3 四到五分钟深度讨论。这条轨道关闭中英混说提示，Part 2 独白到两分钟由客户端收口，这是考场规则，不属于抢话。

Part 3 追问是两条轨道共有的核心机制。考生回答笼统、出现模板化句式、缺少例子或逻辑断层时，考官当场针对细节反问，同一道题最多追问两次。

每次练习结束给出四项反馈：总分区间（例如 6.0–6.5，不冒充官方确定分）、四项分条、拖分最重的一处，以及七分改写。流利连贯页把整段录音画成时间轴，构思停顿与找词卡顿用两种颜色区分，可以逐个点开停顿位置回放。七分改写在原有地道与高级两档之外增加书面一档，Part 3 的公共议题和写作 Task 2 高度重合，书面档直接成为大作文素材。

跨题迁移是语料库的复习形态。一个故事练熟后的若干天，系统故意抛出一道看似无关的新题，引导考生用同一个故事的语块回答。迁移成功的判据是本场回答主动用出该故事至少两个语块。

进度页展示区间趋势、四项分条、当前聚焦项与考试日期倒计时。目标分与考试日期在入口面板设定，进入记忆，影响改写档位与出题节奏。

### 设计稿

设计稿位于 Figma 文件 `6br1NEidzHTn39lmijberV` 的 `22 · 夜光 · 界面` 页，G 排「雅思陪练」与 H 排「复盘与语料」共 12 张，全部由 `21 · 夜光 · 组件` 的实例拼装。实现界面前通过 `figma` MCP 读取对应节点，数字与颜色以设计稿为准。

| 画板 | 节点 | 内容 |
| --- | --- | --- |
| G1 雅思入口 | `515:1461` | 雅思口语入口、专项陪练与整场串练分段、四类母题、目标分与考试倒计时、开始 |
| G2 Part 1 问答 | `517:1496` | 考场进度条与快问快答 |
| G3 Part 2 草稿 | `517:1553` | 题卡、一分钟倒计时、关键词草稿 |
| G4 Part 2 独白 | `519:1543` | 录音表、零到两分钟进度 |
| G5 Part 3 追问 | `519:1652` | 追问标记 |
| G6 四项反馈 | `520:1643` | 区间、四项分条、重复词、看七分改写 |
| H1 流利连贯 | `521:1660` | 语速、停顿数、最长停顿、双色停顿时间轴、逐个回放 |
| H2 七分改写 | `521:1795` | 地道、高级、书面三档，语块与替换词，朗读与跟读 |
| H3 语料库 | `524:1693` | 母题筛选、待迁移提示、故事卡 |
| H4 语料详情 | `524:1792` | 中英混说原话（中文高亮）、语块卡、已迁移题目 |
| H5 跨题迁移 | `524:1850` | 新题与故事语块对照 |
| H6 进度 | `524:1898` | 区间趋势、四项分条、聚焦项、考试日期 |

界面文字只有身份与状态、说话内容、控件动作词、评测真实数据四类。操作方式靠布局、颜色、计时器与进度条传达，不写解释性副标题。

## 与 SpeakUp 的分工

| 能力 | SpeakUp | Voca 雅思模式 |
| --- | --- | --- |
| 场景 | 网页端阶段测评与考前验收 | 移动端每天练习 |
| 单次成本 | 六次包 149.9 元，约 25 元一次 | 自带密钥直连，或托管 Credits 计量 |
| 流程 | Part 1–3 逐题录音评分 | 两条轨道，专项陪练允许中英混说与构思停顿 |
| 追问 | 固定题卡 | 针对笼统、模板、缺例、断层当场追问 |
| 评分 | 四项、十四项子维度，官方标注数据训练 | 四项区间，停顿时间轴，拖分一处，三档改写 |
| 语料 | 无个人语料 | 真实经历提炼成故事与语块，按照四类母题归档 |
| 复习 | 单次报告 | 跨题迁移与生词复习调度，弱项进入记忆驱动出题 |
| 口音与语速 | 多国考官口音、语速调节 | 合成音色按照程序设定英音、澳音、印度音 |

SpeakUp 的考场还原、子维度拆解与口音切换是 Voca 持续追平的方向。官方诊断开放 B2B 接入后，以诊断适配器的形式接入，结果回流语料与记忆，同时作为区间估计的校准源。

## 架构

Voca 底层已经是一个专用的口语 agent：它有自己的回合循环（手动收音、整段识别、流式回复、边出字边合成），有多供应商模型层（OpenAI 兼容、Responses、Gemini 原生三种协议），有长期记忆（每日记忆与生词库），有异步评测与结构化分析。雅思模式让这个 agent 承载第一个完整的训练程序，所以架构按照 agent 运行时来组织，借鉴 coding agent 已经验证过的几条做法。

从 Codex 借鉴：harness 掌握循环，模型只提出内容；会话以追加写入的事件日志为准，进程被杀后可以按照日志恢复；结构化输出先解析校验，失败走修复与降级。从 pi 借鉴：极小的内核与系统提示，供应商层按照协议归一而不是按照厂商写分支，会话是一棵树，重答是从某个节点分出的新枝，扩展能力以数据和独立模块的形式加入，内核不改。从 Grok Build 借鉴：组合根集中装配，可变状态由单一拥有者持有，工具按照状态晚绑定（当前阶段决定模型能触发哪些动作），并提供无界面的回放入口，同一份运行时既服务界面也服务评测流水线。

### 形状取舍

第一种形状是在现有 `PracticeMode.Ielts` 上扩分支：`ChatViewModel` 里按照模式判断计时、题号与评测，提示词里写阶段规则，靠模型自觉推进 Part。这条路改动少，但流程状态散在视图模型、提示词与模型输出三处，Part 何时结束由模型决定，出错无法复现，第二个考试程序进来只能复制一套分支。

第二种形状把训练程序抽成数据加一枚纯函数状态图。`ProgramSpec` 描述阶段、计时、题量、可用动作、提示模板与评测器组合，`ProgramFlow` 是会话级状态图，由客户端独占推进；现有 `TurnFlow` 继续管单个回合，不感知雅思。模型只负责生成提问、追问与回复文字，以及在回复流开头附带一个受约束的控制标记。评测、语料、调度各自是独立模块，通过类型化的事件与效果连接。

采用第二种形状。每一份状态只有一个拥有者（回合状态归 `TurnFlow`，阶段与计时归 `ProgramFlow`，故事与迁移归语料仓库），每件事只有一种做法（Part 推进只由状态图决定），调用方知道得最少（界面只投影状态，不判断模式）。现有六种练习模式随之迁移为六份 `ProgramSpec`，迁移完成后删掉 `PracticeMode` 里按照模式拼提示词的分支，会话表 `mode` 列的取值原样作为 `programId` 保留。

```mermaid
flowchart TD
  UI["界面投影：ChatScreen、雅思页、语料页"] --> VM["ChatViewModel：组合根与效果执行"]
  VM --> PF["ProgramFlow：会话级状态图"]
  VM --> TF["TurnFlow：回合状态机"]
  PF --> CA["ContextAssembler：上下文装配"]
  CA --> LLM["对话模型：三种协议"]
  TF --> ASR["语音识别"]
  TF --> TTS["语音合成"]
  VM --> EV["评测管线"]
  EV --> AS["发音评测"]
  EV --> TA["文本分析"]
  EV --> PA["停顿分析：本地"]
  EV --> LM["学习者模型：故事、迁移、分数、记忆"]
  LM --> CA
  TB["题库：随包加远端换季"] --> PF
  LOG["事件日志：追加写入"] --- PF
```

### 回合内核

`TurnFlow` 维持现状：`Idle → Recording → Transcribing → Responding`，网络回调与主线程以会话标识互斥，效果由视图模型执行。雅思模式对它只增加两件事：`Responding` 阶段的流式回复先经过控制标记解析器，解析器剥掉标记后才把文字交给分句合成；`Persist` 写入的回合带上 `programTurn` 元数据（Part、题号、是否追问、所属题目）。

### 训练程序

```kotlin
@JvmInline value class ProgramId(val wire: String)

data class ProgramSpec(
    val id: ProgramId,
    val version: Int,
    val tracks: List<Track>,
    val evaluators: Set<EvaluatorId>,
    val voiceLocale: String,
)

data class Track(
    val id: TrackId,
    val phases: List<PhaseSpec>,
    val mixedLanguage: Boolean,
)

sealed interface PhaseSpec {
    val part: IeltsPart
    data class QuickAnswers(
        override val part: IeltsPart,
        val frames: IntRange,
        val questionsPerFrame: IntRange,
        val budgetMs: Long,
    ) : PhaseSpec
    data class CueCard(
        override val part: IeltsPart,
        val prepMs: Long,
        val talkCapMs: Long?,
    ) : PhaseSpec
    data class Discussion(
        override val part: IeltsPart,
        val questions: IntRange,
        val maxProbesPerQuestion: Int,
        val budgetMs: Long,
    ) : PhaseSpec
}

enum class IeltsPart { One, Two, Three }
enum class StoryCategory { Person, Place, Object, Event }
```

雅思程序的两条轨道取值如下。整场串练：Part 1 两到三个话题框、每框三到四问、预算五分钟、满四分半后答完当前题即收口；Part 2 准备六十秒、独白上限一百二十秒；Part 3 四到六问、每题最多追问两次、预算五分钟。专项陪练：阶段可单选，不设预算与独白上限，开启中英混说。

程序定义与提示模板放在 `shared/programs/ielts.json`，Android 经 Gradle 资源目录、iOS 经 `project.yml` 资源引入同一份文件，双端不各写一套。出厂基础人设仍在 `SeedContent`，程序模板与之分层叠加；实现时同步更新 `AGENTS.md` 里出厂文字所在位置的约定与 `prompts/` 副本。

### 会话状态图

```mermaid
stateDiagram-v2
  [*] --> Setup
  Setup --> Part1: 开始
  Part1 --> Part1: 答完一题且未满预算
  Part1 --> Part2Prep: 满预算后答完当前题
  Part2Prep --> Part2Talk: 六十秒到或提前开讲
  Part2Talk --> Part2Followup: 收音结束或两分钟到
  Part2Followup --> Part3: 答完收尾问题
  Part3 --> Probe: 回答被判笼统、模板、缺例或断层
  Probe --> Part3: 追问答完
  Part3 --> Part3: 答完一题且未满预算
  Part3 --> Review: 满预算后答完当前题
  Review --> [*]
```

专项陪练从 `Setup` 直接进入所选阶段，阶段结束进入 `Review`。

```kotlin
data class ProgramState(
    val sessionId: String,
    val spec: ProgramSpec,
    val track: TrackId,
    val phase: Phase,
    val phaseStartedAt: Long,
    val asked: List<AskedQuestion>,
    val probesOnCurrent: Int,
    val transferTarget: TransferId?,
)

sealed interface Phase {
    data object Setup : Phase
    data class Answering(val part: IeltsPart, val questionId: String) : Phase
    data class Preparing(val cardId: String, val endsAt: Long) : Phase
    data class Talking(val cardId: String, val capAt: Long?) : Phase
    data class Probing(val questionId: String, val reason: ProbeReason) : Phase
    data object Review : Phase
}

enum class ProbeReason { Vague, Templated, NoExample, LogicGap }

sealed interface ProgramEvent {
    data class Start(val track: TrackId, val at: Long) : ProgramEvent
    data class TurnCommitted(val turnId: String, val at: Long) : ProgramEvent
    data class ExaminerSignal(val turnId: String, val signal: Signal) : ProgramEvent
    data class Tick(val at: Long) : ProgramEvent
    data object SkipPrep : ProgramEvent
    data object Finish : ProgramEvent
}

sealed interface ProgramEffect {
    data class AskNext(val part: IeltsPart, val questionId: String) : ProgramEffect
    data class AskProbe(val questionId: String, val reason: ProbeReason) : ProgramEffect
    data class CloseCapture(val reason: CloseReason) : ProgramEffect
    data class AppendLog(val entry: LogEntry) : ProgramEffect
    data class EvaluateSession(val sessionId: String) : ProgramEffect
}

object ProgramFlow {
    fun reduce(state: ProgramState, event: ProgramEvent): Pair<ProgramState, List<ProgramEffect>>
}
```

状态图必须守住几条不变式：同一时刻只有一个阶段；`Probing` 只能从 Part 3 进入，同一题追问次数不超过 `maxProbesPerQuestion`；`Talking` 期间对话模型不被调用；`CloseCapture` 只在整场串练的独白上限触发；`Review` 之后不再接受回合事件。这些不变式写成 `ProgramFlowTest` 的性质测试，以随机事件序列驱动 `reduce` 并断言。计时由视图模型的单一时钟协程发 `Tick`，`reduce` 只比较传入的时间戳，测试不依赖真实时钟。

### 考官信号

追问判定不额外发一次请求。Part 3 回合的对话请求要求模型在回复首行输出一个控制标记，例如 `⟦probe:vague⟧` 或 `⟦advance⟧`，客户端的流解析器在首行收齐后剥离标记、发出 `ExaminerSignal`，余下文字照常进入分句合成，因此首字延迟不变。标记缺失或无法解析按照 `advance` 处理；状态图拒绝超出追问上限的 `probe`，并改发下一题。这是晚绑定工具的最小形态：当前阶段决定模型允许输出哪些标记，Part 1 只允许 `advance`，Part 2 独白期间不调用模型，Part 3 允许四种追问与 `advance`。

```kotlin
sealed interface Signal {
    data object Advance : Signal
    data class Probe(val reason: ProbeReason) : Signal
}

fun parseSignal(firstLine: String, allowed: Set<SignalKind>): Signal
```

题号、阶段与计时永远由客户端持有，模型不能结束 Part，也不能跳题。模型生成的提问文字只在客户端选定的题目范围内改写语气与衔接。

### 上下文装配

提示词与记忆都是带层级、带优先级、按需选取的结构化内容，由纯函数 `ContextAssembler` 统一拼装。系统提示固定分五层，越靠前越稳定、优先级越高：

| 层 | 来源 | 内容 | 变化频率 |
| --- | --- | --- | --- |
| 运行约束 | 代码常量，用户不可改 | 回复可直接朗读、只输出当前阶段允许的控制标记、不复述记忆 | 随版本 |
| 人设 | `SeedContent` 默认，或用户自定义覆盖 | 口语教练基础行为 | 随版本或用户修改 |
| 程序 | `ProgramSpec` 当前阶段模板 | 本阶段考官行为、题目与题卡 | 随阶段 |
| 画像 | 语义记忆记录渲染 | 身份经历、水平、弱项、目标、偏好 | 随每日整理 |
| 工作集 | 上下文提供者本轮提交 | 到期语块、迁移故事、当前弱项证据、检索命中的故事 | 每轮 |

对话历史接在系统提示之后，已结束的 Part 压成一段英文要点，保留考生用过的故事与语块；原回合仍在库里，复盘与评测读原回合。前三层几乎不变，构成稳定前缀，OpenAI 与 Gemini 的提示缓存依前缀命中，首字延迟与费用随之下降，所以动态内容一律排在后面。层间冲突时以运行约束为准，其次是程序、人设、画像。画像与工作集以「你记得的事」的叙述口吻交给模型，不写成指令。

记忆分四类，各有存储与生命周期。工作记忆是本场回合，只活在会话内，超预算时压缩。情节记忆是故事与会话摘要，存在 `story` 与 `session_digest` 表，平时不载入，只在被选中时引入。语义记忆是长期事实与判断，存在 `memory_record` 表。程序性记忆是语块掌握度与迁移排期，存在生词库与 `transfer` 表。

```kotlin
enum class MemoryKind { Identity, Level, Weakness, Goal, Preference }
enum class MemoryTier { Pinned, Core, Active, Archive }

data class MemoryRecord(
    val id: String,
    val kind: MemoryKind,
    val tier: MemoryTier,
    val text: String,
    val sourceTurnIds: List<String>,
    val confidence: Float,
    val updatedAt: Long,
    val observedAt: Long,
)

sealed interface MemoryOp {
    data class Add(val kind: MemoryKind, val text: String, val evidence: List<String>) : MemoryOp
    data class Revise(val id: String, val text: String, val evidence: List<String>) : MemoryOp
    data class Retire(val id: String, val evidence: List<String>) : MemoryOp
}

fun admit(records: List<MemoryRecord>, op: MemoryOp, turns: Set<String>): MemoryRecord?
```

模型从不整段重写记忆，只提出增加、修改、退役三种操作，每个操作必须引用真实存在的回合作为证据；`admit` 校验证据、长度、与现有记录的重复度，不过关的操作丢弃，单次出错只影响一条记录。置顶记录只能由用户在设置页改，模型的操作改不动它；设置页把全部记录渲染成可编辑文本，保存时逐条写回。

分级决定一条记录何时进入上下文。置顶与核心两级每轮都带，核心是身份与目标这类事实。活跃级每轮也带，但会衰减：弱项记录 7 天内没有被评测重新观察到，降为归档。归档级只在被提供者选中时引入。每层有独立字数预算，超出时从归档开始裁剪，置顶永不裁剪。事实类记录只在出现矛盾证据时修改，判断类记录（弱项、水平）随新评测滚动更新。

动态引入由一组上下文提供者完成。每个提供者读当前会话状态，提交若干带层级、优先级与长度的块，装配器依优先级与预算挑选后拼装：

```kotlin
data class ContextBlock(val layer: Layer, val priority: Int, val source: String, val text: String)

fun interface ContextProvider {
    fun contribute(state: AssemblyInput): List<ContextBlock>
}

data class Assembly(val systemPrompt: String, val included: List<String>, val dropped: List<String>)

fun assemble(input: AssemblyInput, providers: List<ContextProvider>, budget: LayerBudget): Assembly
```

程序提供者依阶段提交模板；排期提供者提交到期语块与到期迁移故事；评测提供者提交最弱一项与它最具体的证据；检索提供者用上一轮回答与当前题目的母题匹配情节记忆与画像记录，例如 Part 2 抽到人物题时引入类别吻合的故事。装配是纯函数，同样输入得到同样提示，用快照测试固定。每轮的 `included` 与 `dropped` 写入回合元数据与 `DiagLog`，回放时能还原模型当时看到的完整上下文。

写回只有两个时点，回合内不写记忆。会话结束时，一次整理请求读完整场回合与评测结果，产出 `session_digest`、故事与记忆操作，下一场会话开始时生效；会话中途退出的，在下次打开应用时补做。每日整理合并重复记录、处理矛盾、执行衰减，词库画像与近七天四项区间在这一步刷新水平记录。一场会话内画像保持不变，前缀缓存不被打断，模型也不会在同一场里反复改口。

提示词是带编号与版本的文件，存在 `shared/prompts/`，文件头声明 `id`、`version` 与所属层，双端读同一份，托管远端配置可分批下发新版本。升级判据是编号加版本与用户是否改写过：没改写的随版本自动升级，改写过的保留用户那份并在设置页标出有新默认可用。这取代对旧版原文的逐字比对，`SeedContent` 里的历史提示词常量随之删除。提示词、装配规则与预算的任何改动都先过回放集与标注集，每条评测结果带上所用的提示词版本。

### 评测管线

评测管线把一次会话的信号分步加工成四项诊断。每个评测器只依赖信号，彼此独立，任何一个失败都不阻断其他项。

```kotlin
data class TurnSignals(
    val turnId: String,
    val part: IeltsPart,
    val transcript: String,
    val words: List<WordScore>,
    val speechSpans: List<LongRange>,
    val durationMs: Long,
)

sealed interface CriterionResult {
    val criterion: Criterion
    val evaluatorVersion: Int
    data class Scored(
        override val criterion: Criterion,
        override val evaluatorVersion: Int,
        val band: BandRange,
        val evidence: List<Evidence>,
    ) : CriterionResult
    data class Missing(
        override val criterion: Criterion,
        override val evaluatorVersion: Int,
        val cause: String,
    ) : CriterionResult
}

enum class Criterion { FC, LR, GRA, P }
@JvmInline value class HalfBand(val twice: Int)
data class BandRange(val low: HalfBand, val high: HalfBand)

interface CriterionEvaluator {
    val id: EvaluatorId
    suspend fun evaluate(session: List<TurnSignals>, profile: LearnerProfile): List<CriterionResult>
}
```

词级时间线来自发音评测。`WordScore` 已带 `startMs` 与 `endMs`，Azure 把 Offset 与 Duration 从 100 纳秒换算成毫秒；腾讯与讯飞评测器按照各自的 WordList 与 `beg_pos`、`end_pos`（10 毫秒一帧）补齐同样的字段。语音识别侧如果供应商提供词级时间戳（千问 `qwen-audio-3.1-asr-flash` 的 `output.sentence.words`、豆包 `show_utterances`、腾讯 WordList），作为第二时间线来源，在发音评测缺失时顶上。

Part 2 独白最长两分钟，超过 Azure 单次 30 秒、腾讯 60 秒的上限。评测器声明能力，管线据此切段：

```kotlin
data class AssessorCaps(val maxAudioMs: Int, val wordTimings: Boolean, val prosody: Boolean)
```

切段在 16 kHz PCM 上进行，用 Silero VAD 的人声区间找离 `maxAudioMs - 5000` 最近的不短于 300 毫秒的静音点切开，每段不带参考文本独立评测，返回的词时间加上段起点偏移后合并成一条时间线。跨段停顿由 VAD 静音区间直接给出，不依赖评测结果。各段并发请求，任何一段失败，该段的词标记为缺失，FC 用 VAD 区间补算语速与停顿，P 用其余段的加权均值并在证据里标注覆盖率。

FC 评测器在本地运行，基于已有的 `analyzePauses`：语速、停顿次数、最长停顿、停顿占比，加上构思停顿与找词停顿的分类（停顿前是填充词或停顿后是从句起始词判为构思，停顿前是冠词、介词、助动词这类开口短语判为找词），再统计话语标记的种类与重复。初始映射如下，正式启用前由标注集校准：每分钟找词停顿超过四次时上限 5.5；语速低于每分钟 90 词时上限 5.0；话语标记种类不少于四种且找词停顿每分钟不超过一次时下限 6.5。停顿分类在标注集上的准确率达到 80% 之前，界面只显示停顿位置与时长，不显示构思与找词两种颜色。

LR 与 GRA 由文本分析一次结构化请求给出：重复词与替换建议、搭配错误、句式种类、无错子句占比、拖分一处，以及地道、高级、书面三档改写，改写对准目标分加半档。客户端同时在本地计算词汇的类符形符比与重复词计数，作为模型判断的旁证写入证据，两者冲突时以本地计数为准。P 来自发音评测的准确度、流畅度与韵律分，映射到半档区间。

总分区间取四项中值的均值，按照雅思规则四舍五入到半档，区间宽度固定半档；任何一项缺失时总分显示为缺失项以外三项的区间，并在四项分条里把缺失项置灰。每条结果记录 `evaluatorVersion`，映射调整后旧结果不被静默改写。

### 学习者模型

Room 数据库从版本 11 升到 12，新增七张表与两个列：

| 表或列 | 字段 | 用途 |
| --- | --- | --- |
| `story` | `id`、`sessionId`、`sourceTurnId`、`category`、`title`、`original`、`createdAt`、`lastUsedAt`、`uses` | 个人故事，`original` 保留中英混说原话 |
| `story_chunk` | `storyId`、`vocabId` | 故事与语块多对多，语块仍是生词库词条，复习逻辑共用 |
| `transfer` | `id`、`storyId`、`topicId`、`dueAt`、`state`、`sessionId`、`reusedChunks` | 跨题迁移排期与结果 |
| `criterion_score` | `turnId`、`sessionId`、`part`、`criterion`、`low`、`high`、`evaluatorVersion`、`evidence`、`at` | 四项诊断明细 |
| `program_event` | `sessionId`、`seq`、`type`、`payload`、`at` | 会话事件日志，追加写入 |
| `memory_record` | `id`、`kind`、`tier`、`text`、`sourceTurnIds`、`confidence`、`updatedAt`、`observedAt` | 语义记忆，取代单段记忆文本 |
| `session_digest` | `sessionId`、`text`、`storyIds`、`at` | 会话摘要，情节记忆 |
| `turn.programMeta` | JSON | Part、题号、是否追问 |
| `turn.supersedes` | 回合标识 | 重答指向被替换的回合 |

目标分与考试日期存在 `SettingsStore`，进入每日记忆素材。

故事提炼放在会话结束的整理请求里：讲的是本人经历且含具体细节的回答，归并成故事并返回母题分类、标题与 1 至 3 个对准目标分的语块，同一场里讲同一经历的几段回答合成一个故事，命中已有故事时追加语块而不新建。转写里的中文片段由客户端按照字符区间识别，语料详情页据此高亮。

迁移排期复用生词复习的思路，按照故事计。故事建立并至少完整讲述一次后，第 2 天排第一次迁移，成功后间隔依次扩到 5 天、12 天、30 天；失败则次日重排同一故事并换一道题。选题从题库里挑类别不同、但 `fits` 包含该故事类别的题目，并优先本季新题。成功判据由 `detectRecalledChunks` 在迁移回合的转写上计算，命中故事语块不少于两个。

弱项回流记忆：每日整理时，近七天四项里最低的一项与它最具体的证据（例如三次重复 good、名词前找词停顿占比）写成活跃级弱项记录，评测提供者每轮把它带进工作集。程序选题时优先能练到这个弱项的题目，教练在专项陪练里围绕它追问。

### 题库

题库是 `shared/programs/ielts-topics.json`，随包发布一份，托管服务通过 `RemoteConfigStore` 按照换季版本下发更新，客户端缓存最新一份并在离线时回退随包版本。题目由 Voca 依据换季规律与考情编写和改编，按照 Part、母题与季度组织：

```json
{
  "season": "2027-01",
  "topics": [
    {
      "id": "p2-skill-friend",
      "part": 2,
      "category": "person",
      "fits": ["person", "event"],
      "fresh": true,
      "prompt": "Describe a friend who taught himself a new skill.",
      "cues": ["who this friend is", "what the skill is", "how he learned it", "how you feel about it"],
      "followups": ["Is it easier to learn skills alone today?"]
    }
  ]
}
```

`fresh` 标出本季新题，`fits` 声明这道题能吸收哪些类别的故事，迁移选题与弱项选题都只读这两个字段。

## 健壮性

会话恢复以事件日志为准。`ProgramFlow` 每次状态变化都写一条 `program_event`，进程被系统回收后重新进入会话时按照日志重放 `reduce` 得到当前状态，计时阶段按照记录的起点与当前时间续算；准备阶段已过期则直接进入独白。回合本身仍由 `turn` 表持久化，两者以 `turnId` 关联。

效果都是幂等的。评测、故事提炼与迁移结果都以 `turnId` 或 `sessionId` 为键写入，重复投递只覆盖不新增；会话评测在 `Review` 进入时触发一次，失败可从复盘页重试，重试不重复扣托管额度，托管侧以请求标识去重。

重答形成分枝。专项陪练里可以对任意一题重答，新回合的 `supersedes` 指向旧回合，上下文与评测只取每题最新一枝，旧枝留在库里供对比。

结构化输出先解析后信任。分析结果的 JSON 解析失败时先做一次本地修复（截取首个完整对象、去掉尾逗号），仍失败则该次评测的 LR 与 GRA 记为缺失，其余两项照常给出。控制标记解析失败按照 `advance` 处理。所有失败在界面上归类为一句错误，原文进 `DiagLog`。

降级规则：

| 故障 | 行为 |
| --- | --- |
| 发音评测失败或未配置 | P 置灰，FC 用识别侧时间戳或 VAD 区间计算 |
| 识别与评测都没有词时间 | FC 只用 VAD 区间给语速与停顿，不做分类 |
| 文本分析失败 | LR、GRA 置灰 |
| 会话整理失败 | 记忆与故事不变，下次打开应用时补做 |
| 对话模型失败 | 沿用回合内核的重试；整场串练计时暂停，恢复后续算 |
| 题库远端拉取失败 | 使用缓存或随包题库 |
| Part 2 部分分段评测失败 | 合并其余段，证据记录覆盖率 |

## 兼容性

数据库迁移只增表增列，不改旧列。现有单段记忆文本在升级时由一次拆分请求转成记录，拆分失败则整段存为一条核心记录，内容不丢。旧会话 `mode` 为 `ielts` 的记录映射到雅思程序的专项陪练轨道，没有 `program_event` 的旧会话按照普通对话打开。六种既有模式迁移为 `ProgramSpec` 后，会话表 `mode` 列的取值与提示词效果保持一致，由回放测试对比迁移前后的系统提示文本。

供应商层继续保持语音识别、对话与分析、语音合成、发音评测四组独立，雅思模式只通过 `AssessorCaps` 与识别侧的时间戳能力做选择，界面不出现供应商分支。不支持词时间的组合（例如 OpenAI `gpt-transcribe`、Gemini Live）照常可用，只是 FC 走 VAD 降级。托管路径下每次评测与分段按照现有 Credits 计量，Part 2 分段数计入单次消耗。

iOS 与 Android 共用 `shared/programs/` 下的程序定义与题库，各自实现 `ProgramFlow` 与评测器，并共享一组 JSON 回放用例，两端测试读同一批用例断言相同的状态序列与区间结果。

## 扩展

新考试或新场景（托福、商务面试）以新的 `ProgramSpec` 与题库文件加入，状态图的阶段类型不够时才新增 `PhaseSpec` 变体。新的评分来源实现 `CriterionEvaluator` 即可接入；官方诊断开放接口后，`OfficialDiagnosisEvaluator` 把十四项子维度归并到四项写入 `criterion_score`，来源标为官方，并进入校准。合成音色按照程序的 `voiceLocale` 选择英音、澳音或印度音，顺带练习听力口音适应。

## 持续迭代

无界面回放是迭代的基础。`ProgramReplay` 读取一份录好的会话（音频、识别与评测返回、模型回复），离线驱动 `ProgramFlow` 与全部评测器，输出状态序列与四项结果，单元测试与 CI 都执行它，不访问网络。`tools/ielts-eval.sh` 在带官方或人工分数的标注集上调用真实供应商，输出每项的平均绝对误差、区间命中率与停顿分类准确率；提示模板、评测映射或供应商的任何改动都先过这一步，误差变差的改动不合入。

校准有两个来源。标注集决定出厂映射；用户在进度页回填的官方成绩或 SpeakUp 报告存成校准样本，样本数达到五条后按照项拟合一个偏移量，只作用于该用户。每条分数带评测器版本，版本变化时进度页的趋势线分段绘制。

程序定义、题库与评测映射都带版本号，并可经远端配置分批下发，用同一机制做对照实验。产品上持续看五个数字：每日开口分钟数、每周新增故事数、迁移成功率、Part 3 追问触发率的走势、区间与官方成绩的偏差。

## 交付顺序

每一步结束都处在可验证的状态，前一步验证通过才开始下一步。

| 步骤 | 内容 | 验证 |
| --- | --- | --- |
| 1 | 词时间线：Azure 已完成，补腾讯、讯飞与识别侧时间戳 | 各评测器解析测试；真机录一段确认时间与回放对齐 |
| 2 | Part 2 长音频切段与合并 | 两分钟录音切段测试；真机独白得到完整时间线 |
| 3 | 上下文装配、结构化记忆与提示词版本化，旧记忆文本拆成记录 | 装配快照测试；旧设备升级后记忆条目完整、系统提示与升级前语义一致 |
| 4 | `ProgramSpec`、`ProgramFlow`、事件日志，六种既有模式迁移 | 性质测试与回放测试；既有模式系统提示对比一致 |
| 5 | 控制标记解析与 Part 3 追问 | 解析测试；真机笼统回答触发追问且首字延迟不变 |
| 6 | 四项评测器与区间合成，G6 与 H1、H2 界面 | 回放用例区间断言；真机整场串练出完整反馈 |
| 7 | 停顿分类上线门槛 | 标注集准确率达到 80% 后开启双色显示 |
| 8 | 故事提炼、语料库，H3、H4 界面 | 中英混说回答生成故事与语块；真机打开语料详情 |
| 9 | 迁移排期、弱项回流，H5、H6 界面 | 排期单元测试；真机次日收到迁移题，记忆含最弱项 |
| 10 | 题库远端换季、iOS 对齐 | 远端下发后客户端换题；iOS 共享回放用例全部通过 |

## 验收

安卓执行 `tools/gate.sh` 与 `tools/gate.sh --full`，iOS 执行 `xcodebuild -project ios/Voca.xcodeproj -scheme Voca -sdk iphonesimulator build-for-testing`。构建与测试通过之后，在真机上完整走一次整场串练与一次专项陪练加跨题迁移：Part 2 独白两分钟准时收口，Part 3 笼统回答被追问，复盘页给出四项区间与停顿时间轴，中英混说的经历进入语料库，次日出现迁移题。真机走通才算交付。

雅思模式始终守住 Voca 的几条约束：专项陪练手动回合、不抢话，界面只有四类文字，四组供应商独立且只认一套内部接口，阶段与计时由客户端状态图独占，分数以区间呈现而不冒充官方确定分。
