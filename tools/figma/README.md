# Figma 画板生成脚本

`Voca` 画板（fileKey `6br1NEidzHTn39lmijberV`）由以下脚本生成，重跑即幂等重建对应页面，不留残稿。

`lib.js` 是构件助手，包含令牌、`frame` / `t` / `icon` / `comp` / `inst`；`fluent-compact.js` 存微软 Fluent System Icons 的 path 数据，`icon()` 从这里取图（与安卓侧 `tools/gen-icons.mjs` 共用同一份图标表）。上面两个是所有脚本的前置。

`components.js` 在 `01 · 组件` 页生成 76 项原子与复合组件（含输入条六态与控件、气泡、评测原句与改写跟读卡、生词卡片与语块盲测胶囊、四组供应商状态行、抽屉组件、评分角标变体与首屏双箭头等）；`org.js` 在同一页补充 4 个顶栏变体（`Speaker/TopBar`、`/Chat`、`/Named`、`/Review`，两脚本合计 80 项）；`screens.js` 在 `02 · 界面` 页生成 21 套 360×792 视图并全部由组件实例拼装（涵盖评测抽屉逐词对照、通栏语法讲解与改写跟读、生词库顶栏语块盲测、账号与四组独立供应商设置页以及最新系统提示词），清页时自动跳过并保留手动维护的 `SPK 10e · 设置 · 账号与双档额度` 与 `SPK 10f · 设置 · 账号未登录`（全页合计 23 套视图）；`drawer.js` 在 `侧边抽屉交互原型` 页生成收起、半程、展开三态与参数看板；`tokens.js` 生成 `00 · 规范` 页的 `SPK 00 · 设计规范`（只清自身节点，不抹除同页其他规范卡），`spec.js` 生成输入条规范卡（区分常态 56 dp 占位与上方 64 dp 溢出画布），`reveal.js` 生成朗读流光规范卡，`grow.js` 生成气泡生长规范卡。画板另含独立页面 `04 · 邮件模板`（`297:2`，含 `Email/BrandLockup` 组件与桌面 600 px / 移动 360 px 验证码邮件预览）等非本目录脚本管理的页面，重跑脚本不会改动这些页面。

`minify.py` 在拼接脚本后移除注释、缩进与标点两侧空格：Figma 的 `use_figma` 单次上限五万字符，整份组件页已逼近该上限；压缩时保留斜杠两侧空格，避免破坏正则字面量。

```bash
./build.sh components "重建组件页"
./build.sh org "重建组织层"
./build.sh screens "重建界面页"
./build.sh drawer "重建抽屉原型"
./build.sh tokens "重建规范页"
./build.sh spec "重建输入条规范卡"
./build.sh reveal "重建朗读流光规范卡"
./build.sh grow "重建气泡生长规范卡"
```

执行顺序为 `components → org → screens → drawer → tokens → spec → reveal → grow`，下游脚本按组件名查找实例，缺前置会直接退出；`tokens` 仅清理自身规范卡，与 `spec`、`reveal`、`grow` 彼此独立。`build.sh` 通过 `swift-daily-oracle/tools/figma-mcp/run.py` 直连 Figma 官方 remote MCP，需提前配置个人访问令牌。

插件 API 注意事项：Auto Layout 帧先 `resize` 会把对应轴锁为 FIXED，应先设 `layoutMode` 再 `resize`，需要 hug 时最后把对应轴设回 AUTO；绝对定位子节点先写 `layoutPositioning` 再写 x/y，普通帧子节点直接改坐标即可；实例内部无法覆盖节点旋转（`relative-transform` 会报错），开合方向通过组件变体里的不同指向图元实现；菜单实例里的选项文字、字体与字号可逐条覆盖。

## 夜光方案

夜光是一套与旧画板零共享的全新设计，深底 `#0F0F14`，颜色按身份分工：青柠 `#C8FF2E` 是你，紫光 `#7C5CFF` 是陪练，粉 `#FF6FB5` 是发音，薰衣草 `#C9B8FF` 是语法；英文 Outfit、中文思源黑体、数字与音标 JetBrains Mono。`night-lib.js` 是唯一基座，`fluent-night.json` 存 61 枚 Fluent 图标路径，`build-night.sh` 只把二者与页面脚本拼起来，图标路径只在带 `@icons` 标记的脚本里嵌入。

`night-spec.js` 在 `20 · 夜光 · 规范` 页建「Night」变量集合（15 个颜色、10 个圆角间距尺寸）、10 个文字样式、5 个效果样式与规范板（颜色身份、字体、形状与光、语音输入三种用法、动效）；`night-icons.js` 在 `21 · 夜光 · 组件` 页把图标建成 `Icon/*` 组件，已有的不重建；`night-comp1.js`（对话核心：圆钮、语音坞、气泡、成绩芯片、顶栏等）、`night-comp2.js`（按钮、表单、玩法、会话、复盘读数）、`night-comp3.js`（语块、盲测、额度、设置、键盘）建组件集；`night-a.js` 到 `night-f.js` 在 `22 · 夜光 · 界面` 页按入口、对话与语音、过场与切换、复盘、语块、我与设置六排摆 30 套 360×792 视图，全部由组件实例拼装。

不透明的令牌色自动绑定到变量；半透明浅底只记色值，因为绑了变量的 paint 落到节点上透明度会被重置。按钮图标层默认隐藏，基座开头关掉 `skipInvisibleInstanceChildren` 才找得到它。组件集重建会删掉旧主组件，所以改了组件脚本之后要把界面六排一起重跑。

```bash
./build-night.sh night-spec "规范"      # 变量与样式先建，后面的脚本才能绑定
./build-night.sh night-icons "图标"
./build-night.sh night-comp1 "组件 1"   # comp2、comp3 同理
./build-night.sh night-a "入口"         # night-b … night-f 同理
```

Figma 远端 MCP 连续调用会返回 429，两次构建之间留 25 秒左右。
