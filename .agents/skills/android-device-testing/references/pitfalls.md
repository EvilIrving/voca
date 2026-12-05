# 已知注意事项与排查经验

本篇记录在 vivo `V2454DA` 真机测试及 Voca 客户端自动化调试过程中总结的技术特征与应对方案。

---

## 1. 点击偶发丢失（手势仲裁吞噬）

- **现象描述**：执行普通点击指令时，界面无跳转响应；连续多次点击后偶发产生动作。
- **原因机理**：底层自动化接口默认的瞬时轻触（tap）按压时间极短（常低于 20ms），容易被 Jetpack Compose 的指针输入系统或手势仲裁机制当成抖动过滤。
- **应对方案**：驱动脚本统一封装 `press` 逻辑，以微小位移的滑动模拟 80ms 的稳定按压；每次调用 `tap_name` 后会自动校验前后界面状态并打印流转结果。

---

## 2. Compose 全屏浮层导致的节点共存

- **现象描述**：设置、生词库或评测抽屉处于前台时，UI 节点转储（dump）仍能提取到底层主界面的输入条或顶栏图标。
- **原因机理**：Compose 采用单一 Activity 承载全屏覆盖动画，底层组件在语义树（SemanticsTree）中仍处于激活或可见状态。
- **应对方案**：在状态判定中按优先级自上而下匹配——先查系统弹窗，再查顶层浮层特征（如「本轮评测」「生词库」「设置」「滑动以取消」「松手取消」「上滑以锁定」），全部不命中后再回落至主对话界面。

---

## 3. 麦克风录音权限拦截

- **现象描述**：首次长按录音时，系统弹出录音权限授予弹窗（`permissioncontroller`），测试流程中断。
- **原因机理**：Android 系统对 `Manifest.permission.RECORD_AUDIO` 实施运行时权限管控。
- **应对方案**：驱动脚本状态判定能够识别 `系统:权限框`；开发阶段可通过 `adb shell pm grant com.voca.speaker android.permission.RECORD_AUDIO` 预先授予权限。

---

## 4. 系统静默安装拦截弹窗自动处理

- **现象描述**：执行覆盖安装（`pm install -r -d`）时，系统可能会在后台唤起 `com.android.packageinstaller/.PackageInterceptActivity` 拦截界面（提示「继续安装」），导致控制台阻塞。
- **原因机理**：厂商定制系统会对命令行触发的静默安装执行二次防劫持校验。在拦截状态下 `uiautomator dump` 会因窗口焦点锁定而报错。
- **应对方案**：驱动脚本安装流程采用后台进程监控结合前台顶层 Activity 轮询（`dumpsys activity activities | grep topResumedActivity`），一旦探测到 `packageinstaller` 就按一组实测坐标逐个点击，「继续安装」按钮在 1080×2376 上实测中心是 `(541, 2217)`，同组还有 `(540, 2210)`、`(302, 2267)`、`(720, 2200)`；每点一次回读前台，离开拦截页即停手。整套最多等待 `VOCA_INSTALL_TIMEOUT`（默认 150 秒），超时直接退出并提示去开「USB 安装」权限。

---

## 5. vivo 系统整机日志过滤与本地诊断日志

- **现象描述**：代码中通过 `Log.d(...)` 或第三方 `Log.w(...)` 输出的日志在 vivo logcat 中经常缺失，误以为执行路径未触达。
- **原因机理**：vivo 商业机型默认在系统底层过滤低级别与部分第三方调试日志。
- **应对方案**：应用通过 `DiagLog` 在私有目录维护滚动诊断日志 `files/diag.log`（及备份 `files/diag.prev.log`，上限 256 KB 轮转）并同步打到 `Log.i("Voca/<tag>", ...)`；真机排查直接执行 `adb exec-out run-as com.voca.speaker cat files/diag.log` 读取完整时间线。

---

## 6. 录音左滑取消与上滑锁定的位移阈值

- **现象描述**：模拟手势时上滑没有取消，反而进入免手持持续录音态；或左滑幅度不够导致松手仍然发送。
- **原因机理**：现行输入条以 `VoiceGesture.kt` 为唯一阈值源——**左滑取消**可走距离为 `min(屏宽 × 0.35, 140 dp)`（360 dp 屏为 126 dp，约 378 px），滑满当刻作废，抬手时进度低于 0.45（左移超过 55%）也作废；**上滑锁定**为向上滑动 96 dp（约 288 px）且左滑进度不低于 0.70。
- **应对方案**：验证取消时用 `mic-down` 后向左 `mic-move` 超过 380 px 再 `mic-up`；验证免手持锁定时用 `mic-down` 后向上 `mic-move` 超过 300 px。

