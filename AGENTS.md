# Voca

双端原生英语口语练习客户端（Android 与 iOS）。一次回合走整段语音识别、流式文本回复与边出字边合成语音三段，发音评测与文本分析各自接专用供应商，聊天、录音、生词与密钥都存在本机。

## 目录

`README.md` 是面向外部读者的功能与构建导览，`todo.md` 追踪待真机验收与后续待实现项。`android/` 是 Kotlin 与 Compose。`ios/` 是 Swift 与 SwiftUI（`ios/project.yml` 经 XcodeGen 生成 `Voca.xcodeproj`，Bundle ID `cain.com.voca`，面向中国大陆以外 App Store，StoreKit 2 三档月卡订阅 `$2.99` / `$6.99` / `$19.99`）。Android 默认支持自带密钥免费直连，官方托管新账号一次性赠 `200 Credits`，接爱猹收支付宝 AI 付四档不过期额度包（`¥0.90 / 150` 限首购、`¥10 / 1,000`、`¥27 / 3,000`、`¥85 / 10,000`）与兑换码。Figma 产品设计总库为 `https://www.figma.com/design/6br1NEidzHTn39lmijberV/Voca`（`fileKey` `6br1NEidzHTn39lmijberV`，主线页为 `20 · 规范`、`21 · 组件`、`22 · 界面` 与 `04 · 邮件模板`，输入条手势阈值对应画板 `164:2`），查阅或修改设计稿统一通过 `figma` MCP。`prompts/`（`system.md`、`session.md`、`memory.md`）里是出厂提示词的仓库副本，客户端不读它，出厂文字只存在于 `SeedContent`，改文字时仓库副本与它一起改。`docs/design/concept.md` 是产品概念与习得机制设计，`docs/design/product.md` 是产品与技术的现状记录，`docs/design/exam-programs.md` 是考试陪练的统一架构（雅思、剑桥通用英语五级与以后的考试共用的类型、评分模型、界面插槽与扩展验收），`docs/design/ielts.md` 是雅思口语陪练的需求、设计稿索引与雅思自己的取值，`docs/design/skins.md` 是多套界面皮肤（夜光、清新）的架构、现状勘查与迁移顺序。`growth/PRODUCT.md`、`growth/reports/`（`cross-platform-benchmarks.md`、`voca-multiplatform-plan.md`、`x-platform-analysis-2026-12-12.md`、`threads-chinese-deep-dive-2026-12-12.md`、`publish-log.md`，每次在任何平台发布主帖、删改旧帖或发送策略性评论后都立即追加记录进 `publish-log.md`）与 `growth/posts/`（按 `<YYYY-MM-DD>-voca/` 保存每批已发原图、多平台正文首评与真机核验截图，旧批次留于 `growth/posts-voca-01/`）存放跨平台增长事实、量化基准、起号终稿与发布归档复盘，配合 `.agents/agents/growth-expert.md` 与 `.agents/skills/social-research/SKILL.md` 使用；真机测试驱动位于 `.agents/skills/android-device-testing/SKILL.md`。`site/` 是公开官网与协议页静态站点，同步到服务器 `/srv/voca/site`。`tools/` 放验收脚本与双端图标生成（`tools/figma/` 仅存双端共用的 Fluent 矢量路径表）。托管后端独立仓库在 `/Users/actor/Documents/code/voca-server`，部署与运维见 `voca-server/AGENTS.md` 与 `voca-server/README.md`。本机私有调研与逆向结论集中在 `hiecho-reverse/PROJECT_MEMORY.md`（并索引同目录下的界面分析、供应商评测协议与机型语音链子报告），只留本机，进了索引由 `tools/repo-hygiene.sh` 当场拦下。

## 验证

安卓执行 `tools/gate.sh`，默认执行仓库卫生、编译 debug 变体、全量单元测试与 release 干净性校验（不打 APK）；`tools/gate.sh --full` 额外执行 Android Lint 与 `tools/secrets-check.sh`；带其他参数就只执行指定的 Gradle 任务，例如 `tools/gate.sh :app:testDebugUnitTest`。真机交互走 `.agents/skills/android-device-testing`，先读屏再动手；装机先执行 `android-drive.sh build` 打包再走 `android-drive.sh install`，它自己盯厂商拦截框并带超时，`gradlew installDebug` 会在「继续安装」上无声挂住。iOS 执行 `xcodebuild -project ios/Voca.xcodeproj -scheme Voca -sdk iphonesimulator build-for-testing` 校验编译与测试目标，真机签名打包后通过 `xcrun devicectl device install app` 装机。构建通过与测试全绿都不算验收，真机与线上实测 1 遍才算。

