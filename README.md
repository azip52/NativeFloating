# NativeFloating 1.3

[![构建状态](https://img.shields.io/github/actions/workflow/status/azip52/NativeFloating/android.yml?branch=main&label=Build%20NativeFloating&logo=github)](https://github.com/azip52/NativeFloating/actions/workflows/android.yml)
![Powered by GPT-6.3-Astra](https://img.shields.io/badge/Powered%20by-GPT--6.3--Astra-202938)
![Xposed API 101](https://img.shields.io/badge/Xposed-API%20101-007ec6)
![Android 17 · API 37](https://img.shields.io/badge/Android-17%20%28API%2037%29-3c9b44?logo=android)
![Android SDK target 36](https://img.shields.io/badge/Android%20SDK-target%2036-82b600?logo=android)

> **由 GPT-6.3-Astra 开发**
>
> **[前往 GitHub Actions 下载 1.3](https://github.com/azip52/NativeFloating/actions/runs/51901774535)** · 仅通过 Actions 构建产物分发，不提供 GitHub Releases。

从屏幕底部连续上滑，就能把正在使用的应用变成浮窗。你可以一边看视频一边回消息，也可以把计算器收在屏幕边缘，需要时点一下继续用。

## 安装前确认

- 理论上支持运行 **Android 17（API 37）** 的原生或类原生系统，需使用 **Pixel 启动器**和**手势导航**。开发和测试使用 **Google Pixel 11 Pro XL（Android 17）**。
- 请在系统设置中**关闭「圈定即搜」**，避免与从屏幕底部上滑开启浮窗的手势冲突。
- 手机已取得 Root 权限，并安装支持现代 Xposed 模块的框架，如 Vector 或兼容的 LSPosed 版本。
- 想放入浮窗的应用需要支持多窗口。

## 下载与启用

> [!IMPORTANT]
> **升级前请注意**
>
> 每次 GitHub Actions 构建的 APK 签名都不同，Android 通常会拒绝覆盖安装。下载新版 APK 后，请**先卸载旧版 NativeFloating，再安装新版**，然后重新启用模块并确认两个作用域。
>
> 如果设备已使用「核心破解」，即使覆盖安装成功，也不能证明新旧 APK 的签名一致。请只从本仓库的 Actions 下载 APK。

1. 登录 GitHub，打开 [NativeFloating 1.3 的构建页面](https://github.com/azip52/NativeFloating/actions/runs/51901774535)。
2. 在运行详情页下方找到 **Artifacts（构建产物）**，点击 **NativeFloating-debug**。解压下载的 ZIP，将其中的 `app-debug.apk` 安装到手机。
3. 打开 Xposed 管理器，启用 **NativeFloating**，勾选 **系统框架（System Framework）** 和 **Pixel 启动器（Pixel Launcher）** 两个作用域，应用更改。
4. 重启手机，打开计算器等支持多窗口的应用，尝试下方手势。

如果看不到下载入口，先确认已登录 GitHub。产物过期时，请在 [Android 构建列表](https://github.com/azip52/NativeFloating/actions/workflows/android.yml?query=branch%3Amain) 中选择带绿色对勾的较新构建，并留意版本号。

## 上滑开启浮窗

1. 在全屏应用中，从屏幕底部上滑。看到 **“继续上滑开启浮窗”** 时，保持手指按住。
2. 滑过屏幕中线，其他应用卡片会淡出。跟随 **“拖动到此处开启浮窗”** 的提示，继续滑向顶部阴影区。
3. 手指进入屏幕顶部三分之一，阴影加深。看到 **“松开开启浮窗”** 时松手即可。

**想取消？** 保持按住并下滑，退出阴影区就不会开启浮窗。继续拖回屏幕下半部，其他应用卡片会重新出现。已松手进入最近任务时，请先回到全屏应用，再从底部连续上滑。

## 移动、缩放与切换

| 想做什么 | 怎么操作 |
| --- | --- |
| 移动浮窗 | 拖动顶部横条。 |
| 等比缩放 | 拖动左下角或右下角的白色弧线。窗口太小时顶栏会自动隐藏，向外拖大即可恢复。 |
| 收到侧边 | 点左上角的最小化按钮。按住侧边图标可上下移动或拖到另一侧。 |
| 恢复或切换 | 点侧边图标，浮窗会回到收起前的大小和位置。当前展开的浮窗会自动收起。 |
| 返回全屏 | 点左上角的最大化按钮，继续使用当前页面。 |
| 关闭浮窗 | 点右上角的关闭按钮。应用退到后台，仍可从最近任务打开。 |

最多可同时保留 **3 个不同应用**，一次展开 **1 个浮窗**。名额已满时，先将一个浮窗最大化或关闭，再添加其他应用。最小化仍会占用名额。

## 手势作用在哪个应用？

先点一下想操作的区域。点过浮窗外的全屏应用后，返回、主页和最近任务手势照常作用于主屏。点过浮窗后，手势会有以下效果。

| 手势 | 浮窗的变化 |
| --- | --- |
| 从屏幕边缘返回 | 在浮窗内返回上一页。 |
| 从底部上滑后直接松手 | 浮窗缩到右上角，仍显示应用内容，主屏保留当前页面。 |
| 从底部上滑，稍作停顿再松手 | 浮窗收成侧边图标，主屏打开最近任务。 |

**没有出现上滑提示？** 先点一下全屏应用，确认还有空余名额，再用计算器试一次。如果所有应用都没有提示，请检查两个作用域是否都已启用，并在应用更改后重启手机。

## 参考项目

- [AIXINJUELUOAI/NativeComplements](https://github.com/AIXINJUELUOAI/NativeComplements) · 上滑开启浮窗、保留应用原有布局。
- [Linoleic/VirtualStage](https://github.com/Linoleic/VirtualStage) · 浮窗等比缩放、侧边图标停靠。

## 许可证

[GNU GPL v3.0 only](LICENSE)
