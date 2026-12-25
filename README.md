# NativeFloating

NativeFloating 是一个面向类原生 Android 的浮窗模块。用户从前台应用连续上滑，将当前任务切换到浮窗。浮窗支持移动、等比缩放、最小化到侧边、恢复全屏和退到后台。

项目处于早期开发。首版以 Pixel 11 Pro XL 上的 Android 17（API 37）、手势导航和 Root + LSPosed 为开发及验收目标。

## 当前开发状态

Git 标签 `1.0` 记录了已阶段验收的基线。后续开发在 `fix/float-swap-and-control-layout` 分支上进行，当前应用为 **`1.0-dev.4`（版本码 25）**。GitHub Actions 已通过单元测试并生成 APK，已覆盖安装到 Pixel 11 Pro XL 并发出重启命令。[当前代码](https://github.com/azip52/NativeFloating/tree/1.0-dev.4) · [构建产物](https://github.com/azip52/NativeFloating/actions/runs/51772467620)

真机已验证横屏 VLC 首次长上滑时收起原有信息浮窗，以及窄窗顶栏随宽度隐藏和恢复。新版为解决运动中阴影短暂脱离的问题，将整窗投影移到任务表面。**新版阴影的真机逐帧验收仍待完成**。接手时从这项测试继续。[开发交接](HANDOFF.md#接手后的第一项测试)

## 唯一触发入口

1. 最近一次有效触摸落在主屏的可接管前台全屏应用中时，从系统导航区域开始一次连续上滑。普通打开最近任务的短滑保持系统行为。
2. 从底部滑到距屏幕顶部约 **三分之一** 的位置时，单应用手势达到触发线。系统触觉反馈开启时，立即请求一次 **30 毫秒**的震动，使用系统强度。判定使用同一手势的累计位移，阈值为当前导航轴长度的 **三分之二**。
3. 松手时，只有仍达到这条触发线、原生手势允许接管且目标任务有效，才将手势开始时的前台任务转成浮窗。回拖到阈值以内、取消手势或接管失败时，交由系统完成原生手势。

已打开的侧边图标仅用于恢复对应浮窗。创建浮窗统一从上述手势进入。

## 浮窗操作

| 控件 | 行为 |
| --- | --- |
| 左上角最大化 | 将同一个任务恢复为前台全屏，保留当前页面。 |
| 左上角最小化 | 将浮窗收成侧边应用图标，首次默认位于右上方。点击图标恢复收起前的尺寸和位置。 |
| 右上角关闭 | 移除浮窗和侧边图标，将同一个任务退到后台并保留在最近任务中。应用的进程和服务继续由 Android 管理。 |
| 顶部拖动横条 | 按住拖动浮窗。松手后保持位置，横条留在可触达区域。 |
| 左下角、右下角 | 按住任一角连续等比缩放，固定对侧上角。 |

## 系统导航手势

系统手势按下时记录原生任务焦点，并在本次手势中沿用该目标。浮窗有焦点且起手为有效上滑时，模块提前接管本次手势。连续上滑后直接松手对应主页，上滑到位后停顿至少约 140 毫秒再松手对应最近任务。导航条原地长按和横向切换沿用系统行为。

拖动浮窗控件时会将焦点交回浮窗。点击侧边图标并成功恢复后，系统把恢复的任务带到前台。只有侧边图标时，导航目标为主屏。

| 手势 | 最近触摸主屏 | 最近触摸浮窗 |
| --- | --- | --- |
| 返回 | 主屏前台应用按系统规则返回。 | 浮窗内的应用按自身的返回栈返回。 |
| 回到主页 | 主屏按系统规则回到桌面。 | 浮窗缩到最小可见尺寸并移到右上角，仍显示应用内容，主屏保留当前页面。 |
| 打开最近任务 | 主屏按系统规则打开最近任务，同一手势继续上滑时仍可满足创建浮窗的条件。 | 当前浮窗收成侧边图标，随后在主屏打开原生最近任务。本次手势仅执行这两步。 |

## 多任务与置顶

- 同时管理最多 **三个不同应用**，且同一时间最多展开 **一个浮窗**。满额时可以显示三个侧边图标，或一个浮窗加两个侧边图标。最大化、关闭或任务退出后释放名额。
- 还有空余名额时，从另一个前台全屏应用长上滑，会在同一次系统转场中把已展开的浮窗收成侧边图标，并展开新应用。点击侧边图标时，将目标恢复到收起前的尺寸和位置，当前展开的浮窗同时收起。图标交换沿用原来的两个名额。
- 侧边图标可以按住沿左、右边缘上下拖动，也可以横跨屏幕拖到另一侧。松手时吸附到较近一侧，保留落点的高度，并避开系统遮挡和其他图标。拖动完成后保留该应用的侧边停靠位置，普通点击仍用于恢复浮窗。
- 浮窗和侧边图标常驻在桌面与普通应用之上，切换前台应用时保持置顶。锁屏、系统授权和身份验证界面由系统优先显示。
- 三个名额占满时，新任务继续走原生手势，现有任务不变。

## 尺寸与横屏

以竖屏屏幕宽度为参照，最小、默认、最大外框宽度的首版目标分别为 **28%、56%、84%**。首次展开使用默认尺寸并居中。窗口按安全区域收敛。当三个顶部按钮和拖动横条放不进同一行时，整条顶栏隐藏，保留应用画面和左右底角缩放。拖动任一底角放大至足够宽，顶栏自动恢复。窗口和两处白色缩放弧的外缘共用一层连续阴影。

进入浮窗时，以应用在前台的逻辑视口为基准保留布局尺寸、密度和内容方向。拖动缩放只更新屏幕上的位置、外框尺寸和内容的合成比例。应用原有的最小布局尺寸仍适用于它自己的逻辑视口，浮窗外框可以显示得更小。

横屏任务在竖屏桌面上继续以横向比例显示，优先保留应用转入前实际的宽高比。例如，16:9 的播放器画面等比缩成横向矩形，四边保持完整。浮窗宽高比与手机当前方向分别处理。

## 实现与验收

`0.2-dev.3` 把两个底角的可触摸区域向窗外扩展到约 48 dp 见方，白色弧线保持原有尺寸。若 Android 原生缩放改写了受管任务的逻辑宽高，模块在转场结束后恢复原始宽高，并按最后一次成功显示的位置重新对齐画面和控件。日志 `VIEWPORT_SIZE_DRIFT` 和 `VIEWPORT_RECOVERED` 分别记录检测和恢复。持续两秒仍未恢复时，模块撤下控件并请求恢复全屏。

- **手势接管**。沿用系统最近任务的手势和转场。松手时核对同一手势跟踪的任务、当前用户及显示器。只在成功接管后提交浮窗转场。
- **触觉验收**。手指仍按住时，首次超过触发阈值便应感到一次震动。同一次手势回拖后再越过阈值或随后松手，均不会重复震动。震动表示已达到距离要求，松手时仍按当时的距离和任务状态判定。
- **任务与呈现**。用原生 `freeform` 承载真实任务，以合成变换处理拖动和缩放。画面、触控命中和输入坐标使用一致的变换。状态栏、挖孔、键盘、旋转及系统安全界面变化时重新计算可用范围。任务消失或接管失败时清理本模块的控件并恢复系统窗口状态。
- **真机通过条件**。连续上滑可以创建浮窗，普通回桌面、普通打开最近任务和取消手势保持系统行为。反复从两个底角缩放时，应用报告的逻辑宽高与密度保持稳定，按钮和应用内容的触控位置对齐。横屏播放器浮在竖屏桌面上时保持比例，最大化、收起、恢复和关闭均作用于原任务。
- **多任务验收**。保持 A 展开，从 B 的全屏页长上滑，再从 C 的全屏页长上滑。确认每次只有新任务展开，旧任务收成侧边图标。尝试第四个应用时应保留原生手势，再点 A 的图标，确认 A 恢复收起前的位置和大小，B、C 留在侧边。覆盖连续快速点击、转场失败和释放名额后加入新应用。
- **控件对齐验收**。拖动、双底角缩放或用主页手势缩小浮窗后，将屏幕从竖屏转为横屏再转回。检查顶部按钮和两处白色弧线仍贴着窗口，并从各自的可见位置再次操作。对照 `dumpsys window windows` 和 `dumpsys input` 检查控件窗口及最终命中区。
- **手势与图标验收**。主屏和浮窗交替获得最后一次触摸后，分别验证返回、主页和最近任务。浮窗主页手势应落到右上角最小可见窗口，浮窗最近任务手势应收成图标并打开主屏概览。图标在同侧上下拖动、跨屏换边后应保持可点击，且拖动松手时保持收起状态。

## 构建与真机测试

GitHub Actions 使用 Java 17 运行 `:app:testDebugUnitTest` 和 `:app:assembleDebug`，上传名为 `NativeFloating-debug` 的调试 APK 产物。测试版本沿用同一个 `applicationId`，各次调试签名以构建产物为准。[构建工作流](.github/workflows/android.yml)

每次 GitHub Actions 构建成功后，从对应运行下载 APK，用 ADB 覆盖安装到 Pixel 11 Pro XL。安装成功后核对应用版本，自动重启测试机，并在对话中提示用户解锁。设备重新连上 ADB 后，等到系统启动完成、用户已解锁且锁屏已解除，再检查模块加载日志并继续真机测试。设备拒绝安装时记录原因。

包名为 `io.github.azip52.nativefloating`。在 Xposed 中同时勾选 Pixel Launcher 和系统框架（System Framework），启用并重启后，从支持多窗口的普通全屏应用做一次长上滑，然后依次验证最小化、侧边恢复、点击另一应用图标进行交换，以及关闭后从最近任务返回。可通过 `adb logcat -d -s NativeFloating` 查看 `FREEFORM_ENTERED`、`FREEFORM_MINIMIZED`、`FREEFORM_RESTORED`、`FREEFORM_CLOSED` 和 `FREEFORM_MAXIMIZED` 的任务 ID。普通回桌面和普通进入最近任务保持系统行为。

系统侧合成就绪时会记录 `VIEWPORT_SERVER_READY`，接管前记录 `VIEWPORT_CAPTURED`。VLC 横屏播放页记录 `VIEWPORT_VIDEO_HANDOFF_WAIT` 和 `VIEWPORT_VIDEO_HANDOFF_STOPPED`，可与解码器连接新表面的时间对照。拖动顶部横条或底角后，可用 `FREEFORM_MOVED` 与 `FREEFORM_SCALED` 比较外框与逻辑边界。真机验收包括缩放后收起并恢复、检查横屏内容是否完整、播放视频时拖动，以及确认缩放后的触控位置。拖动侧边图标后，`FREEFORM_DOCK_MOVED` 记录当前边缘和纵向位置。

## 参考代码

- **NativeComplements**（`f2c354c`，Apache-2.0）。参考最近任务手势的跟踪、松手交接、原生任务接管和固定逻辑视口。NativeFloating 使用导航轴三分之二处的单一触发线。[SwipeMini.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/SwipeMini.java) · [ServerViewport.java](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/ServerViewport.java) · [浮窗架构](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/docs/adaptation/floating-window.md) · [NOTICE](https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/NOTICE.md)
- **VirtualStage**（`4ff6b69`，GPL-3.0）。参考等比缩放、对侧锚定、边界约束与侧边图标定位。[FloatingPreviewMath.kt](https://github.com/Linoleic/VirtualStage/blob/4ff6b699b715fc9dd973a065464247a251fea83c/app/src/main/java/com/virtualstage/service/FloatingPreviewMath.kt) · [FloatingPreviewService.kt](https://github.com/Linoleic/VirtualStage/blob/4ff6b699b715fc9dd973a065464247a251fea83c/app/src/main/java/com/virtualstage/service/FloatingPreviewService.kt)

## 开源许可证

项目采用 GNU General Public License v3.0 only（`GPL-3.0-only`）。当前规格引用上游设计和源码位置。引入上游实现时，在对应源码与发布物中保留原有的著作权、许可证声明以及适用的 `NOTICE`，并标明改动。[许可证全文](LICENSE) · [Apache-2.0 与 GPLv3 兼容说明](https://www.apache.org/foundation/license-faq.html#GPL-compatibility)
