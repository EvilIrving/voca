# 考试陪练统一架构

Voca 的考试陪练由同一套运行时承载：雅思口语是第一个程序，剑桥通用英语五级（A2 Key、B1 Preliminary、B2 First、C1 Advanced、C2 Proficiency，口语里常称 KET、PET、FCE、CAE、CPE）与以后的托福、商务面试都以数据文件加入。本文件定义跨考试共用的类型、评分模型、界面插槽与扩展验收，`ielts.md` 只保留雅思自己的取值、评测映射与设计稿。主要用户是中小学生的剑桥线，口语是必考部分，所以界面的负担与手感与架构同等重要。

## 为什么不靠全局提示词与记忆

让模型凭全局提示词和记忆自己组合出考试流程，在剑桥线上行不通。五个级别的口语题型、限时与评分维度各不相同：A2 Key 只有两部分，B2 First 有四部分且含两张照片的一分钟独白与配对协商，C2 Proficiency 的第三部分是两分钟独白加三方讨论。时间与阶段交给模型，会出现该收口时不收口、该轮到考生发起时模型抢话、评分维度串到另一个考试这几类问题，而且无法复现。所以阶段、计时、题目、可用动作、评分维度全部是客户端持有的数据与状态图，模型只在当前阶段允许的范围内生成提问与回复文字。提示词与记忆负责人设、画像与到期语块，不负责流程。

## 考试之间真正不同的地方

把雅思与剑桥的口语拆开比较，差异落在六根轴上，每根轴对应一处数据而不是一处代码分支。

| 轴 | 雅思 | 剑桥 A2–B2 | 剑桥 C1–C2 |
| --- | --- | --- | --- |
| 阶段类型 | 访谈、独白（带准备）、讨论 | 访谈、独白（看图）、配对协商、讨论 | 访谈、独白、配对协商、讨论 |
| 对话对象 | 一位考官 | 一位考官加一位搭档考生 | 同左 |
| 刺激物 | 文字题卡 | 照片、示意图、情境卡 | 三图选二、抽象话题卡 |
| 计时 | 独白两分钟封顶，其余按预算 | 独白一分钟封顶，协商限时 | 同左，C2 独白两分钟 |
| 评分维度 | 流利连贯、词汇、语法、发音，半档区间 | A2 三项，B1 与 B2 四项，每项零到五分 | 语法、词汇分开的五项 |
| 呈现 | 总分区间 | 盾牌或星级加 CEFR 位置 | 同左 |

两个结构性差异必须在架构层一次解决，否则以后每加一个考试都要动状态图：第一是配对任务，剑桥的协商部分需要一位搭档，Voca 里由 AI 扮演；第二是图片刺激物，照片描述与比较是剑桥口语的主体，题库必须能携带图片。

## 剑桥各级口语形态

下表来自剑桥官方页面与公开样题的二手整理，写入 JSON 前逐级对照官方 sample papers 核一遍部分顺序与时长，尤其是 B1 Preliminary 中情境协商与照片独白的先后。

| 级别 | 全场时长 | 部分 |
| --- | --- | --- |
| A2 Key | 8–10 分钟 | 1 访谈；2 看图协商 |
| B1 Preliminary | 10–12 分钟 | 1 访谈；2 情境协商；3 照片独白（约一分钟）；4 讨论 |
| B2 First | 约 14 分钟 | 1 访谈；2 两张照片独白（一分钟，搭档补充三十秒）；3 图示协商（两分钟讨论加一分钟决定）；4 讨论 |
| C1 Advanced | 约 15 分钟 | 1 访谈；2 三图选二独白（一分钟）；3 协商（两分钟加一分钟）；4 讨论 |
| C2 Proficiency | 约 16 分钟 | 1 访谈；2 协商；3 两分钟独白加三方讨论 |

评分维度：A2 Key 为语法与词汇、发音、互动交流三项；B1 与 B2 为语法与词汇、话语组织、发音、互动交流四项；C1 与 C2 把语法与词汇拆开成五项；另有考官给出的整体表现分。每一项按零到五分评。