---

## 7. macOS 缺失 GNU timeout 命令

- **现象描述**：在自动化命令中加入 `timeout` 保护会导致 macOS zsh 报 `command not found`。
- **原因机理**：macOS 默认 BSD 工具链未包含 GNU coreutils 的 `timeout`。
- **应对方案**：进程生命周期轮询统一采用 POSIX 标准的 `kill -0 $PID` 循环判定，避免平台特有命令依赖。

---

## 8. Java 编译环境自动适配

- **现象描述**：调用 `./gradlew` 时报 `Unable to locate a Java Runtime`。
- **原因机理**：macOS 环境下如未设置全局 `JAVA_HOME`，Gradle 包装器无法定位 JVM。
- **应对方案**：驱动脚本内置自动检测逻辑，未导出 `JAVA_HOME` 时自动加载 `/opt/homebrew/opt/openjdk@17`。

---

## 9. 滚动导致元素坐标位移

- **现象描述**：生词库或设置滚动后，原先记录的坐标点击失效。
- **原因机理**：列表组件按需渲染，滚动后元素物理坐标发生位移，部分项目甚至移出视窗。
- **应对方案**：滚动后重新执行 `el` 获取当前可视区域节点，避免复用过时的绝对坐标。

---

## 10. 零距离 swipe 打不出长按

- **现象描述**：`adb shell input swipe x y x y 3000` 在 Android 16 上被当成瞬时点按，录音态不触发；同一命令点击普通按钮却正常。
- **原因机理**：起止坐标相同时系统把手势折叠成一次 tap，按下与抬起之间没有停留，Compose 的 `pointerInput` 收到 DOWN 后立刻收到 UP。
- **应对方案**：长按一律拆成 `input motionevent DOWN` 与 `input motionevent UP` 两条命令，中间停顿控制按压时长；驱动脚本的 `mic-down` / `mic-up` 即采用该方式。

---

## 11. 隐式广播到不了清单接收器

- **现象描述**：`am broadcast -a com.voca.speaker.CAPTURE_PROBE` 返回 `Broadcast completed: result=0`，但接收器没有执行，探针文件仍是旧内容。
- **原因机理**：这台 vivo 的 Android 16 上，自定义 action 的隐式广播不会投递给清单里注册的接收器。
- **应对方案**：广播显式指定组件，例如 `am broadcast -n com.voca.speaker/.debug.CaptureProbeReceiver -a com.voca.speaker.CAPTURE_PROBE`。

---

## 12. 探针文件写外部目录会失效

- **现象描述**：探针接收器把状态写进 `/sdcard/Android/data/<包名>/files/` 后，重装应用后读取到的仍是旧值。
- **原因机理**：重装后外部私有目录写入可能静默失败，`getExternalFilesDir` 返回可用但写入未落地。
- **应对方案**：探针改写到应用内部目录 `context.filesDir`，脚本用 `adb exec-out run-as <包名> cat files/<名字>` 读取。

---

## 13. 装机不能用 `gradlew installDebug`

- **现象描述**：使用 Gradle 安装任务时，构建完成后停在安装阶段长时间没有输出，手机停在「继续安装」界面无人确认。
- **原因机理**：Gradle 安装走同一 `pm install` 通道，遇到厂商拦截框即同步等待，无轮询与超时保护。
- **应对方案**：构建与装机分两步执行——先执行 `android-drive.sh build` 构建 APK，再执行 `android-drive.sh install` 推送、盯拦截框并带超时退出。

---

## 14. 装完弹「安全守护」页

- **现象描述**：安装成功后前台停在 `com.android.packageinstaller/.InstallSwitchActivity`，应用被压在下面，读屏将其判为「系统:安装确认框」。
- **原因机理**：厂商在安装成功后追加一页安全开关推荐页，并非安装确认框。
- **应对方案**：`install` 结束前若前台仍是 `packageinstaller`，连按两次返回回到应用；读屏遇到该页同样按返回即可。

---

## 15. `dumpsys gfxinfo` 读到 0 帧

- **现象描述**：执行 `tools/gfxinfo.sh` 提示没有读到帧数据。
- **原因机理**：屏幕熄灭或主对话列表为空且界面静止时，SurfaceFlinger 不会提交新帧，`framestats` 为空。
- **应对方案**：性能采样前确保手机保持亮屏、前台位于 `com.voca.speaker` 且对话列表已有内容，先执行 `tools/gfxinfo.sh reset`，完成一段滚动、流式回复或录音交互后再读取统计。
