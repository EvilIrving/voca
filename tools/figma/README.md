# Figma 画板生成脚本

`Voca` 画板（fileKey `6br1NEidzHTn39lmijberV`）由以下脚本生成，重跑即幂等重建对应页面，不留残稿。

`lib.js` 是构件助手，包含令牌、`frame` / `t` / `icon` / `comp` / `inst`；`fluent-compact.js` 存微软 Fluent System Icons 的 path 数据，`icon()` 从这里取图（与安卓侧 `tools/gen-icons.mjs` 共用同一份图标表）。上面两个是所有脚本的前置。

`components.js` 在 `01 · 组件` 页生成 74 项原子与复合组件（含输入条六态与控件、气泡、评测与生词卡片、抽屉组件、评分角标变体与首屏双箭头等）；`org.js` 在同一页补充 4 个顶栏变体（`Speaker/TopBar`、`/Chat`、`/Named`、`/Review`，两脚本合计 78 项）；`screens.js` 在 `02 · 界面` 页生成 21 套 360×792 视图并全部由组件实例拼装（其中 `10 · 设置` 四帧尚未同步到安卓现行的四组配置与托管服务布局）；`drawer.js` 在 `侧边抽屉交互原型` 页生成收起、半程、展开三态与参数看板；`tokens.js` 生成 `00 · 规范` 页，`spec.js` 生成输入条规范卡，`reveal.js` 生成朗读流光规范卡，`grow.js` 生成气泡生长规范卡。画板另含独立页面 `04 · 邮件模板`（`297:2`，含 `Email/BrandLockup` 组件与桌面 600 px / 移动 360 px 验证码邮件预览），不属于上述脚本管理范围，重跑脚本不会改动该页。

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

执行顺序为 `components → org → screens → drawer → tokens → spec → reveal → grow`，下游脚本按组件名查找实例，缺前置会直接退出；`tokens` 按 `SPK` 前缀清页，`spec`、`reveal` 与 `grow` 排在它之后执行。`build.sh` 通过 `swift-daily-oracle/tools/figma-mcp/run.py` 直连 Figma 官方 remote MCP，需提前配置个人访问令牌。

插件 API 注意事项：Auto Layout 帧先 `resize` 会把对应轴锁为 FIXED，应先设 `layoutMode` 再 `resize`，需要 hug 时最后把对应轴设回 AUTO；绝对定位子节点先写 `layoutPositioning` 再写 x/y，普通帧子节点直接改坐标即可；实例内部无法覆盖节点旋转（`relative-transform` 会报错），开合方向通过组件变体里的不同指向图元实现；菜单实例里的选项文字、字体与字号可逐条覆盖。
