# Voca

Voca 是一款专为英语口语进阶设计的双端原生口语客户端，覆盖开源 Android 端与 iOS 端（官网：[voca.onecat.work](https://voca.onecat.work)，产品概念与习得机制见 [docs/design/concept.md](docs/design/concept.md)，现行实现与视觉规范见 [docs/design/product.md](docs/design/product.md)）。项目源于个人日常高频练习的真实诉求：拒绝死记硬背单词书与语法条文，通过每天三十分钟的真实语境交流逐步提升到地道流利表达，解决通用语音交互频繁抢话打断构思、商业口语软件年费捆绑且提示词与规则封闭等问题。

---

## 核心问题与解决思路

### 1. 解决思考停顿被抢话的交互困境
非母语表达时往往需要十秒甚至更长时间构思句式与挑选词汇。通用大模型的全双工实时语音与商业软件内置的静默感应（VAD）通常在一至三秒静音后就误判为发言结束并提前切入，打断表达节奏。Voca 放弃全自动断句，采用手动控制收音起止的回合制交互，给练习者充裕的构思时间；同时支持中英混说，卡壳或想不起词时可以直接夹入中文，由陪练顺着意图给出自然的英文回应。

### 2. 摆脱商业口语应用的高昂溢价与封闭规则
主流商业口语应用普遍采用每年数百元的订阅制，把模型推理、运营与声学评测打包加价。个人每天三十分钟对练直接调用各家供应商的公开接口，每月接口费用很低。Voca 坚持本地客户端架构，不设会员体系，默认自带密钥（Bring Your Own Key）直连各大模型与语音服务商；系统提示词与全局记忆全部透明开放，随时可以查看和修改。

### 3. 数据安全与隐私自主掌控
所有敏感接口凭证经 Android Keystore 硬件加密后只留在设备本地；全部对话历史、录音音频与生词库都持久化在本机数据库与私有目录。默认走自带密钥直连，请求直达服务商，不经过中间服务器；设置页顶部提供可选的托管服务入口，显式启用后语音识别、对话与分析、语音合成和发音评测统一经托管网关转发，由网关代持服务商密钥并按用量扣除 Credits，聊天记录、录音与生词仍只写本机。不开托管就不经过任何中间服务器。

---

## 产品体验与功能

### 1. 直达开口舞台与六种练习玩法
完成首次服务选择后，冷启动直达空舞台，可在自由对练、语块特训、盲测复习、诊断提炼、雅思迁移、台词半句六种玩法之间直接开练；历史会话收在左侧抽屉里，点开任意一条都能接着往下聊，对话请求严格依据当前模型的真实上下文窗口（自带密钥通过 `/models` 与 `models.dev` 同步，官方托管为 100 万 token，窗口未知时不设人为截断）保留完整历史上下文，不设固定轮次上限。界面采用 `#0F0F14` 夜光深底与身份分色（青柠代表用户、紫光代表陪练、粉色代表发音、薰衣草代表语法）。用户发言气泡下沿挂载发音与语法成绩芯片及就地重述卡，点击呼出半屏评测面板；助手气泡配实时紫光描边与逐词青柠高亮，下方常驻朗读、译文、收藏、复制与一键收入语块库动作。

### 2. 贴合手感的回合制语音坞
底部夜光语音坞与中心悬浮圆钮内建确定性五态手势状态机：
- **按住即录**：按住中心青柠圆钮满 190 毫秒展开为按住说态，中置收音计实时跳动电平并显示录音计时；
- **滑出作废**：按住态手指滑出圆钮半径（68 dp）切换警示红提示，松手当场作废；
- **短按免手持**：短按圆钮不足 190 毫秒直接进入最长 5 分钟的免手持长说态，外圈进度环在剩余 30 秒切换琥珀色提醒；
- **暂停试听与转文字草稿**：免手持录音时可随时暂停回放紧凑振幅时间轴，或一键转成文字草稿校对后再发送。

### 3. 多维半屏评测抽屉
点击用户气泡右下角的综合分角标呼出半屏评测抽屉，呈现本轮表达的完整诊断：
- **原声复听与逐词对照**：回放本轮录下的真实原声，并随当前改写档位用删除线标出被调整的原句词汇；
- **双列分值与通栏语法讲解**：分别给出音素级发音分与语法分，通栏卡片讲清语病原因与用法规律；
- **音素级声学偏误定位**：基于国际音标标出读错的词与具体音素问题；
- **双档位母语者改写与声学跟读**：提供「地道表达」与「高级表达」双版本，高亮对应改写词汇并支持直接朗读；改写卡内置「跟读」声学练习胶囊，点击开录、点「停止」后复用本地录音与已配置发音评测引擎对照当前改写句即时返回分值、准确度/流利度/韵律摘要与首条音素建议，底部左侧为「继续对话」、右侧为「收进生词本」。

### 4. 语境生词库、静默回收与语块盲测
不做孤立词汇列表，生词库只沉淀对话中真实出现的高价值语块与搭配：
- **完整语境沉淀**：每张词卡记录词形、国际音标、一句中文释义与对话中的真实英文例句，例句中的目标搭配高亮标出，底层同步追踪语体、掌握度（待激活、提示后用出、已主动掌握）与复现次数；
- **神经语音朗读**：调用已配置的语音合成服务朗读例句（例句为空时朗读单词），不退回系统机械语音；
- **自由对话静默回收与语块盲测**：自由对练开段自动静默引入最多 3 条待复习语块引导跨场景自然复现（已主动掌握的语块冷却 3 天）；生词库顶栏右侧提供「语块盲测」入口，直接开启新会话并由陪练主动抛出无提示生活场景，用户命中目标语块后自动区分主动产出与提示后用出并推进掌握度；
- **复习状态归类**：依据收录时间、掌握度与复现次数分成「今天」「待复习」「全部」三档筛选并显示条数，支持左滑删除与 5 秒内撤销。

### 5. 四组独立供应商配置、托管充值与打卡热力图
- **四组独立装配与连通探测**：语音识别、对话与分析、语音合成、发音评测各配各家，凭据按供应商分开存放，清除一家不影响同组其他家；设置页内置四路轻量连通性测试，并在同组配置了多家时支持自动回退；
- **可选托管与支付宝 AI 付充值**：设置页顶部「账号」卡片提供邮箱验证码登录，新账号即赠 200 Credits 免费试聊，登录后直接展示余额、官方托管 / 自带密钥模式切换与四档按量额度包（体验口语 0.90 元 / 基础口语 10 元 / 进阶口语 27 元九折 / 畅学口语 85 元八五折）；
- **练习热力图与关于页**：设置页展示 26 周 × 7 天的练习热力矩阵，基于每轮真实录音时长归并统计每日活跃度，点击单格可查看当日日期与练习时长；底部提供意见反馈、诊断日志上传、检查更新以及用户协议与隐私政策。

---

## 二语习得与认知科学机制

完整理念与后续演进规划见 [docs/design/concept.md](docs/design/concept.md)：

- **动态可理解性输入（Comprehensible Input, i+1）与低焦虑环境**：日常口语绝大部分依赖高频词汇的组合调用。Voca 引导陪练依据对方当下的实际流畅度动态维持略高于当前水平的纯口语输入，遇理解困难时先用更浅显的英语配合具体生活画面换种说法，仅在明确需要时补充简短中文，把阅读记忆里的被动词汇逐步转化为口语主动表达。
- **语块习得（Lexical Chunks）、静默回收与盲测**：拒绝孤立背词。对话中提炼的高价值语块连同真实原句收进生词库并记录掌握度与复现次数；自由对练开段静默将最多 3 条待复习语块带入上下文，推动目标搭配在不同场景下自然重现，也可从生词库顶栏直接进入「语块盲测」进行无提示主动提取。
- **单点自然重述、即时声学跟读与跨会话音素记忆**：对话中不中断节奏，也不在回复末尾附加书面点评；陪练遇到明显语病或中式表达时每轮最多选取一处用自然英语顺口重述，并在合适时邀对方用自己的话重说一句；完整的逐词对照、中文语法讲解、双档改写与改写句声学跟读留在独立评测抽屉；每日全局记忆同步汇总对话、语法评测与声学音素偏误，持续跟踪口语水平与高频弱项。

---

## 架构设计

产品架构纵向划分为交互体验层、学习闭环层、核心业务能力层以及供应商与本机安全层，将回合制口语交互与二语习得流程收束在清晰边界内。

```mermaid
flowchart TD
    subgraph L1["1. 交互体验层"]
        ChatScreen["主对话舞台（夜光深底 / 六种玩法 / 流式逐词高亮 / 双项成绩芯片）"]
        InputControl["手势语音坞（按住即录 / 滑出作废 / 短按免手持 / 暂停试听与转文字草稿）"]
        ReviewSheet["半屏评测抽屉（原声复听 / 逐词对照 / 音标偏误 / 双档改写与跟读）"]
        VocabBook["语境生词库（真实例句 / 搭配高亮 / 例句朗读 / 语块盲测）"]
        Dashboard["设置与成长中心（托管入口 / 四组独立配置 / 26 周热力图）"]
    end

    subgraph L2["2. 学习闭环层"]
        Buffer["手动构思缓冲（取消自动断句抢话，保留充裕思考停顿）"]
        CI["动态可理解性输入（随流畅度自适应 i+1 纯口语对话）"]
        Recast["单点自然重述与跟读（对话顺口重述，抽屉逐词对照与声学跟读）"]
        Spaced["语块主动回收（静默带回待复习语块 / 语块盲测 / 掌握度追踪）"]
        DualMemory["跨会话记忆（每日汇总对话、语法评测与音素偏误，持续跟踪弱项）"]
    end

    subgraph L3["3. 核心业务能力层"]
        TurnPipeline["回合管线（整段语音识别 → 流式文本回复 → 边出字边合成播放）"]
        AcousticHub["声学评测引擎（国际音标对齐、音素偏误定位、韵律打分）"]
        TextHub["异步文本分析（语法校验、双档母语改写、语境搭配提取）"]
        MemoryHub["记忆调度中枢（MemoryLedger 增量改写、字数上限、设置页可编辑）"]
        AssetHub["本地资产管理（会话续聊、真实开口时长归并、生词复现追踪）"]
    end

    subgraph L4["4. 供应商与本机安全层"]
        AsrVendors["语音识别（千问 / 豆包 / 腾讯云 / Gemini / OpenAI）"]
        TtsVendors["语音合成（千问 / 豆包 / 腾讯云 / Gemini / OpenAI / Azure）"]
        AssessVendors["发音评测（微软 Azure / 腾讯智聆 / 科大讯飞）"]
        TextVendors["对话与分析（DeepSeek / 千问 / Gemini / OpenAI / Kimi / GLM / 自定义）"]
        PrivacyVault["本机存储与安全（自带密钥直连 / 硬件密钥加密 / 聊天录音生词本地化 / 可选托管转发）"]
    end

    L1 --> L2
    L2 --> L3
    L3 --> L4
```

### 业务分层剖析

- **交互体验层**：冷启动直达开口舞台，夜光深底配合身份分色让焦点集中在声音与表达上；手势语音坞让练习者完全掌握开口与结束时机，评测与语块库以抽屉和独立页面承接，不打断主对话流。
- **学习闭环层**：把二语习得机制转化为具体交互。手动回合制保留完整构思停顿；动态可理解性输入（i+1）纯口语对话激发被动词汇；对话里单点自然重述、抽屉里逐词对照讲解并支持改写句声学跟读；语境语块连同原句收进生词库，在自由对话里静默回收并支持专项语块盲测；全局记忆每日汇总对话内容、语法评测与声学音素偏误，让陪练持续记住个人经历与高频弱项。
- **核心业务能力层**：一次收音拆成整段识别、流式文本回复与边出字边合成播放三段，每段失败各自隔离并支持重试；声学评测深入音素与国际音标维度；异步文本分析在后台完成语法讲解、双档改写与生词提取；记忆中枢负责全局画像改写并在设置页开放完整文字编辑；资产层按真实录音时长绘制练习热力图。
- **供应商与本机安全层**：坚持自带密钥与本地优先。四组服务各自独立选配，凭据、历史对话、录音与生词全部保存在本机，默认直连各家接口。托管服务是显式开启的可选转发路径，关闭时不经过任何中间服务器。

---

## 供应商接入

四组服务各配各的，凭据在设置页填写，经 Android Keystore 加密后只留在本机；清除某一家只清那一家，同组里另一个已配置的服务商自动接手。同一份 Azure 语音资源的密钥与区域可以分别供发音评测与语音合成使用，腾讯云的识别与合成在首次升级时自动继承已录入的评测三件套凭据，后续各自独立清除、互不影响。

### 推荐组合

日常练习英语口语，一套均衡省心的配法是：语音识别用千问，对话与分析用 DeepSeek，语音合成用千问，发音评测用 Azure。

语音识别五家都只接收松手之后的整段录音，不维持空闲长连接。千问 `qwen-audio-3.1-asr-flash` 优先接收 OGG/Opus（不可用时退回 16 kHz WAV），中英混说一次转完；豆包 Seed-ASR 2.0（`volc.seedasr.auc`）同样支持 OGG/Opus 与 WAV 单次整段识别；腾讯云混元实时语音识别（`Hy-ASR-3.0-preview`）走 HMAC-SHA1 签名 WebSocket 分片发送 16 kHz PCM 并合并稳态句段；Gemini `gemini-3.5-transcribe` 走单次 `generateContent`；OpenAI `gpt-transcribe` 走 multipart 上传 16 kHz WAV。五家都按上传音频计费，每天练半小时的接口费用很低。

语音合成六家按同一套接口输出 24 kHz 单声道 16 位 PCM。千问 `qwen-audio-3.1-tts-flash` 走百炼 `inference` 双向 WebSocket，内置龙安环、龙安灵心、许南川、龙安洋四把双语音色；豆包 `doubao-seed-tts-3.0` 走全双工 WebSocket，内置 Lisa、Tim、Stokie、小何、云舟五把 3.0 音色；腾讯云 `stream_wsv2` 走全双工 WebSocket，内置云晓芙、云小团、云大围三把超自然大模型 2.0 音色；Gemini `gemini-3.8-flash-tts` 与微软 Azure（Ava、Andrew、Emma、Brian 四把 DragonHD 高清神经音色）走分句 REST；OpenAI `gpt-realtime-2.1-mini` 走 Realtime WebSocket 流式接收 24 kHz PCM。主回复朗读、评测改写与生词卡共用这一套配置，没有系统机械语音兜底，未配置凭据时提示前往设置。

发音评测把 Azure 放在默认位：不给参考文本也能评，返回音素级国际音标与韵律分，单次 30 秒上限正好匹配手动回合制的常见长度；F0 定价层每月包含 5 小时实时转写与 50 万字符合成，每天半小时用不满。手上有原文的跟读复述可选讯飞，四项分更细，音素偏误按音节归集，新应用每天免费 500 次，付费合千次 27 到 42 元。需要自由说或较长录音可选腾讯，录音模式单段上限 60 秒、后付费每次 0.005 元，句子模式返回音素与国际音标。

对话与分析用 DeepSeek 很省心：模型清单接口直接返回上下文窗口、输出上限与思考档位，中文语法讲解与地道改写都准确，单价在几家里偏低。追求更快的首字响应可选 Gemini Flash 或千问 Flash。

### 微软 Azure 语音

在 https://portal.azure.com 开通账号并绑定一张国际银行卡完成身份校验，创建 Foundry Tools 下的语音资源，定价层选 F0 即可获得每月 5 小时实时转写与 50 万字符神经语音合成。资源的「密钥和终结点」页提供两把密钥与 Location，设置页两格填写密钥与 API 区域短名（如 `eastasia`、`eastus`、`japaneast`，门户概览里的 Location 显示的是 `East Asia` 这种全称）。

短音频评测一次 POST 送完整段：地址拼成 `https://<区域>.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1?language=en-US`，密钥放 `Ocp-Apim-Subscription-Key` 头，评分参数是 Base64 编码的 JSON，放 `Pronunciation-Assessment` 头，包含参考文本、百分制、音素粒度、综合维度与韵律开关。16 kHz PCM 加上 44 字节 RIFF 头后整段上传，单次上限 30 秒，超出的末尾部分由客户端截断。微软部分新文档把地址写成资源专属域名 `<资源名>.cognitiveservices.azure.com/stt/...`，本客户端只识别区域式主机名，资源仅提供自定义域名时可换用其他评测服务商。

### 科大讯飞 语音评测流式版

在 https://www.xfyun.cn 注册并完成实名，创建应用后添加「语音评测（流式版）」服务，到服务页 https://console.xfyun.cn/services/ise 获取 AppID、APIKey、APISecret 三项，填入设置页对应三格。新应用默认每天 500 次调用，需要更高额度可在服务页领取试用包或购买套餐。

地址是 `wss://ise-api.xfyun.cn/v2/open-ise`。鉴权将 `host: ise-api.xfyun.cn`、`date: <RFC1123 时间>`、`GET /v2/open-ise HTTP/1.1` 三行拼成原串，用 APISecret 计算 HMAC-SHA256 再 Base64，连同 APIKey 一起打包成 `authorization` 放进 query，本机时间与服务器偏差过大会在握手阶段被拒。

朗读型评测要求提供参考文本，拿不到文本时客户端不发请求。音频为 16 kHz、16 位、单声道 PCM，按 1280 字节一帧、每 40 毫秒一帧连续发送，单次会话不超过 5 分钟。业务参数固定 `ent=en_vip` 与 `category=read_sentence`，参考文本放入 `[content]` 节点并在开头补 BOM，开启 `ise_unite=1` 与 `extra_ability` 两项才会返回四维分值与音素级偏误。

### 腾讯云 智聆口语评测

用 QQ 或微信登录 cloud.tencent.com 完成实名，在 https://console.cloud.tencent.com/soenew 开通并获取账号信息中的数字 AppID（注意不是账号 UIN，填错会返回 `4002` 鉴权失败）以及 SecretID、SecretKey 三项，中英文共用一份额度。计费按调用次数，后付费 0.005 元每次，套餐从 9.9 元 1 万次起，大额档合到 3 元每千次。

本客户端接入的是新版服务（文档号 1774）；同一产品另有基础版（文档号 884）。两者返回码形态不同：基础版返回英文字符串（如 `AuthFailure.AccountUnavailable`），新版返回数字码（如 `4002` 鉴权失败）。凭据不属于新版服务时会收到 `4002` 或 `4003`。

一条 WebSocket 对应一次评测，地址为 `wss://soe.cloud.tencent.com/soe/api/<AppID>`。签名不走云 API 的 TC3：除 `signature` 外的全部参数按字典序拼成「主机加路径加查询」的原串并去掉 `wss://`，用 SecretKey 做 HMAC-SHA1 再 Base64，最后仅对签名值本身 urlencode 回填。参数值在签名阶段保持原样、在请求阶段全部编码，两处时机不同是接口对接最易出错的地方。`timestamp` 单位为秒，`expired` 需大于它且间隔不超过 90 天，`nonce` 取十位以内随机正整数，`voice_id` 每次连接生成一个 UUID。

客户端走录音模式（`rec_mode=1`）：有参考文本时按词数在句子（20 词以内）与段落之间切换 `eval_mode`，无原文时走自由说；严苛度 `score_coeff` 取 `2.5`，引擎固定 `16k_en`。收到 `code=0` 握手回执后将整段 16 kHz PCM 音频一次性作为单个二进制帧发送，紧接着发送 `{"type":"end"}` 文本帧，等到 `final=1` 后断开。录音模式单次上限 60 秒，超出服务端返回 `4014`。国际音标仅在句子模式的参考文本里拼入 `{::cmd{F_IPA=true}}` 时返回，段落与自由说不返回该字段。

### 阿里的两个产品

口语评测位于智能科教内容生成平台（SSECP），控制台在 https://aicontent.console.aliyun.com ，左侧「智能批改」下的「口语评测」。鉴权分两段：服务端先用 `appid` 与 `app_secret` 按 MD5 换取 `warrant_id`，端侧再拿 `warrant_id` 与 AppKey 连接评测通道。评测通道的签名、控制帧结构与音频封装均未公开，官方仅提供端侧 SDK，无法做纯协议直连，因此客户端没有接入这一家，发音评测只保留 Azure、腾讯与讯飞三家。

百炼是另一套体系：API Key 走 `Authorization: Bearer`，端点在 `dashscope.aliyuncs.com`，不提供音素级发音评测接口，密钥与 SSECP 不互通。百炼 API Key 在本客户端用于千问语音识别（`qwen-audio-3.1-asr-flash`）、千问对话与分析以及 `qwen-audio-3.1-tts-flash` 语音合成，在 https://bailian.console.aliyun.com 获取。

### 语音识别、语音合成与对话分析的密钥

语音识别支持千问、豆包、腾讯云、Gemini 与 OpenAI 五家。千问识别走 `https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation`，使用百炼 API Key；豆包在 https://console.volcengine.com/ark 开通，走 `https://openspeech.bytedance.com/api/v3/auc/bigmodel/recognize/flash`，鉴权头为 `X-Api-Key`；腾讯云使用 AppID、SecretID、SecretKey 三件套，走 `wss://asr.cloud.tencent.com/asr/v2/<appid>`；Gemini 在 https://aistudio.google.com/apikey 获取密钥，走 `generateContent`；OpenAI 在 https://platform.openai.com/api-keys 获取密钥，走 `/v1/audio/transcriptions`。

语音合成支持六家：千问 `qwen-audio-3.1-tts-flash` 走 `wss://dashscope.aliyuncs.com/api-ws/v1/inference`；豆包 `doubao-seed-tts-3.0` 走 `wss://voice.cn-beijing.volces.com/api/v3/text-to-speech/{voice_id}/streaming-input`；腾讯云 `stream_wsv2` 走 `wss://tts.cloud.tencent.com/stream_wsv2`；Gemini 走 `generativelanguage.googleapis.com` 的 `gemini-3.8-flash-tts`；OpenAI `gpt-realtime-2.1-mini` 走 `wss://api.openai.com/v1/realtime`；Azure 走 `https://<区域>.tts.speech.microsoft.com/cognitiveservices/v1`，填入密钥与区域两格。

对话与分析的端点已经预置，填入 API Key 即可使用：OpenAI 走原生 Responses API（`api.openai.com/v1/responses`）、Gemini 走原生接口（`generativelanguage.googleapis.com/v1beta`，`x-goog-api-key` 头）、DeepSeek（`api.deepseek.com/v1`）、千问（`dashscope.aliyuncs.com/compatible-mode/v1`）、Kimi（`api.moonshot.cn/v1`）与 GLM（`open.bigmodel.cn/api/paas/v4`）走对话补全协议，另有自定义端点一行可自由填写地址（以 `/responses` 结尾自动走 Responses 协议）、鉴权方式与附加头。保存密钥后自动拉取该服务商的模型清单，列出实际可用的对话模型。

账号与托管服务位于设置页最上方，官方网关地址 `https://voca-api.onecat.work` 内置在客户端中，勾选用户协议与隐私政策后通过邮箱验证码登录即可使用（iOS 端同时支持 Sign in with Apple，同一邮箱在 Android 与 iOS 共享账号与 Credits 余额）。登录后由独立后端 `voca-server` 代持各家密钥并按用量实时回写 Credits：新账号一次性赠送 200 Credits，提供五把豆包 3.0 托管音色（Lisa、Tim、Stokie、小何、云舟），服务端通过环境变量配置各段主备顺序（默认语音识别豆包回退千问、对话与分析 DeepSeek 回退千问、语音合成豆包回退千问、发音评测腾讯智聆）。卡片内直接提供官方托管与自带密钥模式切换：Android 端线上支持支付宝 AI 付四档不过期额度包（体验口语 0.90 元 / 150 Credits 限首购一次，与标准额度包 10 元 / 27 元九折 / 85 元八五折）及兑换码充值，付完跳回应用自动静默同步余额；iOS 端面向中国大陆以外 App Store，仅提供 StoreKit 2 自动续期月卡（轻练月卡 1,200 Credits / `$2.99`、高频月卡 3,200 Credits / `$6.99`、畅练月卡 10,000 Credits / `$19.99`，服务端离线验签 Apple Root CA - G3 证书链并处理 App Store Server Notifications v2 回调）。单轮中途余额归零仍完整放行剩余朗读与评测；启用托管时四组能力统一经托管网关转发，停用或未登录时全部回到自带密钥配置；聊天记录、录音与生词在两种模式下均只写本机。

---

## 技术栈与开发指南

- **平台与开发语言**：双端原生开发。Android 位于 `android/`，采用 Kotlin 配合 Jetpack Compose 声明式 UI，由 `AppContainer` 按需惰性装配依赖，`VocaRouter` 管理页面路由与 `voca://` 深链，`OverlayHost` 统一承载弹窗与协议文档浮层；iOS 位于 `ios/`，采用 Swift 5.9 与 SwiftUI（`iOS 18.0+`，`ios/project.yml` 经 XcodeGen 生成工程），本地用 `libsqlite3` 与 Keychain 持久化，支持 StoreKit 2 订阅与 Sign in with Apple。
- **音频管线**：Android 经 `AudioRecord`、iOS 经 `AVAudioEngine` / `AudioToolbox` 统一以 48 kHz 单声道采集并封成 OGG/Opus 供语音识别上传（OpenAI、腾讯云混元或无编码器时退回 16 kHz 录音），同一路降采样到 16 kHz 供人声检测与发音评测，并保留 24 kHz 本地音频用于原声复听；下行语音合成统一输出 24 kHz PCM16，边收边播。
- **状态驱动与容错**：回合生命周期收敛于单一确定性状态机 `TurnFlow`，网络回调与主线程会话标识原子互斥；主界面职责拆分为 `HostedAccountController`、`PlaybackController`、`SegmentController`、`SettingsController` 与 `VocabController`；底层由 `ProviderRegistry`、`FallbackAdapters`、`ProviderProbe`、`VocaNet`、`NetworkMonitor` 与本机 `CrashGuard` / `Telemetry` 支撑。
- **官网与托管后端**：`site/` 存放官网宣传页、用户协议与隐私政策静态文件，发布于 https://voca.onecat.work ；托管后端 `voca-server` 部署在腾讯云上海轻量服务器（systemd `voca-api.service` + Caddy HTTPS `https://voca-api.onecat.work`），具体部署与运维见 `voca-server/README.md`。
- **构建、测试与 CI**：Android 执行 `tools/gate.sh` 校验仓库卫生、编译 debug、运行单元测试并检查 release 干净性，`tools/gate.sh --full` 额外运行 Android Lint 与 `tools/secrets-check.sh`，配置 GitHub Actions 工作流 `.github/workflows/android-ci.yml`；iOS 使用 `xcodegen` 与 `xcodebuild` 构建并经 `xcrun devicectl` 真机安装。

### 本地构建

Android 需要 JDK 17 与 Android SDK（Platform 37），`JAVA_HOME` 指向 JDK 17，SDK 路径写在 `android/local.properties` 的 `sdk.dir` 或环境变量 `ANDROID_HOME` 中，这两项不进版本库。首次构建需要联网拉取依赖：

```bash
cd android && ./gradlew :app:assembleDebug
```

日常验收执行 `tools/gate.sh`，它会先校验仓库卫生，再通过 `--offline` 利用本地 Gradle 缓存编译 debug 变体、运行全量单元测试并执行 `tools/check-release-clean.sh`；需要完整预发检查时执行 `tools/gate.sh --full`（增加 `:app:lintDebug` 与 `tools/secrets-check.sh`）。真机装机先执行 `.agents/skills/android-device-testing/scripts/android-drive.sh build` 打包，再执行 `android-drive.sh install` 自动处理厂商安装拦截框。

iOS 需要 Xcode 与 `xcodegen`，修改 `ios/project.yml` 后先生成工程，再编译测试或签名装机：

```bash
cd ios && xcodegen generate
xcodebuild -project Voca.xcodeproj -scheme Voca -sdk iphonesimulator build-for-testing
xcodebuild -project Voca.xcodeproj -scheme Voca -sdk iphoneos -destination "id=<UDID>" -allowProvisioningUpdates build
xcrun devicectl device install app --device <UDID> <path/to/Voca.app>
```

供应商凭据在设置页填写，经 Android Keystore 加密后仅保存在本机。仓库根目录的 `.env` 不进版本库，仅用于在本地构建时向 debug 变体注入开发期凭据，以及覆盖默认文本模型名、Azure 区域或 `VOCA_HOSTED_URL`（未设置时默认内置 `https://voca-api.onecat.work`）；release 包不携带任何开发者凭据（由 `tools/secrets-check.sh` 校验）。

---

## 许可

Apache License 2.0，全文见 [LICENSE](LICENSE)。
