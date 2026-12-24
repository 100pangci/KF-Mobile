# 持续集成与开发构建

向 main 提交、对 main 建立或更新 PR，或在 Actions → CI → Run workflow 选择分支。新工作流进入默认分支后才有手动入口。PR 检出合并预览提交，文件名中的短 SHA 对应实际构建的源码。每个 PR 或分支只保留最新运行。工作流只读仓库，测试使用虚构数据，无需站点配置。

- `build` 使用完整 Git 历史。Gradle 官方 setup-gradle 校验 Wrapper JAR，按默认分支写缓存。发行包由 Wrapper 的 SHA-256 校验。检查 Python、KMP 元数据、Apple KLIB、主机测试、Lint、Debug 及隔离的基准工程。保留原有构建组合，另从 `4708c96` 构建固定的 v0.3 基准包，从当前检出构建 v0.4 基准包与测量程序。具体版本选项见[基准说明](../benchmark/README.md)。Debug 打包前核验签名、包名和版本名。`--continue` 汇总独立任务的错误，任一失败仍会令构建失败。
- `device` 先编译完整设备测试包并释放编译进程。在 GitHub 托管的临时 Linux 设备作业上清理未使用的 .NET 和 Haskell 工具，为系统镜像与用户分区留出空间。要求 KVM 可用，强制硬加速启动 API 36 AOSP x86_64，核对启动、唤醒与版本，运行完整共享设备测试。两个作业都显式安装 [Ubuntu 24.04 镜像清单](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md#android)中的平台 37.1、Build Tools 37.0.0 和 Platform Tools。
- 失败时可下载已生成的离线测试网页和 Lint 报告，保留 7 天。排查启动故障看对应步骤的输出。不要添加原始设备日志、会话、密钥或 Gradle 目录。构建成功后保留 Debug、校验表和 MPL 源码 14 天。请核对同一提交的设备结果。临时签名不同会阻止覆盖安装，卸载将清除本机数据。
- `Apple simulator` 仅手动运行，需 macOS 和 Xcode，用于链接和执行共享测试。Linux 仅编译 KLIB。完整性能测量按[独立设备说明](../benchmark/README.md)在本地运行。CI 和 Apple 工作流均不使用正式签名密钥。

两个 Linux 作业均用[报告统计脚本](../.github/scripts/test_summary.py)将各自的执行、失败、错误和跳过数写入运行摘要。不输出 XML 内容、用户名或设备名称。缺失报告、零测试、失败、错误或跳过都会使检查失败。主机与设备都运行 `commonTest`，两项计数不可相加作为唯一用例数。

首次接入曾遇到 SDK 工具不在路径中、AVD 目录不一致、编译与模拟器并发占用过高以及系统分区空间不足。第[七轮](https://github.com/100pangci/KF-Mobile/actions/runs/51363117754)遇到剪贴板空值，第[八轮](https://github.com/100pangci/KF-Mobile/actions/runs/51369408214)的 152 项中 1 项在应用窗口获得焦点前超时。改用同 API 的 AOSP 镜像并明确唤醒、解锁、检查电源状态。复制仍仅点击一次，要求读取到新的系统剪贴板记录并核对正文与不可见内容。运行状态以 [PR 检查页](https://github.com/100pangci/KF-Mobile/pull/1/checks)的对应提交为准。

[第九轮](https://github.com/100pangci/KF-Mobile/actions/runs/51375112258)的 169 项中仍只有剪贴板失败。设备亮屏、已解锁，测试视图已附着且可见，但当前活动窗口属于其他进程。为此对专用 CI 模拟器完成首次开机设置，关闭过场动画，并在缺少焦点时收起通知栏，将测试应用自己的任务带到前台。失败时只记录预定义的窗口类别与无响应弹窗标志。[第十轮](https://github.com/100pangci/KF-Mobile/actions/runs/51380921555)暴露了系统任务信息可空的编译问题，`0da6995` 已修正。后续验证见[开发版记录](PHASE_3G.md)。

[第十一轮](https://github.com/100pangci/KF-Mobile/actions/runs/51382394892)在 `82bba60` 上首次两项均通过。下载的报告显示主机 128 项、设备 185 项，均无失败和跳过。剪贴板用例在 KVM 上用时 11.890 秒。已对照合并预览 `214fccdd9d` 的两个父提交、源码树、208 个文件内容及权限，核实 Debug 的签名和校验表。后续新增用例与基准构建的结果以分支头的运行摘要为准。

[第十二轮](https://github.com/100pangci/KF-Mobile/actions/runs/51387296523)的主机 130 项通过，设备 189 项中剪贴板失败。焦点诊断确认前台有 Android 的无响应弹窗，当时无法确定哪个进程无响应。后续在开机后等待包管理队列和广播空闲。仅专用 CI 设备会检查当前弹窗的窗口标题、进程名和系统按钮。只有唯一匹配已知系统进程时才点一次「等待」，不关闭进程。应用自身无响应、来源不明或焦点未恢复都会失败。原有单击次数、剪贴板时间戳和正文断言不变。

设备作业结束时还会[检查事件缓冲区](../.github/scripts/check_emulator.py)中的无响应记录。只输出应用和其他进程的计数，发现 KF 进程无响应就令作业失败。事件缓冲区容量有限，计数仅覆盖当时仍保留的记录。另有[独立脚本测试](../.github/scripts/test_checks.py)核对计数、拒绝异常输入及输出脱敏。

[第十三轮](https://github.com/100pangci/KF-Mobile/actions/runs/51483402193)对应的 `db7444c` 在本机运行 195 项设备测试，唯一失败来自新增的窗口标题解析用例。Android ICU 对正则表达式里的字面右花括号要求转义。已同时转义两端花括号，并增加截断和尾随字符拒绝断言。该解析器只存在于设备测试包中。

## Android 正式签名

仓库所有者可以运行 [Signed Android APK](../.github/workflows/signed-apk.yml)。在 Actions 中选择 `main` 或 `feature/native-community` 手动运行。只有 `feature/native-community` 接受以 `[sign-apk] ` 开头的提交标题主动请求签名。`dev/v0.4` 使用 Debug 构建。普通 PR、标签和其他分支不触发签名。工作流只生成构建产物，不创建标签、合并或发布版本。

`assemble` 在没有签名凭据的运行器上构建 Release，打包同一提交的源码。`unsigned-…` 是保留一天的中间产物。`sign` 使用新的 GitHub 托管运行器，校验下载摘要、提交、包名、调试标记与对齐，不检出仓库或运行 Gradle。只有签名步骤接收 `android-signing` 环境中的两个 Secrets。该环境的部署规则限定前述两个分支。修改工作流和分支权限时请审查谁能读到密钥。

- `ANDROID_KEYSTORE_BASE64` 保存 PKCS12 密钥库的 Base64 内容，别名为 `kf-mobile`。`ANDROID_KEYSTORE_PASSWORD` 保存该副本的独立密码。请另外备份原始密钥库与密码，GitHub 无法回读 Secret 原值。
- 环境变量 `ANDROID_CERT_SHA256` 固定公开证书的 SHA-256。工作流在签名前核对证书，签名后再次核对 APK 的签名者、v2、v3 和文件对齐。临时密钥库在签名步骤退出时删除。
- 下载保留 14 天的 `KF-Mobile-版本-提交-release`，解压后执行 `sha256sum -c SHA256SUMS.txt`。再用 Build Tools 37.0.0 的 `apksigner verify --verbose --print-certs` 检查 APK，核对签名者证书 SHA-256 与可信备份的证书指纹一致。包中 `signer.cer` 仅包含公钥证书。
