# v0.2 A 阶段 · v0.1 代码审查与回归基线

审查日期为 2026-12-23，起点为 `main` 上的 `57d5fcf`。本页对应[路线图 A](ROADMAP.md#a-代码审查与实站调研)，实站观察见[第二轮调研](SITE_RESEARCH.md#第二轮只读观察)。

[B 阶段](PHASE_2B.md)已处理 A1 至 A3，[C 阶段](PHASE_2C.md)已处理 A4 至 A6 和 A8，[D 阶段](PHASE_2D.md)已处理 A7。下文保留 `fb5fc28` 时的复现与测试名。

本阶段记录 v0.1 行为。名称含 `Currently` 的测试和阅读位置测试用于复现已知问题。后续修复时保留输入和操作步骤，将断言改为下表中的预期结果。测试通过只表示结果可复现。

## 问题清单

### 账号与存储

|编号与优先级|复现步骤|实际结果与影响|预期与后续工作|
|---|---|---|---|
|A1 · P0|登录后让存储在清理的第一步抛错，点退出，销毁并重建 `ForumModel`|界面先显示存储错误。旧会话仍可读，重建后进入 `Active`，有在共享设备上重开旧账号的风险|B 先在持久存储中使旧凭据失效，再处理剩余文件。清理中断后重启应停在登录页或重试清理。验证每个失败点|
|A2 · P0|收藏一个主题，打开并重建模型，强制刷新时让服务器返回 401|重建后收藏存在。401 触发 `logout` 后会话和整个数据库消失，收藏一同丢失|B 把用户记录和可销毁缓存分开。只在验证属于同一账号后解锁记录，归属不明时隔离|
|A3 · P1|在独立 SQLite 库写入首页、250 个收藏首屏和 241 个其他页，关闭后重开|保留 1 + 250 + 240 共 491 页。取消收藏后旧首屏到下一次写入才参与淘汰。收藏量会影响总磁盘占用|B 为快照设置独立容量预算。淘汰正文不得删除收藏记录，优先保护近期续读页|

- **A1 只模拟了删除前失败。** 当时的 `AndroidFiles` 先删除 Keystore 密钥再删除目录。本次没有制造系统密钥故障，也不能推断删除密钥后残留的文件仍可解密。新版实现位于 [Android 平台源集](../shared/src/androidMain/kotlin/app/kf/data/AndroidFiles.kt)。
- [ForumModel](../shared/src/commonMain/kotlin/app/kf/presentation/ForumModel.kt) 先取消并等待旧账号任务，再关闭客户端与数据库。正常退出测试在请求悬挂时触发，验证取消、清除、重建和另一虚构账号登录。没有观察到旧收藏混入新账号。
- [ForumDatabase](../shared/src/commonMain/kotlin/app/kf/data/ForumDatabase.kt) 仅在写入页时淘汰旧快照。SQLite 测试使用两个独立命名空间，确认另一个库取不到已保存的页和收藏。测试使用虚构数据和独立临时文件，不覆盖 Android Keystore 加解密。

对应测试为 [AccountDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/AccountDeviceTest.kt) 中的 `failedClearCurrentlyAllowsOldTicketToReopen`、`expirationClearsSavedTopicsAndDoesNotRestoreTheOldAccount`、`logoutWaitsForInFlightRequestBeforeClearing`，以及 [ForumDatabaseDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/data/ForumDatabaseDeviceTest.kt)。

### 分页、导航与请求

|编号与优先级|复现步骤|实际结果与影响|预期与后续工作|
|---|---|---|---|
|A4 · P0|加载三页，第三页停稳后先断网刷新，再让第一页刷新成功|失败时合并结果保留。成功时状态从三页变成一页，第三页定位丢失。三个页快照仍可读|C 按页更新，在替换前记录可见回复及偏移。成功、失败和自动重试都应保留原位置|
|A5 · P0|每页 10 层，离线追加至第 100 页，再按返回|阅读状态持有全部 1,000 层，返回后才重置。仓库的 24 页内存上限管不到合并列表|C 引入有界页面窗口，记录当前页和可重载的邻页入口。用同一数据集测正反向翻页|
|A6 · P0|在可见楼层之前插入一条回复，再移除，分别刷新|现有列表键包含索引。前插后首个可见楼层从第 3 楼移到第 2 楼，移除后回到第 3 楼|C 使用稳定的主题内回复标识，缺号时保留独立条目。插入、移除和淘汰页面都需校正首个可见条目|
|A7 · P0|打开已收藏的主题，等缓存完成后重建应用模型|会话与收藏可恢复，导航从动态首页开始。库中没有楼层或段落进度|D 持久化阅读位置，提供可离线使用的继续阅读入口。定位失效时说明降级范围|

[PageLoader](../shared/src/commonMain/kotlin/app/kf/presentation/PageLoader.kt) 的 `refresh()` 请求首次打开的页，成功后把空的旧值传给合并函数。[Reader](../shared/src/commonMain/kotlin/app/kf/presentation/Reader.kt) 追加时复制已加载列表并按已知楼号去重，缺号记录会保留。[Reading](../shared/src/commonMain/kotlin/app/kf/ui/Reading.kt) 的列表键由索引与楼号组成。三处要分别验证数据范围、条目身份和实际视口。

- [ReaderTest](../shared/src/commonTest/kotlin/app/kf/presentation/ReaderTest.kt) 的 `refreshingThreePagesCurrentlyDropsTheReadingPositionOnSuccess` 包含相邻页重复、缺号和失败重试。三页合并得到 `0, 1, 2, 未知, 未知, 4, 5`，成功刷新后只剩 `0, 1`。`readingCurrentlyRetainsAll100PagesUntilBack` 覆盖 A5。`latePageAfterBackCannotReplaceTheNextTopic` 验证旧主题的迟到结果未覆盖新主题。
- [ForumRepositoryTest](../shared/src/commonTest/kotlin/app/kf/data/ForumRepositoryTest.kt) 覆盖共用请求、取消部分或全部订阅、旧快照先显示再刷新、磁盘拒写及恢复。内存保留最近写入的 24 页，再次读取旧页没有延长其保留时间。磁盘拒写时返回 `Storage`，旧数据可读，新内容没有发布。
- [ReadingDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/ReadingDeviceTest.kt) 在真实 Compose 界面上观察楼层标签。模拟恢复 Compose 可保存状态后，第三页可见楼层保持不变。工具栏连续返回两次，先回主题列表再回版块。旋转和强制停止的整机观察沿用[首版设备记录](VERIFICATION.md#设备观察)。

#### 视口实测

以下读数来自 API 36 模拟器的 Compose 语义树，只统计可见高度大于零的楼层标签。输入由测试引擎提供，每页 12 层。数据集与实站样本分开。

|操作|操作前可见楼层|操作后可见楼层|界面加载范围|
|---|---|---|---|
|保存并恢复 Compose 状态|29–34|29–34|三页，共 36 层|
|第三页停稳后刷新成功|29–34|7–12|先回到第一页，随后预取第二页。采样时共 24 层|
|在第 3 楼之前补回第 1 楼|3–8|2–7|同一主题，后续楼号不变|
|再次移除第 1 楼|2–7|3–8|列表仍按原索引定位|

无界面测试没有运行预取逻辑，刷新后的第一页就是最终状态。设备测试中第二页被重新载入，仍未恢复原阅读位置。后续比较时应同时记录已加载的页数与可见楼层。

### 站点和正文

|编号与优先级|复现步骤|实际结果与影响|预期与后续工作|
|---|---|---|---|
|A8 · P1|解析含重复分页条、上一页、末页和空 `toread` 的第二页|[ForumParser](../shared/src/commonMain/kotlin/app/kf/site/ForumParser.kt) 只保留下一页。[Routes](../shared/src/commonMain/kotlin/app/kf/site/Routes.kt) 重建链接时省略空字段。未证实该省略会造成请求失败|C 保存可验证的上下页目标。对未知参数保留证据，避免拼接未验证的筛选或动作链接|
|A9 · P1|解析带内嵌图片的引用、非引用 `fieldset` 中的链接，以及人工构造的嵌套引用|[BodyParser](../shared/src/commonMain/kotlin/app/kf/site/BodyParser.kt) 使用整个节点的文本，丢失引用层次、图像和可点击目标|E 区分普通说明、引用与权限提示，递归解析允许的内容，限制深度并测试旧快照|

[SecondPassTest](../shared/src/commonTest/kotlin/app/kf/site/SecondPassTest.kt) 还验证了账号菜单与作者链接的区别、分类链接隔离、正文边界、缺号和异常分类。菜单定位只用于检查脱敏样本，生产代码没有据此关联账号。未知权限、验证和限流状态继续通过合成输入测试。

## 性能基线方案

首轮 [Debug 模拟器样本](VERIFICATION.md#性能样本) 只作历史参考。本阶段的 100 页测试给出了模型持有的条目数，不能据此推算堆大小或帧率。当前没有连接 Android 物理设备。

1. **固定对照条件。** 使用同一真机、系统版本、刷新率和电源模式。由 `57d5fcf` 与候选版本分别构建同配置的可分析 Release 包。共用离线数据、相同编译模式和操作脚本，记录机型、温度、应用版本、缓存状态及工具版本。将测试数据入口限制在基准构建内。
2. **分别测量典型路径。** 冷启动到首页、命中缓存后打开第 3 页、连续滚动并回读 100 页、反复打开并返回 30 个主题、预览含图及引用的主题。每个场景先预热，再独立执行至少 10 轮。冷启动每轮重启进程，缓存命中和未命中分开记录。
3. **保存可比较的原始读数。** 使用 Macrobenchmark 的启动与帧指标，记录首次显示、可交互时间、帧耗时 P50/P95/P99 和超时帧占比。在进入前、峰值、返回后固定空闲 30 秒记录 PSS、存活页数和请求数。异常轮次附 Perfetto 轨迹与复现条件，去除可能含身份或站点内容的材料。
4. **根据基线确定预算。** 先用两组相同版本测量自然波动，再比较候选版本。单独比较 Baseline Profile 开关，不和分页改动混测。确认能稳定复现的退化必须定位原因。页面窗口上限、内存和耗时预算由真机数据确定。

## 复核入口

本次在 Windows、JDK 21、Android SDK 37.1 上完成检查。Android 测试设备为只读的 Android 16 / API 36 x86_64 模拟器，1080 × 2400，420 dpi，SwiftShader。测试宿主通过 `ForumModel` 的内部构造函数传入 Ktor 内存引擎。应用原有公开构造入口仍创建真实论坛客户端。

|项目|本次结果|
|---|---|
|共享测试在 Android 主机上运行|30 项通过，包含原 18 项和新增 12 项|
|Android 模拟器|36 项通过，包括上述 30 项和额外 6 项设备测试。失败、错误和跳过均为 0|
|Android 检查及打包|`shared:check`、`androidApp:check`、Debug 构建通过，Android Lint 未报告问题|
|跨平台检查|共享元数据、iOS 设备及模拟器 ARM64 共享库、模拟器测试 KLIB 编译通过。Windows 未运行 iOS 测试|
|交付边界|Debug APK 的 v2 签名有效。Git 可见文件、解包后的应用 APK 与测试 APK 均未发现本次测试凭据的 UTF-8、UTF-16LE 或表单编码字面值。测试引擎仅见于测试 APK|

以下命令使用项目的 Gradle Wrapper。设备任务需要已启动的 Android 模拟器或测试设备。首次构建可能下载测试工具和依赖。所有测试都不需要 `.env` 或实站账号。

```powershell
.\gradlew.bat :shared:testAndroidHostTest :shared:compileTestKotlinIosSimulatorArm64
.\gradlew.bat :shared:connectedAndroidDeviceTest
.\gradlew.bat :shared:check :shared:compileCommonMainKotlinMetadata :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :androidApp:check :androidApp:assembleDebug
```

主机 XML 在 `shared/build/test-results/testAndroidHostTest/`，设备 XML 在 `shared/build/outputs/androidTest-results/connected/androidMain/`。界面用例用 `Synthetic visible floors` 记录虚构楼层编号。设备任务也会运行共享测试，两边的数量有重叠。
