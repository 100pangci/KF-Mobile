# v0.2 F 阶段 · 阅读界面与偏好

2026-12-23，基于 `e3bcdc1` 实现[路线图 F](ROADMAP.md#f-阅读界面与偏好)。使用 Android 16 / API 36 x86_64 只读模拟器，1080 × 2400、420 dpi、SwiftShader。应用包只打开空登录页。其余操作使用[独立测试宿主](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/ResumeFixtureActivity.kt)、虚构主题和进程内图片服务。本阶段未登录论坛或请求真实站点。

## 从打开应用到原文

修改前先安装 E 阶段测试包，运行 `ResumeDeviceTest.historyLibraryControlsAndCacheMissPreserveTheAccountAndExplicitProgress`。已有有效会话和第 328 楼进度时，从首页点一次「继续阅读」就能回到第 11 页。打开应用图标也计入时共两次。在「收藏 → 阅读历史 → 主题」则需从首页点三次。因此保留三个主入口，将阅读设置放进「更多」，读帖过程中也能直接改排版。

## 固定样本截图

|登录|首页|版块|
|---|---|---|
|![空登录页](screenshots/f-login.png)|![续读入口和社区动态](screenshots/f-home.png)|![常用版块、最近访问和分组](screenshots/f-boards.png)|

|1.3 倍字号的列表|320 dp 宽、2 倍字号的标题|320 dp 宽、2 倍字号的首页|
|---|---|---|
|![长标题列表](screenshots/f-listing.png)|![完整长标题、作者、时间和操作区](screenshots/f-narrow.png)|![大字号的首页分组](screenshots/f-narrow-feed.png)|

![横屏下限制列表行宽](screenshots/f-landscape.png)

|长帖第 328 楼|阅读历史|空收藏|
|---|---|---|
|![长帖的楼层、作者和引用](screenshots/f-long.png)|![历史列表及离线状态](screenshots/f-history.png)|![收藏为空的提示](screenshots/f-empty.png)|

|深色阅读预览|系统动态色与缓存|离线缺页|
|---|---|---|
|![深色字号与行距](screenshots/f-settings.png)|![动态色和本机占用](screenshots/f-cache.png)|![离线时没有对应缓存](screenshots/f-error.png)|

与[首版截图](VERIFICATION.md#运行截图)对照，首页加入可直接续读的整行入口，列表标题加粗，分类、作者、时间和动态变化提示次行显示。版块名称右侧的菜单提供固定、移除和排序。楼号使用带底色的标识，作者允许换行，时间单列一行，复制按钮保留独立空间。引用的底色和竖线随层级变化。向下滚动时顶栏从 64 dp 收到 48 dp，保留返回、刷新、书签和阅读操作。失败时刷新入口变为当前页重试。

### 重拍方式

在独立 API 36 测试模拟器上安装 `androidApp/build/outputs/apk/debug/androidApp-debug.apk`，打开 `app.kf.mobile/.MainActivity`，只截空表单。另用 `adb install -t shared/build/outputs/apk/androidTest/shared-androidTest.apk` 安装测试包，执行 `adb shell am start -W -n app.kf.mobile.shared.test/app.kf.presentation.ResumeFixtureActivity`。

1. 保持默认字号，进入「版块」固定摄影交流，访问示例版后返回。进入摄影交流，将系统字号调至 1.3 倍，分别截竖屏和横屏列表。
2. 还原方向，访问「示例主题」和「山间的傍晚」后回首页。保持收藏为空，分别截「我的收藏」和「阅读历史」。本轮各主题的相对时间、缓存字节数允许随操作时点改变。
3. 进入阅读设置，字号和行距各增加一级，选择深色。开启系统动态色，滚动到缓存区。清理页面后强制停止测试包，断网冷启动，点「继续阅读」检查缺页。恢复连接后确认自动重试。
4. 恢复默认设置，用 `adb shell wm size 840x2020` 和 `adb shell settings put system font_scale 2.0` 检查 320 dp 窄屏。进入摄影交流的第一条长主题，检查全部标题与按钮。用 `adb shell wm size reset` 和 `adb shell settings put system font_scale 1.0` 还原。
5. 从头打开示例主题，跳第 11 页，再跳第 328 楼。向上滑动正文，让顶栏收起，停在第 5 段附近。等位置写入后按系统主页键，再强制停止测试包。断网重开，点击首页续读并恢复网络。对照阅读标记。使用返回键会依次退回跳楼和跳页的出发位置。截图裁去系统栏后缩小，仅保留测试内容。

## 数据范围

|操作|变动|保留|
|---|---|---|
|暂停记录|暂停更新阅读历史、进度和最近访问|已有数据、手动固定与收藏操作|
|批量移除收藏|只移除选中的本机收藏|历史、进度和缓存|
|批量移除历史|删除选中主题的历史、最近与最远位置|收藏、版块和缓存|
|清空历史|删除全部历史、进度和最近访问的版块|收藏、固定版块、缓存和设置|
|清页面|销毁页面密钥并移除快照，返回首页重新加载|登录、图片缓存和所有账号记录|
|清图片|清除 Coil 内存和磁盘缓存|离线页面、登录和所有账号记录|
|恢复默认设置|设备回到跟随系统、绯月配色、16 sp 字号、26 sp 行高，当前账号图片改为按需|历史开关、其他账号偏好和阅读记录|
|删除当前账号的本机数据|退出并删除本机会话、缓存、该账号的记录及密钥|其他账号、设备外观和论坛账号|

最近访问按版块编号去重，最多八个。固定、最近访问和站点分组按顺序显示，重复项只显示一次。历史与收藏按标题、作者或来源做本地筛选。离线优先依据续读目标页，未读主题依据第一页。实际缓存页码合并连续区间，跨缺口单独列出。离线页只表示本机有快照，仍需有效会话和可解密的内容。

## 复测与修正

- 调整楼层头部后，测试视口恰好落在两段之间。原算法把留白截到上一段末尾，跳转返回后第 5 段从 277 px 移到 283 px。[ReadingViewport](../shared/src/commonMain/kotlin/app/kf/ui/ReadingViewport.kt) 现在单独保留段后像素，新布局按实际留白限制恢复范围，旧记录的段内比例含义不变。
- 独立宿主中，顶栏收起时第 328 楼第 5 段的屏幕纵坐标为 450 px。首次断网冷启动后顶栏自动展开，正文下移至 492 px，差值正好是 420 dpi 下的 16 dp。现在随进度保存 `compactBar`，旧记录和从头打开时默认展开。复测中，强制停止前、断网冷启动点一次续读后、恢复联网后三次都为 450 px。转横屏和改用 1.3 倍系统字号时，第 5 段仍可见，分别回到竖屏和默认字号后均为 450 px。这里量的是原始屏幕坐标，和自动测试中相对 Compose 根布局的坐标分开比较。
- 在一个预览页停够 5 秒后再跳到另一个位置，返回后立即退后台，原预览状态可能使已确认的停留被丢弃。现在计时到达后将该停留转为正常记录。新增[嵌套跳转测试](../shared/src/commonTest/kotlin/app/kf/presentation/ReadingJourneyTest.kt)覆盖整个过程没有拖动的情况。
- 图片缓存清理可能在下一帧之前完成。原来的忙碌状态切换会被合并，画面仍显示旧用量。现按清理完成次数触发计量。测试宿主中图片磁盘占用从 4.6 KiB 降到 0 B，页面文件仍为 32.0 KiB，Coil 目录只剩日志索引文件。
- 反向测试中，页面文件从 32.0 KiB 降至重新加载首页后的 16.0 KiB。图片磁盘仍为 4.6 KiB，内存仍为 29.7 KiB。断网重开时首页标记第 1 页需联网，点击后显示缺页。联网后自动载入原主题，深色和动态色仍然生效。
- 大字号下缩短首页标签间距，缓存的磁盘和内存读数分别换行。阅读页顶部按钮保留 48 × 48 dp 操作区，弹出菜单仍可跳页和跳楼。键盘焦点在新顶栏完成布局后交回「更多」。

## 无障碍与减少动效

|返回原主题的 TalkBack 焦点|断网冷启动|离线重开长帖|
|---|---|---|
|![关闭对话框后绿色焦点框回到第三个主题](screenshots/f-focus.png)|![已缓存第 11 页，续读到第 328 楼](screenshots/f-resume.png)|![断网后仍显示第 328 楼正文](screenshots/f-offline.png)|

启用模拟器内置 TalkBack 16.0，使用模拟器触屏事件逐次右滑。绿色焦点框依次停在「绯月」、刷新、更多、继续阅读、社区动态、新主题、被推帖和三条完整主题行。双击第三行后焦点到确认框标题，系统返回后回到第三行。按焦点框和语义树检查，未校对语音合成发音。关闭 TalkBack 后，将窗口、转场和动画时长倍率均设为 0，单独运行 [PreferencesDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/PreferencesDeviceTest.kt) 的六个用例，全部通过。该组同时检查关键按钮名称、键盘焦点、触控范围与文字对比度。

对每套配色抽查六组文字和背景组合，最低对比度如下。动态色取自该模拟器当前的系统调色板，其他壁纸和设备可能产生不同的颜色。

|主题|绯月配色|系统动态色|
|---|---|---|
|浅色|5.16∶1|5.86∶1|
|深色|7.89∶1|7.25∶1|

## 阅读位置与图片回归

|场景|Compose 设备测试结果|
|---|---|
|第 328 楼内调整排版|字号从 16 sp 增至 19 sp，行距增加一级。楼内偏移从 1203 px 调整为 1694 px。跳到第 323 楼再返回，第 5 段纵坐标保持 277 px|
|查看引用、跨主题、从楼主列表跳转|三次返回，第 5 段均为 277 px，历史仍只有原主题|
|停在页尾超过 5 秒，再返回并退到后台|第 5 段从 277 px 回到 277 px。重新读取记录，最近第 328 楼，最远第 345 楼|
|服务器响应到达前已滚动到第 335 楼|虚构响应替换原回复并插入新内容。第 335 楼仍在 325 px，最近与最远位置均已更新|
|列表刷新、读帖后返回|第 3 页的「讨论 40」在刷新前、刷新后和返回时均为 288 px，置顶区保持展开|
|全屏预览、切图、失败重试、关闭|「第一张 · 暮色」在进入和关闭时均为 685 px。进程内服务记录第一张请求一次、第二张两次、未点按的第三张零次，未收到论坛凭据|

## 构建与回归入口

```powershell
.\gradlew.bat --no-daemon '-Pkotlin.compiler.execution.strategy=in-process' --offline :shared:connectedAndroidDeviceTest :shared:check :shared:compileCommonMainKotlinMetadata :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :shared:compileTestKotlinIosSimulatorArm64 :androidApp:check :androidApp:assembleDebug --console=plain --continue
```

|测试|覆盖范围|
|---|---|
|[LibraryListTest](../shared/src/commonTest/kotlin/app/kf/presentation/LibraryListTest.kt)|旧版记录、版块固定和排序、最近访问、批量移除及延迟写入、页码区间、字号和单位格式|
|[ReaderTest](../shared/src/commonTest/kotlin/app/kf/presentation/ReaderTest.kt)|仅在社区动态出现新编号时标记新条目，已有主题改标题或改回复数不触发|
|[AccountDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/AccountDeviceTest.kt)|单清图片、单清页面、紧邻清理的偏好写入、退出、切换账号和恢复|
|[ResumeDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/ResumeDeviceTest.kt)|续读、缺页、调整字号与行距、跨楼和跨主题返回时的段落坐标|
|[WindowDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/WindowDeviceTest.kt)|百页往返、五页窗口、仓库保留量及图片缓存|

主机测试结果位于 `shared/build/test-results/testAndroidHostTest/`。设备结果位于 `shared/build/outputs/androidTest-results/connected/androidMain/`。设备测试也会执行同一批共享用例。独立宿主和设备测试共用测试包的私有存储，重拍后先卸载 `app.kf.mobile.shared.test` 再运行全量回归。

### 最终全量结果

- Android 主机 **78/78**、模拟器 **120/120** 通过。对照 XML 中的类名和用例名，模拟器包含相同的 78 项共享测试和 42 项设备专项。两端失败、错误、跳过均为零。
- SQLite 和 Compose 分别从第 1 页读到第 100 页，再返回第 1 页。各核对 199 个停留点，当前页始终在窗口内。SQLite 窗口最多 5 页、50 行，Compose 窗口最多 4 页，两组内存仓库均保留 24 页。Compose 往返复用 4 张行内图片，Coil 内存缓存从 143,064 B 增至峰值 203,880 B。此读数仅包含图片缓存。
- 共享检查、Android 检查、Debug APK 构建、共享元数据、iOS 设备与模拟器 ARM64 共享库和模拟器测试 KLIB 编译均通过。Android Lint 未报告问题。

## 安装包与验证范围

Android Debug APK 全新安装后冷启动到空登录页，未输入账号或提交表单。版本为 `0.2.0-dev`，`versionCode = 2`、`minSdk = 26`、`targetSdk = 37`，APK v2 签名通过。清单仅包含一个 Activity，系统备份和明文网络均关闭。应用包与测试包的 ZIP 条目校验通过。从 `commonTest` 和 `androidDeviceTest` 提取的 26 个顶层测试类型描述符都只出现在测试包的 DEX 中。本次本机调试应用包的 SHA-256 为 `3c00e7a2903141ba3584b97ec718c3bc7112083e5857bb0dc543ad62f1d3cdc2`。

检查 Git 暂存快照的 123 个文件、应用 APK 的 142 个条目及测试 APK 的 148 个条目，均未匹配本机账号凭据的原文、URL 编码或表单编码。核对 230 个本地文档链接和其中 48 个标题锚点，全部有效。16 张新增截图均已裁去系统栏，无 EXIF 和 PNG 文本元数据。

Windows 只编译 iOS 共享库与测试 KLIB，未运行 Apple 宿主或模拟器。物理设备的发布构建性能和七天连续试用仍待 G 阶段。已交付安装包仍为 v0.1.0。