## 统一模型

雅思文档里的 `ProgramSpec`、`PhaseSpec`、`Criterion` 提升为跨考试类型。`IeltsPart` 与 `Criterion` 枚举不再出现在核心层，改为字符串标识，由程序文件声明。

```kotlin
@JvmInline value class ProgramId(val wire: String)    // "ielts"、"cambridge-pet"
@JvmInline value class PartId(val wire: String)       // "p1"、"p2"，程序内唯一
@JvmInline value class CriterionId(val wire: String)  // "fc"、"gv"、"ic"

data class ProgramSpec(
    val id: ProgramId,
    val family: FamilyId,            // "ielts"、"cambridge"
    val level: LevelId?,             // 剑桥为 "a2"…"c2"，雅思为空
    val version: Int,
    val tracks: List<Track>,
    val rubric: RubricSpec,
    val language: LanguageProfile,
    val voices: List<VoiceRole>,
    val storyDomains: List<DomainId>,
)

data class Timing(val budgetMs: Long?, val capMs: Long?, val prepMs: Long?)

sealed interface PhaseSpec {
    val part: PartId
    val timing: Timing
    data class Interview(override val part: PartId, override val timing: Timing,
        val frames: IntRange, val questionsPerFrame: IntRange) : PhaseSpec
    data class LongTurn(override val part: PartId, override val timing: Timing,
        val stimulus: StimulusKind, val partnerReactMs: Long?) : PhaseSpec
    data class Collaborative(override val part: PartId, override val timing: Timing,
        val stimulus: StimulusKind, val discussMs: Long, val decideMs: Long,
        val partner: VoiceRole, val partnerWaitMs: Long) : PhaseSpec
    data class Discussion(override val part: PartId, override val timing: Timing,
        val questions: IntRange, val maxProbesPerQuestion: Int) : PhaseSpec
}

enum class StimulusKind { None, CueCard, Photos, Diagram, Situation }

data class LanguageProfile(
    val cefr: String,              // "A2"…"C2"，约束考官词汇与句长
    val maxSentenceWords: Int?,
    val speechRate: Float,         // 合成语速倍率
    val mixedLanguageDefault: Boolean,
)

data class VoiceRole(val id: String, val label: String, val locale: String)
```

雅思取值是这套类型的一个实例：Part 1 是 `Interview`，Part 2 是 `LongTurn`（准备六十秒、封顶一百二十秒，刺激物为题卡），Part 3 是 `Discussion`。剑桥 B2 First 是 `Interview`、`LongTurn`（两张照片，封顶六十秒，搭档补充三十秒）、`Collaborative`（讨论一百二十秒、决定六十秒）、`Discussion`。运行时的 `Phase` 随之增加 `Collaborating(cardId, discussEndsAt, decideEndsAt)`，其余状态沿用雅思文档。状态图的阶段类型只有这四种，新考试优先复用，确实装不下才新增变体。

### 配对协商与 AI 搭档

`Collaborative` 阶段里 AI 同时承担两种身份：考官只念任务说明，搭档与考生对话。两者是两个 `VoiceRole`，在界面上以名字徽章区分（身份文字属于允许的四类），能分开合成音色的供应商用两种音色，不能分开的用同一音色加徽章。搭档遵守两条规则：任务说明结束后先等待 `partnerWaitMs`，给考生先发起的机会，因为发起话题本身就是互动交流项的评分点；考生沉默超过等待时间后搭档才抛出第一句，并刻意留下可追问的缺口，例如只表态不论证。协商阶段不使用追问标记，控制标记集合只有 `advance` 与 `nudge` 两种。

### 评分模型

评测器不再直接产出某个考试的评分项，而是产出六个维度的结果，各考试的 `RubricSpec` 声明如何折算成自己的评分项。

