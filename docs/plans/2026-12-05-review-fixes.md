# 评审修复计划

把 2026-12-05 四路评审（产品、架构、新人可读性、交互）中经源码复核且需要推进的工程修复拆成 5 个可独立验证的批次。每批做完都能编译、过单测并在真机验证对应路径，批次之间不互相阻塞。

完成口径沿用 `AGENTS.md`：`tools/gate.sh` 全绿，且真机验证一遍。基线是 468 条单测 0 失败、1 跳过，设备通过 `adb mdns services` 动态发现。

## U0 恢复验收护栏（先做）

真机驱动脚本与提示词一致性测试当前失效，修完这一批后面的验收才可靠。

- `android-drive.sh:124` 的收音态判据换成源码中真实存在的「滑动以取消」「松手取消」「上滑以锁定」「丢掉这段录音」。
- `android-drive.sh:259` 的 `simulate_record_cancel` 改为向左滑动取消，对齐现行左滑作废手势，避免向上滑动误触发免手持录音。
- `android-drive.sh:373` 删除指向已移除控件「连接自检」的 `selfcheck` 子命令。
- `SeedContentTest.kt:24` 的 `File("../prompts/system.md")` 在 `:app` 工作目录下解析到缺失的 `android/prompts`，`isFile` 恒假，一致性断言从未执行。改为从当前目录逐级向上查找仓库根目录的 `prompts/system.md` 并一并校验 `prompts/memory.md`，找不到直接失败，不静默跳过。

验收：`tools/gate.sh :app:testDebugUnitTest` 全绿，且临时改动 `prompts/system.md` 或 `prompts/memory.md` 中 1 个字符时测试变红；真机持续触控收音后 `state` 返回 `app:收音中`。

## U1 删除语义与迟到写回

三条路径都会把已删数据写回来或静默丢掉录音，统一收敛出口。

### U1.1 删当前会话不复活

- `SessionLedger`（`ui/chat/SessionCycle.kt`）新增 `discard()`：把 `current` 标为 closed，不交付写库。
- `ChatViewModel.deleteSession`（`:1194`）与 `deleteSessions`（`:1204`）命中当前段时走 `abandonSegment()`：停网络、停播放、清 `flow`、`ledger.discard()` 后 `ledger.begin()`，不调用 `endSegment`。
- `SessionStore.closeSession`（`:173`）保留 `insertIfAbsent` 给正常收口；补充防御，行缺失且窗口内无轮次时返回 null，不写零轮空记录。
- 测试：`SessionPersistenceTest` 补充两条，删当前会话后 `loadSessions` 不含该 id；删其他会话后当前段统计不变。

### U1.2 迟到译文不插回

- `translate(text)`（`ChatViewModel.kt:980`）改为 `translate(turnId)`，同步更新 `ChatScreen` 与 `VocaRoot` 调用方。
- `SessionStore.saveTurn` 拆分为 `insertTurn(turn)` 与 `updateTurn(turn): Boolean`，后者走 `update` 并检查返回行数，0 行返回 false。
- `ChatViewModel.kt:784`、`:987`、`:1698` 三处写回改走 `updateTurn`。
- `TurnFlow.upsertEchoText`（`:427`）只更新已存在轮次，不新增；`deleteTurn` 命中 `echoTurnId` 时先派发 `StopResponding`，消除流式期间删除的隐患。
- 测试：`TurnDeleteTest` 补充「删除后同一 id 的迟到更新不写回」，保留现有 `LateAnalysisTest` 四条断言。

### U1.3 收音中切会话不静默丢弃

- `endSegment`（`ChatViewModel.kt:1108`）先检查 `flow.phase is TurnPhase.Recording` 或 `pendingRecording != null`，满足时走正常回合收口后再切换；无法收口时保留音频并浮出一条提示。
- 验收：真机免手持录音时打开抽屉切换会话，录音依正常回合走完或明确提示已丢弃。

## U2 数据库单入口

- 新建 `data/db/VocaDb.kt`：统一维护迁移数组与 `fun open(context): VocaDatabase`。
- `SessionStore.kt:35` 与 `ChatViewModel.kt:141` 改调此处。
- 测试：新增 `VocaDbTest` 断言版本 1 到当前版本每档均有迁移；保留 `ExportedSchemaTest`。
- 验收：`tools/gate.sh` 全绿；全仓检索 `databaseBuilder` 只剩 `VocaDb.kt` 一处。

## U3 错误文案与归类

- `ProviderFault.kt:15-26`：`Key` 组排到 `Quota` 之前；`insufficient` 收紧为 `insufficient_quota`、`insufficient balance`；`429` 只留在 `Busy`，解决 Google 的 `Insufficient Permission` 被误判为「额度已用完，请充值」的问题。
- `ProviderFaultTest` 补充三条：`insufficient permission`、`insufficient_quota`、`429`。
- `SpeechTranscriber.kt` 中重复 6 次的「语音识别失败，请稍后重试」与多处重复的「未连通，请检查网络」各收敛为单一常量；`ChatViewModel.kt` 末尾的提示常量一并归位。
- 验收：`tools/gate.sh` 全绿，检索上述两句文案只剩一处定义。

## U4 新人可读性与清理

- `ChatScreen`（`ChatScreen.kt:95-128`、`VocaRoot.kt:176`）32 个参数收敛为 `ChatActions`，回调漏接线在编译期即可暴露。
- `ChatViewModel` 拆出低耦合三块：建库（随 U2）、会话段（`SegmentController`）、托管账号（`HostedAccountController`）；录音、回复与评测保持不动。
- 删除无调用方代码：`SessionStore.clearTurns` / `due` / `bumpVocab`、`VoiceInputBar` 的 `acceptsText = false` 分支、`audio/TtsSpeaker.kt` 中无多实现的 `TtsSpeaker` 接口。
- 日志统一：`VoiceRecorder.kt` 中 28 处 `Log.w` 统一收进 `DiagLog`；`OpenAiCompatibleEngine.kt:466` 的 `TAG` 改回类名。
- `VoiceGesture.kt:82` 注释里的「纵向五十七」改为 96。
- 验收：`tools/gate.sh` 全绿；`VoiceRecorder.kt` 的 `Log.w` 计数清零；`ChatScreen` 参数个数降到 10 以内。

## 完成顺序

U0 优先完成。U1 与 U2 涉及文件互不重叠，可以并行。U3 与 U4 在其后按需推进，互不阻塞。

每批结束都执行 `tools/gate.sh`，涉及界面的批次加真机验证一轮：

| 批次 | 单测 | 真机路径 |
| --- | --- | --- |
| U0 | `SeedContentTest`、`android-drive.sh` 自身 | 收音态识别、左滑取消、设置页识别 |
| U1 | `TurnFlowTest`、`TurnDeleteTest`、`SessionPersistenceTest`、`LateAnalysisTest` | 删当前会话、翻译中删气泡、录音中切会话 |
| U2 | `VocaDbTest`、`ExportedSchemaTest` | 冷启动正常 |
| U3 | `ProviderFaultTest` | 错误提示单句准确归类 |
| U4 | 全量 | 主流程回归 |

## 不进本轮

- 生词回流：系统提示目前只拼入系统提示词与全局记忆，库内待复习词条尚未回流对话，需先确定产品交互方式。
- 输入条手势、画板与动效参数不动，不在本轮修改范围内。

## 不做

不引入依赖注入框架，不重写输入条，不动画板脚本，不新增持久化表结构，不改 release 打包方式。
