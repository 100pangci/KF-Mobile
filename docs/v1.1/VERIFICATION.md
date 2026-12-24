# v1.1.0 验证汇总

基线为 v1.0.0 的 `13ae43e`。首轮构建与升级使用 `52dac1d`，收藏测试修正为 `fa9b630`，搜索错误处理修正和第二轮同源码 APK 对照使用 `5404ce9`。PR #3 合入 `main` 的提交为 `4c41578`，文件树与分支头 `3450d5a` 相同。Android 版本号按实际检出提交的完整历史计算。

## 证据范围

|验证对象|方法与结果|
|---|---|
|真实论坛|已完成[逐次核验](SITE.md)。搜索和续页、加入和移除收藏、纯文本回帖、购买首楼均核对了实际站点响应。使用本地单次请求工具。未用真实账号运行 CI、自动化回归或录制公开截图。|
|Android 主机|`5404ce9` 上 146 项通过，失败、错误和跳过均为零。包含 145 项共享测试和 1 项 Android 本机回环传输测试。|
|iOS 共享代码|[Apple simulator 工作流](../../.github/workflows/apple.yml)在 `52dac1d` 上通过 145 项。随后三次因 macOS 26 运行器容量不足未执行。`3450d5a` 的运行 `51576287227` 在 macOS 15、Xcode 26.3 和 iOS 模拟器 SDK 26.2 上完成两个 ARM64 KLIB 和模拟器测试。19 个测试类共 145 项通过，0 失败、0 跳过，用时 2 分 21.26 秒。类名和方法名与 Android 主机、设备的共有用例逐一对应。没有构建 iOS 客户端。|
|Android 8.0 / API 26|[三组 GIF 测试](MEDIA.md)通过，包含正文、引用、全屏、编辑器、私信和签名。最后一轮原生分辨率下应用和其他 ANR 事件均为零。该平台只执行了定向回归。|
|Android 16 / API 36|收藏测试修正后，本机和 CI 均通过 226 项。`5404ce9` 再跑完整套件，145 项共享测试和 81 项设备专用测试全过，0 失败、0 错误、0 跳过，报告用时 9 分 49.20 秒。事件缓冲中应用和其他 ANR 都为零。三组 GIF 另行在最终截图实现上复测通过。|
|构建与静态检查|Windows 上共享元数据、两个 Apple ARM64 KLIB、模拟器测试源码、`:shared:check`、`:androidApp:check`、Debug、设备测试包与优化 Release 均构建成功。Android Debug 和 Release 的 Lint 均报告 `No issues found.`，Debug APK 通过 v2 签名检查。两个 APK 均已核对版本、四套 ABI、明文通信和备份禁用标记，未检出测试宿主、虚构站点或本机凭据文件。Compose 对 `Lists.kt` 的 `BasicTextField` 和 `Reading.kt` 的底部面板状态 API 仍有弃用提示。Windows 跳过的 Apple 原生执行另由 macOS 完成。|
|构建辅助工具|16 项基准脚本测试、4 项 CI 脚本测试、`actionlint` 全部通过。包含换序测量、升级与失败清理。用虚构表单和站外链接检查了离线结构工具的白名单过滤。|
|优化包|[四组 APK、诊断和升级](RELEASE.md)。D 包在空白模拟器上两次启动，另做无网络样本 → v1.0.0 → D 覆盖安装。后两版各两次冷启动均可从收藏读到缓存正文。使用独立临时签名。|
|R8 归档|核对了八个诊断文件和两种 GIF 解码器映射。另用临时收件证书在 OpenSSL 3.2.4 下按签名工作流的 CMS 参数加密两轮 D 包的诊断 ZIP，解密后分别为 10,274,097 和 10,274,550 字节，与各自原 ZIP 一致。未调用正式签名工作流。|
|性能和内存|[离线基准与轨迹](PERFORMANCE.md)。每版四项各 10 轮，另测内存、升级和 30 个主题导航。模拟器未代替实体手机验收。|

与 v1.0.0 按路径和方法名比较，共享用例从 136 增至 145，设备专用从 75 增至 81，Android 主机专用仍为 1，基准仪器仍为 9，Python 从 17 增至 20。五条有关两套收藏、私信和搜索确认的旧测试已按当前交互重写。各平台会重复执行共享用例，不应将平台计数相加作为互相独立的场景数。

## 发现与复测

