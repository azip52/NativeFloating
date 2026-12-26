# NativeFloating 开发交接

## 当前版本与分发

**1.3 · versionCode 36**。开发统一在 `main` 进行。1.3 沿用 [1.2-dev.4 的功能代码](https://github.com/azip52/NativeFloating/commit/693b6a846d28d685379d15298970fb735ae725bb)，更新了 [APK 版本](app/build.gradle.kts) 和文档。[使用指南](README.md) 面向用户。项目署名为 **GPT-6.3-Astra**。

- 版本标记使用与 `versionName` 相同的 Git 标签 `1.3`。更新版本时递增 `versionCode`，先提交版本配置，再给通过构建的提交打标签。不要移动历史标签。
- APK 仅由 [GitHub Actions](https://github.com/azip52/NativeFloating/actions/workflows/android.yml) 分发，不创建 GitHub Release。用户登录 GitHub 后从成功运行的 Artifacts 下载 `NativeFloating-debug`，解压得到 `app-debug.apk`。调试签名以实际构建为准。
- 目标环境为 Android 17（API 37）、Pixel 启动器、手势导航、Root 和兼容现代 Xposed API 的框架。模块清单声明 [最低 Xposed API 101](app/src/main/resources/META-INF/xposed/module.prop)。固定作用域为系统框架及 Pixel 启动器。主要测试机为 Pixel 11 Pro XL。
- 各版本的真机结果归属各自的 APK。升级时分别核对提交、构建产物和设备上的包，避免将过往验收数字当作新版本的复测结果。

[交互规格](#交互规格) · [代码入口](#设计取舍与代码入口) · [构建与诊断](#开发与诊断流程) · [回归清单](#安装流程与后续回归) · [历史版本](#版本与证据) · [故障记录](#过往故障与修复依据) · [参考代码](#参考实现与许可证)

## 交互规格

### 从全屏创建浮窗

1. 最近一次有效触摸落在主屏的可接管前台全屏应用中时，从系统导航区域开始一次连续上滑。普通打开最近任务的短滑保持系统行为。
2. 保持手指按住，短滑停顿进入概览，或连续上滑到距底部三分之一处。若当前任务可接管，顶部出现白色提示“继续上滑开启浮窗”。手指到达屏幕中线后，其他任务及概览操作栏淡出，当前应用卡片沿用系统缩放和跟手轨迹，顶部三分之一变暗，提示改为“拖动到此处开启浮窗”。
3. 手指进入顶部 **三分之一**，阴影加深，提示“松开开启浮窗”。系统触觉反馈开启时，首次越线请求一次 **30 毫秒**系统强度震动。退出该区域立即取消创建资格，回到中线下方再恢复其他卡片。中线回退有 0.5% 屏高的防抖余量，创建边界没有余量。
4. 松手时仍在触发区、原生手势允许接管且同一任务仍符合条件，才交接到浮窗。明显横向切换、多指、取消或方向变化时恢复系统处理。已松手的静态概览不显示引导。三个名额已满或目标不可接管时保留原生手势。

以上以底部导航为例。边界按默认显示器当前逻辑尺寸及手指屏幕坐标计算，起手离底边的距离不会移动触发线。侧边导航以相对导航边的方向计算。

已打开的侧边图标仅用于恢复对应浮窗。创建浮窗统一从上述手势进入。

### 浮窗控件与导航

| 控件 | 行为 |
| --- | --- |
| 左上角最大化 | 将同一个任务恢复为前台全屏，保留当前页面。 |
| 左上角最小化 | 将浮窗收成侧边应用图标，首次默认位于右上方。点击图标恢复收起前的尺寸和位置。 |
| 右上角关闭 | 移除浮窗和侧边图标，将同一个任务退到后台并保留在最近任务中。应用的进程和服务继续由 Android 管理。 |
| 顶部拖动横条 | 按住拖动浮窗。松手后保持位置，横条留在可触达区域。 |
| 左下角、右下角 | 按住任一角连续等比缩放，固定对侧上角。 |

系统手势按下时记录原生任务焦点，并在本次手势中沿用该目标。浮窗有焦点且起手为有效上滑时，模块提前接管本次手势。连续上滑后直接松手对应主页，上滑到位后停顿至少约 140 毫秒再松手对应最近任务。导航条原地长按和横向切换沿用系统行为。

拖动浮窗控件时会将焦点交回浮窗。点击侧边图标并成功恢复后，系统把恢复的任务带到前台。只有侧边图标时，导航目标为主屏。

| 手势 | 最近触摸主屏 | 最近触摸浮窗 |
| --- | --- | --- |
| 返回 | 主屏前台应用按系统规则返回。 | 浮窗内的应用按自身的返回栈返回。 |
| 回到主页 | 主屏按系统规则回到桌面。 | 浮窗缩到最小可见尺寸并移到右上角，仍显示应用内容，主屏保留当前页面。 |
| 打开最近任务 | 主屏按系统规则打开最近任务，同一手势继续上滑时仍可满足创建浮窗的条件。 | 当前浮窗收成侧边图标，随后在主屏打开原生最近任务。本次手势仅执行这两步。 |

### 多任务与置顶

- 同时管理最多 **三个不同应用**，且同一时间最多展开 **一个浮窗**。满额时可以显示三个侧边图标，或一个浮窗加两个侧边图标。最大化、关闭或任务退出后释放名额。
- 还有空余名额时，从另一个前台全屏应用长上滑，会在同一次系统转场中把已展开的浮窗收成侧边图标，并展开新应用。点击侧边图标时，将目标恢复到收起前的尺寸和位置，当前展开的浮窗同时收起。图标交换沿用原来的两个名额。
- 侧边图标可以按住沿左、右边缘上下拖动，也可以横跨屏幕拖到另一侧。松手时吸附到较近一侧，保留落点的高度，并避开系统遮挡和其他图标。拖动完成后保留该应用的侧边停靠位置，普通点击仍用于恢复浮窗。
- 浮窗和侧边图标常驻在桌面与普通应用之上，切换前台应用时保持置顶。锁屏、系统授权和身份验证界面由系统优先显示。
- 三个名额占满时，新任务继续走原生手势，现有任务不变。

### 布局、缩放和横屏

以竖屏屏幕宽度为参照，最小、默认、最大外框宽度的目标分别为 **28%、56%、84%**。首次展开使用默认尺寸并居中。窗口按安全区域收敛。当三个顶部按钮和拖动横条放不进同一行时，整条顶栏隐藏，保留应用画面和左右底角缩放。拖动任一底角放大至足够宽，顶栏自动恢复。窗口和两处白色缩放弧的外缘共用一层连续阴影。

进入浮窗时，以应用在前台的逻辑视口为基准保留布局尺寸、密度和内容方向。拖动缩放只更新屏幕上的位置、外框尺寸和内容的合成比例。应用原有的最小布局尺寸仍适用于它自己的逻辑视口，浮窗外框可以显示得更小。

横屏任务在竖屏桌面上继续以横向比例显示，优先保留应用转入前实际的宽高比。例如，16:9 的播放器画面等比缩成横向矩形，四边保持完整。浮窗宽高比与手机当前方向分别处理。

顶部控件为浅灰圆底和深灰图标，移动横条带 2 px 深灰衬边。浮窗的操作控件共享一个有界窗口。任务首显和尺寸变化跟随该窗口重绘，移动时在同一事务中平移两个表面。横屏 VLC 首次进入由系统停止通知和有期限的复核推进。

## 设计取舍与代码入口

核心约束是**任务的逻辑尺寸与屏幕上的可见尺寸要分开**。例如，应用可以按 1080 × 2404 排版，而只占据 479 × 1066 的显示区域。主路径使用原生 freeform 承载已有任务，捕获进入前的视口配置，再给任务表面施加缩放和平移。这样既能保留页面与返回栈，也能让横屏播放器继续使用横屏布局。用小窗可见尺寸逐帧调用任务 `setBounds` 会重新触发布局，是早期出现内容拥挤和播放器画面异常的重要区别。

| 需要改什么 | 从哪里读起 |
| --- | --- |
| 模块加载、系统版本、作用域 | [NativeFloatingModule.java](app/src/main/java/io/github/azip52/nativefloating/NativeFloatingModule.java) 校验 API 37 和 Pixel Launcher 进程，分别在 Launcher 和 `system_server` 安装钩子。 |
| 从全屏创建浮窗、触觉反馈 | [QuickstepProbe.java](app/src/main/java/io/github/azip52/nativefloating/QuickstepProbe.java) 从 OtherActivityInputConsumer 读取同一触摸流，把 MOVE 和 UP 屏幕坐标交给 [OverviewSwipe.java](app/src/main/java/io/github/azip52/nativefloating/OverviewSwipe.java)。仅松手后准备视口，在 Home 转场完成后交接原任务。 |
| 概览引导 | [OverviewGuide.java](app/src/main/java/io/github/azip52/nativefloating/OverviewGuide.java) 只调整邻卡及操作区的 transitionAlpha。阴影画在 Launcher 根视图，只有单行文字使用无焦点、不可触摸的提示窗口，避开实时任务表面遮挡。 |
| 已展开浮窗的导航 | [FloatingNavigation.java](app/src/main/java/io/github/azip52/nativefloating/FloatingNavigation.java) 在 Quickstep 导航区域内跟踪单指输入。[FloatingSwipe.java](app/src/main/java/io/github/azip52/nativefloating/FloatingSwipe.java) 区分快速松手与上滑后约 140 ms 的停顿。这是另一条路径，调整它不会改变创建阈值。 |
| 任务状态、图标交换、拖动恢复 | [FreeformTask.java](app/src/main/java/io/github/azip52/nativefloating/FreeformTask.java) 中 `managed` 表示当前展开任务，`docked` 保存已收起任务，`change` 跟踪尚待系统确认的切换。重点看 `setFreeform`、`presentMove`、`refreshExpanded` 和 `settleChange`。任务身份同时核对 token，任务 ID 用于定位日志。 |
| 固定逻辑视口、同步合成 | [ViewportWire.java](app/src/main/java/io/github/azip52/nativefloating/ViewportWire.java) 传递捕获、启动、呈现和停止请求。[ViewportServer.java](app/src/main/java/io/github/azip52/nativefloating/ViewportServer.java) 在受管任务上把任务与控件的位置写入同一事务。[ViewportLayout.java](app/src/main/java/io/github/azip52/nativefloating/ViewportLayout.java) 处理交给客户端的布局配置、窗口坐标和 insets。 |
| 控件热区与拖动几何 | [FreeformControls.java](app/src/main/java/io/github/azip52/nativefloating/FreeformControls.java) 负责单个透明窗口、绘制和局部触摸区，[DragPlacement.java](app/src/main/java/io/github/azip52/nativefloating/DragPlacement.java) 计算角标、尺寸与边界，[FreeformDock.java](app/src/main/java/io/github/azip52/nativefloating/FreeformDock.java) 管理侧边图标。 |

`VIEWPORT_ATTACHED` 表示固定视口已接入。固定视口不可用时保留原生手势。

- **手势接管**。使用系统最近任务的手势和转场。预查只读任务资格，松手时核对同一手势跟踪的任务、当前用户和显示器。仅在成功接管后提交浮窗转场。
- **任务与呈现**。画面、触控命中和输入坐标使用一致的变换。状态栏、挖孔、键盘、旋转及系统安全界面变化时重新计算可用范围。任务消失或接管失败时清理本模块的控件并恢复系统窗口状态。

## 开发与诊断流程

- 构建统一由 GitHub Actions 完成。工作流使用 Java 17，运行 `:app:testDebugUnitTest` 和 `:app:assembleDebug`，产物名为 `NativeFloating-debug`。`compileSdk`、`minSdk`、`targetSdk` 当前均为 36。钩子目前只在 Android 17 / API 37 的目标环境安装。[CI 配置](.github/workflows/android.yml) · [回归测试目录](app/src/test/java/io/github/azip52/nativefloating)
- Windows 本机可用 PowerShell 7，通过本地 `127.0.0.1:7890` 代理访问 GitHub。部署前核对目标提交、Actions 运行和产物摘要，检查 APK 包名及版本，再用 `adb -s <serial> install -r <apk>` 覆盖安装。第 33 次构建中 APK 本身的 SHA-256 为 `990924f9939b201de48accf937fcc5bb42a1d32ebdef05c1d4194acf82af836d`。
- 模块包名为 `io.github.azip52.nativefloating`，作用域为 `system` 和 `com.google.android.apps.nexuslauncher`。查看启动日志中的 `VIEWPORT_SERVER_READY`、`QUICKSTEP_READY`、`FLOATING_NAVIGATION_READY`。若日志缓冲已滚动，先开实时日志，再做一次有时间标记的复现。[作用域](app/src/main/resources/META-INF/xposed/scope.list)

以下为 PowerShell 只读诊断命令。在已确认的测试机上运行。连接多台时给每条 adb 命令加 `-s <测试机序列号>`。

```powershell
$adb = Join-Path $env:LOCALAPPDATA 'Android/Sdk/platform-tools/adb.exe'
& $adb devices -l
& $adb shell dumpsys package io.github.azip52.nativefloating | Select-String 'versionName=|versionCode='
& $adb logcat -v time -s NativeFloating ShellDesktopMode ShellWindowDecoration
```

实时日志用 Ctrl+C 结束。发生画面与边框错位时，先保留现场，再按相同任务 ID 对照这三个视角。

```powershell
& $adb shell dumpsys activity activities | Select-String 'topResumedActivity|mode=freeform'
& $adb shell dumpsys input | Select-String 'NativeFloating controls|DragResizeInputListener'
& $adb shell dumpsys activity service com.google.android.apps.nexuslauncher/com.android.quickstep.TouchInteractionService
```

### 日志与操作对照

| 操作 | 核对要点 |
| --- | --- |
| 启动和上滑 | `VIEWPORT_SERVER_READY`、`QUICKSTEP_READY`、`FLOATING_NAVIGATION_READY` 三项齐全。以 `OVERVIEW_GUIDE` 查看 HINT、GUIDE、READY 的往返，松手前不得出现 `VIEWPORT_CAPTURED`。 |
| 创建、收起、还原、关闭、最大化 | 核对同一任务 ID 的 `FREEFORM_ENTERED`、`FREEFORM_MINIMIZED`、`FREEFORM_RESTORED`、`FREEFORM_CLOSED`、`FREEFORM_MAXIMIZED`。 |
| 移动、缩放和侧边图标 | 用 `FREEFORM_MOVED` 与 `FREEFORM_SCALED` 比较外框与逻辑边界。用 `FREEFORM_DOCK_MOVED` 检查侧边和纵向位置。 |
| 横屏 VLC | 比较 `VIEWPORT_VIDEO_HANDOFF_WAIT`、`VIEWPORT_VIDEO_HANDOFF_STOPPED`、解码器重新连接表面的时间及首个实际视频帧。 |

## 安装流程与后续回归

从成功的 Actions 运行下载测试包，核对 ZIP 摘要与 APK 的包名、版本和签名。测试包沿用同一个 `applicationId`。核对成功后将该包覆盖安装到本次指定的测试机。覆盖安装失败时记录设备返回的原因，保留原包和现场。

每次安装成功并核对 `versionName`、`versionCode` 后，对本次安装使用的设备执行 `adb -s <serial> reboot`。若重启后仍需要密码，再提示用户解锁。设备重连后，确认 `sys.boot_completed=1`、当前用户状态为 `RUNNING_UNLOCKED` 且锁屏已解除，再继续测试。尽早采集本次启动的 `NativeFloating` 日志，核对系统框架和 Pixel Launcher 的加载标记。若缺少模块加载标记，先检查管理器中的模块开关和两个固定作用域。

| 优先级 | 操作 | 通过依据 |
| --- | --- | --- |
| 1 | 设置进入浮窗 → 收起 → 还原 → 移至中央。从左右白弧稍靠外的位置分别连续放大、缩小。 | `FREEFORM_SCALED` 对应当前任务，逻辑宽高稳定。画面、按钮、角标与真实点击位置一起移动。对照新布局取触点，旧绝对坐标只用于相同几何条件。 |
| 2 | 在该测试任务上验证一次**确实发生**的原生尺寸改写，记录改写前后任务模式、逻辑框和可见框。 | 出现 `VIEWPORT_SIZE_DRIFT` 后应有同一任务的 `VIEWPORT_RECOVERED`，且画面、点击位置均恢复。如果整轮只有 `FREEFORM_SCALED`，只能确认角标接管成功，恢复分支仍待测。若进入退出分支，要检查旧控件是否消失。 |
| 3 | VLC 播放并锁定横屏方向 → 进入竖屏桌面上的浮窗 → 边播放边拖动、缩放 → 收起再还原。再用 YouTube 复查。 | 视频正常、比例正确，任务不越界。按钮与视频同步，点按落在可见控件。 |
| 4 | 交替触摸主屏与浮窗，分别测试返回、Home、最近任务。再试三应用交换、图标跨边拖动、最大化和关闭。 | 主屏走系统行为。浮窗 Home 缩为右上小窗，最近任务收为图标并打开原生概览。任一时刻最多展开一个，收起/关闭后没有遗留控件。 |

### 完整验收清单

- **引导和触觉验收**。分别在中线、触发线两侧停留，检查邻卡、阴影和文字，深拖时白字仍应可读。首次进入触发区应感到一次震动。同一次手势回拖再越线或松手均不会重复震动。以松手位置和任务状态决定是否创建，松手或中断后检查提示窗口和邻卡都已复原。
- **真机通过条件**。连续上滑可以创建浮窗，普通回桌面、普通打开最近任务和取消手势保持系统行为。反复从两个底角缩放时，应用报告的逻辑宽高与密度保持稳定，按钮和应用内容的触控位置对齐。横屏播放器浮在竖屏桌面上时保持比例，最大化、收起、恢复和关闭均作用于原任务。
- **多任务验收**。保持 A 展开，从 B 的全屏页长上滑，再从 C 的全屏页长上滑。确认每次只有新任务展开，旧任务收成侧边图标。尝试第四个应用时应保留原生手势，再点 A 的图标，确认 A 恢复收起前的位置和大小，B、C 留在侧边。覆盖连续快速点击、转场失败和释放名额后加入新应用。
- **控件对齐验收**。拖动、双底角缩放或用主页手势缩小浮窗后，将屏幕从竖屏转为横屏再转回。检查顶部按钮和两处白色弧线仍贴着窗口，并从各自的可见位置再次操作。对照 `dumpsys window windows` 和 `dumpsys input` 检查控件窗口及最终命中区。
- **手势与图标验收**。主屏和浮窗交替获得最后一次触摸后，分别验证返回、主页和最近任务。浮窗主页手势应落到右上角最小可见窗口，浮窗最近任务手势应收成图标并打开主屏概览。图标在同侧上下拖动、跨屏换边后应保持可点击，且拖动松手时保持收起状态。
- **创建与关闭**。从支持多窗口的普通全屏应用长上滑，验证最小化、从侧边还原、点另一图标交换、关闭后从最近任务返回原任务。锁屏、授权框和身份验证界面应由系统优先显示。

## 版本与证据

| 版本 | 代码与构建 | 核心变化 |
| --- | --- | --- |
| 1.3（36） | [标签](https://github.com/azip52/NativeFloating/tree/1.3) · [构建与真机检查](#13-构建与真机检查) | 将已有功能标为 1.3，分开使用指南与开发交接记录。 |
| 1.2-dev.1 至 1.2-dev.4（32–35） | [概览引导验收](#12-概览引导验收) | 同一手势复用手指位置，按屏幕比例显示可逆引导并处理横屏画布。 |
| 1.1-dev.1 至 1.1-dev.6（26–31） | [统一验收](#11-统一验收) · [改造过程](#11-改造过程与复测要点) | 任务模式与视口提交分开跟踪，补齐按代次恢复、交换回滚、释放重试和控件同步。 |
| 1.0-dev.4（25） | [代码](https://github.com/azip52/NativeFloating/tree/1.0-dev.4) · [Actions #33](https://github.com/azip52/NativeFloating/actions/runs/51772467620) | 运动阴影基线。528 个录屏帧中有 294 个运动帧，未见独立投影脱离。 |

## 1.3 构建与真机检查

[Actions #45](https://github.com/azip52/NativeFloating/actions/runs/51901774535) 对 [366c054](https://github.com/azip52/NativeFloating/commit/366c0547c91125a8166cad91a30e50c2d04a2f96) 执行了单元测试和 APK 构建，均通过。标签 `1.3` 指向该提交。已核对 `NativeFloating-debug` 的 ZIP 摘要和包内清单，`app-debug.apk` 的 SHA-256 为 `d7aae2250cca42da3362c28812d90c3de134ded0a7b669e5ca9f14dc068807ff`。

- Pixel 11 Pro XL（Android 17）从 `1.2-dev.4` 覆盖安装到 `1.3`（36），设备上的 APK 摘要与下载包一致。重启解锁后确认 `VIEWPORT_SERVER_READY`、`FLOATING_NAVIGATION_READY` 和 `QUICKSTEP_READY ... guide=true`。
- 从设置长上滑，依次记录 `HINT → GUIDE → READY`，松手后同一任务进入浮窗，六个控件触摸区齐全。点击关闭后记录 `FREEFORM_CLOSED`，回到桌面，没有提示窗口、浮窗控件或侧边图标残留。
- 本轮只验证版本升级和基本操作。手势边界、横屏与多应用交换沿用下方 1.2 的验收记录。

## 1.2 概览引导验收

[Actions #44](https://github.com/azip52/NativeFloating/actions/runs/51899711116) 已运行 53 项单元测试并打包 [693b6a8](https://github.com/azip52/NativeFloating/commit/693b6a846d28d685379d15298970fb735ae725bb)。调试 APK 的 SHA-256 为 `48e97ec1cbf14767763dac8d69e6a7d7f6227b6e2a71dfd08d52ae4948c8ff44`。Pixel 11 Pro XL，Android 17，Pixel 启动器 17 / 907。已核对安装后的包摘要、`VIEWPORT_SERVER_READY` 和 `QUICKSTEP_READY ... guide=true`。

- `1.2-dev.4` 在默认方向策略下验证了 90°、270° 两种横屏。从计算器长滑，顶部 360 px 显示阴影，两次均创建浮窗。Android 可能在 2404 × 1080 的横屏应用上方合成 1080 × 2404 的竖向 Launcher 画布。手势尺寸和方向统一读取同一份 DisplayInfo，绘制时才把阴影转入根视图坐标。全局强制横屏会改变系统的卡片轨迹，应与默认方向策略分开验收。
- 竖屏中线位于 Y=1202，触发区下缘位于 Y≈801.33。从 Y=2360 起手，在 Y=801 松手成功创建，越线后回到 Y=802 松手保留概览。三次短滑回桌面的 527 帧录屏中未采到首行提示。其他逻辑尺寸和侧边导航由单元测试覆盖，尚未在其他机型上验证。
- `1.2-dev.1` 的文字与阴影在同一 Launcher 绘制层，高位拖动时文字被实时应用表面盖住。`1.2-dev.2` 将单行提示放在不接收触摸或焦点的独立小窗口中，白字带半透明深色底，阴影仍在当前卡片后方。松手即撤下提示，成功创建时邻卡保持隐藏到 Home 交接，取消则恢复。
- `1.2-dev.2` 普通短滑会短暂显示首行提示。用计算器从 (531,2392) 滑至 (531,1904)，时长 225 ms，三次短滑共采到 9 帧文字。`1.2-dev.3` 在距底部六分之一到三分之一之间等待 Quickstep 的概览停顿信号，持续滑至三分之一可直接显示。相同三次短滑的 528 帧录屏中未采到提示。停在 Y=1710 时仍能显示首行提示。
- 1080 × 2404 下，计算器连续手势 Y=1710 → 1120 → 695 → 975 → 1520 依次进入提示、引导、可松手、引导、提示状态。截图同一处背景的绿色通道为 53 → 41 → 26 → 41 → 53。邻卡和底部操作随回拖恢复。由 Y=2360 起手并在 Y=801 松手，系统目标 RECENTS，成功创建。
- 运行时使用 `OtherActivityInputConsumer.onMotionEvent`，MOVE 先交给 Quickstep 创建处理器，UP 在原方法之前读取。不要用 Launcher 的缩放进度或从按下位置累计的位移代替显示坐标。横向偏移达到横跨方向尺寸的 1/5 或导航轴长的 1/4 中较小者，整次手势交还系统。
- 同一手势两次进入触发区只有一次震动请求。越过半屏再横向滑动恢复邻卡，取消及回拖均无意外创建。验证取消时检查 Quickstep 收到的实际事件。此设备的 Monkey 脚本指定 CANCEL 时可能实际派发 UP，不能作为取消证据。用连续滑动到触发区后注入 `input motionevent CANCEL` 复测，确认 Quickstep 收到 `ACTION_CANCEL`、提示窗口移除且没有浮窗交接。
- 设置、信息、计算器占满三个名额后，时钟的长滑没有引导或震动请求。释放一个名额后时钟成功创建。侧边图标交换、收起、恢复、最大化、关闭、浮窗焦点下的 Home 和最近任务手势均通过。结束时测试机恢复自动旋转和默认方向策略，无提示、浮窗控件或侧边图标残留。

## 1.1 统一验收

[Actions #40](https://github.com/azip52/NativeFloating/actions/runs/51891577079) 已运行 48 项单元测试并打包 [26e310a](https://github.com/azip52/NativeFloating/commit/26e310ac94acb83f5f0a8a77454014c6062b59ae)。调试 APK 的 SHA-256 为 `4163a03c78b28ff3ec784436f18bbd8c35ce424e4768dcb94f71dbdcaa96c8c8`。Pixel 11 Pro XL 的系统框架和 Pixel Launcher 已加载同版模块。

- 信息和设置各在横竖屏收还 30 轮，4,791 张 SurfaceFlinger 快照中，120 次恢复的内容与控件窗口同帧首显，124 次退出未采到末框偏移或控件残留。视口请求到两者齐全的中位时间为 114.5 ms，P95 为 139 ms，最大为 151 ms。退出控件提前撤下的中位时间为 18.5 ms，最大为 53 ms。
- 信息竖屏从请求到齐全的中位时间由基线 340 ms 降至 116.5 ms。单看内容从 57.5 ms 增至 116.5 ms。后续应优先提前准备缓冲，保留首显几何和输入约束。
- 设置连续缩放的不同几何中，203/204 个样本四边全部对齐。首个右下角缩放样本仍有水平 12 px、竖直 27 px 偏差，17 ms 后恢复。此前左角拖动中的持续偏移未重现。下轮重点核对第一次重绘的同步序号与实际缓冲，避免按毫秒增加补偿。
- 390 dpi 下 353 px 仅保留两角，354 px 恢复六块触摸区。隐藏顶栏处点击可进入应用搜索。系统改写逻辑尺寸后，607 ms 恢复原视口。确认了 Home、最近任务和重新从桌面打开时移除侧边入口。
- 横屏 VLC 的两次创建、六次还原均在目标框内显示应用与控件，视频层仍晚 101–1,240 ms。播放器首图日志到视频层可见间隔为 0–10 ms。两次创建均出现停止通知，交接等待为 61 ms、56 ms。移动和双角缩放后视频比例和播放正常。YouTube 仅验证了离线页面。

### 1.1 改造过程与复测要点

`1.1-dev.1` 已验证按代次恢复、三应用交换和四次角标缩放。设置应用的原生尺寸漂移在 771 ms 后恢复。信息应用连续 9 次还原的六控件延迟中位数为 57 ms，10 次退出均无控件拖尾，仍有两次首帧全屏和一次收起前偏移。`1.1-dev.2` 在配对的起止事务内只对本次任务的 TO_FRONT 与 TO_BACK 处理可见性。核对 `VIEWPORT_GATE` 日志及首尾的实际图层位置，并覆盖最大化、交换和从桌面重新打开已收起应用。

`1.1-dev.2` 的 12 次恢复和 13 次退出未采到全屏闪帧、偏移或控件残留，六控件分批出现的中位时差仍为 58.5 ms。

统一验证受管任务的创建、收起、恢复、交换、最大化和关闭。核对 `VIEWPORT_SERVER_READY`、`QUICKSTEP_READY`，并检查每次操作的 `op`、`generation` 和最终任务模式。桌面和系统框架要加载同一个版本的 v5 协议。

- `1.1-dev.3` 将控件合成一个窗口，首轮布局禁用输入。任务首显、缩放和 Home 收缩通过 `WindowState.applyWithNextDraw` 串接，`FrameOrder` 拒绝过期重绘。检查 `VIEWPORT_DRAW_MERGED`、SurfaceFlinger 图层和最终输入区域。透明缓冲不代表按钮已经可见。
- `1.1-dev.4` 使用系统公开的单个覆盖窗口遮挡上限。单就触摸区域本身无法避免 Android 拒绝内容区的触摸。还原时对已校验的控件父层与任务一起解除遮挡。比较首个可见缓冲时需要同时检查控件提前和滞后两个方向。
- `MediaHandoff` 只在首次创建横屏 VLC 播放页时生效。检查 `VIEWPORT_STOP_WATCH_READY` 与 `VIEWPORT_VIDEO_HANDOFF_WAKE`，复核采用与切换相同的 96 ms 周期，最长等待 1.2 秒。首图仍由播放器决定。测试机的 Android 17 为 `ActivityRecord.activityStopped` 增加了 `HandoffActivityData` 参数，`1.1-dev.5` 适配此签名，只观察方法完成，不访问交接内容。
- 连续缩放还需逐帧检查。左下角缩放会改变窗口横坐标和宽度。从 `1.1-dev.6` 开始关闭控件窗口单独的位移动画，一次只允许一个未完成的重绘。下一帧只提交最新指针位置，防止连续变更布局覆盖尚未返回的同步序号。
- `TaskChange` 对照两侧任务和截止时间推进变更。恢复时从 `FREEFORM_MODE_CONFIRMED` 到 `VIEWPORT_ATTACHED` 分别对应模式确认与合成请求成功。后者不保证物理屏幕已经显示。系统侧就绪通知可触发 `VIEWPORT_WAKE`，漏报时有 96 ms 核对。稳定态保留 250 ms 检查。
- `ViewportSession` 区分捕获、启动、呈现、收起和释放。收起保留快照，过期回调不能移动新一代窗口。交换失败时观察 `FREEFORM_ROLLBACK` 和 `FREEFORM_RECONCILED`。出现 `VIEWPORT_RELEASE_UNCONFIRMED` 必须检查实际任务、图层及输入。任务查询和平台反射绑定在 `TaskPlatform`。
- 复测竖屏信息应用连续收起、还原和关闭，比较首个可见框、最后可见框、六控件齐全和撤除时刻。基线 12 次恢复的控件延迟中位数为 285 ms，12 次收起及 2 次关闭中 11 次有短暂残留。用 SurfaceFlinger 图层和录像判断，不能仅看客户端成功日志。
- 使用 VLC 播放本地带时间码彩条，临时选横向。分别检查首次进入、侧边恢复和最大化，对齐 onStop、Received first picture 与视频层可见时间。验收后恢复 VLC 自动感应，清理临时片。

此前桌面首排图标持续重叠的现象，在没有浮窗的 Pixel Launcher 上也能通过全局强制横屏复现。使用默认方向策略时，VLC 回桌面途中曾短暂显示侧转的图标，转场结束后竖屏排列正常。

## 早期版本与验收依据

| 版本 | 已知结果 | 解释结果时的边界 |
| --- | --- | --- |
| `0.1` | 用户确认常规应用布局、等比缩放、VLC 横屏播放与 YouTube 通过阶段测试。 | 历史版本可按提交取回。[基线 `16c579c`](https://github.com/azip52/NativeFloating/commit/16c579cebfbd8f6a9822e1ec596c6273efcf35e6) |
| `0.2-dev.1` | 开始按浮窗焦点路由 Home 和最近任务。用户报告上滑频繁打开 Google 搜索。 | 日志中的实际入口是「圈定即搜」。仅看模块的手势结束日志会漏掉被 Quickstep 提前取消的手势。 |
| `0.2-dev.2` | 将接管移到原始触摸流。按用户意愿在这台测试机关闭「圈定即搜」后，真机自动触摸验证了创建浮窗、Home 缩小、停顿后收起并打开最近任务。 | 这是特定设备和设置下的结果。仍需覆盖真实手势节奏。关闭圈定即搜是设备偏好，模块没有替用户改系统开关。[构建记录](https://github.com/azip52/NativeFloating/actions/runs/51708954456) |
| `0.2-dev.3` | 扩大底角热区，增加逻辑尺寸恢复和退出清理。单测覆盖上次漏接的真实坐标以及屏幕边界。 | 输入命中测试没有执行 Android Shell 转场。逻辑尺寸恢复、VLC 播放中缩放和异常退出清理都还需要真机验证。 |
| `0.2-dev.4`、`0.2-dev.5` | 从新应用建窗时，现有浮窗收成侧边图标。修正控件布局以及横屏下的缩放和收起时序。 | 为后续“信息浮窗 + 横屏 VLC”真机复测提供基础。[交换](https://github.com/azip52/NativeFloating/commit/df013fb) · [横屏缩放](https://github.com/azip52/NativeFloating/commit/c16ae6c) |
| [`1.0`](https://github.com/azip52/NativeFloating/tree/1.0) | 历史 Git 标签指向 `dbd10f7`。 | 该提交的 APK 配置仍是 `0.2-dev.3`（19）。回溯时需区分 Git 标签和应用版本。 |
| `1.0-dev.1`（22） | 记录 Quickstep 松手时跟踪的任务及已展开任务。 | 横屏首滑已移动 939 px，门槛为 720 px。起手时记录的是信息，VLC 随后获得焦点。同机竖屏重放捕获了 `result=TASK_COUNT`。 |
| `1.0-dev.2`（23） | 从同一手势的系统转场识别真正退到后台的全屏任务。 | 直接松手与停顿后松手各测一轮，均在首滑收起信息并展开 VLC。详见下文。 |
| `1.0-dev.3`（24） | 顶栏放不进一行时整体隐藏，放宽后恢复。 | 390 dpi 下的边界单测为 353 px 隐藏、354 px 显示。实机在竖屏桌面和横屏播放器上都观察到窄窗只余两角。点按原顶栏位置能打开信息应用的搜索页。独立绘制的阴影在运动中出现短暂分离。 |
| `1.0-dev.4`（25） | 任务表面直接投影，移除独立阴影窗口并在退出时清理投影。 | 运动阴影已通过逐帧验收。恢复闪帧、控件时差和 VLC 重建延迟已记录。 |

历史开发版本使用版本号加 `-dev.N` 的格式。可直接按标签回溯 `1.0-dev.1` 至 `1.0-dev.4`，无对应标签的版本按各节的提交或构建记录定位。

保持竖向应用的浮窗展开，让主屏播放器进入横屏，从两个底角分别缩小、放大。再用浮窗最近任务手势收起它，确认主屏停留在概览。从桌面以全屏方式打开已收起的应用时，侧边入口应随之消失。

对比缩放浮窗后立即从底边上滑，以及先轻点浮窗外的全屏应用再上滑这两种操作。核对按下时 Quickstep 记录的任务和系统切换焦点的先后顺序。若松手时的 `QUICKSTEP_RELEASE` 含有 `result=TASK_COUNT`，`running` 是这次手势跟踪的任务编号，`expanded` 是已展开浮窗的任务编号。

`1.0-dev.2`（`versionCode=23`）在 Quickstep 只记录了已展开浮窗时，核对该手势的系统转场。若其中恰好有一个符合创建条件的全屏任务正在退到后台，松手时再次核对任务 token，再交换浮窗。真机上保持 VLC 横屏全屏播放，先缩小、放大信息浮窗，再从 VLC 底边长上滑。直接松手（`HOME`）和停顿后松手（`RECENTS`）各独立测试一次，两次起手均记录为信息，两次均在首次上滑时记录 `source=closing_transition`，随后出现信息的 `FREEFORM_MINIMIZED` 和 VLC 的 `FREEFORM_ENTERED`。普通短滑、取消手势及多个候选任务仍需单独验证。

## 过往故障与修复依据

1. **创建手势难触发、震动太晚。** 用户明确要求单段长上滑。早期按整段导航轴位移判断，1.2 起按手指在屏幕中的实际位置判断。越线时反馈，松手再决定是否创建。诊断要同时看 `QUICKSTEP_THRESHOLD`、`QUICKSTEP_CANDIDATE` 和 `FREEFORM_ENTERED`，三者分别是越线、准入候选、实际进入。[连续阈值提交](https://github.com/azip52/NativeFloating/commit/263d02f)
2. **置顶失效，或拖动时按钮先走、画面跟在后面。** 早期出现切换前台应用后浮窗消失，以及只移动控件栏的情况。后来将置顶落实到任务，主路径按帧对任务和控件一起提交位置。用户已确认拖动同步改善。继续优化性能时要保留这一同步关系。[任务置顶](https://github.com/azip52/NativeFloating/commit/72ef45e) · [同步合成](https://github.com/azip52/NativeFloating/commit/724b10e)
3. **横屏 VLC 黑屏、锁屏解锁后恢复，或播放中缩放时画面突然放大。** 用户的复现顺序是播放 → 旋转至横屏 → 在 VLC 内锁定方向 → 长上滑。保留进入前的视口，并对 VLC 横屏播放页设置有上限的交接等待。随后补上原生表面更新、转场完成时重新应用合成变换。用户最终确认 VLC 和 YouTube 正常。视频交接日志为 `VIEWPORT_VIDEO_HANDOFF_*`。[固定原布局](https://github.com/azip52/NativeFloating/commit/49ba954) · [VLC 交接](https://github.com/azip52/NativeFloating/commit/7a1b1df) · [转场补偿](https://github.com/azip52/NativeFloating/commit/9836c61)
4. **上滑误触「圈定即搜」。** 在若干失败样本中，Quickstep 先取消最近任务动画，约 450 ms 后导航条长按识别器激活。等待 `calculateEndTarget` 再接管会错过这些输入流。`0.2-dev.2` 在确认浮窗有焦点且手指明确上滑时提前接管，向原识别器发送取消事件。定位时同时检查模块的 `FLOATING_NAVIGATION_CLAIM/RELEASE` 和 Launcher 手势历史中的 `NavHandleLongPressInputConsumer`。[修复提交](https://github.com/azip52/NativeFloating/commit/1a34a5c)
5. **底角缩放后应用铺满屏幕，按钮仍留在原位。** 见下一节。这次故障有系统输入和任务尺寸证据，与 VLC 视频表面黑屏应分开排查。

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

**NativeComplements**（`f2c354c`，Apache-2.0）。参考最近任务手势的跟踪、松手交接、原生任务接管和固定逻辑视口。[SwipeMini.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/SwipeMini.java) · [ServerViewport.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/ServerViewport.java) · [浮窗架构](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/docs/adaptation/floating-window.md) · [NOTICE](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/NOTICE.md)

**NativeComplements** 的手势交接、固定逻辑视口和控件可触摸区域最接近本项目。尤其值得参考的是可见手柄与命中区分别计算，以及只在受管任务上应用转场处理。当前先保留 NativeFloating 已验证的同步合成路径，若仍有漏接，再用输入证据决定是否需要调整控件组织方式。[WindowControls.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowControls.java)

### VirtualStage

**VirtualStage**（`4ff6b69`，GPL-3.0）。参考等比缩放、对侧锚定、边界约束与侧边图标定位。[FloatingPreviewMath.kt](https://github.com/Linoleic/VirtualStage/blob/4ff6b699b715fc9dd973a065464247a251fea83c/app/src/main/java/com/virtualstage/service/FloatingPreviewMath.kt) · [FloatingPreviewService.kt](https://github.com/Linoleic/VirtualStage/blob/4ff6b699b715fc9dd973a065464247a251fea83c/app/src/main/java/com/virtualstage/service/FloatingPreviewService.kt)

**VirtualStage** 使用虚拟显示与浮动预览容器。其按下时保存原始框、固定对角并独立测试几何运算的做法适合参考。NativeFloating 已有相应几何测试，本阶段最值得补的是系统转场与实际输入分发的集成验证。

### 许可与上游声明

项目采用 GNU General Public License v3.0 only（`GPL-3.0-only`）。当前规格引用上游设计和源码位置。引入上游实现时，在对应源码与发布物中保留原有的著作权、许可证声明以及适用的 `NOTICE`，并标明改动。[许可证全文](LICENSE) · [Apache-2.0 与 GPLv3 兼容说明](https://www.apache.org/foundation/license-faq.html#GPL-compatibility)
