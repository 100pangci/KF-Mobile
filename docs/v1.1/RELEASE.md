# v1.1.0 Android 构建、裁剪与升级

正式版使用包名 `app.kf.mobile`、`versionName=1.1.0` 和 `versionCode=134`。下载、正式签名、校验表和安装验证见 [v1.1.0 发布页](https://github.com/100pangci/KF-Mobile/releases/tag/v1.1.0)。下文的 APK 大小和摘要用于比较开发阶段的不同构建。

## 最新应用源码对照

搜索错误处理修正后，重新导出 `5404ce99a52eb35c156f8db859ab5392a8a49555`，按相同环境构建四组未签名 APK，`versionCode=127`。四组均保留相同包名、版本、依赖和四种 ABI。D 比 A 减少 11,579,597 字节，**缩小 71.07%**。与 v1.0.0 已发布的正式签名包相比小 72.08%。

|组别|配置|APK 字节|DEX|原生库|资源|其他条目|ZIP 开销|
|---|---|---:|---:|---:|---:|---:|---:|
|A|不裁剪代码或资源|16,292,884|11,315,139|4,271,144|513,900|92,530|100,171|
|B|仅 R8|7,215,455|2,233,823|4,271,144|513,900|91,657|104,931|
|C|R8 和资源裁剪|6,852,383|2,233,069|4,271,144|154,649|91,646|101,875|
|D|C 加语言过滤、压缩原生库|**4,713,287**|2,233,069|2,349,055|23,033|91,646|16,484|

|文件|SHA-256|
|---|---|
|A|`4ff4e1c4815a5dba167270246cfb66c17b38ea67a2e150517807b3aaa3b06903`|
|B|`9c20d0c57f8b00e670d3720417d943a1d27e483a703cde060ff4d6063b0a823e`|
|C|`f36e83eedf3e68f2090701ecf7f619f8b21a0f40db93b27b5fd02848e69edcf0`|
|D|`a9db66fc2b84b4081e0838933d11ce63fa624970e06d6278206f0634536b601d`|
|同提交 Git 工作区 Release|`80307e92a940bd0e9990b2591e9949246d3c0c689f044e136a6d1afd08d0a23e`|

本轮 D 的归档名为 `r8-5404ce99a52e-a9db66fc2b84b408.zip`，映射 SHA-256 为 `a0efb119a7389b6534315bcd3143df8835a8a2f726cf9a5c473c2cd8ce23b4c6`。已逐项核实八份诊断，使用本轮映射再次还原合成栈，并验证加密归档能完整解密。A、B、C 总大小与首轮相同，DEX 变化及 ZIP 对齐差异相互抵消。两轮包和映射不能混用。

每阶段分别减少 9,077,429、363,072、2,139,096 字节。A 到 B 的 DEX 文件从三个减至一个，B 到 C 的 `res/` 文件从 41 个减至三个。工作区 Release 为 4,713,355 字节，解压后仅 Git 版本元数据与 D 不同。单独核对了工作区归档，两个包的映射一致。

## NDK 修正后的构建复核

`52265f7` 与 `5404ce9` 的应用源码相同。本机工作区包与上次工作区包解压后只有 `AndroidManifest.xml` 和 Git 元数据发生变化，使用临时签名通过全新安装和 4 → 5 → 130 断网升级。PR 检查 `51571305174` 检出临时合并提交 `3241cd0`，文件树与分支相同，提交计数多一。构建和设备作业分别生成优化包，归档与安装检查记录的未签名包摘要一致。本机与 CI 的 R8 映射摘要也与本轮 D 一致。

|未签名 Release|版本号|字节|SHA-256|
|---|---:|---:|---|
|`52265f7` 本机|130|4,713,355|`d27ce863d7256bfc993c4f069e5bbaf5954dd9969d5a40ba20b1321e9843f8c1`|
|`3241cd0` Linux CI|131|4,713,347|`dc4029192b39da6a49b4db0804a965cf4c5773dc1fcec64d0ce1a020bac45bbe`|

另外对照了本机和 CI 的 Debug，解包后只有清单和 `assets/lucide-LICENSE.txt` 的换行不同。源码 ZIP 内只有 `version-code.txt` 不同。两份 ZIP 的归档注释各自包含检出提交。

## 首轮构建基准

应用源码提交 `52dac1d8e65091553f5ee522557d50eb4c452d52`，完整历史提交数 119。这里的哈希与体积只对应表中指定的构建。后续测试或文档提交同样会增加 `versionCode`。CI 检出 PR 合并提交时，以实际检出的提交计数为准。

使用 JDK 21、AGP 9.5.3、R8 9.5.29、Kotlin 2.5.0、Compose 1.13.0、Android SDK 37.1 与 Build Tools 37.0.0。包名 `app.kf.mobile`，`versionName` 为 `1.1.0`，最低 API 26。以下四组均从一次 `git archive` 导出的源码构建，依赖相同，使用同一 JDK、SDK、Gradle 和版本号，均为未签名 Release。

|组别|配置|APK 字节|DEX|原生库|资源|其他条目|ZIP 开销|
|---|---|---:|---:|---:|---:|---:|---:|
|历史参考|v1.0.0 正式签名包|16,883,082|11,273,723|4,902,392|513,900|106,360|86,707|
|A|不裁剪代码或资源|16,292,884|11,315,129|4,271,144|513,900|92,548|100,163|
|B|仅 R8|7,215,455|2,233,729|4,271,144|513,900|91,673|105,009|
|C|R8 和资源裁剪|6,852,383|2,233,510|4,271,144|154,649|91,656|101,424|
|D|C 加语言过滤、压缩原生库|**4,713,739**|2,233,510|2,349,055|23,033|91,656|16,485|

按 ZIP 中各项的 `compress_size` 汇总。资源指 `res/` 和 `resources.arsc`。ZIP 开销包含对齐、文件头、目录和可能的签名块。A 到 B 减少 9,077,429 字节，B 到 C 再减少 363,072 字节，C 到 D 再减少 2,138,644 字节。**D 比 A 小 71.07%**，约 4.50 MiB。对照历史正式包小 72.08%，其中也包含版本、依赖及签名差异。

|文件|SHA-256|
|---|---|
|v1.0.0|`13f65f25340fdf5690aed2fff570bc058aff3caf9b1f66c29a128e7e14792bbc`|
|A|`22e8b1372e0db2ef9927e4a6e16ab36d2f9776c1842ec68c85baae07d902c6bf`|
|B|`176095bb2cbf0b99adf0256eccdcda819aa8404c499368e89f9df5d459ac5b82`|
|C|`c360a957910b9da7ee271b6a91e659ea1add6a512e9c38b0dcc33d488212fbed`|
|D|`9e9315f6dd08205136a76009b8eecc02ac818c785fee5ee7240b9bc8820c81f9`|
|同提交 Git 工作区 Release|`1adff9432764213814082734752c388258f96afe931865da9655411264c5cc8e`|

工作区包为 4,713,807 字节。与 D 逐项解压对照，差异仅在 `META-INF/version-control-info.textproto`。工作区保留 Git 元数据，导出目录没有 `.git`。两份构建各自归档，`mapping.txt` 的 SHA-256 同为 `0cbbc4293167bca348116d287f9c98a5252ff9d2d065763e13892cc49e5ad97a`。

## 取舍与诊断

- [正式配置](../../androidApp/build.gradle.kts)使用 `proguard-android-optimize.txt`、AGP 默认资源优化和依赖提供的消费者规则。[项目规则](../../androidApp/proguard-rules.pro)未新增保留项或忽略警告。构建日志无 R8 缺失类报告，合并配置未关闭压缩、优化或混淆。反序列化、SQLite 和加密记录读取另以实际安装验证。
- 保留 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64` 的 SQLite 原生库和动态 GIF 依赖。没有为缩包停用功能或拆分 ABI。资源保留默认、中文和英文，其他系统语言可能回退。压缩 `.so` 使安装器解压适用的 ABI，安装耗时与占用需单独评估。表中的差值只说明 APK 文件大小。
- GitHub 预检 `51564711048` 的优化包为 4,911,215 字节。AGP 在运行器上找不到默认 NDK，日志报告无法剥离原生符号。对照两边的 Debug 包，四套 SQLite 原生库带有额外的 `.symtab` 和 `.strtab`。用 NDK 28.2.13676358 的 `llvm-strip --strip-unneeded` 处理后与本机逐字节一致。已在 [Linux 构建准备](../../.github/actions/build-tools/action.yml)中安装该版本，CI 和正式签名的构建阶段共用该步骤。诊断和安装脚本检查四个 SQLite ELF 文件，拒绝带有本版库静态符号表标记的包。
- [检查脚本](../../tools/release_check.py)核对版本、非调试属性、四套 SQLite 文件、`zipalign -c -P 16 4`、APK 内意外文件和两个 GIF 解码器映射。实查 `AnimatedImageDecoder`、`GifDecoder` 及两者工厂均在映射中。运行时帧证据见[媒体记录](MEDIA.md)。
- 本机归档位于 `.local/apk-study/<完整提交>/diagnostics/`，D 对应 `r8-52dac1d8e650-9e9315f6dd082051.zip`。清单包含提交、版本号、APK 字节数和摘要。逐项校验了 `mapping.txt`、`mapping.prt`、`configuration.txt`、`resources.txt`、`seeds.txt`、`usage.txt`、`configanalyzer.html` 和 `configanalyzer.pb`。还原堆栈前应先匹配构建摘要，再在本机用对应映射执行 `retrace mapping.txt stacktrace.txt`。本轮用 Android SDK 的 Retrace 9.4.14 还原了一条合成栈，确认可定位到 `FavoriteSync.apply` 第 58 行及被内联的 `CommunityPage.getRows` 第 31 行。未触发应用崩溃。不要把真实日志或映射提交到公开仓库。
- [CI](../../.github/workflows/ci.yml)只上传诊断摘要。[签名工作流](../../.github/workflows/signed-apk.yml)可通过 `R8_ARCHIVE_CERT_PEM` 配置独立接收方的公开证书，使用 CMS 和 AES-256-GCM 封装归档，保留 90 天，解密私钥离线保管。未配置时只有摘要，无法据此还原堆栈。签名任务在新运行器中核对源码提交、计数、未签名包和已固定的签名证书。正式交付前需另行保管对应的完整映射。

## 实际优化包运行

专用 Android 16 / API 36 x86_64 模拟器开启飞行模式并关闭 Wi-Fi。全新安装和升级各从没有 `app.kf.mobile` 的状态开始。每次新建短期测试密钥，结束后比对设备中安装包的摘要，仅卸载该次测试安装并恢复网络。截图来自首轮 D 的实际程序，数据为虚构样本。

`5404ce9` 的 D 已复测全新安装和 4 → 5 → 127 覆盖升级。全新安装后两次启动都显示登录页，`TotalTime` 为 1,683、996 ms。升级时 v1.0.0 的两次启动为 1,076、467 ms，D 为 620、501 ms，四次均从收藏打开同一篇缓存正文。两张启动检查截图按同一方式缩放并去掉系统栏后，可见应用区域与下图逐像素一致。首轮详细步骤和数据如下。

|全新安装，第二次启动|从 v1.0.0 覆盖升级，第二次启动|
|---|---|
|<img width="270" src="../screenshots/v11/release-login.png" alt="优化包启动到登录页">|<img width="270" src="../screenshots/v11/release-offline.png" alt="升级后在飞行模式下阅读缓存正文">|

1. 单独为 D 加临时签名，安装后两次 `force-stop` 和 `am start -W`，均识别到登录标题、用户名输入框和存活进程。`TotalTime` 为 932、601 ms。
2. 从 `13ae43e` 的源码导出构建无 `INTERNET` 权限的样本包，版本号 4。在独立模拟器写入虚构登录、收藏和阅读缓存。用同一把临时密钥重签历史 v1.0.0 及 D，依次执行 `adb install -r`。版本号为 4 → 5 → 119。重签前核对了发布页中 APK、源码、证书和校验表四个文件的摘要，原 APK 的 v2、v3 签名均通过验证。发布源码 ZIP 的 452 个条目与对应 Git 导出逐项一致。
3. v1.0.0 两次强停冷启动，`TotalTime` 为 1,127、712 ms。D 两次为 940、431 ms。四次均从首页打开收藏、选取同一主题、识别到缓存正文。页面可以提示断网，原内容仍可读。未上传旧收藏。`TotalTime` 是启动检查的附带数据，正式计量另见[性能对照](PERFORMANCE.md)。

以上使用独立的临时签名验证了实际优化包和离线样本的覆盖兼容性。正式签名由 `main` 的独立工作流完成。不同签名无法直接覆盖，卸载会删除本机记录。

## 复现

在完整克隆中先安装[构建环境](../../README.md#从源码构建)。以下示例假定依赖已缓存。`$previous` 指向校验过的 v1.0.0 原包，`$serial` 只应指向空白测试模拟器。未缓存依赖时删除 `--offline`。在已有 APK 的源码目录里切换提交后需要重新构建。

```powershell
python -B tools/compare_apk.py --offline --reference $previous
.\gradlew.bat --offline :androidApp:assembleRelease
python -B tools/release_check.py archive
python -B tools/release_check.py smoke --serial $serial
```

[对照工具](../../tools/compare_apk.py)把源码、`version-code.txt`、A–D、日志、`sizes.json` 和诊断保存在 `.local/apk-study/<完整提交>/`。前三组用[外部初始化脚本](../../tools/compare-apk.init.gradle)临时切换开关。D 使用正式构建配置。若验证 D，请从该目录下的 `source` 执行 `tools/release_check.py smoke`，勿混用工作区的 APK。

覆盖测试前，在没有 `.git` 的独立 v1.0.0 导出目录执行 `gradlew -I <当前仓库的 tools/upgrade-seed.init.gradle> -PkfBenchmark=v4 :benchApp:assembleBenchmark`。在空白断网模拟器上给 `smoke` 追加 `--seed <样本 APK> --previous <历史 APK>`，测试结果写入 `--out` 指定的私有目录。脚本将临时密钥放在自动清理的目录中，不会自动卸载应用。全新和升级测试需各自使用空白环境。
