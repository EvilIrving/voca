# 界面设计系统与多皮肤

Voca 的界面重建在一套新的设计系统上：令牌按角色命名，组件库不知道皮肤的存在，每个页面是状态的纯投影，皮肤是数据加三个外壳槽位。夜光与清新是这套系统的两份皮肤，以后的皮肤只增加文件。重建先于一切新界面（考试陪练、清新稿其余画板），旧代界面代码不兼容、不桥接、不保留，迁移完成时仓库里不存在任何旧时代产物。

Figma 里规范页 `20 · 规范`（`454:2`）包含 `NIGHT 规范`（`461:904`）与 `FRESH 规范`（`536:2`），组件页 `21 · 组件`（`454:281`）包含夜光组件与 `FRESH 组件`（`539:84`，28 组全量变量绑定组件含外壳槽位 `AmbientBackdrop`、`Dock`、`TopBar`），界面页 `22 · 界面`（`451:2`）左侧 `x = 0` 为夜光 A–H 共 43 屏，右侧 `x = 3400` 逐行对齐排列 `Fresh A` 至 `Fresh H` 全量 43 屏（`547:1976`、`547:2234`、`547:2791`、`547:3234`、`548:2792`、`548:3042`、`548:3712`、`548:4130`），共享变量集 `Skin`（`VariableCollectionId:454:3`，69 个角色变量）含 `Night` 与 `Fresh` 双模式，清新首张界面参考稿为 `443:5`（Fresh A · 对话）。

## 现状勘查

| 事实 | 数据 |
| --- | --- |
| `Palette` 是全局单例，界面直接读取 | 25 个文件共 667 处 `Palette.` 引用 |
| Material 主题被绕开 | 全仓只有 1 处读取 `MaterialTheme.colorScheme` |
| `VocaTheme` 固定深色方案与浅色状态栏图标 | 浅色皮肤会得到看不清的状态栏 |
| 旧一代组件与夜光组件并存 | `VocaPrimitives.kt`、`Components.kt` 仍用 `clay`、`paper`、`tint`、`ink4`、`hair` 兼容别名，共 16 处 |
| 色值写死在组件里 | `0xFFD9464B`、`0xFFB39FF0` 等按压色字面量 |
| 样式名混进组件名 | `NightButton`、`NightCard`、`NightTopBar` 等十余个组件与 `nightGlow`、`NightAmbientCanvas` 被各屏直接调用 |
| 文字样式在加载时读取颜色 | `Type.kt` 有 43 处 `Palette.` 引用 |
| 形状字面量散落 | 90 处 `RoundedCornerShape(` |
| 模式颜色写在会话抽屉里 | `practiceModeVisual` 把模式映射到固定颜色 |
| 单文件体量大 | `VocaRoot.kt` 1070 行、`ChatScreen.kt` 705 行，路由、状态与布局混在一起 |
| iOS 同构 | `Palette.swift` 与 625 处引用 |

结论：旧代结构无法承载第二套皮肤，在原地加一份浅色调色板要改 667 处引用，兼容别名还会让旧一代组件继续存活。所以不修补，重建。

### 两套皮肤的真实差异

| 维度 | 夜光 | 清新 |
| --- | --- | --- |
| 身份色 | 用户青柠，陪练紫光 | 用户紫色渐变，陪练白色，青柠成为发音与扬声器的强调色 |
| 底 | 深色加环境光 | 浅灰紫底加三团模糊光斑 |
| 气泡形状 | 对称圆角 | 非对称圆角 24/24/24/6，尾角朝向说话人 |
| 填充 | 纯色与半透明描边 | 渐变（用户气泡与收音按钮） |
| 层次 | 发光 | 带色投影 |
| 字体 | Inter 加 Noto Serif | Plus Jakarta Sans 加 Noto Sans SC |
| 输入条 | 贴底 | 悬浮卡片，距边缘 20 |
| 状态栏图标 | 浅色 | 深色 |
| 按压反馈 | 压暗 | 压暗加轻微缩放 |

第一行决定令牌的命名方式：夜光里颜色按身份分工，`lime` 属于你、`violet` 属于陪练；清新里这个对应关系反过来。令牌因此只能按角色命名，不能沿用色名。

### 清新稿的可用性

对稿件取色计算对比度：次级文字 `#8a879c` 在 `#f5f5fa` 上 3.21:1，低于正文需要的 4.5:1，改为 `#6f6c80`（4.68:1，白底 5.08:1）。流式回复里未朗读的灰字 `#b9b6c8` 在白底上 1.98:1，只作过渡态，朗读完成回到主文字色。柠檬黄绿 `#d4ff3a` 在白底上 1.16:1，只能作填充配深色字。粉色 `#ff5c8a` 在白底上 2.94:1，作小号文字时用加深一档。用户气泡渐变末端 `#a15cff` 上的白字 3.82:1，需要把气泡字号字重定在大字号标准内，或收窄渐变终点。落入令牌时一并修正，由对比度测试守住。

## 新架构

### 分层

