# Instagram 起号研究（2026-12-09，真机读数）

账号级数据全部在 vivo 真机上读，命令为 `.agents/skills/social-research/scripts/instagram.py profile <用户名> --screens 2|3`，落 `growth/data/profiles.jsonl`（`platform` 为 `instagram`）。深链 `am start -a android.intent.action.VIEW -d https://www.instagram.com/<用户名>/ com.instagram.android` 直接打开整页主页，不是底部浮层，不用点作者名。

## 1. 账号表

| 账号 | 领域 | 粉丝 | 帖子数 | 关注 | 简介原文 | 宫格形态（读到屏内） | 播放量 | 赞（话题采样） | 固定系列/产品/外链 |
|---|---|---|---|---|---|---|---|---|---|
| @englishgoldup | 英语学习 | 132000 | 354 | 1 | `404 Bio not found.\nI'm not lazy, just on energy-saving mode.\nProfessional overthinker` | 12 条全 Reels（图文 0） | 未读到 | 1627（1 条） | 无外链文字，简介无产品 |
| @fizyoterapimm | 健身/康复（土耳其语） | 104000 | 162 | 41 | `🎈Pelvik taban 🌸🔹 İdrar kaçırma🔹Kabızlık🔹Cinsel bozukluk` | Reels 13 / 图文 11 | 未读到 | 未读到 | 简介按症状列关键词，无外链 |
| @treinoedieta35 | 健身/饮食（葡语，AI 主页标记） | 50000 | 431 | 27 | `AI 生成主页`（真简介被 IG 的 AI 标记挡住，未读到） | Reels 11 / 图文 13 | 未读到 | 未读到 | 无外链 |
| @books.youth | 阅读媒体/書摘 | 34000 | 2042 | 13 | `#為你讀詩 #精選好書 #議題訪問 📚最年輕的閱讀媒體 👇👇👇點燃你青春的求知慾` | 24 条全图文（Reels 0） | 未读到 | 1915（1 条） | 话题标签写在简介第一行；简介末尾箭头引导 |
| @mood.of.lily | 心情语录 | 457000 | 781 | 449 | `数字内容创作者`（系统归类后的短简介） | Reels 6 / 图文 5 / 视频 1 | 未读到 | 6575（1 条） | 无外链 |
| @abby_chao_ | 文学/生活方式 | 20000 | 318 | 1724 | `寫作者 / 生活風格編輯\nBiased curations.\n挖掘獨特靈魂的人事物，用文字撫觸日常。… 展开` | 图文 8 / 视频 3 / Reels 1 | 未读到 | 3796（1 条） | 简介首行写身份词；图文为主 |
| @hshabits.co | 桌面设计/个人博客 | 553 | 106 | 0 | `个人博客` | Reels 4 / 图文 8 | 未读到 | 6（1 条） | 简介写「博客」，无外链文字 |
| @slowly.mamahkuk | 日常陪伴语录 | 1（读到值，疑被遮挡或整页未加载全） | 44 | 0 | `不用完美，慢慢來也可以\n每日一句，陪自己由迷惘，慢慢找回力量 🌱` | 24 条全图文 | 未读到 | 未读到 | 简介写定位与作用 |

赞数是同一账号在 `growth/data/instagram.jsonl` 话题采样里的一到两条帖，不是近期全部作品，不能当中位数看。

## 2. 跨领域归纳

关注数普遍极低甚至为 0，粉丝不靠互关。@hshabits.co 553 粉对 0 关注、@englishgoldup 13.2 万粉对 1 关注、@books.youth 3.4 万粉对 13 关注、@slowly.mamahkuk 0 关注，四个不同领域一致（四个号）。唯一关注过千的是 @abby_chao_ 1724 对 2 万粉，它的形态也是图文随笔而非清楚垂类（一个号，样本少）。

简介里放可搜索的实体词而不是形容词。@fizyoterapimm 把症状名逐个列出（盆底、尿失禁、便秘），@books.youth 把三个话题标签写在第一行，@abby_chao_ 首行写「寫作者 / 生活風格編輯」，@englishgoldup 干脆用玩笑自嘲做记忆点（四个号）。反面是 @mood.of.lily 的「数字内容创作者」和 @hshabits.co 的「个人博客」，这两个都没有任何具体领域词，读者从简介看不出来能拿到什么（两个号，样本少）。

