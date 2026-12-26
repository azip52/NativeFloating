# NativeFloating 开发交接

## 当前版本与分发

**当前版本为 1.3（versionCode 36），开发统一在 `main` 进行。** [标签 1.3](https://github.com/azip52/NativeFloating/tree/1.3) 对应 [366c054](https://github.com/azip52/NativeFloating/commit/366c0547c91125a8166cad91a30e50c2d04a2f96) 和 [Actions #45](https://github.com/azip52/NativeFloating/actions/runs/51901774535)。与 [1.2-dev.4](https://github.com/azip52/NativeFloating/commit/693b6a846d28d685379d15298970fb735ae725bb) 相比只改了[应用版本](app/build.gradle.kts)和文档，`app/src` 未变。**1.3 已验证安装、重启、上滑建窗和关闭**，手势与图层的详细测试分别见 [1.2](#12-概览引导验收) 和 [1.1](#11-统一验收) 的记录。

[验收边界](#已知限制与待验证项) · [交互规格](#交互规格) · [代码入口](#设计取舍与代码入口) · [构建与诊断](#开发与诊断流程) · [真机回归](#安装流程与后续回归) · [版本与证据](#版本与证据) · [故障记录](#过往故障与修复依据) · [上游与许可](#参考实现与许可证)

- **适用环境**　理论上支持运行 Android 17（API 37）的原生或类原生系统。已实测 Google Pixel 11 Pro XL、Android 17、Pixel 启动器和手势导航。按 [README](README.md) 关闭「圈定即搜」以免与上滑冲突，模块不会替用户修改此开关。
- **模块要求**　需要 Root 和支持现代 Xposed API 的框架（如 Vector）。[模块配置](app/src/main/resources/META-INF/xposed/module.prop) 的最低及目标 API 均为 101。[固定作用域](app/src/main/resources/META-INF/xposed/scope.list) 是系统框架（`system`）和 Pixel 启动器（`com.google.android.apps.nexuslauncher`）。应用包名为 `io.github.azip52.nativefloating`。
- **分发方式**　仅提供 [GitHub Actions](https://github.com/azip52/NativeFloating/actions/workflows/android.yml) 构建产物，不创建 GitHub Release。README 保留 **由 GPT-6.3-Astra 开发** 的署名、下载入口和用户指南。开发细节、历史版本与验收证据在本文件维护。

### 已知限制与待验证项

| 项目 | 最后一次有证据的结论 | 后续如何确认 |
| --- | --- | --- |
| 首次快速缩放 | 1.1-dev.6 的 204 个几何样本中有 1 个短暂错位，17 ms 后恢复。 | 优先对照第一次重绘的同步序号、控件缓冲和应用图层。详见[统一验收](#11-统一验收)。 |
| 视频首帧 | 1.1-dev.6 中横屏 VLC 的视频层仍晚于窗口。YouTube 在线播放只有早期用户反馈，该轮只测了离线页。 | 分开测窗口首显、解码器首图及视频层可见时间，另测 YouTube 在线播放。 |
| 设备覆盖 | 其他逻辑尺寸与侧边导航有单测。尚无其他机型的真机结论。 | 使用默认旋转策略，记录显示尺寸、方向、Launcher 版本和导航边。 |
| 异常路径 | 已实测逻辑尺寸漂移后恢复。现有记录不足以证明恢复超时退出、交换回滚和释放失败等分支全部通过。 | 按下方回归表记录真实触发的分支、最终任务、图层和输入状态。 |

首次缩放偏差与 VLC 首帧等待是已接受的阶段性限制，后续版本未对这两项重新逐帧测量。下文的回归清单是验证方法，各次实测结果按 APK 单独记录。

## 交互规格

### 从全屏创建浮窗

从前台全屏应用的系统导航区开始一次连续单指上滑。已松手的静态概览和侧边图标都不能创建新浮窗。普通短滑由系统处理。

以底部导航为例，`H` 为默认显示器当前逻辑高度，`y` 为手指距顶部的屏幕坐标，进度 `p = 1 − y / H`。阈值与起手位置无关。侧边导航改用逻辑宽度和相对导航边的坐标。手势中显示尺寸、旋转或导航边变化时放弃接管。

| 状态 | 进入条件 | 画面与反馈 |
| --- | --- | --- |
| `HIDDEN` / `PENDING` | 起手后 `p < 1/6` 时隐藏。首次到达 `1/6 ≤ p < 1/3` 时等待 Quickstep 的概览停顿信号。 | 不显示提示，普通短滑可直接回桌面。 |
| `HINT` | 等到停顿信号，或连续滑至 `p ≥ 1/3` 且尚未到中线。 | 顶部白字“继续上滑开启浮窗”。回拖时提示可保留至 `p < 1/6`。 |
| `GUIDE` | 上滑到 `p ≥ 1/2` 且尚未进入顶部三分之一。 | 邻卡、概览操作栏和清除按钮淡出。当前卡片沿用系统跟手轨迹，顶部三分之一变暗，显示“拖动到此处开启浮窗”。 |
| `READY` | `y ≤ H/3`，含边界。 | 阴影加深，显示“松开开启浮窗”。开启系统触觉反馈且设备支持时，同一手势首次越线请求一次 30 ms 默认强度震动。 |

- **回退**　手指退出顶部三分之一立即失去创建资格，若仍在中线上方则恢复浅色阴影。只有中线回退有 0.5% 屏高的防抖余量，进度低于 49.5% 时恢复邻卡。再次越线不重复请求震动。
- **取消**　收到 `ACTION_CANCEL`、多指输入或明显横向切换时清理引导。横向偏移达到横跨方向尺寸的 1/5 与导航轴长度的 1/4 中较小者时，本次手势余下部分交还系统。
- **松手**　用最后的 UP 坐标判断。仅在 `READY`、系统原目标为 `HOME` 或 `RECENTS` 且同一任务通过复核时准备交接。松手即撤下文字和阴影，成功接管时邻卡保持隐藏至 Home 交接，取消或未接管时恢复。

### 浮窗控件与导航

| 控件 | 行为 |
| --- | --- |
| 左上角最大化 / 最小化 | 最大化将原任务恢复到前台全屏。最小化将它收为侧边图标，首次默认靠右上方。 |
| 右上角关闭 | 移除浮窗入口，将同一任务退到后台并保留在最近任务中。进程生命周期由 Android 管理。 |
| 顶部横条 | 按住移动，松手保持位置。拖动控件会请求将焦点交回浮窗。 |
| 左右底角的白弧 | 等比缩放，固定对侧上角。顶栏隐藏时仍可从底角放大。 |

底部导航起手时读取原生任务焦点。仅有侧边图标时导航目标为主屏。返回由系统处理，浮窗有焦点时使用应用自身的返回栈。

| 手势 | 主屏有焦点 | 浮窗有焦点 |
| --- | --- | --- |
| 上滑后直接松手 | 按系统规则回到桌面。 | 浮窗缩到右上角，仍显示应用内容，主屏保留当前页面。 |
| 上滑后停顿再松手 | 打开原生概览，松手前继续上滑可进入创建流程。 | 先将浮窗收成图标，再打开主屏概览。此次手势不再创建新浮窗。 |

浮窗导航有独立判定。明确向上移动后才接管，接管前的原地长按和横向切换保留系统行为。松手时向上位移至少 64 dp 且仍以上滑为主才执行动作。距最后一次有效移动至少 140 ms 时收起并打开概览，否则缩到右上角。接管后取消、多指或位移不足不执行这两个动作。

### 多任务与置顶

- 最多管理 **三个不同包名**，同一时间最多展开 **一个**。最小化保留名额。满额或重复包名不再创建，最大化、关闭及任务退出后释放名额。已收起任务重新全屏获得焦点并可见时移除其图标。
- 还有名额时，从另一全屏应用建窗会在同一转场收起旧浮窗。点击侧边图标恢复原尺寸和位置，已有浮窗同时收起。交换沿用原有名额，恢复时会按当前安全区域调整边界。
- 图标可沿边上下拖动或跨屏换边，松手吸附到较近一侧并避开遮挡和其他图标。在该任务受模块管理期间保存停靠侧与相对高度。
- 在桌面和普通应用上保持置顶。锁屏、系统授权和身份验证界面优先，遇到已识别的系统提示时隐藏控件和图标。

### 布局、缩放和横屏

外框宽度以显示器短边为基准，最小、默认、最大目标为 **28%、56%、84%**，受原始逻辑尺寸、宽高比和安全区域约束。首次展开居中。横屏应用进入竖屏桌面后仍保留原内容方向与宽高比。

顶部按钮为浅灰圆底、深灰图标，拖动横条带 2 px 深灰衬边。三按钮和横条放不下一行时整条顶栏隐藏，足够宽后恢复。整窗阴影由任务表面投影，白弧外缘与圆角对齐，无独立阴影窗口。

## 设计取舍与代码入口

**任务的逻辑尺寸与屏幕上的可见尺寸分开处理。** 例如，原任务按 1080 × 2404 排版，合成到 479 × 1066 的外框。保留原生 freeform 任务、页面和返回栈，捕获进入前的布局、密度和方向。移动或等比缩放时更新合成变换，逐帧用可见尺寸重设任务 `setBounds` 会让应用重新排版。

| 模块 | 代码与职责 |
| --- | --- |
| 加载 | [NativeFloatingModule.java](app/src/main/java/io/github/azip52/nativefloating/NativeFloatingModule.java) 分别在 `system_server` 和系统 Pixel Launcher 安装钩子。`compileSdk`、`minSdk`、`targetSdk` 均为 36，两个加载入口都要求运行时 API 恰为 37。 |
| 全屏上滑 | [QuickstepProbe.java](app/src/main/java/io/github/azip52/nativefloating/QuickstepProbe.java) 观察 `OtherActivityInputConsumer.onMotionEvent`，MOVE 先让 Quickstep 创建处理器，UP 在原方法作同步决策前采样。[OverviewSwipe.java](app/src/main/java/io/github/azip52/nativefloating/OverviewSwipe.java) 用同一份 `DisplayInfo` 的尺寸和旋转计算位置。 |
| 概览绘制 | [OverviewGuide.java](app/src/main/java/io/github/azip52/nativefloating/OverviewGuide.java) 保留当前卡片，仅在独立的 `transitionAlpha` 通道淡出其他卡片和操作区，时长 90 ms。将阴影转入 Launcher 根视图坐标，黑色遮罩目标 alpha 为 56/255 和 128/255。单行白字位于无焦点、不可触摸的独立窗口。 |
| 浮窗导航 | [FloatingNavigation.java](app/src/main/java/io/github/azip52/nativefloating/FloatingNavigation.java) 在 Quickstep 导航区跟踪触摸。确认向上后向原输入流发送取消事件。[FloatingSwipe.java](app/src/main/java/io/github/azip52/nativefloating/FloatingSwipe.java) 判定缩小或收起，打开概览前先等原动画结束及收起完成。 |
| 任务切换 | [FreeformTask.java](app/src/main/java/io/github/azip52/nativefloating/FreeformTask.java) 保存 `inFlight`（等待交接）、`change`（转场待确认）、`managed`（展开任务）和 `docked`（收起任务）。[TaskPlatform.java](app/src/main/java/io/github/azip52/nativefloating/TaskPlatform.java) 封装任务查询与平台反射，[TaskChange.java](app/src/main/java/io/github/azip52/nativefloating/TaskChange.java) 按新旧任务状态决定等待、呈现、完成、回滚或释放。 |
| 逻辑视口 | [ViewportWire.java](app/src/main/java/io/github/azip52/nativefloating/ViewportWire.java) 在 Launcher 与系统框架之间传递 v5 协议。[ViewportSession.java](app/src/main/java/io/github/azip52/nativefloating/ViewportSession.java) 按所有者和代次管理捕获、启动、呈现、收起、释放。[ViewportLayout.java](app/src/main/java/io/github/azip52/nativefloating/ViewportLayout.java) 固定客户端配置并映射窗口坐标和输入法 insets。 |
| 合成与重绘 | [ViewportServer.java](app/src/main/java/io/github/azip52/nativefloating/ViewportServer.java) 同步提交任务与控件表面。[FrameOrder.java](app/src/main/java/io/github/azip52/nativefloating/FrameOrder.java) 限制一次仅有一个待完成重绘，丢弃过期回调。[TransitionGate.java](app/src/main/java/io/github/azip52/nativefloating/TransitionGate.java) 在一次明确的切换中匹配一对起止事务，限制为目标任务的 `TO_FRONT` 或 `TO_BACK`。 |
| 拖动与控件 | [FreeformControls.java](app/src/main/java/io/github/azip52/nativefloating/FreeformControls.java) 将展开窗口的控件画在一个有界透明窗口内。[DragTouch.java](app/src/main/java/io/github/azip52/nativefloating/DragTouch.java) 区分点击和拖动，[WindowDrag.java](app/src/main/java/io/github/azip52/nativefloating/WindowDrag.java) 根据起始框计算拖动，[DragPlacement.java](app/src/main/java/io/github/azip52/nativefloating/DragPlacement.java) 处理等比缩放、角标和边界。[FreeformDock.java](app/src/main/java/io/github/azip52/nativefloating/FreeformDock.java) 为各图标使用独立窗口。 |
| 播放器交接 | [MediaHandoff.java](app/src/main/java/io/github/azip52/nativefloating/MediaHandoff.java) 仅用于从横屏 VLC 播放页首次建窗。等待原播放页停止后再进入浮窗，侧边恢复不重走这段等待。 |

### 创建、切换与清理

1. **预查**　`canPreview` 只读检查。限用户 0、默认显示器、正在运行且可调整大小并支持多窗口的普通全屏任务。系统须支持原生 freeform，Launcher 须有任务管理和系统覆盖窗口权限。锁屏、锁定任务模式、系统提示、已有未完成的切换或拖动、存在未受管 freeform 任务等都可能阻止创建。
2. **选择任务**　从 Quickstep 跟踪的任务中排除已展开的浮窗后，必须有唯一候选。若只记录到原浮窗且它未变，可用同次系统转场中唯一符合条件的退后台任务补选。松手时核对候选与预览，补选时还要核对 token。`prepare` 成功捕获视口后才把结束目标改为 Home，否则保留原目标。
3. **交接**　Home 完成后 `launchAfterHome` 再检查任务、包名、token、焦点与设备状态。此时资格丢失会放弃建窗。`setFreeform` 使用原始逻辑框，`settleChange` 分开确认任务模式与实际呈现。按 `task`、`op` 和 `generation` 关联同一操作，任务 ID 可能复用。
4. **呈现**　纯移动由 `presentMove` 在同一事务中平移两个表面。首显、缩放和 Home 收缩需要重绘时经 `WindowState.applyWithNextDraw` 合并，继续拖动只保留最新位置。控件安全区域排除系统栏、挖孔、强制系统手势区并为角标留边。键盘变化通过映射输入法区域传给应用，不保证整窗自动避开键盘。
5. **退出**　收起使用 `PARK` 保留快照，结束管理使用 `STOP`。提交失败时先读回双方真实状态，再由 `rollback` 或 `reconcile` 处理。旧代次回调不得移动新窗口。尺寸漂移由 `refreshExpanded` 处理，见[历史样本](#历史故障样本与-02-dev3-的处理)。

| 时间约束 | 作用范围 |
| --- | --- |
| 建窗请求 3 s | 从捕获后建立请求开始计时。VLC 最多等待 1.2 s，且不超过该请求剩余时间。收到停止通知会提前复核，超时则放弃本次建窗。 |
| 切换、回滚各 2 s | 就绪通知主动唤醒，96 ms 复核一次。稳定状态每 250 ms 检查。尺寸漂移恢复另有 2 s 截止时间。 |
| 控件重绘 350 ms | 等待同步重绘的超时上限，超时通知客户端重新检查。 |
| 浮窗导航 | Home 收缩遇忙每 32 ms 重试，最长 1 s。收起前等待原生概览动画结束，每 32 ms 检查，最长 2 s。 |
| 视口退出 | 首次请求未确认后最多再试 8 次，从 32 ms 开始递增，单次间隔上限 1 s。 |

## 开发与诊断流程

- **仓库**　`fix/float-swap-and-control-layout` 的提交已并入 `main`，后续不新开分支。远端写入使用已授权的 GitHub 连接器。Windows 上使用 PowerShell 7，本机曾通过 `127.0.0.1:7890` 代理读取 GitHub，其他环境按实际网络配置。
- **构建**　只用 [Android 工作流](.github/workflows/android.yml) 构建。Java 17、Gradle 8.14.4，先运行 `:app:testDebugUnitTest`，再运行 `:app:assembleDebug`。[单元测试目录](app/src/test/java/io/github/azip52/nativefloating) 只覆盖可独立测试的逻辑，Shell 转场、真实输入与图层同步仍需真机核验。
- **版本**　修改 APK 版本时同步更新 `versionName` 并递增 `versionCode`。正式版本先验证构建再给对应提交打同名标签，保留历史标签。纯文档更新沿用原 APK，可在提交信息中加 `[skip ci]`。按提交、运行编号和摘要定位测试包，避免用最新一次成功运行替代已验收的构建。

### 真机诊断

以下是 PowerShell 只读示例。先列出设备，再输入本次目标序列号。`adb.exe` 使用 PATH 中的实际路径。实时日志用 Ctrl+C 结束。日志缓冲已滚动时，先开始采集再复现。

```powershell
$adb = (Get-Command adb.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
& $adb devices -l
$serial = Read-Host '输入测试机序列号'
& $adb -s $serial shell dumpsys package io.github.azip52.nativefloating | Select-String 'versionName=|versionCode='
& $adb -s $serial shell dumpsys activity activities | Select-String 'topResumedActivity|mode=freeform'
& $adb -s $serial shell dumpsys window | Select-String 'NativeFloating|mCurrentFocus='
& $adb -s $serial shell dumpsys input | Select-String 'NativeFloating|DragResizeInputListener'
& $adb -s $serial shell dumpsys activity service com.google.android.apps.nexuslauncher/com.android.quickstep.TouchInteractionService
& $adb -s $serial logcat -v time -s NativeFloating ShellDesktopMode ShellWindowDecoration
```

### 日志与操作对照

| 阶段 | 核对要点 |
| --- | --- |
| 启动 | 系统侧 `VIEWPORT_SERVER_READY`，Launcher 侧 `FLOATING_NAVIGATION_READY` 和 `QUICKSTEP_READY`。检查 `freeform=true`、`guide=true`。若缺失，先核对版本、作用域与重启，再看 `VIEWPORT_SERVER_UNAVAILABLE`、`QUICKSTEP_UNAVAILABLE`、`OVERVIEW_GUIDE_UNAVAILABLE` 等错误。 |
| 创建 | `OVERVIEW_GUIDE` 显示阶段变化。`QUICKSTEP_THRESHOLD` 记录越线及反馈请求，`QUICKSTEP_CANDIDATE` 表示候选。`VIEWPORT_CAPTURED` 只能在收到 UP 后出现，接着检查 `FREEFORM_HANDOFF` 和 `FREEFORM_ENTERED`。 |
| 未创建 | `QUICKSTEP_RELEASE` 的 `BELOW_THRESHOLD` 或 `NATIVE_TARGET` 表示原生处理。`TASK_COUNT` 时对照 `running`、`expanded` 及预览任务。`FREEFORM_NOT_ADMITTED` 查资格和捕获，`FREEFORM_SKIPPED` 查 Home 后复核原因。 |
| 呈现 | `FREEFORM_MODE_CONFIRMED` 仅表示模式确认，`VIEWPORT_ATTACHED` 表示呈现请求已获确认。对照 `VIEWPORT_GATE`、`VIEWPORT_WAKE`、`VIEWPORT_DRAW_MERGED` 和 `VIEWPORT_DRAW_TIMEOUT`。判断首末帧需看 SurfaceFlinger 快照与录像，透明缓冲和成功日志都不足以证明像素已显示。 |
| 切换 | `FREEFORM_MINIMIZED`、`FREEFORM_RESTORED`、`FREEFORM_MAXIMIZED`、`FREEFORM_CLOSED` 对照任务 ID。若有 `FREEFORM_SUBMIT_UNCERTAIN`、`FREEFORM_ROLLBACK`、`FREEFORM_RECONCILED`、`VIEWPORT_RELEASE_UNCONFIRMED`，检查最终任务模式、图层和输入窗口。 |
| 拖动 | `FREEFORM_MOVED`、`FREEFORM_SCALED` 对比可见框与逻辑框，`FREEFORM_DOCK_MOVED` 查看图标停靠。窗口名为 `NativeFloating controls`、`NativeFloating minimized app` 和 `NativeFloating overview hint`。 |
| VLC | 启动时查 `VIEWPORT_STOP_WATCH_READY`。对照 `VIEWPORT_VIDEO_HANDOFF_WAIT`、可选的 `VIEWPORT_VIDEO_HANDOFF_WAKE`、`VIEWPORT_VIDEO_HANDOFF_STOPPED` 或 `VIEWPORT_VIDEO_HANDOFF_SKIPPED`，再核对播放器首图和视频层。 |

## 安装流程与后续回归

### 安装与重启

1. 登录 GitHub，从目标运行的 Artifacts 下载 `NativeFloating-debug`。先比对 ZIP 与 Actions 的摘要，再解压 `app-debug.apk`，分别核对 APK 的 SHA-256、包名、版本和签名证书。ZIP 摘要、APK 摘要和证书指纹是三个不同的值。
2. 当前工作流未配置固定签名。已核对 #33、#35 至 #45 的 12 个调试 APK，证书指纹各不相同。普通用户升级按 README 先卸载旧版再安装新版，重新启用模块并确认两个作用域。卸载会清除模块本地数据。指定测试机按既有流程使用 `adb -s <serial> install -r <apk>` 尝试覆盖，失败时保留原包和现场，记录设备报错，不自动卸载。
3. 核对设备上的版本号、版本码和已安装 APK 摘要，确认已启用模块及两个作用域。每次成功安装后在同一台测试机执行 `adb -s <serial> reboot`，尽早采集本次启动日志。等到 `sys.boot_completed=1`、用户 0 为 `RUNNING_UNLOCKED` 且锁屏解除，再检查[启动标记](#日志与操作对照)。若仍需密码，请用户解锁。

### 完整验收清单

| 场景 | 操作和通过依据 |
| --- | --- |
| 日常启动 | 从设置长上滑建窗，收起、还原、移至中央，再关闭。从最近任务打开应回到原任务。检查上滑提示、控件和侧边入口均无残留。 |
| 引导与取消 | 分别测短滑回桌面、停顿进概览、连续长滑、中线及触发线两侧、回拖再进入、横滑、多指、旋转与真正的取消事件。按[创建规则](#从全屏创建浮窗)核对图层、提示、一次反馈和松手资格。触觉日志只证明发出请求，体感需另行确认。 |
| 移动与缩放 | 从两处白弧稍靠外的位置连续放大、缩小，跨过顶栏显隐边界。检查 `FREEFORM_SCALED`、逻辑宽高和密度、对侧锚点、控件命中及亮色背景下的整窗阴影。拖动或 Home 缩小后横竖屏往返，按新几何复测。 |
| 漂移恢复 | 必须观察到真实的系统尺寸改写。记录原生模式、逻辑框和可见框，核对同一任务的 `VIEWPORT_SIZE_DRIFT` → `VIEWPORT_RECOVERED` 及最终画面和触点。只有缩放日志不能算恢复通过。超时退出另查[历史故障样本](#历史故障样本与-02-dev3-的处理)。 |
| 导航与焦点 | 交替触摸主屏、浮窗，按[导航规则](#浮窗控件与导航)测返回、Home 和最近任务。对比缩放后立即上滑与先点主屏再上滑，覆盖竖向浮窗叠在横屏播放器上的情形。 |
| 三应用交换 | 从 A 到 B 再到 C，满额时第四个应用保留原生手势。点 A 后核对原位置与尺寸，B、C 留在侧边。图标同侧移动和跨边拖动后仍可点击。最大化或关闭后能加入新应用。从桌面重开已收起任务时，旧图标应消失。 |
| 转场与输入 | 连续快速操作、切换失败、任务退出和系统提示前后，核对最多一个展开任务、无多余图层或输入区。重复收还时记录首末帧、内容与控件的可见时差。分别检查控件提前和滞后。 |
| 视频 | 用 VLC 播放本地时间码测试片，在应用内锁横屏后建窗，检查移动、双角缩放、收还和最大化。对齐 `onStop`、`Received first picture` 与视频层首帧。另测 YouTube，区分在线播放与离线页面。 |

结束时恢复测试前的自动旋转、桌面方向策略和播放器方向设置，清理本轮临时测试片，确认桌面无模块窗口残留。记录测试版本、构建编号、设备和实际覆盖场景。

## 版本与证据

下表是功能阶段索引。`1.1`、`1.2` 为阶段简称，实际 APK 使用 `-dev.N` 后缀。无标签的版本按提交或运行编号回溯。

| APK 版本 | versionCode | 证据 |
| --- | --- | --- |
| 1.3 | 36 | [构建与真机检查](#13-构建与真机检查) |
| 1.2-dev.1 至 1.2-dev.4 | 32–35 | [概览引导验收](#12-概览引导验收) |
| 1.1-dev.1 至 1.1-dev.6 | 26–31 | [统一验收](#11-统一验收) · [分版本改造](#11-改造过程与复测要点) |
| 1.0-dev.1 至 1.0-dev.4 | 22–25 | [焦点、控件和阴影](#早期版本与验收依据)，均有同名标签 |
| 0.1.0-dev.1 至 0.1.0-dev.15、0.1、0.2-dev.1 至 0.2-dev.5 | 1–21 | [早期开发与阶段基线](#早期版本与验收依据)，注意 `1.0` 标签与 APK 版本名不同 |

## 1.3 构建与真机检查

[Actions #45](https://github.com/azip52/NativeFloating/actions/runs/51901774535) 的单元测试和打包均通过，测试源码共 53 项。下列值均来自该次运行。[#46](https://github.com/azip52/NativeFloating/actions/runs/51901997368) 是添加一次性标签任务时触发的另一次 Android 构建。标签任务已移除，1.3 标签没有移动。

| 核对项 | SHA-256 |
| --- | --- |
| Actions ZIP | `b957ac6e71321af5b1375afe024aab8638ad492b2bf73d656970efe480a46789` |
| `app-debug.apk` | `d7aae2250cca42da3362c28812d90c3de134ded0a7b669e5ca9f14dc068807ff` |
| APK 签名证书 | `5233f9a8feb25759caaea8361a8eb3296c2c136edd7059ffb8dd35dbd4698369` |

- Pixel 11 Pro XL 从 `1.2-dev.4` 覆盖安装到 `1.3`（36），设备上的 APK 摘要与下载包一致。虽然 #44 和 #45 的签名证书不同，这台测试机仍能覆盖安装，其他设备按[安装流程](#安装与重启)处理。
- 重启解锁后系统框架与 Launcher 均已加载，三项启动标记齐全，`freeform=true guide=true`。从设置上滑观察到 `HINT → GUIDE → READY`，松手后同一任务进入浮窗，六个触摸区齐全。点击关闭后记录 `FREEFORM_CLOSED`，回到桌面无提示、控件或侧边图标残留。

## 1.2 概览引导验收

[Actions #44](https://github.com/azip52/NativeFloating/actions/runs/51899711116) 对 [693b6a8](https://github.com/azip52/NativeFloating/commit/693b6a846d28d685379d15298970fb735ae725bb) 运行了 53 项单元测试并打包。`1.2-dev.4` 的 APK SHA-256 为 `48e97ec1cbf14767763dac8d69e6a7d7f6227b6e2a71dfd08d52ae4948c8ff44`。Pixel 11 Pro XL，Android 17，Pixel 启动器 17 / 907。已核对安装后的包摘要与模块加载标记。

| 版本 | 改动与短滑复测 |
| --- | --- |
| `1.2-dev.1`（[#41](https://github.com/azip52/NativeFloating/actions/runs/51897262382)） | 按手指屏幕位置绘制可逆引导。文字和阴影同在 Launcher 绘制层，深拖时文字被实时任务表面遮挡。 |
| `1.2-dev.2`（[#42](https://github.com/azip52/NativeFloating/actions/runs/51898173537)） | 白字和半透明深色底移至独立提示窗口。计算器三次短滑（531,2392 → 531,1904，225 ms）共采到 9 帧提示。 |
| `1.2-dev.3`（[#43](https://github.com/azip52/NativeFloating/actions/runs/51898996079)） | 短滑等待系统概览停顿信号。停在 Y=1710 可见首行提示。相同三次短滑的 528 帧中未采到提示。 |
| `1.2-dev.4`（#44） | 修正横屏输入坐标到固定旋转画布的映射。相同三次短滑的 527 帧中未采到提示。1.2-dev.3 和 1.2-dev.4 各有 2 帧被自动筛为候选，人工复核均为背景。 |

**以下为 1.2-dev.4 实测。**

- **边界**　竖屏 1080 × 2404，中线 Y=1202，触发线 Y≈801.33。计算器从 Y=2360 起手，Y=801 松手，原目标为 `RECENTS`，成功创建。设置应用越线后回到 Y=802 松手保留概览。同一手势两次越线只请求一次震动。过中线再横滑恢复邻卡，无意外创建。
- **回拖**　计算器连续手势 Y=1710 → 1120 → 695 → 975 → 1520，依次为 HINT → GUIDE → READY → GUIDE → HINT。截图中同一背景点（1025,510）的绿色通道为 53 → 41 → 26 → 41 → 53，邻卡与底部操作恢复。
- **取消**　本机 Monkey 脚本指定 CANCEL 时可能实际派发 UP。连续滑到触发区后注入 `input motionevent CANCEL`，确认 Quickstep 收到 `ACTION_CANCEL`，提示窗口移除且没有浮窗交接。
- **横屏**　默认方向策略下，计算器 90° 和 270° 长滑均在顶部 360 px 显示阴影并创建浮窗。系统可将 1080 × 2404 的竖向 Launcher 画布合成到 2404 × 1080 的横屏应用上方。全局强制横屏会改变卡片轨迹，需要分开判断。
- **名额与导航**　设置、信息、计算器占满三个名额后，时钟长滑无引导或震动请求。释放一个名额后时钟成功创建。交换、收起、恢复、最大化、关闭、浮窗焦点下的 Home 和最近任务手势通过。结束时已恢复自动旋转和默认方向策略，无引导、控件或侧边图标残留。

## 1.1 统一验收

[Actions #40](https://github.com/azip52/NativeFloating/actions/runs/51891577079) 对 [26e310a](https://github.com/azip52/NativeFloating/commit/26e310ac94acb83f5f0a8a77454014c6062b59ae) 运行了 48 项单元测试并打包。`1.1-dev.6` 的 APK SHA-256 为 `4163a03c78b28ff3ec784436f18bbd8c35ce424e4768dcb94f71dbdcaa96c8c8`。Pixel 11 Pro XL 的系统框架和 Pixel Launcher 均已加载该版模块。

- **收还与退出**　信息和设置各在横竖屏收还 30 轮，共 4,791 张 SurfaceFlinger 快照。120 次恢复的内容与控件窗口在同一快照首显。124 次退出未采到末框偏移或残留，控件提前撤下的中位时间为 18.5 ms，最大 53 ms。
- **首显时间**　从视口请求到两者齐全，中位数 114.5 ms，P95 为 139 ms，最大 151 ms。单看竖屏信息，内容与控件齐全由基线 340 ms 降至 116.5 ms，内容单独首见从 57.5 ms 增至 116.5 ms。后续可评估提前准备缓冲，同时保持首显几何和输入一致。
- **连续缩放**　设置的 204 个不同几何样本中 203 个四边对齐。首次右下角缩放有一个样本出现水平 12 px、竖直 27 px 的偏差，17 ms 后恢复。此前左角拖动中的持续偏移未重现。
- **触摸与恢复**　390 dpi 下宽 353 px 仅保留两角，354 px 恢复六个触摸区。点击已隐藏的顶栏位置能进入应用搜索。系统改写逻辑尺寸后 607 ms 恢复原视口。Home、最近任务和从桌面重开已收起应用时移除图标均通过。
- **视频**　横屏 VLC 的两次创建和六次还原均在目标框内显示应用与控件。两次创建从等待到停止确认分别为 61 ms、56 ms。视频层晚于窗口 101–1,240 ms，播放器首图日志到视频层可见仅 0–10 ms。移动和双角缩放后比例和播放正常。YouTube 只验证了离线页面。

### 1.1 改造过程与复测要点

改造前竖屏信息基线为 12 次恢复，目标框正确至六控件齐全的中位时差为 285 ms。12 次收起和 2 次关闭中有 11 次短暂残留。此时差与上节从视口请求开始计算的总时长起点不同。

| 版本 | 关键变更与证据 |
| --- | --- |
| `1.1-dev.1` | [#34](https://github.com/azip52/NativeFloating/actions/runs/51887753981) 因缺少 `WindowDrag.expiresAt` 编译失败。[5a783bc](https://github.com/azip52/NativeFloating/commit/5a783bc) 补齐字段后 [#35](https://github.com/azip52/NativeFloating/actions/runs/51887888655) 通过。按代次恢复、三应用交换、四次角标缩放已验证，设置尺寸漂移 771 ms 后恢复。信息连续 9 次还原的六控件延迟中位数 57 ms，10 次退出无控件拖尾，仍有两次首帧全屏和一次收起前偏移。 |
| `1.1-dev.2`（[#36](https://github.com/azip52/NativeFloating/actions/runs/51888574399)） | 限定转场可见性处理。12 次恢复和 13 次退出未采到全屏闪帧、偏移或残留，六控件分批出现的中位时差仍为 58.5 ms。 |
| `1.1-dev.3`（[#37](https://github.com/azip52/NativeFloating/actions/runs/51889747980)） | 六个控件合并到单一窗口，首轮布局禁用输入，重绘与任务呈现同步。 |
| `1.1-dev.4`（[#38](https://github.com/azip52/NativeFloating/actions/runs/51890238297)） | 采用系统公开的单个覆盖窗口遮挡上限。单独限制触摸区域无法避免 Android 拒绝内容区触摸。还原时控件父层与任务一起解除遮挡。 |
| `1.1-dev.5`（[#39](https://github.com/azip52/NativeFloating/actions/runs/51890591007)） | 适配测试机 `ActivityRecord.activityStopped` 新增的 `HandoffActivityData` 参数，仅观察停止完成，不读取交接内容。 |
| `1.1-dev.6`（#40） | 关闭控件窗口单独的位移动画，串行提交缩放重绘，避免新的布局请求覆盖未完成的同步序号。 |

全局强制横屏时，即使没有浮窗也能复现 Pixel Launcher 首排图标持续重叠。默认方向策略下，VLC 回桌面途中出现过图标短暂侧转，结束后竖屏排列正常。

## 早期版本与验收依据

| 版本 | 关键变化与当时的验收范围 |
| --- | --- |
| `0.1.0-dev.1` 至 `0.1.0-dev.15`（1–15） | 先后完成手势跟踪与反馈、原生 freeform、置顶与侧边图标、移动和缩放、固定视口和视频交接。见[故障记录](#过往故障与修复依据)。 |
| `0.1`（16） | [16c579c](https://github.com/azip52/NativeFloating/commit/16c579cebfbd8f6a9822e1ec596c6273efcf35e6) · [#18](https://github.com/azip52/NativeFloating/actions/runs/51706163895)。用户确认常规应用布局、等比缩放、VLC 横屏播放与 YouTube 通过阶段测试。 |
| `0.2-dev.1`（17） | 依据浮窗焦点路由 Home 和最近任务。上滑频繁进入 Google 搜索，日志确认实际入口为「圈定即搜」。 |
| `0.2-dev.2`（18） | [#20](https://github.com/azip52/NativeFloating/actions/runs/51708954456)。接管移到原始触摸流。测试机关闭「圈定即搜」后，自动触摸验证建窗、Home 缩小及停顿后收起并进入概览。 |
| `0.2-dev.3`（19） | [#21](https://github.com/azip52/NativeFloating/actions/runs/51740394010)。扩大底角热区，增加尺寸恢复和异常退出清理。该版单测覆盖漏接坐标与边界，后续真机恢复结果见 [1.1](#11-统一验收)。 |
| [Git 标签 1.0](https://github.com/azip52/NativeFloating/tree/1.0) | 指向 `dbd10f7`。该提交的 APK 配置仍为 `0.2-dev.3`（19），不能按标签名推断应用版本。 |
| `0.2-dev.4`、`0.2-dev.5`（20、21） | 新任务建窗时收起旧浮窗，修正控件布局、横屏缩放及收起时序。[交换](https://github.com/azip52/NativeFloating/commit/df013fb) · [横屏缩放](https://github.com/azip52/NativeFloating/commit/c16ae6c) |
| `1.0-dev.1`（22） | 首滑移动 939 px，超过当时的 720 px 位移门槛。起手记录的是信息，VLC 随后获得焦点。同机竖屏重放捕获 `result=TASK_COUNT`。 |
| `1.0-dev.2`（23） | 引入同次转场的唯一退后台任务补选。VLC 横屏全屏播放时先缩放信息浮窗，直接松手（`HOME`）和停顿松手（`RECENTS`）各一轮。两轮起手均记录为信息，首滑均记录 `source=closing_transition`，随后信息收起、VLC 展开。多候选场景未在该轮验证。 |
| `1.0-dev.3`（24） | 窄窗隐藏顶栏，竖屏桌面和横屏播放器均确认仅余两角，原顶栏位置可以点到内容。此时独立阴影在运动中偶有分离。 |
| [`1.0-dev.4`](https://github.com/azip52/NativeFloating/tree/1.0-dev.4)（25） | [Actions #33](https://github.com/azip52/NativeFloating/actions/runs/51772467620)。改用任务表面投影，退出时清理。528 个录屏帧中有 294 个运动帧，未见独立投影脱离。恢复闪帧、控件时差和 VLC 重建延迟转入 1.1 跟踪。 |

`1.0-dev.4` 的 [#32](https://github.com/azip52/NativeFloating/actions/runs/51772467553) 和 #33 均来自 `90eda73`。基线选用 #33 的 APK，SHA-256 为 `990924f9939b201de48accf937fcc5bb42a1d32ebdef05c1d4194acf82af836d`。

## 过往故障与修复依据

1. **建窗难触发或反馈太晚。** 早期[连续上滑阈值](https://github.com/azip52/NativeFloating/commit/263d02f)依据导航轴位移。自 `1.2-dev.1` 起按手指在屏幕上的位置判断。回放历史日志要先看版本，越线时反馈，松手才决定是否接管。
2. **置顶失效，或拖动时按钮先走、画面跟在后面。** 早期出现切换前台应用后浮窗消失，以及只移动控件栏的情况。后来将置顶落实到任务，主路径按帧对任务和控件一起提交位置。用户已确认拖动同步改善。继续优化性能时要保留这一同步关系。[任务置顶](https://github.com/azip52/NativeFloating/commit/72ef45e) · [同步合成](https://github.com/azip52/NativeFloating/commit/724b10e)
3. **横屏 VLC 黑屏、锁屏解锁后恢复，或播放中缩放时画面突然放大。** 用户的复现顺序是播放 → 旋转至横屏 → 在 VLC 内锁定方向 → 长上滑。保留进入前的视口，并对 VLC 横屏播放页设置有上限的交接等待。随后补上原生表面更新、转场完成时重新应用合成变换。对应的用户确认见 0.1，后续首帧数据见 1.1。[固定原布局](https://github.com/azip52/NativeFloating/commit/49ba954) · [VLC 交接](https://github.com/azip52/NativeFloating/commit/7a1b1df) · [转场补偿](https://github.com/azip52/NativeFloating/commit/9836c61)
4. **上滑误触「圈定即搜」。** 在若干失败样本中，Quickstep 先取消最近任务动画，约 450 ms 后导航条长按识别器激活。等待 `calculateEndTarget` 再接管会错过这些输入流。`0.2-dev.2` 在确认浮窗有焦点且手指明确上滑时提前接管，向原识别器发送取消事件。定位时同时检查模块的 `FLOATING_NAVIGATION_CLAIM`、`FLOATING_NAVIGATION_RELEASE` 和 Launcher 手势历史中的 `NavHandleLongPressInputConsumer`。[修复提交](https://github.com/azip52/NativeFloating/commit/1a34a5c)
5. **缩放后内容铺满屏幕，按钮仍留在原位。** 下方样本可由输入命中和原生任务尺寸改写解释，应与播放器视频表面黑屏分开排查。

## 历史故障样本与 0.2-dev.3 的处理

`0.2-dev.2` 的设置应用任务曾以 `task=260` 复现。以下 ID 和坐标仅属于该次复现，新的测试应从日志读取实际值。

| 时刻或证据 | 观察 |
| --- | --- |
| 10:35:27.521 | 模块记录 `FREEFORM_SCALED`，可见框为 `[215,551][694,1617]`，原逻辑尺寸为 `1080 × 2404`。 |
| 10:35:28.215 | Shell 的 `onDragPositioningStart` 记录按下点约 `(697.9, 1628.6)`。对照输入分发器的右下角热区 `[631,1554][704,1627]`，手指落在下缘外约 1.6 px。 |
| 10:35:28.513 | Shell 记录 `onResizeEnd: boundsChanged=true`。任务边界由 `[0,161][1080,2565]` 改为 `[0,161][1080,2404]`，逻辑高度从 2404 变为 2243，窗口模式仍为 `FREEFORM`。 |

旧版恢复条件要求逻辑尺寸仍然吻合，而 Launcher 看到控件已挂载就提前返回。两者叠加解释了为什么系统改写尺寸之后，画面和控件会持续分离。查看命中位置时使用 `dumpsys input` 的最终 `touchableRegion`，单看 WindowManager 的原始布局坐标容易误判。

`0.2-dev.3` 为原 30 dp 角标向外增加 18 dp 透明触摸空间，按约 48 dp 见方布局，并为外沿预留屏幕安全边距。刷新时发现同一受管任务的实际宽高偏离捕获值，会记录 `VIEWPORT_SIZE_DRIFT`，等待 Shell 转场释放表面，恢复逻辑尺寸，再用最后成功的可见框呈现任务和控件。成功会记录 `VIEWPORT_RECOVERED`。持续约两秒仍失败时，模块撤下控件，请求聚焦任务恢复前台全屏，失焦任务退到后台。退出日志为 `VIEWPORT_RECOVERY_EXIT`，交回系统时还可能出现 `VIEWPORT_RECOVERY_RELEASED`。Launcher 进程退出时，清理已受管任务也不再要求尺寸吻合。[实现与差异](https://github.com/azip52/NativeFloating/commit/308111a58696b5d8444fd00a96169e8797f6cc65)

## 参考实现与许可证

### NativeComplements

**NativeComplements**（`f2c354c`，Apache-2.0）。参考最近任务手势跟踪、松手交接、原生任务接管和固定逻辑视口。可见手柄与命中区分别计算，转场只处理受管任务。[SwipeMini.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/SwipeMini.java) · [ServerViewport.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/ServerViewport.java) · [浮窗架构](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/docs/adaptation/floating-window.md) · [WindowControls.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowControls.java) · [NOTICE](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/NOTICE.md)

### VirtualStage

**VirtualStage**（`4ff6b69`，GPL-3.0）。该项目使用虚拟显示与浮动预览容器。参考其按下时保存原始框、等比缩放、固定对角、边界约束、侧边图标定位与几何单测。[FloatingPreviewMath.kt](https://github.com/Linoleic/VirtualStage/blob/4ff6b699b715fc9dd973a065464247a251fea83c/app/src/main/java/com/virtualstage/service/FloatingPreviewMath.kt) · [FloatingPreviewService.kt](https://github.com/Linoleic/VirtualStage/blob/4ff6b699b715fc9dd973a065464247a251fea83c/app/src/main/java/com/virtualstage/service/FloatingPreviewService.kt)

### 许可与上游声明

项目采用 GNU General Public License v3.0 only（`GPL-3.0-only`）。当前规格引用上游设计和源码位置。引入上游实现时，在对应源码与发布物中保留原有的著作权、许可证声明以及适用的 `NOTICE`，并标明改动。[许可证全文](LICENSE) · [Apache-2.0 与 GPLv3 兼容说明](https://www.apache.org/foundation/license-faq.html#GPL-compatibility)