## 部署

官网与托管后端共用腾讯云上海轻量服务器 `ubuntu@110.42.189.38`（实例 `lhins-7dar7vkc`，Caddy 自动 HTTPS，本机口令与 CLI 状态见 `local-environment` skill，机内传包走 `sshpass -e`，轻量快照、防火墙、DNSPod 与 SES 控制面走本机 `tccli`）。官网静态页位于 `site/`，对应 `https://voca.onecat.work`（服务器目录 `/srv/voca/site/`），发布时执行 `COPYFILE_DISABLE=1 rsync -rlptvz --no-owner --no-group --chmod=Du=rwx,Dgo=rx,Fu=rw,Fgo=r --exclude '._*' --exclude '.DS_Store' -e "sshpass -e ssh -o PreferredAuthentications=password -o PubkeyAuthentication=no" site/ ubuntu@110.42.189.38:/srv/voca/site/`，禁用 `--delete` 以保留服务器上的 `email-icon.png`（邮件模板图标）与 `download/Voca.apk`（安卓下载包），同步后核对 `https://voca.onecat.work` 关键页面返回 200 且 SHA256 与本地一致。托管后端在 `/Users/actor/Documents/code/voca-server` 执行 `go test -race -count=1 ./...` 后静态交叉编译 Linux `amd64` 二进制，停服制作数据库快照并原子替换 `/srv/voca/bin/voca-server` 后重启 `voca-api.service`，详细步骤与运维命令见 `voca-server/README.md`。

## 硬约束

手动回合制是骨架：按下收音、松手结束，不依赖服务端自动断句，不抢话。界面上的字只有4 类，身份与状态、说话内容、可点控件的动作词、评测给出的真实数据，解释性副标题与重复标签都不写。输入条的数字只认 `VoiceGesture` 与画板 164:2，阈值只此 1 份。语音识别、对话与分析、语音合成、发音评测4 组各自独立，客户端只认1 套内部接口，界面不写供应商分支。密钥、聊天历史、录音与生词只在本机，界面只出现归类之后的一句错误，原文进日志；托管服务是显式开启的另1 条转发路径，不开就不经过任何中间服务器。竞品逆向的结论与取证材料只留本机，进不了版本库也去不了任何远端。

## 代码约定

会话状态收敛成 1 枚状态机，网络回调与主线程的会话标识互斥，界面只对事件流做投影。手势层单独成层，挂在没被变换的那一层的祖先上。采集以 48 千赫兹单声道封成 OGG/Opus 供语音识别上传，同步降采样成 16 千赫兹单声道 16 位供人声检测、发音评测与 WAV 回退，下行合成统一 24 千赫兹。注释写为什么，不写是什么。

## 输出形式要求

篇幅与排版层面，直接切入主题，使用自然流畅的单段话作答，剔除寒暄问候、开场白与多余铺垫解释。排版保持极简，不使用复杂的排版格式、顺序标签、序号或分点罗列。

语气与内容层面，保持清晰易懂与平实客观，剔除学术官腔、书面套话与迎合讨好，基于科学逻辑与事实依据陈述，避免长篇理论堆砌或大段策略说教。

词汇禁忌层面，禁用单字动词及类似单字词（如碰、落、跑、按、别、再），禁用制造焦虑的词汇（如攻坚、风险、天花板、底线、危机），禁用免责兜底与推诿表达（如仅供参考、不作为依据、不构成、以官方为准、自行判断、请咨询、视情况、酌情、不保证、无法确认、注、说明等）。

## 文档维护

这个文件只放每次会话都要用到的操作说明与硬约束，全仓保留的每一份文档都必须从本文件或其指路的专题索引直接可达，不留游离文档。产品与技术的现状写 `docs/design/product.md`，本机调研结论写 `hiecho-reverse/PROJECT_MEMORY.md`（不进版本库）。仓库文档只保留当前生效的事实，增补或合并内容遵循 `seamless-blend` 自然融入上下文，剔除过时结论、废弃逻辑、修复过程、改动前后对照或旧称呼遵循 `seamless-clean` 彻底抹除且不留痕迹，失去作用的文件直接删除；不立条目名、不冠「关于……」，新结论顺着对应章节自然延展。要紧的约束在文件开头与结尾各出现1 次：长文里首尾读得最细，中段最容易被略过。

## 动手前

改界面或计费交互前先看 `docs/design/product.md` 对应小节并通过 `figma` MCP 对照 Figma 设计稿 `6br1NEidzHTn39lmijberV`（`20/21/22` 夜光系列页），不要凭记忆写数字或颜色。清理不熟悉的节点、文件或状态之前，先列出内容和数量，确认能重建。