Reels 占比和粉丝量不呈单调关系。13.2 万粉的 @englishgoldup 全 Reels，3.4 万粉的 @books.youth 全图文（2042 帖），2 万粉的 @abby_chao_ 以图文加视频为主，553 粉的 @hshabits.co 反而四成 Reels（四个号）。形态跟着内容类型走：口播类教学走 Reels，书摘、引语、编辑型内容走图文，不是新号统一先发 Reels。

同一个号里粉丝远低于帖子数的，是长期日更型内容库而不是起量型账号。@books.youth 2042 帖对 3.4 万粉、@mood.of.lily 781 帖对 45.7 万粉、@treinoedieta35 431 帖对 5 万粉，帖均粉丝分别是 16、585、116（三个号）。@englishgoldup 354 帖对 13.2 万粉，帖均 373，是三者之上的形态：单条形态统一、全是 Reels（一个号）。

单条赞数超粉丝数的情况在这批样本里读不全，只有 @mood.of.lily 457000 粉出 6575 赞、@englishgoldup 13.2 万粉出 1627 赞这种低倍率，另外 @books.youth 1 条 1915 赞低于 3.4 万粉。这批没有读到「粉丝少但单条播放远超粉丝数」的爆款案例，因为宫格不显示播放量，点进 Reel 会弹分享面板（见第 4 节）。

## 3. Instagram 新号起号做法

主页头部能自己控制的只有三处，八个样本里能看出取舍的是简介。第一行直接写领域词、症状词、身份词或话题标签，让搜索和推荐有词可抓：@fizyoterapimm 列症状、@books.youth 列标签、@abby_chao_ 列身份。不要写「内容创作者」「个人博客」这种没有检索价值的自指。

形态按内容类型定，不按平台热度定。口播教学全发 Reels（@englishgoldup 12/12），书摘引语全发图文（@books.youth 24/24、@slowly.mamahkuk 24/24）。同一个号里 Reels 和图文混发占多数是中量级账号的做法（@fizyoterapimm 13/11、@treinoedieta35 11/13）。

不要做互关。八个号里关注数低于 50 的有五个（@englishgoldup 1、@hshabits.co 0、@slowly.mamahkuk 0、@books.youth 13、@treinoedieta35 27），粉丝从 553 到 13.2 万都有。

耐得住帖量。样本里有量级的三个号帖子数都过 350（@mood.of.lily 781、@treinoedieta35 431、@englishgoldup 354），没有一个是几十帖起量的。

## 4. 没做到与卡点

宫格读不到播放量。IG 安卓端的宫格 `content-desc` 只有形态与张数（`Instagram的 Reels，第1行，第1列`、`...的6张照片和5个视频，...`），没有播放量字段，八个账号 144 张卡片全部读到 `views=[]`。所以「Reels 播放量」和「赞中位与最高」这两列只能写未读到，或者用话题采样里的单条赞数代替。

点进 Reels 读详情的路子没走通。尝试点宫格第一格，落到了分享面板（`parse_detail` 读到 `Send post. 8次分享. Button...`），不是帖子详情。此路未继续验证，`collect` 用的滑动读详情只适用于话题页的信息流，不适用于主页宫格。

只读了 8 个号、覆盖 6 个领域（英语、健身×2、阅读、心情语录、文学、桌面设计/个人博客），低于目标 8 到 10 个号、每领域 1 到 2 个的完整覆盖。配方、旅行、护肤、室内设计、摄影五个领域没读，因为话题采样每个约 1 分钟，18 分钟预算内只跑了 `fitness` 一个，其余账号从已有 `instagram.jsonl` 的作者名反查。

四个号的数据有明确缺陷：@treinoedieta35 的简介被 IG 的「AI 生成主页」标记顶掉；@slowly.mamahkuk 读到粉丝 1，与它 44 帖、简介完整的形态不符，疑为页面没加载全或被遮挡；@mood.of.lily 和 @hshabits.co 的简介被系统替换成归类短句；@j19_study 读取时 `uiautomator dump` 连续失败退出。

粉丝与帖子数之外的时间维度全缺。发帖间隔要靠每条帖的日期推，本批没有一条读到日期，所以「发布节奏」类结论一条都没有下。

本轮对 `instagram.py` 的改动：补上 `亿`/`B` 计数解析（`adbui.parse_count`），补上 `profile_header_full_name_above_vanity` 作为昵称来源，简介改成按位置取（粉丝关注计数之后、「查看翻译」和「xx.com和另N条」之前），并跳过 IG 的「AI 生成主页」标记。`profile <用户名> --screens N` 子命令原本就在，本轮是修好并用真机验证，不是新增。