```kotlin
enum class Dimension { Fluency, Lexis, Grammar, Pronunciation, Discourse, Interaction }

data class RubricSpec(
    val criteria: List<CriterionSpec>,
    val scale: Scale,
    val overall: Overall,
)
data class CriterionSpec(val id: CriterionId, val label: String, val from: Map<Dimension, Float>)

sealed interface Scale {
    data object HalfBandRange : Scale      // 雅思：半档区间，宽度固定半档
    data object Shields : Scale            // 剑桥：零到五分，界面呈现盾牌或星级
}
```

雅思：流利连贯来自流利与话语组织，词汇与语法各取一个维度，发音取发音。剑桥 A2：语法与词汇来自词汇与语法两个维度，发音，互动交流。剑桥 B1 与 B2 多一项话语组织。剑桥 C1 与 C2 语法与词汇各自成项。现有四个评测器（本地停顿分析、文本分析、发音评测、区间合成）保持不变，新增一个互动评测器，输入是 `Collaborative` 与 `Discussion` 阶段的回合文本，统计考生主动发起的次数、对搭档观点的回应与追加、轮流发言长度的均衡、请求重复或澄清的修复行为，其余维度与雅思共用。

结果页的呈现由 `Scale` 决定：区间在雅思下是一条半档范围，在剑桥下是盾牌行加一句 CEFR 位置，比如接近 B1。同一个反馈组件按 `RubricSpec` 的条目数画条，条数、标签与刻度全部来自数据。

低龄用户的口语评测对发音宽容度更高：`LanguageProfile.cefr` 同时是发音评分映射表的选择键，A2 与 B1 的映射以语义可懂度为主，不以口音贴近度为主，出厂映射由标注集校准，与雅思同一套流程。

### 目标与进度

目标分与考试日期推广为 `Goal(programId, targetScore, examDate)`，存在 `SettingsStore`，进入每日记忆。雅思的目标是分数，剑桥的目标是通过某一级，进度页按 `Scale` 绘制。故事与语块的母题分类也改由程序声明：雅思为人物、地点、物品、事件，剑桥低龄级别为家人、学校、爱好、日常，迁移选题只读 `fits` 与 `storyDomains`，逻辑原样复用。

### 题库与刺激物

题库文件按程序拆分：`shared/programs/<programId>-topics.json`，题目携带 `stimulus` 字段，类型为文字、图片集或示意图。

```json
{
  "id": "fce-p2-hobbies-01",
  "part": "p2",
  "stimulus": { "kind": "photos", "assets": ["img/fce-p2-01-a", "img/fce-p2-01-b"],
                "question": "Why do the people enjoy doing these activities?" },
  "partnerPrompt": "Which of these do you think takes more practice?",
  "fits": ["hobby", "school"]
}
```

图片素材随题库按需下载，缓存在本机，题库清单里带内容哈希。图片由 Voca 自制或由图像模型生成并逐张审核，题目由 Voca 依据公开的题型规则原创，不搬运官方真题。正式命名上，剑桥线对外使用考试级别的官方名称并写明对标关系，不使用剑桥标识。

## 界面：考试是设置，不是新界面

两条原则约束全部考试界面：第一，会话页只有一个，所有考试差异经过一个固定插槽呈现；第二，输入条不增加任何控件。

### 入口

新建会话面板里的模式行保持原有长度。现有「雅思迁移」行升级为「考试陪练」，副标题显示当前目标，例如 `B1 Preliminary · 3 月 14 日`。目标只在首次进入时设定一次：一个平铺的列表，雅思与剑桥五级共六项，不分两层，选择后记住，之后在这一行右侧可改。进入之后的面板就是雅思设计稿 G1 的形态：专项陪练与整场串练两段、母题、开始，剑桥线没有额外的页面。

### 会话页插槽

会话页的对话区与输入条保持现状。变化只有两处：标题栏下方多一条细的阶段条，用圆点表示当前所在部分，不写文字；对话区与输入条之间多一个 `PhaseSurface` 插槽，按当前阶段挂载以下四种渲染器之一。

