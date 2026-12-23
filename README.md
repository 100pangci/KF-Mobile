# KF-Mobile

[![CI](https://github.com/100pangci/KF-Mobile/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/100pangci/KF-Mobile/actions/workflows/ci.yml)

绯月论坛的非官方原生阅读客户端。使用 Kotlin Multiplatform、Compose Multiplatform 与 Material 3 Expressive，首个可安装目标为 Android 8.0 及以上。

|版块|主题列表|阅读|深色模式|
|---|---|---|---|
|![版块](docs/screenshots/boards.png)|![列表](docs/screenshots/listing.png)|![阅读](docs/screenshots/reading.png)|![深色](docs/screenshots/dark.png)|

截图来自 Android 模拟器，个人标识和部分社区内容已遮挡。

## 使用

使用已有论坛账号登录。首页可切换社区动态、新主题与被推帖。版块页支持名称筛选，版块内部支持折叠置顶和连续翻页。阅读页支持原生文本、引用、站内表情、按需加载图片、确认后打开 HTTPS 外链。点书签可收藏到本机。

客户端只读，不会发帖、购买、回复或修改站内收藏。会话有效时可离线查看已缓存内容。以下续读、分页和账号存储改进已进入 v0.2 开发分支。已交付的 v0.1.0 安装包仍会在退出时清除收藏。

### 继续阅读

首页点「继续阅读」可回到上次停留的楼层和段落。「收藏」里的「我的收藏」和「阅读历史」会显示上次位置、时间、续读页是否可用以及已缓存的其他页码。已有进度的主题也可以从头打开。两个列表都能筛选标题、作者或来源，按时间、标题或离线状态排序，批量移除匹配的条目。取消收藏保留进度。

在「版块」点一行右侧的菜单可固定版块、调整常用顺序、移出最近访问。暂停记录期间不更新历史、进度和最近访问。清空历史会删除进度和最近访问的版块，保留固定版块与收藏。

「阅读操作」可以回到顶部、跳页、跳楼和查看已加载的楼主回复。跳页限于已知入口，跳楼只查已加载和已缓存的内容。没有明确末页链接时只显示「已加载内容末尾」。点击有可靠目标的引用、站内主题或版块链接后，按返回可回到原段落。

### 正文与图片

主界面点「更多 → 阅读设置」可预览并调整字号、行距、浅色、深色或跟随系统。Android 12 及以上还可选择系统动态色。设备外观会跨账号保留。读帖时也能从「阅读操作 → 字号与行距」直接调整排版。

长按可选择段内文字，点楼层右侧的复制图标可按阅读顺序复制本楼正文。未展开的折叠区只复制标题。权限提示没有解锁操作，外部 HTTPS 链接在确认后才交给系统打开。

在「阅读操作」中点「图片加载」可按账号选择模式。默认只自动显示站内表情，其他图片点「加载图片」后显示。纯文字模式不请求图片。自动加载会直接访问外部图床，消耗流量并向图床暴露网络地址。

点已显示的图片进入全屏预览。双击或双指缩放，放大后可拖动。恢复到 100% 后可左右滑动，底部箭头也能切图。按需模式下切到未加载的图片需要单独点按。关闭预览可继续阅读。

### 翻页和刷新

版块和主题都可以往回翻。接近列表边缘时会优先读取缓存，也可点「加载上一页」或「加载下一页」。工具栏显示当前页码。点刷新只更新首个可见条目所在的页。断网时保留原内容，确认无权访问时清除该主题的正文缓存。相邻两页衔接异常时，可以单独重新加载这两页。

网络恢复时，客户端只自动重试因断网失败的页面。遇到限流、服务器繁忙或人工验证时，当前列表暂停自动请求。请按页面提示处理后手动重试。

### 本机数据

- **清理缓存**可在「阅读设置」查看占用，单独清页面或图片。「更多」中的清理缓存会同时清除两者。清页面会回到首页重新加载，续读需要联网。所有清缓存操作都保留登录和账号记录。
- **退出登录**或确认登录失效时，应用清除会话和缓存，锁定已确认账号的加密记录。再次登录同一账号后可恢复。身份无法确认时会标明临时会话，此时的收藏、历史、进度、版块和图片加载偏好随会话清除。
- **删除本机账号数据**会永久删除所选账号的本机记录。登录后可在「更多」中核对本机编号，退出后也能从登录页的「管理本机数据」单独删除。操作不影响论坛账号和其他账号的收藏。

从 v0.1.0 升级时，请保留原应用和登录状态，直接覆盖安装同签名的新版本。首次打开需联网核验旧会话。断网时可保留原件，稍后重试。选择隔离会移除旧登录凭据，之后无法自动迁移旧收藏。本机记录没有云备份。

## 从源码构建

在 GitHub Actions 的 CI 运行页下载 `KF-Mobile-版本-提交-debug`，解压后在同一目录执行 `sha256sum -c SHA256SUMS.txt`。内含 APK 和对应源码。CI 每次使用临时调试签名，可能无法覆盖本机开发包或上一次 CI 的安装。卸载会删除本机数据，建议使用独立模拟器，日常升级请始终使用相同密钥。详见[持续集成说明](docs/PHASE_3A.md)。

需要 JDK 21、Android SDK Platform 37.1、Build Tools 37.0.0 及 Platform Tools。将 `ANDROID_HOME` 指向 SDK 根目录。新版本 Android CLI 的安装命令为 `android sdk install platforms/android-37.1`。Windows 下使用 PowerShell 运行以下命令。

```powershell
.\gradlew.bat :shared:testAndroidHostTest :shared:compileCommonMainKotlinMetadata :androidApp:lintDebug
.\gradlew.bat :shared:check :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :androidApp:check
.\gradlew.bat :androidApp:assembleDebug
.\gradlew.bat :androidApp:installDebug
```

第一行运行 Android 主机测试、共享元数据编译及 Lint。第二行做包含 Apple 目标库的扩展检查。后两行分别构建和安装 Android 应用。

macOS 或 Linux 可将 `.\gradlew.bat` 替换为 `sh gradlew`。生成的 APK 在 `androidApp/build/outputs/apk/debug/androidApp-debug.apk`。安装任务需要已连接的 Android 设备。首次构建需要下载依赖。Gradle Wrapper 已固定发行版校验和，依赖版本见 `gradle/libs.versions.toml`。

构建、单元测试及应用运行均不读取 `.env`。无需提供开发者账号。测试固定使用已脱敏片段与内存 HTTP 引擎，禁止提交 Cookie、完整网页、用户信息或带参数的访问日志。

## 维护入口

- [实站调研](docs/SITE_RESEARCH.md) 记录页面证据与未确认行为。
- [架构](docs/ARCHITECTURE.md) 说明站点边界、缓存和会话生命周期。
- [产品设计](docs/PRODUCT_DESIGN.md) 说明信息架构和交互。
- [验证记录](docs/VERIFICATION.md) 区分构建、离线测试、设备实测及已知限制。
- [v0.2 A 阶段审查](docs/PHASE_2A.md) 记录问题复现、模拟器读数和测试命令。连接 Android 测试设备后可运行 `.\gradlew.bat :shared:connectedAndroidDeviceTest`。
- [v0.2 B 阶段验证](docs/PHASE_2B.md) 记录账号隔离、旧版迁移、清理中断与 Android Keystore 验证。
- [v0.2 C 阶段验证](docs/PHASE_2C.md) 记录双向翻页、局部刷新、可见位置和离线长帖往返测试。
- [v0.2 D 阶段验证](docs/PHASE_2D.md) 记录阅读历史、断网冷启动续读和跳转返回测试。
- [v0.2 E 阶段验证](docs/PHASE_2E.md) 记录复杂正文、站内导航、图片请求与全屏预览测试。
- [v0.2 F 阶段验证](docs/PHASE_2F.md) 记录阅读设置、版块与收藏管理、缓存清理和固定样本截图。
- [v0.2 G 阶段验证](docs/PHASE_2G.md) 记录离线性能对照、覆盖升级和压力测试。可按[基准说明](benchmark/README.md)在独立 Android 设备复测。
- [路线图](docs/ROADMAP.md) 列出阶段进度、实施顺序与验收标准。

`shared/src/commonMain/kotlin/app/kf/site` 集中适配页面。优先补充一条只包含必要标签的 `commonTest` 回归用例，使用替换文本、示例 ID 和虚构地址，再修正解析。iOS 目标预留给共享库，目前未提供 iOS 可运行宿主。

## 许可证

Copyright (c) 2026 KF-Mobile contributors

项目原创代码采用 [Mozilla Public License 2.0（MPL-2.0）](LICENSE)。第三方依赖、论坛名称、用户内容与截图中的第三方素材各自保留原有权利。本项目与论坛运营方没有官方关联。

分发 APK 时，请按 MPL 2.0 第 3.2 条向接收者提供相应的 MPL 授权源码，并说明获取方式。