- 首次执行完整 226 项套件时，`PreferencesDeviceTest.filterAndSelectAllOnlyRemoveTheMatchesInEachTab` 未找到「全选」。首次同步前也可能短暂处于空闲，测试改为等待完整清单读取结束，核实筛选后有两项、批量按钮可用、移除旧版未合并收藏没有站内写入。单项连续通过三次，随后本机 226 项全部通过，事件缓冲中应用和其他 ANR 都为零。
- GitHub Actions 预检 `51564711048` 对应 `fa9b630`。主机 146 和设备 226 项全部通过，0 失败、0 错误、0 跳过。事件缓冲中应用 ANR 为 0，其他进程为 1。对照本机报告核实了全部方法名。两个作业各自构建的优化 APK 摘要相同。已校验 Debug、源码 ZIP 和校验表，源码与同提交 Git 导出的 482 个条目相符。检查体积时发现运行器的 NDK 差异，详见[构建记录](RELEASE.md)。
- 搜索回归增加混合收费提示、收费续页链接及定位回复失败的样本。定位失败前后比较结果与续页状态，并核实没有多发查询。定位失败只提示错误，再点原条目可以重试定位。
- `da5e2b4` 对 CI 构建准备和安装检查作了修正。用 `5404ce9` 的 D 验证了通过路径，再仅替换四个 SQLite 文件为预检产物中的未剥离版本，检查脚本如期停止。未将这个合成包安装到设备。
- `52265f7` 的 PR 检查 `51571305174` 检出 GitHub 临时合并提交 `3241cd0`。主机 146 项、设备 226 项全部通过，0 失败、0 错误、0 跳过，应用和其他 ANR 都为 0。CI Debug 的八个原生库逐个匹配本机 D 包，两个独立作业的优化包摘要一致。已核对 Debug 签名、校验表和源码归档全部 484 个条目。

## 复现检查

需要[完整克隆和构建依赖](../../README.md#从源码构建)，以及一台允许安装独立测试 APK 的解锁模拟器。命令使用已缓存的依赖。首次下载依赖时移除 `--offline`。`$env:ANDROID_SERIAL` 仅指向测试机。`kfCiAvd` 允许测试在专用设备上将测试窗口移回前台，避免剪贴板检查受焦点影响。

```powershell
python -B -m unittest discover -s benchmark
python -B -m unittest discover -s .github/scripts
.\gradlew.bat --offline --continue --max-workers=2 '-Pkotlin.compiler.execution.strategy=in-process' :shared:assembleAndroidDeviceTest :shared:testAndroidHostTest :shared:compileCommonMainKotlinMetadata :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :shared:compileTestKotlinIosSimulatorArm64 :shared:check :androidApp:check :androidApp:lintRelease :androidApp:assembleDebug :androidApp:assembleRelease
python -B .github/scripts/test_summary.py host
.\gradlew.bat --offline --max-workers=2 '-Pkotlin.compiler.execution.strategy=in-process' '-Pandroid.testInstrumentationRunnerArguments.kfCiAvd=true' :shared:connectedAndroidDeviceTest
python -B .github/scripts/test_summary.py device
python -B .github/scripts/check_emulator.py
```

Apple 平台在装有 Xcode 和 ARM64 模拟器的 macOS 上执行 `./gradlew :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64 :shared:compileTestKotlinIosSimulatorArm64 :shared:iosSimulatorArm64Test`。手动工作流默认使用 macOS 26。该镜像无法调度时，可勾选 `use_macos_15` 或运行 `gh workflow run apple.yml --ref dev/v1.1 -f use_macos_15=true`，在 macOS 15 上使用 Xcode 26.3 执行相同任务。工作流只使用固定的 GitHub 托管镜像。自动化使用替换网页片段、内存 HTTP 引擎、本机回环服务或无联网权限的基准应用。

## 验证边界

- 本轮没有合适的真实未读样本。阅读后状态、引用和表情回帖、编辑、新主题、发信、附件及其风险分支以离线测试为主。没有实站验证转账、取款、活动消费、分类新建或移动。未发现的站点入口见[功能矩阵](../FEATURE_MATRIX.md)。
- 四套 ABI 均在 APK 内。实际运行使用 x86_64 模拟器。ARM 实机性能、不同输入法、长期使用、超大动图和功耗尚无结论。
- 真实网站协议、Android 测试交互和实际裁剪包的断网启动各有独立记录。未在正式签名的 v1.1.0 APK 上登录真实账号。正式包的下载校验和覆盖升级结果见[发布页](https://github.com/100pangci/KF-Mobile/releases/tag/v1.1.0)。