| 阶段 | 渲染器 | 内容 |
| --- | --- | --- |
| 访谈、讨论 | 空 | 不占位，界面与自由对练一致 |
| 独白准备 | 题卡 | 文字题卡或照片，倒计时环，关键词草稿 |
| 独白进行 | 题卡收起 | 倒计时环，照片可再展开 |
| 协商 | 协商卡 | 示意图或情境卡，搭档名字徽章 |

追问标记沿用雅思设计稿 G5。渲染器都是由 `Stimulus` 与 `Timing` 数据驱动的纯投影，不读程序标识，所以新增考试不新增渲染器；新增刺激物种类才新增。

### 人体工学

所有可操作元素都在屏幕下三分之一的拇指区：收音按钮、准备阶段的提前开讲、阶段结束后的下一步。上方的题卡与照片只读，可以捏合放大，不承载按钮。每个阶段只有一个主要动作，就是长按收音；准备阶段点一下收音按钮等同提前开讲，不另设「跳过」按钮。倒计时是 `PhaseSurface` 里的进度环，不叠在收音按钮上，输入条的手势层与阈值（画板 164:2）保持唯一。阶段切换由状态图自动推进，伴一次触感反馈，没有「确认进入下一部分」这类弹窗。独白封顶由客户端收口，考官念一句收尾语，与雅思相同。

低龄用户的界面使用同一套组件，只在两处不同：字号与点击区放大一档，由程序的 `LanguageProfile` 选取，不是一个新皮肤；计时环不显示数字。界面文字仍然只有身份与状态、说话内容、控件动作词、评测真实数据四类。

## 扩展验收

新增一个考试的完成标准是：只增加一份程序文件、一份题库与图片清单、一份评分映射，界面、状态图、评测管线零改动。验收用两个测试守住。一个是注册表测试，遍历 `shared/programs/` 下全部程序，逐个用回放驱动 `ProgramFlow`，断言每个阶段能走到 `Review`、不变式成立、`RubricSpec` 的每个维度都有评测器提供。另一个是界面快照测试，对每份程序的每种阶段渲染一次 `PhaseSurface`。新增考试需要改动状态图或界面代码时，视为架构缺陷，先补架构再加考试。

## 数据与迁移

`criterion_score.criterion` 与 `program_event` 已是字符串键，不用改。`turn.programMeta` 里的 `part` 存 `PartId`。会话表 `mode` 列取值为 `ProgramId`，旧值 `ielts` 原样保留，剑桥为 `cambridge-a2`、`cambridge-b1`、`cambridge-b2`、`cambridge-c1`、`cambridge-c2`。雅思文档里数据库升到版本 12 的迁移直接带上这些通用名字，不先写雅思专用字段再改。

## 交付顺序

界面设计系统重建（`skins.md` 迁移顺序的前五步）先于所有考试界面完成，阶段条、题卡、协商卡与反馈页直接建在新的令牌与组件库上，不在旧界面代码上实现。

雅思文档的十步照旧，第四步的类型直接按本文定义，雅思取值成为第一份程序实例。剑桥线在雅思第六步之后接入，因为它复用词时间线、停顿分析与评分管线：先做 B1 Preliminary，因为它覆盖四种阶段类型里的三种，是对中小学生最贴近的一级；随后 A2 Key，再是 B2 First 加入图示协商与互动评测器，最后 C1、C2。每一级的验收是真机整场走完，AI 搭档先等待、再开口，独白一分钟准时收口，结果页给出盾牌与 CEFR 位置。

## 待定事项

针对未成年人的合规要求（监护人同意、录音与数据留存的提示）需要在剑桥线上线前确定，决定范围包括首次进入时的年龄选择与本机录音的保留期。AI 搭档能否用两种音色取决于所选语音合成供应商，不支持时的徽章方案已在上文给出。图片素材走自制还是图像模型生成，取决于审核成本，建议先用生成加人工逐张审核做出 B1 的第一批。
