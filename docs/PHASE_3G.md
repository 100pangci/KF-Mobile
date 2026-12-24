# 0.3.0-dev 验证与实站授权范围

开发基线为 `68e138b299539cc26112c2d47eecb32f70370d7b`。本轮在 `feature/native-community` 上开发，版本号 3。可从[草稿 PR](https://github.com/100pangci/KF-Mobile/pull/1)核对分支头、[对应检查](https://github.com/100pangci/KF-Mobile/pull/1/checks)、产物和校验值。没有合入 `main` 或正式发布。v0.2 的[真机基线和七天使用](ROADMAP.md#七天试用清单)仍留给开发者。

## 证据怎么读

|问题|依据|
|---|---|
|本次支持哪些论坛功能|[逐项矩阵](FEATURE_MATRIX.md)列出入口、请求、响应、权限、费用、原生实现、自动化和缺口|
|哪些内容在真实账号下看过|[第三轮同源采样](PHASE_3B.md)共 64 次请求，唯一 POST 为登录。只在内存复核页面和表单，没有真实业务提交|
|如何查找、返回与恢复|[内容发现](PHASE_3C.md)和[社区交互](PHASE_3D.md)区分站内与本机数据。远端搜索结果布局、翻页及扣费只有合成测试，未实际查询|
|请求会不会重复发出|[提交与回读](PHASE_3E.md)说明账号绑定、一次性凭据、磁盘故障、站内冲突、余额及未知结果。Android 生产网络另用回环 HTTP 服务器检查 10 种请求与响应组合|
|界面和系统选择器是否操作过|[31 张模拟器截图](PHASE_3F.md)和文件往返记录，所有数据均为虚构样本。点击确认的转账、搜索等均由测试宿主内部处理|
|如何下载和复核|[工作流](PHASE_3A.md)分别运行 Linux 构建与 KVM 设备检查，APK、对应源码和 `SHA256SUMS.txt` 在同一份构建产物内。PR 的短 SHA 指向合并预览提交|

## 可复现检查

Windows 使用 JDK 21、Gradle 9.9.3、Kotlin 2.5.0、AGP 9.5.3、Compose 1.13.0、SDK 37.1 和 Build Tools 37.0.0。以下命令从仓库根目录依次执行。首次构建先下载依赖。设备用例需要一台独占、已解锁的 Android 测试设备。性能测量期间不要运行其他构建或设备测试。

```powershell
python -B -m unittest discover -s benchmark
python -B -m unittest discover -s .github/scripts
.\gradlew.bat --offline '-Pkotlin.compiler.execution.strategy=in-process' --continue :shared:check :shared:testAndroidHostTest :shared:compileCommonMainKotlinMetadata :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :shared:compileTestKotlinIosSimulatorArm64 :androidApp:check :androidApp:assembleDebug :shared:assembleAndroidDeviceTest
.\gradlew.bat --offline '-Pkotlin.compiler.execution.strategy=in-process' :shared:connectedAndroidDeviceTest
python -B .github/scripts/test_summary.py host
python -B .github/scripts/test_summary.py device
.\gradlew.bat --offline '-Pkotlin.compiler.execution.strategy=in-process' -PkfBenchmark=v2 :benchApp:lintBenchmark :benchmark:check
python benchmark/run.py --offline --reader-upgrade --serial emulator-5554
```

`commonTest` 同时在 Android 主机和设备运行。主机另有生产网络测试，设备另有 Keystore、SQLite、原生界面、进程恢复与导航等检查。Windows 和 Linux 只编译 Apple ARM64 设备、模拟器及模拟器测试 KLIB。手动 Apple 工作流尚未进入默认分支，未执行 macOS 链接与模拟器测试，项目也没有 iOS 可运行宿主。

### 2026-12-24 本机回归

|范围|结果|统计口径|
|---|---|---|
|Android 主机|130 项全过|129 个共享用例及 1 个真实网络引擎的回环用例|
|Android 16 模拟器|189 项全过|同一批共享用例及 60 个 Android 专用用例。使用专用设备参数 `-Pandroid.testInstrumentationRunnerArguments.kfCiAvd=true`|
|Python|10 项全过|计时、帧、轨迹、内存、安装保护、升级顺序及清理行为|

`543366a` 的 Kotlin 代码在两份 XML 报告中合计 190 个不同类名与方法名组合，零失败、零错误、零跳过。随后 `dc853ca` 补充了本机搜索取消提示，并用 KTX 的异步 `edit` 保存设备外观。GitHub 运行与本机结果分别核对，历史问题和修复见[持续集成记录](PHASE_3A.md)。

## 阅读性能与升级

基准使用 API 36、x86_64、3 GiB、1080 × 2400、420 dpi、60 Hz 和 SwiftShader。采用独立的不可调试、允许分析且移除联网权限的测试包。v0.2 从上述基线提取，开发版取工作区。两个版本都暂停历史记录，每个场景运行 10 次，另各采样 23 次 PSS。测量范围、Perfetto 轨迹与统计方法见[基准说明](../benchmark/README.md)。

早期第一轮运行与主机编译重叠，v0.2 和开发版的滚动超时帧分别为 4.72% 与 15.57%，开发版最后两轮有明显波动。随后独占模拟器的第二轮为 9.81% 与 10.07%，滚动 CPU 帧 P95 分别为 16.06 和 16.05 毫秒。两次均通过覆盖安装、两次冷启动和 30 主题导航检查。早期两组均未与后续数据合并，模拟器波动无法代表真机体验。

第二轮记录如下。每版 40 份计时轨迹，四个计时场景内均为零请求。30 个主题依次返回原位置，5 次手动刷新、3 次慢响应旋转，共增加 34 次样本请求。

|指标|v0.2|开发版早期构建|
|---|---:|---:|
|冷启首显 P50 / P95，毫秒|1446.24 / 1475.72|1461.30 / 1585.94|
|冷启首页就绪 P50 / P95，毫秒|2480.85 / 2534.87|2537.61 / 2661.49|
|缓存开帖 P50 / P95，毫秒|31.21 / 42.12|33.62 / 43.02|
|返回 P50 / P95，毫秒|60.71 / 64.64|62.21 / 69.22|
|滚动 CPU 帧 P50 / P95 / P99，毫秒|10.38 / 16.06 / 25.98|10.60 / 16.05 / 25.94|
|滚动超时帧|208 / 2121|213 / 2116|
|总 PSS 采样峰值 / 空闲 30 秒，KiB|99239 / 95934|101065 / 97653|

## 产物和隐私

使用 Build Tools 37.0.0 的 `apksigner verify --verbose` 和 `aapt2 dump badging` 核对签名、`app.kf.mobile`、`0.3.0-dev`、版本号 3、最低 API 26 和目标 API 37。临时签名与本机开发签名通常不同，无法保证覆盖安装。保留旧数据时请勿卸载，优先在独立模拟器上安装。

在本地核对下载后的校验表、源码包的 Git 注释、PR 两个父提交和分支源码树。Windows 导出对照文件时使用 `git -c core.autocrlf=false -c core.eol=lf archive --format=zip`，保留 `.gitattributes` 指定的批处理换行。压缩时间戳受时区影响，应逐文件核对解压后的内容。开发机单独检查新增 Git 对象及解压的 APK、源码包，排除本机凭据、私有路径和密钥，检查 APK 中无测试宿主、内存站点或基准包。正式构建、应用及 CI 均不读取开发机的站点配置。

## 待集中授权的真实操作

以下各组尚未执行。确认一项只包括指定目标、次数和上限内的操作。提交前需再次核对当次表单与实际提示。若要清理试验记录，删除、撤回及恢复原值也需列入授权。遇到人工验证、费用变化、异常权限或结果不确定即停止，不自动重复。请勿在公开 PR 或问题单中填写账号凭据、私信、私人链接或真实交易资料。

|范围|需要指定的对象或限额|核对内容|
|---|---|---|
|全站、版内、用户主题与续页|关键词、版块或作者、查询和翻页次数、允许消耗的积分与配额。费用无法界定时保留未验证状态|表单、计费与间隔提示、结果、重叠项和返回|
|打开未读、发信与屏蔽|指定测试消息、同意收信的测试对象、内容、副本和屏蔽名单变更|已读状态、发件副本、对方回执、名单变化|
|站内收藏|指定主题与分类，分别授权加入、新建、移动、移出|查对应分类与完整列表，确认本机记录不受影响|
|发帖、回复、引用、编辑|允许测试的版块与帖子、本人编辑目标、确切标题与正文、是否允许 @、附件或可见性限制|核对楼层、排版、附件、通知和其他客户端修改冲突|
|资料、头像、密码与消息删除|逐字段指定新值及是否恢复。密码由账号持有人在可信设备输入。删除只限明确指定的可丢弃消息|核对生效状态、登录失效和删除后的完整列表|
|推帖、提交优秀、评分和异议|指定目标、理由、次数、积分与通知影响。异议须有实际依据并同意进入人工审核|先观察入口后的反馈，再决定是否提交下一步|
|红包、出售与购买|指定帖子、标价、红包总额与数量、KFB 或贡献上限、是否接受购买名单公开|核对费用、可见范围、记录和退款条件|
|转账和取款|指定收款人、币种、金额、存款类型、手续费上限及是否接受利息损失|独立核实双方记录和余额，单凭差额不判定成功|
|神秘等级与争夺活动|指定领取、颜色、单次战斗、配点、物品或光环，限定次数、库存和消耗上限|核对奖励、次数、背包和资产，熔炼等不可逆项目单列|

尚未找到能核对身份、费用和内容的站内鉴权附件入口，也没有确认背包里部分物品的使用和出售控件。高级搜索、全站用户回复列表和评分入口之后的表单缺少可靠证据。无明确入口时不会拼造操作地址。真实站点验证与开发版离线检查的结果须分开记录。
