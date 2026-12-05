---
name: android-device-testing
description: "Voca 口语客户端 Android 真机自动化测试驱动。用于在这台 vivo 手机上启动 App、在主对话、长按收音、评测抽屉、生词库与设置之间按名字精准交互、校验页面流转与元素特征，以及执行免打扰的静默装机与屏幕状态判别。"
---

# Voca Android 真机自动化测试规范

以仓库根目录 `AGENTS.md` 确立的产品规约为基础，本测试驱动专门保障 Voca 客户端在 Android 真机环境下的可观测性、交互可靠性与验证闭环。

## 驱动与资源组件

| 资源路径 | 用途说明 |
| --- | --- |
| `scripts/android-drive.sh` | 核心执行驱动（相对路径 `.agents/skills/android-device-testing/scripts/android-drive.sh`），纯基于 `adb` 与 `/tmp`，无需外部重型测试框架 |
| `references/element-map.md` | 真机全界面元素坐标映射表，记录核心按钮、文本节点与布局边界 |
| `references/pitfalls.md` | 真机实测踩坑记录与排查经验汇总 |

**执行环境约束**：所有指令在**仓库根目录**下执行。脚本具备路径自我校验机制，从其他目录调用将自动提示并退出，确保工程临时文件统一受限于 `/tmp`，保持工作区整洁。

---

## 1. 设备接入与动态端口发现

无线调试环境下服务监听端口每次重连均会动态变化，禁止在脚本或文档中硬编码固定的 IP 与端口。标准连接步骤如下：

```bash
adb devices                        # 检查当前设备连接状态；已显示 device 即可直接使用
adb mdns services                  # 检索局域网内广播的 ADB 服务
```

在 `adb mdns services` 输出中，仅提取带有 `_adb-tls-connect._tcp` 标识的那一行末尾地址：

```
adb-<序列号>-xxxxx  _adb-tls-connect._tcp  192.168.x.x:5xxxx
                                     ↑ 取此行末尾的真实 ip:port
```

```bash
adb connect 192.168.x.x:5xxxx      # 连接提取到的动态地址
adb devices -l                     # 确认状态变更为 device
```

**连接规则**：
- 仅认准 `_adb-tls-connect._tcp`，勿连接 `_adb._tcp` 或 `_adb-tls-pairing._tcp` 配对通道。
- 若提示连接拒绝或超时，优先执行 `adb kill-server && adb start-server` 并重查 mDNS，或使用 USB 数据线直连。
- 多设备并存时，可通过环境变量 `VOCA_DEV` 指定目标序列号，脚本默认自动选取唯一的有效设备。

---

## 2. 状态感知准则：先读屏，再动手

任何界面交互或断言之前，先调用状态读取指令确认当前视窗与页面归属：

```bash
.agents/skills/android-device-testing/scripts/android-drive.sh state
```

该指令输出三项上下文信息：
1. **当前前台应用**：本应用（`com.voca.speaker`）、系统桌面（`com.bbk.launcher2`）或系统权限弹框。
2. **所在页面特征**：`app:主对话`、`app:收音中`、`app:评测抽屉`、`app:生词库`、`app:设置`。
3. **关键操作项与文本**：当前屏幕上的主要控件与文本摘要。

### 页面特征表

Compose 声明式界面采用全屏覆盖浮层呈现，层叠组件在底层语义树中依然可见。页面识别按优先级自上而下匹配：

| 页面类别 | 界面特征 | 到达路径 | 返回路径 |
| --- | --- | --- | --- |
| `系统:安装确认框` | 前台为 `*packageinstaller*` | 推送安装包触发 | 自动点击实测标定坐标 |
| `系统:权限框` | 前台为 `*permissioncontroller*` | 首次录音请求权限 | 授予权限或拒绝返回 |
| `系统:设置页` | 前台为 `*settings*` | 授权跳转 | 物理返回键 |
| `app:收音中` | 包含 `滑动以取消` / `松手取消` / `上滑以锁定` / `丢掉这段录音` | 长按输入条或右侧麦克风圆钮 | 松手发送、左滑作废，或锁后点取消 / 暂停点垃圾桶 |
| `app:评测抽屉` | 包含 `本轮评测` 标题 | 点击用户气泡右下角综合分角标 | 点击右上角「关闭」或底部「继续对话」 |
| `app:生词库` | 包含 `生词库` 标题与 `搜索词或音标` | 点击顶栏最右侧生词本图标 | 点击左上角「返回对话」图标 |
| `app:设置` | 包含 `设置` 标题与 `托管服务` / `语音识别` / `对话与分析` / `语音合成` / `发音评测` | 拉开左侧抽屉点右下角「设置」图标 | 点击左上角「返回对话」图标 |
| `app:主对话` | 包含 `点击输入或长按说点什么` 或 `按住说话`，或顶栏含 `生词库` | 启动应用或关闭上层浮层 | 按 Home 键回桌面 |
| `系统桌面` | 包含 `第N页，共M页` | 物理 Home 键 | 执行 `launch` 启动应用 |

