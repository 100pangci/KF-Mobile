# KF-Mobile 验证记录

Android [v1.2.0](https://github.com/100pangci/KF-Mobile/releases/tag/v1.2.0) 使用 PR #4 合入的应用代码。发布版本为 `1.2.0`（168），沿用 v1.1.0 的包名和正式签名。见[验证与升级](v1.2/VERIFICATION.md)、[逐项实站记录](v1.2/SITE.md)、[三组换序对照和模拟网络](v1.2/PERFORMANCE.md)及[新旧界面对照](v1.2/README.md)。临时测试签名不支持覆盖正式安装。

Android [v1.1.0](https://github.com/100pangci/KF-Mobile/releases/tag/v1.1.0) 使用 PR #3 合入的应用代码。发布版本为 `1.1.0`（134），沿用 v1.0.0 的包名和正式签名。见[验证汇总](v1.1/VERIFICATION.md)、[实站记录](v1.1/SITE.md)、[构建与覆盖升级](v1.1/RELEASE.md)和[离线性能](v1.1/PERFORMANCE.md)。正式安装包的校验值和安装结果见发布页。

Android [v1.0.0](https://github.com/100pangci/KF-Mobile/releases/tag/v1.0.0) 使用 PR #2 合入的应用代码。发布版本为 `1.0.0`（5），签名与升级限制见 [README](../README.md#安装与升级)。开发阶段的 [0.4.0-dev 验证](PHASE_4I.md)和[模拟器对照](PHASE_4H.md)保留当时的版本、测试环境和测量数据。站内操作的实测范围见 [0.3 记录](PHASE_3G.md)和[功能矩阵](FEATURE_MATRIX.md)。[持续集成](PHASE_3A.md)说明如何定位构建和设备报告。真机基准与七天连续试用仍待完成。

## 持续集成报告

[Android CI](../.github/workflows/ci.yml) 和 [Apple 工作流](../.github/workflows/apple.yml) 分开上传报告。在对应运行页选择与构建编号匹配的附件。以下是工作流的检查范围，具体结果以当次运行日志和报告为准。

| 附件前缀 | 包含内容 | 可核查的范围 |
|---|---|---|
| `checks-` | Android 主机测试、Lint、R8 JSON 索引 | 共享逻辑和优化包的静态检查 |
| `device-` | 连接设备测试报告、`device-smoke/smoke.json`、测试 APK | API 36 模拟器上从 v1.1 升级到本次 R8 包，离线读取合成收藏，运行设备测试 |
| `apple-` | `iosSimulatorArm64Test` 报告 | 共享库在 iOS 模拟器上的测试，当前没有 iOS 应用宿主 |

这些报告的保留期设为 7 天。Android CI 对独立基准模块执行构建检查，性能计时需按[离线对照说明](../benchmark/README.md)单独执行。

## Phase 1 历史记录

本文记录 v0.1.0 交付包。开发分支的账号与缓存变更见 [v0.2 B 阶段验证](PHASE_2B.md)，分页和刷新复测见 [v0.2 C 阶段验证](PHASE_2C.md)，第 328 楼断网冷启动、跳转和返回实测见 [v0.2 D 阶段验证](PHASE_2D.md)，正文混排和图片预览见 [v0.2 E 阶段验证](PHASE_2E.md)，阅读设置、独立清理与截图对照见 [v0.2 F 阶段验证](PHASE_2F.md)。

[v0.2 G 阶段验证](PHASE_2G.md)单独记录两版在同一模拟器上的 Macrobenchmark 对照。下文的 Debug 手工样本使用不同的构建、数据和测量方法，不能与该对照合并。

2026-12-22，Windows、JDK 21、Gradle 9.9.3、Android SDK 37.1。设备为本机 Android 16 / API 36 的 Google APIs x86_64 模拟器，1080 × 2400，420 dpi。启动时使用临时只读副本、3 GB 内存、SwiftShader，测试 Debug 构建。以下为迭代中实际记录的测试，性能数字只适用于这次运行。

## 编译与自动化检查

构建使用 Temurin 21.0.12.1。核对了 Gradle 官方发布的 Wrapper JAR 校验和。工程使用 Kotlin 2.5.0、Compose 1.13.0、AGP 9.5.3。Windows 可生成 iOS 设备与模拟器 ARM64 共享库的 KLIB，`iosSimulatorArm64Test` 因运行环境缺少 macOS 而由 Kotlin 插件标为不可运行。没有链接或运行 Apple 应用。

```powershell
.\gradlew.bat :shared:clean :androidApp:clean :shared:check :shared:compileCommonMainKotlinMetadata :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :androidApp:check :androidApp:assembleDebug --no-build-cache
```

离线测试涵盖登录表单的中文及保留字符编码、同源限制、重定向与状态码、会话持久性、真实片段变异、异常媒体、跨页去重、缓存过期、请求共用与取消、刷新失败和本地收藏。测试使用替换文本和内存网络引擎，不需要账号。

干净构建耗时 48 秒，Android Lint 无问题。Android 主机测试共 18 项，失败、错误及跳过均为 0。测试结果可在构建后的 `shared/build/test-results/testAndroidHostTest/` 中复核。

|测试类|通过数|
|---|---:|
|ForumParserTest|8|
|ForumClientTest|3|
|SessionTest|1|
|ForumRepositoryTest|4|
|ReaderTest|2|

交付包 `app.kf.mobile` 版本 0.1.0，minSdk 26、targetSdk 37。包含 arm64-v8a、armeabi-v7a、x86 和 x86_64。`apksigner verify --verbose` 确认 APK v2 签名有效。本次文件为 20,206,199 字节，SHA-256 为 `9bb2bf775bc1483067af5e2b1d9eb1981981d4829c3cd69d004ee167a879510d`。Debug 构建使用本机调试密钥，其他开发机生成的签名与校验和会不同。解包检查没有发现环境文件、调试密钥、临时测试工具或测试凭据的 UTF-8、UTF-16LE、表单编码字面值。

## 设备观察

|场景|操作与证据|结果|
|---|---|---|
|登录与恢复|独立的本机测试程序通过原生输入框完成登录，关闭测试进程后从桌面 Activity 冷启动。登录会话密文和首页快照已写入应用私有目录。|成功。未触发人工验证。随后成功在线读取此前没有缓存的版块和主题。|
|最终 APK 从空会话复测|退出清理后，再次使用真实账号登录并冷启动。输入 `Galgame` 筛选版块，清空筛选，打开电子产品交流，展开和收起置顶，进入主题。|筛出 5 个版块。登录初始缓存只有首页，打开页面后增加版块与阅读快照。原生界面能读到楼主、回复和 6 个行内表情。最终已在本机退出，移除临时测试程序。|
|动态与版块|切换首页三组内容，滚动版块，打开电子产品交流，检查置顶、正文入口和相邻页缓存。|新主题与被推帖内容不同，版块显示 7 个置顶，滚动后 SQLite 同时含第 1、2 页。|
|帖子和连续阅读|打开有 36 条回复的主题，滚动经过第 29、30、31、32 楼，继续至 36 楼。|第二页已写入，显示末尾提示。楼号按站点显示，不补齐源站缺失编号。|
|返回、旋转和前后台|记录可见条目与位置，竖屏转横屏再转回。按 Home 后重新唤起。|旋转前后可见行及坐标一致，前后台切换后版块位置保留。|
|网络延迟|模拟器网络延迟设为 1600 ms，点进未打开的主题后约 320 ms 检查工具栏区域，随即按系统返回。|可见阅读工具栏，返回后上级条目与坐标一致。该间隔是采样时点，未做端到端延迟基准。|
|离线启动|强制停止，打开飞行模式，关闭 Wi-Fi 与蜂窝数据，冷启动。|Activity 报告 1893 ms。可见首页缓存，可从本机收藏进入已缓存主题，楼主与多条回复可见。|
|失败与重试|在断网状态分别刷新首页和阅读页，恢复联网后点重试。|两处均保留原内容和局部重试入口，阅读页重试后错误消失。|
|自动恢复复测|较早版本在阅读页重试后仍可能保留首页的断网提示。安装最终 APK，断网刷新两页，再恢复网络且不点重试。|恢复网络 9 秒后，两页都已消除错误状态，原有内容可用。|
|移除收藏与退出|取消书签、检查本机记录数，退出并强制停止后冷启动。|收藏数归零，会话与页面数据库所在的私有目录已清除，登录表单为空。|
|主题和字号|系统深色、1.3 倍字体、切换系统动态色。|深色、字号、系统配色均生效，已恢复初始设置。|

## 性能样本

通过 `adb shell dumpsys gfxinfo app.kf.mobile reset` 重置，在含表情的阅读页连续上滑 4 次，每次约 440 ms。使用 `dumpsys gfxinfo` 与 `dumpsys meminfo` 读取累计值。

|读数|结果|
|---|---|
|帧数与系统 Janky frames|153 帧中 8 帧，5.23%。旧版计数器为 142 帧，92.81%。|
|帧时长百分位|P50 为 30 ms，P90 为 34 ms，P95 为 36 ms，P99 为 65 ms。|
|总 PSS|重启后 98,788 KB，打开含图主题 138,138 KB，四次滑动后 140,810 KB，另一主题跨页后 148,895 KB。|

首轮截图发现多个表情被当作独立段落，标点单独换行。改为行内占位和异步图片，重新检查了普通与大字号截图。首页或阅读页网络失败时不清空现有列表。这些结果不足以证明稳定 60 fps 或排除内存泄漏，下一步应在真机做 Release 基准、长列表和长时间切换测试。

## 运行截图

截图使用系统 `screencap` 获取，在本地对账号名、帖内署名、部分标题和正文进行遮挡并等比缩小。截图覆盖调试过程中的各个版本。没有将真实响应写进测试数据。

|登录|动态|版块|
|---|---|---|
|![登录](screenshots/login.png)|![动态](screenshots/home.png)|![版块](screenshots/boards.png)|
|[主题列表](screenshots/listing.png)|[原生阅读](screenshots/reading.png)|[本机收藏](screenshots/saved.png)|
|![主题列表](screenshots/listing.png)|![原生阅读](screenshots/reading.png)|![收藏](screenshots/saved.png)|
|[跨页](screenshots/pagination.png)|[断网重试](screenshots/offline.png)|[动态色](screenshots/dynamic.png)|
|![跨页](screenshots/pagination.png)|![断网](screenshots/offline.png)|![动态色](screenshots/dynamic.png)|
|[深色](screenshots/dark.png)|[大字号](screenshots/scaled.png)| |
|![深色](screenshots/dark.png)|![大字号](screenshots/scaled.png)| |

## 验证范围

实站验证使用一个账号。未故意触发错误密码、站点限流、特殊权限或验证码。未验证多账号交替使用、付费与隐藏内容、外站媒体兼容性、真机耗电、iOS 宿主和运行时。没有发帖或修改站内收藏。当前功能仅针对已采样的标准页面。登录状态失效或手动退出都会清除本机收藏，进程终止后从首页恢复。对持续停留的页面可手动刷新。