```mermaid
flowchart TD
  SK["shared/skins：令牌 JSON"] --> GEN["tools/skins/gen：生成 Kotlin 与 Swift"]
  GEN --> DS["designsystem 模块：令牌、kit、外壳"]
  DS --> SC["screens：状态的纯投影"]
  VM["ViewModel：UiState 与 Action"] --> SC
  SC --> APP["app 模块：路由与组合根"]
```

界面拆成两个 Gradle 模块。`:designsystem` 持有令牌、组件库与外壳，只依赖 Compose；`:app` 持有页面、路由与业务。页面只能经 `:designsystem` 暴露的组件与 `VocaTheme` 取样式，`:designsystem` 不暴露原始颜色、形状与字体的构造函数，页面里写不出字面量。iOS 对应一个独立的 Swift 包 `VocaDesign`，结构与 Android 一一对应。

每个页面是 `fun XScreen(state: XUiState, onAction: (XAction) -> Unit)` 的纯投影，不持有网络、数据库与会话，状态由 ViewModel 暴露。`VocaRoot.kt` 与 `ChatScreen.kt` 按这条规则拆开：路由表、导航动画、覆盖层宿主各自成文件，聊天页拆成线程、顶栏、输入条三块。

### 令牌

令牌分三层，页面只见到最上两层。

第一层是原始值，只存在于 `shared/skins/<id>.json`，如色阶、半径、字号。第二层是角色，由皮肤文件把原始值指派给角色，是页面唯一能读的东西：

```kotlin
@Immutable
data class SkinTokens(
    val id: SkinId,
    val isLight: Boolean,
    val colors: RoleColors,
    val shapes: RoleShapes,
    val effects: RoleEffects,
    val type: RoleType,
    val press: PressFeedback,
    val ambient: AmbientSpec,
)

data class RoleColors(
    val canvas: Color, val surface: Color, val surfaceRaised: Color, val line: Color,
    val text1: Color, val text2: Color, val text3: Color, val text4: Color,
    val you: Fill,            // 用户气泡与用户相关强调，纯色或渐变
    val coach: Fill,          // 陪练气泡
    val accent: Color,
    val pronunciation: Color, val grammar: Color,
    val danger: Color, val warning: Color,
    val onYou: Color, val onCoach: Color, val onAccent: Color,
    val score: ScoreRamp,     // 评分高低的色阶，取代各处的分数着色函数
    val heat: List<Color>,    // 打卡热力五档
)
```

第三层是语气 `Tone`：`Coach`、`You`、`Accent`、`Pronunciation`、`Grammar`、`Warning`，供业务层表达“这个东西属于谁”，皮肤把语气映射成颜色。练习模式、考试程序、评测项都只声明语气，不再有模式到颜色的映射函数，`practiceModeVisual` 随之删除。

按压、禁用、选中这些状态色由 `PressFeedback` 与统一的叠加规则从角色色推导，令牌里没有 `pressed` 字面量。`Fill` 是 `Solid` 与 `Gradient` 两种，统一经 `Modifier.fill(...)` 绘制；层次统一经 `Modifier.elevate(...)`，内部按皮肤画发光或投影。形状只经 `shapes` 的角色取得：气泡的四角、卡片、胶囊、控件。字体样式由 `type` 生成，颜色在使用点从当前皮肤取，样式文件在加载时不读任何颜色。

### 组件库

`:designsystem` 里的组件以 `Voca` 为前缀：`VocaButton`、`VocaIconButton`、`VocaPill`、`VocaCard`、`VocaField`、`VocaSwitch`、`VocaSegmented`、`VocaTopBar`、`VocaSheetHeader`、`VocaBubble` 等，由 Figma `21` 的组件逐个对应。组件内没有任何皮肤分支，差异全部来自令牌。结构上令牌覆盖不到的差异只有三个外壳槽位，由皮肤各提供一份实现：

- `AmbientBackdrop`：背景环境光的画法。
- `InputBarChrome`：输入条贴底或悬浮的外框。外框内的收音手势层独立成层，挂在没被变换的祖先上，`VoiceGesture` 与阈值（画板 `164:2`）与皮肤无关，只有一份。
- `TopBarChrome`：顶栏外框。

页面代码里不得出现对皮肤标识的判断。

### 皮肤文件与分发

`shared/skins/night.json`、`shared/skins/fresh.json` 与 `shared/skins/fonts.json` 是唯一来源，`tools/skins/gen` 同时生成 Android 与 iOS 常量，两端不手抄。字体随包，Plus Jakarta Sans 不走系统回退。皮肤标识存在 `SettingsStore.skin`，默认 `night`，`VocaTheme` 经 `CompositionLocal` 提供令牌，切换即时生效，不重建界面。状态栏图标明暗取 `isLight`。系统深浅色模式不参与。

### 全局规则

按压反馈、涟漪替身这类全局行为归 `PressFeedback`，皮肤自己声明，不再有挂在主题外面的单例。动效物理参数（`VocaMotion` 的弹簧体系）与皮肤无关，原样保留在 `:designsystem`。Material 主题只作为底层机制由 `VocaTheme` 内部填充，页面不直接读 `MaterialTheme`。

