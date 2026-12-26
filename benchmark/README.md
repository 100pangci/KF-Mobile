# Android 离线性能对照

在一台解锁、竖屏、默认字号的专用 Android 测试手机上，按顺序测量指定基线和当前工作区。使用 Git 完整检出、Python 3.10 以上、可用的 `adb` 和 [Android 构建环境](../README.md#从源码构建)。建议使用 API 34 以上，测试 APK 最低要求 API 31。首次构建需要下载依赖。让设备维持相同的刷新率、供电和温度，关掉会抢占前台的应用，计时期间暂停其他构建与分析工具。

```powershell
adb devices
python -B benchmark/run.py --v12 --serial $env:ANDROID_SERIAL
python -B benchmark/run.py --v12 --new-first --serial $env:ANDROID_SERIAL
```

v1.2.0 使用 `--v12`，从 `1b07d0742e3b4ed4ce96a855876b94fe09da5133` 提取 v1.1.0（`baseline5`），与工作区（`v6`）换序测量。每次使用独立输出目录。保留两轮各自的 `v5.json`、`v6.json`、轨迹与 PSS 样本。两轮都走旧到新的升级验证。见[本次数据和边界](../docs/v1.2/PERFORMANCE.md)。

v1.1.0 使用 `--release-upgrade`，按下面的命令运行。脚本从 `13ae43eab3e0732bfb8071d91cf1db2ec9c6c9f1` 提取 v1.0.0 的共享与 Android 源码（`baseline4`），再构建工作区（`v5`）。两版均运行在同一款无网络权限的基准宿主。`v4.json` 和 `v5.json` 分别记录环境、耗时分布、帧、请求数、内存采样与 APK 摘要。正式打包的优化与升级另见[构建记录](../docs/v1.1/RELEASE.md)。

```powershell
python -B benchmark/run.py --offline --release-upgrade --serial $env:ANDROID_SERIAL
```

历史对照使用 `--ui-upgrade`，从 `4708c968543ec54ada76cfc91a69b1b57754347c` 提取 v0.3 共享与 Android 源码（`baseline3`），再构建工作区（`v4`），分别输出 `v3.json` 和 `v4.json`。

```powershell
python -B benchmark/run.py --offline --ui-upgrade --serial emulator-5554
```

仍可单独选择 `--reader-upgrade` 从 `68e138b299539cc26112c2d47eecb32f70370d7b` 提取 v0.2（`baseline2`），将当前源码以 `v3` 标识打包。四个开关互斥。都不传时走原先的 v0.1 升级路径。要复现历史版本的准确对照，需检出相应时期的开发提交。旧测量见[上轮验证](../docs/PHASE_3G.md)。

```powershell
python benchmark/run.py --offline --reader-upgrade --serial emulator-5554
```

把示例序列号换成测试设备在 `adb devices` 中的标识。依赖齐全后可追加 `--offline`。模拟器只豁免 AndroidX 的 `EMULATOR` 检查，其读数单独记录。在实体设备上保留 AndroidX 的环境检查。脚本不读取 `.env`，不需要论坛账号。

## 跨版本模拟请求

[同样本对照](../docs/v1.2/PERFORMANCE.md#同一组虚构页面的新旧请求对照)只用 Android 主机测试和 Ktor MockEngine，无需设备或论坛账号。用 `git archive` 分别导出 `1b07d07`、`7b7698a` 到两个空目录，各自按 `git rev-list --count` 的结果写入根目录 `version-code.txt`。将同一份 [PairedLatencyTest.kt](fixtures/PairedLatencyTest.kt) 复制到两个副本的 `shared/src/androidHostTest/kotlin/app/kf/site/`，其余文件保持原样。依次在两个副本内执行以下命令。

```powershell
.\gradlew.bat --offline --no-daemon --max-workers=2 '-Pkotlin.compiler.execution.strategy=in-process' :shared:testAndroidHostTest --tests '*PairedLatencyTest'
```

从 `shared/build/test-results/testAndroidHostTest/TEST-app.kf.site.PairedLatencyTest.xml` 取 120 行 `KFPair,` 开头的输出。去除前缀后各列与 [134 原始读数](../docs/measurements/v12/paired/134.csv) 相同。`networkNs` 是模拟响应等待时间之和，`totalNs` 是动作总时长。按延迟和动作分组，先换算毫秒，再用 [percentile](summarize.py) 计算各组 P50、P95。回复须同时核对 `result`，结果未知的耗时不能视为已定位的耗时。

## 执行顺序

1. [run.py](run.py) 根据选项构建 `:benchApp:assembleBenchmark` 两次，并构建 `:benchmark:assembleBenchmark`。`--release-upgrade` 依次使用 `-PkfBenchmark=baseline4` 和 `-PkfBenchmark=v5`。两次构建共享输出路径，脚本先保存独立副本，再安装。构建后检查包名、版本、非调试标志、可分析标志、联网权限与签名一致性。不要同时运行两个版本的 Gradle 打包任务。
2. 安装 `app.kf.benchmark` 和 `app.kf.mobile.bench`。若设备已有这两个测试包中的任意一个，脚本会在安装前停止，以保留已有实验。脚本不安装、不覆盖、不清理 `app.kf.mobile`。
3. 运行旧版四项计时与独立内存采样。随后在计时区外刷新首页，避免测量时长超过两分钟的缓存期限。通过界面创建一项收藏，使用 `adb install -r` 覆盖安装新版。连续两次强制停止后启动，分别检查打开收藏前的会话核验次数、打开后的单次收藏读取和原条目。测试不会提交合并。
4. 仅清空独立目标包的样本，以相同条件运行新版，再进行 30 个主题的导航检查。完成后恢复旋转设置并卸载测试包。若主机断电或 `adb` 断开，请在同一测试设备上核对旋转设置及这两个包的状态。

## 数据与构建边界

- [基准应用](../benchApp/build.gradle.kts)在 `release` 配置基础上构建，关闭调试，允许 shell 采集性能数据，使用本机调试签名。两版都使用当前依赖和构建工具。`v1` 从 Git 提交 `3e9db0d1df0e0711d887387cd4e97244f0474518` 取共享 Kotlin 代码和原 Android 存储实现。只有生成副本中的客户端构造处增加了进程内传输。`v2` 直接引用当前共享代码和 Android 实现。
- [目标清单](../benchApp/src/main/AndroidManifest.xml)移除了 `INTERNET`。两版共用[固定响应](../benchApp/src/main/kotlin/app/kf/bench/Site.kt)，首页有 30 个虚构主题，每个主题一页 64 楼。正常经过解析、Android Keystore、SQLite 和 Compose。自动填写的虚构登录、会话建立和首次开帖都在计时前完成。新版从阅读历史页暂停记录，保证两版都能直接点开同一帖子。
- 早期 v0.1 只能顺序向后读，首页进入首屏是各版本都能复现的路径。跳页、百页回读、图片和故障注入由 `:shared:connectedAndroidDeviceTest` 分开检查。滚动基准没有图片下载、真实论坛延迟或进度写入。两版均通过同一 `AndroidKfApp` 宿主和顶栏返回按钮计时，预测性返回另做设备测试。

## 指标含义

每个[计时场景](src/main/kotlin/app/kf/benchmark/ReaderBenchmark.kt)默认执行 10 次，使用 `CompilationMode.Full()`。它会在测试前请求 ART 完整编译，无法据此推断 Baseline Profile 带来的改进。

|场景|准备与动作|计量边界|
|---|---|---|
|`coldStart`|每轮刷新并等待首页写入完成，然后按 Home。AndroidX 执行 `StartupMode.COLD`|首次显示用 TTID。首页已有非空动态列表时通过 `ReportDrawnWhen` 标记 TTFD，另用 UI Automator 验证首条标题可见|
|`openTopic`|预先打开首条主题再返回，测量时点击同一标题|`KFOpenFirstMs` 从松手到包含正文的目标帧提交回调。另检查首楼文字|
|`scrollTopic`|从同一帖顶部连续上滑三次，每次从屏幕高度的 80% 到 25%，65 步|验证首楼离屏且仍能读到同一帖。记录 CPU 帧时长和超出帧截止时间的毫秒数|
|`backToList`|在正文页点击顶栏返回|`KFBackFirstMs` 从松手到列表帧提交回调。另检查动态标签和原主题标题|

帧提交回调在渲染器将帧提交到交换链后触发，屏幕实际点亮时间还受显示系统影响。非启动场景用 `FrameTimingMetric`。每个场景把各轮的帧合并后按帧统计，`frameOverrunMs > 0` 计为超时。开帖、返回的帧数较少，应结合每轮操作耗时解读。分位数对排序后下标 `(N - 1) × p` 线性插值，10 轮耗时的高分位尤其容易受极值影响。

[独立检查](src/main/kotlin/app/kf/benchmark/FixtureChecks.kt)通过 `dumpsys meminfo` 读取总 PSS，通过 Activity 只输出页数和计数的诊断行核对当前阅读窗口、请求数和收藏数。采样点为首页、十轮滚动及返回、最后一次返回后空闲约 5 秒和 30 秒。这里的阅读页数不含仓库和 SQLite 中的快照。峰值取离散样本的最大值，未覆盖采样间隙。计时期间不执行堆转储或强制 GC。

## 本机结果

每次运行写入 `.local/benchmarks/<时间>/`。保留原始 JSON、Perfetto 轨迹、仪器输出与 APK 以便本机复核。目录在 Git 忽略范围内。轨迹可能包含设备标识、前台进程和系统信息，对外只分享核对后的统计量。使用完后可删除对应的实验目录。

```powershell
$run = Get-ChildItem .local/benchmarks -Directory | Sort-Object Name -Descending | Select-Object -First 1
python benchmark/summarize.py "$($run.FullName)/v4/app.kf.benchmark-benchmarkData.json"
python benchmark/summarize.py "$($run.FullName)/v5/app.kf.benchmark-benchmarkData.json"
```

[汇总脚本](summarize.py)拒绝重复或缺失场景、轮数不足、计时缺失、帧数不匹配及计时期间出现样本请求的结果。执行完整对照时，`run.py` 还逐轮核对 Perfetto 文件，拒绝缺失、空文件和重复引用，并核对每个内存采样点的顺序、阅读页数和请求数。独立汇总只需要原始 JSON。

在仓库根目录运行 `python -B -m unittest discover -s benchmark` 可离线检查[脚本测试](test_benchmark.py)，包括异常数据、已有包保护、v0.2 到 v0.3 的安装与校验顺序、安装中断和卸载失败后的恢复。无需连接设备。真机验收前应重复同版本测量，确认自然波动，再做版本差异与 Profile 对照。参阅 [v0.2 历史基准](../docs/PHASE_2G.md)与[社区开发版对照](../docs/PHASE_3G.md)。

### 排查滚动退化

可选的 [trace_summary.py](trace_summary.py) 使用本地 Perfetto Python 库和 `trace_processor_shell`，本次使用 `perfetto 0.60.0`。先结束设备测量。在已安装依赖的终端中把 `$processor` 指向本地可执行文件，`$run` 取上文的实验目录。原始轨迹留在本机。

```powershell
python -B benchmark/trace_summary.py "$($run.FullName)/v4/app.kf.benchmark-benchmarkData.json" --processor $processor
python -B benchmark/trace_summary.py "$($run.FullName)/v5/app.kf.benchmark-benchmarkData.json" --processor $processor
```

脚本先按 JSON 核对轮次、请求、帧和轨迹，再逐份查询目标进程主线程的 `Choreographer#doFrame`、`traversal` 以及渲染线程的 `DrawFrame` 或 `DrawFrames`。每轮先计次数和总时长，再分别取跨轮中位数。缺失切片时报错。该统计覆盖整份轨迹，包含手势和后续绘制。首帧提交耗时与超时帧率仍用上面的 Macrobenchmark 指标。

用本地 Perfetto Trace Processor 打开 `ReaderBenchmark_scrollTopic_iter*.perfetto-trace`。以下查询按线程展开 Compose 和渲染切片。合并多轮时，用总时长除以总次数。切片可能互相嵌套，也可能包含等待时间，不能相加得到帧时长。

```sql
SELECT CASE WHEN t.tid = p.pid THEN 'main' ELSE t.name END AS thread_name,
       CASE WHEN s.name LIKE 'eglSwapBuffers%' THEN 'swap'
            WHEN s.name LIKE 'Drawing %' THEN 'Drawing'
            ELSE s.name END AS section,
       COUNT(*) AS calls, SUM(s.dur) / 1e6 AS total_ms
FROM slice AS s
JOIN thread_track AS tt ON s.track_id = tt.id
JOIN thread AS t USING (utid)
JOIN process AS p USING (upid)
WHERE p.name = 'app.kf.mobile.bench' AND s.dur > 0 AND (
    (t.tid = p.pid AND s.name IN ('postAndWait', 'AndroidOwner:measureAndLayout', 'AndroidOwner:onTouch',
        'Record View#draw()', 'Compose:recompose', 'Compose:onPositionedCallbacks',
        'compose:lazy:prefetch:compose', 'compose:lazy:prefetch:measure'))
    OR (t.name = 'RenderThread' AND (s.name LIKE 'eglSwapBuffers%'
        OR s.name LIKE 'Drawing %' OR s.name = 'flush commands'))
)
GROUP BY thread_name, section
```

### 检查顺序影响

用 `--new-first` 复现 [v1.1.0 的换序复测](../docs/v1.1/PERFORMANCE.md#先测新版)。同一台设备上分别执行默认和换序两轮，保留两个目录。换序只改变计时与内存采样的先后。先安装工作区版本，测完后卸载独立目标包，再全新安装旧版并测量。之后照常创建旧收藏、覆盖升级、核对两次启动、清空独立样本并检查导航。两种顺序都不降级覆盖已安装的应用。

```powershell
python -B benchmark/run.py --offline --release-upgrade --new-first --serial $env:ANDROID_SERIAL
```

以下交叉复测步骤适用于历史 v0.4 对照。

两版都保留完整四项测量。若相同旧版在不同轮次也出现较大波动，可在主流程结束后对滚动单独交叉复测。沿用同一目录中的 `test.apk`、`v3.apk` 和 `v4.apk`，事先核对版本、签名和两份 JSON 中的 `sha256`，不要重新打包。只使用没有安装这两个基准包的专用设备。

1. 安装一次仪器包。按 v0.4、v0.3、v0.3、v0.4 顺序各做一组，每组都全新安装对应的 `app.kf.mobile.bench`，核对已安装文件的摘要。即使是连续的两组 v0.3，也要卸载自己刚装的基准目标后再装。
2. 每组单独运行 `app.kf.benchmark.ReaderBenchmark#scrollTopic`，采用默认 10 次。用 `additionalTestOutputDir` 指定不同结果目录。可复用 [Device.instrument](run.py) 的参数。单项结束后先取回对应目录再移除目标包，最后清理本次安装的仪器包。
3. 对照每组的环境字段、帧数、请求数和 10 份 Perfetto 轨迹。先分别比较前两组与后两组，再按版本合并两个组的原始帧重新计算分位数。超时占比用合并后的超时帧数除以总帧数。不要对两个组的 P95 或百分比直接取平均。

同一次交叉复测可检查先后顺序和短时波动，不能控制宿主机调度、驱动或真实手机的发热。参见 [0.4 验证与性能记录](../docs/PHASE_4I.md)。

### 堆转储

只在独立测试包上分析堆。允许 `am dumpheap` 的测试系统可在 `run.py` 命令末尾加 `--heaps`。脚本在每版最后一个 PSS 采样结束后执行 `adb shell am dumpheap -g`，取回按版本命名的堆文件并删除设备副本。用 Android Studio 分别检查 `ReadingSession`、`ReadingViewport`、`ReadingMedia` 和 `ForumPage.Reading` 的实例及引用。前几项属于已离开的阅读路径，最后一项可能由页面仓库正常保留。堆文件只能在本机分析，检查完删除。

### 图片内存专项

在单独的空白测试模拟器上运行[图片压力测试](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/MediaDeviceTest.kt)。默认全量回归执行 20 轮。可通过 `kfMediaRounds` 延长，超过 20 轮时，最后一次退出 30 秒后额外采样一次。以下命令要求只有一个已连接的设备，且没有安装过共享测试包。

```powershell
.\gradlew.bat :shared:assembleAndroidDeviceTest
adb install -t shared/build/outputs/apk/androidTest/shared-androidTest.apk
adb shell am instrument -w -e kfMediaRounds 60 -e class 'app.kf.presentation.MediaDeviceTest#repeatedZoomAndExitReleasesTheReadingSessionWithoutExtraImageRequests' app.kf.mobile.shared.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -v raw -s 'System.out:I' | Select-String '^Synthetic media (exit [0-9]+|idle30s) KiB' | Select-Object -Last 61
adb uninstall app.kf.mobile.shared.test
```

核对仪器报告 `OK (1 test)`、轮次、PSS、托管堆已用量、原生堆已分配量和仍可达的阅读会话数。该专项在退出后主动请求垃圾回收，使用 Debug 测试进程。不要将其 PSS 与前述两版基准应用直接比较。
