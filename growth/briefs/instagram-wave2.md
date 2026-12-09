你是增长研究员，在 /Users/actor/Documents/code/kotlin-voca 工作。手机已用 adb 连好，Instagram（包名 com.instagram.android）已登录，手机网络正常。你必须在 18 分钟内收尾并写好报告。

## 先读
只读 `.agents/skills/social-research/scripts/instagram.py` 与 `.agents/skills/social-research/references/account-research.md`。

## 约束
- 手机一次只执行一个命令，绝对不要删除 `growth/data/` 里的任何已有记录。
- 不点关注、不点赞、不评论、不发帖、不登录、不处理验证码。不输出任何密钥。
- 每做完一批立刻写入报告，不要攒到最后。

## 第一步：验证并补上读主页命令（最多 5 分钟）
先用 `adb shell am start -a android.intent.action.VIEW -d "https://www.instagram.com/instagram/" com.instagram.android` 验证深链是否直接打开整页主页。用 `adb shell uiautomator dump` 看头部（名称、帖子数、粉丝数、简介、外链）和宫格（类型与 Reels 播放量）。
若深链可用，在 `.agents/skills/social-research/scripts/instagram.py` 里加上 `profile <用户名> --screens 3` 子命令，把头部和宫格写入 `growth/data/profiles.jsonl`（`platform` 为 `instagram`），并先用 1 个小号验证通过。若深链不通或读不到，最多换 2 种方式（例如应用内搜索用户名），仍不通就直接把卡点写进报告并结束。

## 第二步：跨领域读 8–10 个已起量小号（至少 6 个领域）
先从已有 `growth/data/instagram.jsonl` 里挑，或用 `instagram.py <话题> --count 5` 从下面话题里找粉丝 1000 到 30 万的个人/小账号（跳过明星、官方大牌）：
`fitness`、`recipes`、`travel`、`skincare`、`studygram`、`interiordesign`、`photography`、`dailyquote`
每个领域读 1 到 2 个号，每读完 3 个立刻看输出，有空数据或错页就停手换下一个。

## 第三步：写报告
写入 `growth/reports/2026-12-09-instagram-起号研究.md`：
1. 账号表：账号、领域、粉丝、帖子数、简介原文、宫格 Reels/图文比例、播放量或赞中位与最高、有无固定系列、有无产品或外链、粉丝少但单条播放远超粉丝数的爆款案例。
2. 跨领域归纳：共同做法、个别现象、每条结论后标出依据的账号，样本少于 3 个标注「样本少」。
3. 一页「Instagram 新号起号做法」：只写有依据的动作。
4. 没做到与卡点：如实记录。

数字用读到的原值，读不到写「未读到」，不编造，短句平实。全部做完后，最后一行只回复报告路径。