## 守门

三类自动检查全部进 `tools/gate.sh`：

- 仓库卫生：`:app` 里不得出现 `Color(0x`、`RoundedCornerShape(`、`Palette`、`Night` 前缀与 `MaterialTheme.colorScheme`；`:designsystem` 之外不得构造字体。违反即失败，不设告警档。
- 对比度：遍历每套皮肤的正文、次级、控件文字及其底色，低于 4.5:1（大字号 3:1）即失败；令牌完整性测试保证每套皮肤填满所有角色。
- 快照矩阵：组件库每个组件的各状态（默认、按压、禁用、选中）在每套皮肤下渲染一次，核心页面在每套皮肤下渲染一次。基线以 Figma 设计稿为准：每套皮肤的第一次基线要逐张与设计稿对照审定后入库，不以旧代码的渲染结果为基准，之后的改动与基线逐像素比较。

## 界面入口

切换放在设置页「外观」，一行两个并排缩略预览，点选即生效，不进新页面，不弹确认。首次安装默认夜光，引导页不增加选择步骤。皮肤只改颜色、形状、字体、层次与外壳，不改文字、信息结构、手势与阈值，所以两套皮肤的操作习惯完全一致。界面文字仍是身份与状态、说话内容、控件动作词、评测真实数据四类。

## Figma

设计库先重整，再写代码。三页改为不带皮肤名的 `20 · 规范`、`21 · 组件`、`22 · 界面`，颜色、圆角、投影、字体全部绑定 `skin` 变量集，模式为夜光与清新，同一批画板切换模式得到另一套皮肤；不复制整套页面。结构不同的外壳（悬浮输入条、环境光斑）做成清新版组件变体。`21` 中现有实例若未绑定变量，先绑定，否则模式切换无效。清新规范页要写明令牌与上节的对比度修正。清新稿现只有 1 张画板，夜光已有 31 张主界面加雅思 12 张，切换模式后逐屏审看，只重画结构真有差异的页面。`AGENTS.md` 里的页面名与引用在这一步同步更新。

## 删除清单

以下内容在迁移完成时全部不存在，不保留兼容别名、转发函数、旧名字或注释里的迁移痕迹：

- `Palette.kt` 与其中全部旧别名（`paper`、`card`、`tint`、`hair`、`ink`、`clay` 系列）。
- 旧一代 `VocaPrimitives.kt`、`Components.kt` 的全部实现，以及其中的按压色字面量。
- `Night` 前缀的所有名字、`nightGlow`、`NightAmbientCanvas`，由 `Voca*` 组件与 `elevate`、`AmbientBackdrop` 取代。
- `practiceModeVisual`、分数着色函数与其他散落的颜色映射。
- `VocaTheme` 里固定的深色方案、状态栏常量与全局涟漪替身单例。
- `Type.kt` 里在加载时读取颜色的样式。
- 页面里的 `RoundedCornerShape(` 与色值字面量。
- `AGENTS.md`、`product.md`、README 里引用以上旧名字的描述。

## 迁移顺序

每一步结束都处在可验证的状态，前一步通过才开始下一步。以下步骤在任何考试陪练界面之前完成，考试陪练的阶段条、题卡、协商卡与反馈页从第一行代码起就建在新系统上。

| 步骤 | 内容 | 验证 |
| --- | --- | --- |
| 1 | Figma 设计库重整：`skin` 变量集、组件绑定变量、清新规范页与外壳变体 | 在 Figma 中切换模式，`22` 的核心画板两套皮肤都完整 |
| 2 | 令牌 JSON 与生成器，`:designsystem` 与 `VocaDesign` 两个模块骨架，对比度与完整性测试 | 两端生成常量一致，测试通过 |
| 3 | 组件库：由 Figma `21` 逐个实现 `Voca*` 组件与三个外壳槽位，夜光与清新各一份 | 组件快照矩阵与设计稿审定通过 |
| 4 | 页面分批迁移：聊天、会话抽屉、生词、评测与复盘、个人与充值、设置、引导；每批拆成 `Screen` 加 `UiState` 加 `Action`，同批删除对应的旧引用；`Palette` 的引用数只减不增，由卫生检查棘轮锁住 | 每批 `tools/gate.sh` 通过，该批页面快照与设计稿一致，真机走一遍 |
| 5 | 删除清单收尾：`Palette.kt`、旧组件文件与旧名字全部删除，卫生检查升为零容忍 | 全仓检索不到清单中的任何名字，`tools/gate.sh --full` 通过 |
| 6 | 设置页「外观」行与切换，清新其余画板补齐 | 真机在两套皮肤间切换，全部页面可用 |
| 7 | iOS 按同样顺序重做：`VocaDesign` 包、页面分批迁移、删除清单 | `xcodebuild … build-for-testing`，真机 |

步骤 1 到 5 把夜光迁到新系统，视觉以 Figma 夜光稿为准；步骤 6 起清新上线。Android 先行，iOS 在 Android 的令牌、组件与页面划分稳定后照做，两端共用同一份皮肤文件。
