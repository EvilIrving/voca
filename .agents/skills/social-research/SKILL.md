---
name: social-research
description: "用 adb 读安卓真机上的小红书、Threads、Instagram，结构化采集搜索结果与互动数据，出各平台的选题依据，并在发布后读回数据复盘。任何产品、任何平台的增长选题、起号、复盘前先读。"
---

# 社交平台真机采样

增长判断只认真机数据。这个技能提供读屏工具、数据口径与报告脚本，平台机制与写作规则放在 `references/`。

## 先读

- `references/platforms.md`：各平台的推荐机制、形态与红线，附实测样本与证据级别。
- `references/account-launch.md`：新号起号与产品首发节奏。
- `references/writing.md`：写出人话，去掉 AI 味。交稿前必须过一遍。

## 工具

所有命令在要沉淀数据的仓库根目录执行，数据落在该目录的 `growth/data/`（可用环境变量 `GROWTH_DATA` 改）。手机已用 `adb devices` 确认连上，各 App 已登录，采样期间手机归 agent 使用。

```bash
S=.agents/skills/social-research/scripts   # 路径按本技能所在仓库调整

python3 $S/xhs.py search "<词>" [--screens 6] [--tab 最新]   # 搜索结果卡片与相关词
python3 $S/xhs.py crawl "<种子词>"... --budget 14             # 按相关词扩词
python3 $S/xhs.py note "<搜索词>" "<标题前 10 字>" [--screens 4]  # 自动翻前 5 屏找帖，读完整正文与评论
python3 $S/xhs.py users "<词>"                                # 用户 tab 的账号与粉丝
python3 $S/xhs.py deep "<词>" --min-followers 500 --max-followers 30000 --top 2   # 逐个进主页读头部与笔记赞数
python3 $S/xhs.py content-profiles "<词>" --top 3 --min-followers 500 --max-followers 30000  # 从综合结果的高赞普通笔记反查作者主页，商业领域词靠它才拿到个人号
python3 $S/xhs.py me                                          # 自己主页的赞数，复盘用

python3 $S/threads.py "<词>" [--screens 6]                    # 搜索结果，每条含赞、回复、转发、分享
python3 $S/threads.py feed --screens 8                        # 首页推荐流
python3 $S/threads.py profile "<词>" --n 3 --skip-suspect     # 从搜索结果点进作者主页读头部、置顶与串文

python3 $S/instagram.py "<话题>" [--count 10]                 # 话题页宫格点进详情，逐条读赞与评论
python3 $S/instagram.py profile "<用户名>" [--screens 3]       # 深链直开主页，读粉丝、简介与宫格形态分布

python3 $S/report.py xhs|threads|instagram|accounts [--data <文件名>] [--since 2026-12-09] \
  > growth/reports/<日期>-<平台>.md

$S/run-worker.sh [--timeout 1200] growth/briefs/<任务>.md [...]  # 目录锁串行调度 pi 手机工作者
```

`report.py` 默认读各平台的 jsonl 全集，按单轮数据复算时用 `--data` 指定文件或 `--since` 限定时间。换调研方向时另存数据文件，避免不同方向混算中位数。

## 机型与网络的坑

- 手机装了小红书分身，深链会弹「选择要使用的应用」，`xhs.py` 已固定选主应用。
- Threads 搜索结果先是骨架屏，脚本会轮询到出现再读，一个词约 45 秒到 1 分钟。简体中文关键词在 Threads 常常没有结果，用繁体或英文。
- 带中文的输入走深链，不用 `adb shell input text`。
- 每个新平台的读屏脚本都从 `uiautomator dump` 开始，不靠截图识字。
- 桌面端已接入 `ego-browser` 时，Threads 搜索（`serp_type=default` 与 `serp_type=recent`）、Threads 个人主页（可从 `og:description` 拿到安卓端不显示的总串文数，并读精确发帖时间）以及 Instagram 公开主页粉丝数都可以直接在网页端并行采集，不占用手机。

## 指挥 pi 工作者做采样

