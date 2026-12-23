# 持续集成与开发构建

向 main 提交、对 main 建立或更新 PR，或在 Actions → CI → Run workflow 选择分支。新工作流进入默认分支后才有手动入口。PR 检出合并预览提交，文件名中的短 SHA 对应实际构建的源码。每个 PR 或分支只保留最新运行。工作流只读仓库，测试使用虚构数据，无需站点配置。

- `build` 使用完整 Git 历史。Gradle 官方 setup-gradle 校验 Wrapper JAR，按默认分支写缓存。发行包由 Wrapper 的 SHA-256 校验。检查 Python、KMP 元数据、Apple KLIB、主机测试、Lint、Debug 及隔离的 v2 基准工程。`--continue` 汇总独立任务的错误，任一失败仍会令构建失败。
- `device` 先编译完整设备测试包并释放编译进程。在 GitHub 托管的临时 Linux 设备作业上清理未使用的 .NET 和 Haskell 工具，为系统镜像与用户分区留出空间。要求 KVM 可用，强制硬加速启动 API 36 AOSP x86_64，核对启动、唤醒与版本，运行完整共享设备测试。两个作业都显式安装 [Ubuntu 24.04 镜像清单](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md#android)中的平台 37.1、Build Tools 37.0.0 和 Platform Tools。
- 失败时可下载已生成的离线测试网页和 Lint 报告，保留 7 天。排查启动故障看对应步骤的输出。不要添加原始设备日志、会话、密钥或 Gradle 目录。构建成功后保留 Debug、校验表和 MPL 源码 14 天。请核对同一提交的设备结果。临时签名不同会阻止覆盖安装，卸载将清除本机数据。
- `Apple simulator` 仅手动运行，需 macOS 和 Xcode，用于链接和执行共享测试。Linux 仅编译 KLIB。完整性能测量按[独立设备说明](../benchmark/README.md)在本地运行。没有发布和签名密钥配置。

首次接入曾遇到 SDK 工具不在路径中、AVD 目录不一致、编译与模拟器并发占用过高以及系统分区空间不足。第[七轮](https://github.com/100pangci/KF-Mobile/actions/runs/51363117754)遇到剪贴板空值，第[八轮](https://github.com/100pangci/KF-Mobile/actions/runs/51369408214)的 152 项中 1 项在应用窗口获得焦点前超时。改用同 API 的 AOSP 镜像并明确唤醒、解锁、检查电源状态。复制仍仅点击一次，要求读取到新的系统剪贴板记录并核对正文与不可见内容。运行状态以 [PR 检查页](https://github.com/100pangci/KF-Mobile/pull/1/checks)的对应提交为准。
