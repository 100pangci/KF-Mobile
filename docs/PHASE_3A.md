# 持续集成与开发构建

向 main 提交、对 main 建立或更新 PR，或在 Actions → CI → Run workflow 选择分支。新工作流进入默认分支后才有手动入口。PR 检出合并预览提交，文件名中的短 SHA 对应实际构建的源码。每个 PR 或分支只保留最新运行。工作流只读仓库，测试使用虚构数据，无需站点配置。

- `build` 使用完整 Git 历史。Gradle 官方 setup-gradle 校验 Wrapper JAR，按默认分支写缓存。发行包由 Wrapper 的 SHA-256 校验。检查 Python、KMP 元数据、Apple KLIB、主机测试、Lint、Debug 及隔离的 v2 基准工程。依次从固定提交构建 v0.2 基准包、从当前代码构建 v0.3 基准包及测量程序。Debug 打包前核验签名、包名和版本名。`--continue` 汇总独立任务的错误，任一失败仍会令构建失败。
- `device` 先编译完整设备测试包并释放编译进程。在 GitHub 托管的临时 Linux 设备作业上清理未使用的 .NET 和 Haskell 工具，为系统镜像与用户分区留出空间。要求 KVM 可用，强制硬加速启动 API 36 AOSP x86_64，核对启动、唤醒与版本，运行完整共享设备测试。两个作业都显式安装 [Ubuntu 24.04 镜像清单](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md#android)中的平台 37.1、Build Tools 37.0.0 和 Platform Tools。
- 失败时可下载已生成的离线测试网页和 Lint 报告，保留 7 天。排查启动故障看对应步骤的输出。不要添加原始设备日志、会话、密钥或 Gradle 目录。构建成功后保留 Debug、校验表和 MPL 源码 14 天。请核对同一提交的设备结果。临时签名不同会阻止覆盖安装，卸载将清除本机数据。
- `Apple simulator` 仅手动运行，需 macOS 和 Xcode，用于链接和执行共享测试。Linux 仅编译 KLIB。完整性能测量按[独立设备说明](../benchmark/README.md)在本地运行。没有发布和签名密钥配置。

两个 Linux 作业均用[报告统计脚本](../.github/scripts/test_summary.py)将各自的执行、失败、错误和跳过数写入运行摘要。不输出 XML 内容、用户名或设备名称。缺失报告、零测试、失败、错误或跳过都会使检查失败。主机与设备都运行 `commonTest`，两项计数不可相加作为唯一用例数。

首次接入曾遇到 SDK 工具不在路径中、AVD 目录不一致、编译与模拟器并发占用过高以及系统分区空间不足。第[七轮](https://github.com/100pangci/KF-Mobile/actions/runs/51363117754)遇到剪贴板空值，第[八轮](https://github.com/100pangci/KF-Mobile/actions/runs/51369408214)的 152 项中 1 项在应用窗口获得焦点前超时。改用同 API 的 AOSP 镜像并明确唤醒、解锁、检查电源状态。复制仍仅点击一次，要求读取到新的系统剪贴板记录并核对正文与不可见内容。运行状态以 [PR 检查页](https://github.com/100pangci/KF-Mobile/pull/1/checks)的对应提交为准。

[第九轮](https://github.com/100pangci/KF-Mobile/actions/runs/51375112258)的 169 项中仍只有剪贴板失败。设备亮屏、已解锁，测试视图已附着且可见，但当前活动窗口属于其他进程。为此对专用 CI 模拟器完成首次开机设置，关闭过场动画，并在缺少焦点时收起通知栏，将测试应用自己的任务带到前台。失败时只记录预定义的窗口类别与无响应弹窗标志。[第十轮](https://github.com/100pangci/KF-Mobile/actions/runs/51380921555)暴露了系统任务信息可空的编译问题，`0da6995` 已修正。后续验证见[开发版记录](PHASE_3G.md)。

[第十一轮](https://github.com/100pangci/KF-Mobile/actions/runs/51382394892)在 `82bba60` 上首次两项均通过。下载的报告显示主机 128 项、设备 185 项，均无失败和跳过。剪贴板用例在 KVM 上用时 11.890 秒。已对照合并预览 `214fccdd9d` 的两个父提交、源码树、208 个文件内容及权限，核实 Debug 的签名和校验表。后续新增用例与基准构建的结果以分支头的运行摘要为准。

[第十二轮](https://github.com/100pangci/KF-Mobile/actions/runs/51387296523)的主机 130 项通过，设备 189 项中剪贴板失败。焦点诊断确认前台有 Android 的无响应弹窗，当时无法确定哪个进程无响应。后续在开机后等待包管理队列和广播空闲。仅专用 CI 设备会检查当前弹窗的窗口标题、进程名和系统按钮。只有唯一匹配已知系统进程时才点一次「等待」，不关闭进程。应用自身无响应、来源不明或焦点未恢复都会失败。原有单击次数、剪贴板时间戳和正文断言不变。

设备作业结束时还会[检查事件缓冲区](../.github/scripts/check_emulator.py)中的无响应记录。只输出应用和其他进程的计数，发现 KF 进程无响应就令作业失败。事件缓冲区容量有限，计数仅覆盖当时仍保留的记录。另有[独立脚本测试](../.github/scripts/test_checks.py)核对计数、拒绝异常输入及输出脱敏。

[第十三轮](https://github.com/100pangci/KF-Mobile/actions/runs/51483402193)对应的 `db7444c` 在本机运行 195 项设备测试，唯一失败来自新增的窗口标题解析用例。Android ICU 对正则表达式里的字面右花括号要求转义。已同时转义两端花括号，并增加截断和尾随字符拒绝断言。该解析器只存在于设备测试包中。