采样和读账号是重复劳动，交给 pi 里配置好的便宜模型做，自己只看汇总，省 token。所有手机任务统一走 `scripts/run-worker.sh`，它通过 `/tmp/phone_research.lock` 目录锁保证串行互斥，并在独立进程组超时后整组清理子进程，杜绝多路争抢手机或残留进程。

```bash
.agents/skills/social-research/scripts/run-worker.sh --timeout 1200 \
  growth/briefs/<任务1>.md [growth/briefs/<任务2>.md ...]
```

- 任务书写在 `growth/briefs/`，必须自成一体：先读哪些文件、可用命令、硬约束、要做的步骤、报告落点与「读不到就写未读到」。
- 手机只有一台，一律由 `run-worker.sh` 串行排队，不要用 `pgrep -f` 探测 `pi` 进程（`pi` 运行时会改写进程名），运行期间也不要手动操作手机。
- 一个任务书只放一个目标，步骤不超过 3 步，要求每完成一批就立刻落盘更新报告，避免超时丢进度。判断完成看报告文件内容，不看进程退出码。
- 不让工作者做的事：登录、关注、点赞、评论、发布、处理验证码、删除 `growth/data/` 已有记录。
- 任务书里附上已知读屏坑（见 `account-research.md`），交回的报告随机抽查 2 条对照 `growth/data/` 原始记录，对不上就打回，读不出来的部分如实写进「没做到」。

## 怎么做有效研究

刷是看不出东西的。每一轮研究开始前，先写一句要回答的问题，例如「这个赛道里赞数高的帖子靠什么」，做完能回答就停。

1. 用关键词定向搜，不刷推荐流，不连续上滑看视频。只有一类场景允许看推荐流：确认某个平台的形态在最近一周的分布。
2. 搜到的赞数最高的 5 到 10 条，读完整正文，看评论，找它为什么起量：有没有补充句，有没有留口子，是不是系列，开头一句怎么写。
3. 把一个词下面的赞数中位数和最高值分开看。中位数高说明整个池子有人看，最高值高但中位数低说明只有个别账号能吃到。
4. 机制类的问题用桌面搜索验证，标注来源数量与证据级别，一篇博客的说法不当结论。
5. 对账号级的问题（新号怎么起来的）打开 3 到 5 个账号的主页，看粉丝量、最近 10 条的赞数分布，找「粉丝少但单条很高」的账号，它们的写法才可复制。
6. 每轮结束写进 `growth/reports/`：回答了什么问题，依据哪几行数据，哪些还是猜测。

## 采样纪律

1. 一个方向至少 10 个词、每个词 5 屏以上才下结论，样本少于 8 条的特征不下结论。
2. 先看数据再写内容，选题与钩子必须能指到报告里的一行数字。
3. 对标账号先背调是不是官方矩阵或投流号，再决定能不能学（见 platforms.md 的小红书条目）。
4. 数据与结论分开：`growth/data/` 是原始材料，不进版本库；`growth/reports/` 是汇总，进版本库。

## 发布

发布不在本技能里自己写，复用现成的：

- 小红书、Threads、Instagram、即刻、X、公众号的发布脚本在 `swift-daily-oracle/.agents/skills/autopilot/scripts/`（`auto-xhs`、`auto-threads`、`auto-ins` 等），默认只演练，加 `--publish` 才真发，小红书支持 `--schedule "MM-DD HH:MM"` 定时。
- 脚本卡住时，用 `kotlin-voca/.agents/skills/android-device-testing/scripts/android-drive.sh` 的 `state`、`el`、`tap <名字>`、`press <x> <y>`、`shot` 读屏与点击。它里面的 `press` 用 80ms 稳定按压，比 `input tap` 少丢点击；`install` 能处理 vivo 的安装拦截框。它的 `launch` 与页面识别是 Voca 专用，别用在别的 App 上。
- 发布前后都用控件树核对，不盲发。发布前必须有用户的明确授权。

## 不做的事

不替用户登录，不处理验证码，不批量互动，不自动点发布。发布前交用户确认。