---

## 3. 指令集参考速查

| 指令语法 | 作用与执行说明 |
| --- | --- |
| `devices` | 列出所有已连接设备并输出当前选定机器 |
| `state` | 输出前台视窗、当前页面与核心操作项 |
| `el` 或 `elements` | 输出当前屏内所有可见可交互元素及其中心点物理坐标 |
| `tap <名字>` | 检索指定的文本或 `content-desc`，施加 80ms 稳定按压，并对比输出状态跳转差异 |
| `press <x> <y> [ms]` | 指定绝对物理坐标点按，默认按压 80ms |
| `record [毫秒数]` | 模拟长按右侧麦克风圆钮录音（默认 2500ms 后松手发送） |
| `mic-down` / `mic-move <x> <y>` / `mic-up` | 分步发送按下、拖动、抬起事件，用于精确验证左滑取消与上滑锁定 |
| `capture` | 触发 debug 采集探针广播并读取 `files/capture_state.txt` |
| `vocab` | 点击顶栏「生词库」打开生词库页 |
| `settings` | 点击「设置」打开设置页（需先拉开左侧会话抽屉） |
| `review` | 点击评测入口打开本轮评测抽屉 |
| `shot [名称]` | 截取当前设备屏幕并保存至 `/tmp/voca-<名称>.png` |
| `build` | 调用 `android/gradlew assembleDebug` 执行构建（内置 Java 17 环境探测） |
| `install [apk]` | 推送安装包并调用系统安装服务，自动处理 vivo 拦截弹窗与安装后安全页 |
| `launch` | 冷启动或唤醒应用主界面 |
| `home` | 模拟物理 Home 键回桌面 |
| `back` | 模拟物理返回键 |
| `raw <adb 参数...>` | 透传一次 adb 调用（探针广播、`run-as` 读取 `files/diag.log` 等） |

详细元素清单参阅 `references/element-map.md`；排查要点参阅 `references/pitfalls.md`。

---

## 4. 自动化构建与静默装机流程

vivo 机型在执行覆盖安装时，会在系统底层唤醒 `PackageInterceptActivity` 拦截界面并暂停命令响应。整套处置收在 `install` 内，单条命令执行完即可，外面不用套监控循环：

```bash
DRV=.agents/skills/android-device-testing/scripts/android-drive.sh
$DRV build                      # 构建 debug 变体，产物在 android/app/build/outputs/apk/debug/
$DRV install                    # 推送 + 安装 + 盯拦截框 + 收尾，默认 150 秒超时
$DRV state                      # 校验装机后落地界面
$DRV shot install-verify        # 保存界面截图备查
```

流程要点：
- 安装进程在后台运行，脚本每秒读取一次 `dumpsys activity activities` 的前台 Activity；拦截期间 `uiautomator dump` 会被锁死，因此不依赖无障碍树。
- 「继续安装」按钮在这台 vivo PD2454（1080×2376）上实测中心是 `(541, 2217)`；脚本按 `(541, 2217)`、`(540, 2210)`、`(302, 2267)`、`(720, 2200)` 逐个点击，每点一次回读前台，离开拦截页即停手。
- 整套最多等待 `VOCA_INSTALL_TIMEOUT`（默认 150 秒），超时直接退出并提示去开发者选项开启「USB 安装」权限。
- 安装成功后 vivo 可能再推一页 `InstallSwitchActivity`，那不是安装确认框，脚本连按两次返回将其收掉。
- 构建与装机分成两条命令执行：`gradlew installDebug` 把安装混在 Gradle 任务里同步等待，遇到拦截框时会无声挂住。
- 装机完毕后应用进程会自动重置，先调用 `state` 确认当前页面后再开展后续验证。
