# Android 动态媒体验证

## 从下载到播放

Android 目标引入与其他 Coil 依赖同版的 `coil-gif` 3.7.0。沿用 Coil 默认组件注册，API 28 以上使用 `AnimatedImageDecoder.Factory`，API 26–27 使用 `GifDecoder.Factory`。共享 UI 不直接引用 Android 类。`ReadingMedia` 取得加载成功的 `Painter` 后由 `LifecycleStartEffect` 配对管理播放和释放。图集只让当前页接管播放，入口复用正文中的已解码对象。离开界面、停止生命周期或切换页面时释放相应观察者。

站内表情使用会话隔离的键。独立图片禁用 Coil 内存与磁盘缓存，预览期间只暂存入口和少量已查看图片。默认按需加载外部图片，自动模式明确网络风险，纯文字正文不构造图片请求。外部媒体请求关闭重定向，不附加论坛 Cookie、授权头或来源页。静态表情索引只从编辑器认可的站点地址读取，解析编号和相对路径，不执行脚本。编辑预览不下载正文中的任意外部图片。附件缩略图从用户本次选择的字节解码，不写入草稿或图片缓存。

## 验证播放而非单帧解码

样本来自 [OfflineImages.kt](../../shared/src/androidDeviceTest/kotlin/app/kf/presentation/OfflineImages.kt) 的 `motionGif()`。16 × 16 像素、红蓝两帧、每帧 220 毫秒、无限循环。[MediaDeviceTest](../../shared/src/androidDeviceTest/kotlin/app/kf/presentation/MediaDeviceTest.kt) 在 Android 8.0 / API 26 和 Android 16 / API 36 的 x86_64 模拟器上分别验证两种解码器。下表列出 API 36 的采样方法。

|位置|判据|附加检查|
|---|---|---|
|引文表情、正文图片|在 8 秒窗口内同一节点中心先后采到红和蓝|按需点按前外图请求为零|
|全屏预览|系统截图中心区域在不同时间出现两种颜色|从正文进入再退出，外图请求合计一次，无凭据|
|选择表情、插入后预览、本地 GIF 附件|先等待目标界面出现，再按时间检查系统截图像素|保留站点表情标记，未提交表单、未访问正文外链|
|私信和个人签名|复用正文渲染，对各页面内的表情节点检查两帧|不请求外部图床|

全屏持续重绘会干扰等待 Compose 空闲的截图方式。改用 `UiAutomation.takeScreenshot()` 在 12 秒内采样，要求单张截图只有一种样本色且达到最少像素数，两种颜色需在不同截图出现。另用 `adb exec-out screencap -p` 连续采集六张同一全屏预览，中心颜色依次为蓝、红、红、蓝、红、蓝。静态界面截图只展示排版。

## Android 8.0

`MovieDrawable` 在绘制时持续请求下一帧。最初私信页能采到蓝、红、红、蓝、红，Espresso 却在等待主线程空闲时超时。改为在动画可见期间遍历系统无障碍节点，按控件名称切换场景。表情单独出现时检查屏幕，同屏另有动图时只检查图片区域。退出测试前退到桌面，触发停止播放。三项测试在 720 × 1600 和设备原生的 1080 × 1920 下均通过。

强制将逻辑尺寸调至 1080 × 2400 时，旧系统的 WindowManager 无法返回截图。测试在该接口返回空值时通过仪器进程的 `screencap -p` 取帧，原判据不变，三项再次通过。相关代码仅在 `androidDeviceTest` 中运行。测试使用全屏截图，请在独立模拟器上运行，避免通知或其他应用遮挡样本。

在已安装测试 APK 的专用模拟器上，可单独执行以下命令。预期输出为 `OK (3 tests)`。

```powershell
$suite = 'app.kf.presentation.MediaDeviceTest'
$cases = @(
    "$suite#changingGifFramesInQuoteBodyAndGalleryReuseTheSameDownload",
    "$suite#editorPlaysTheSelectedFaceAndLocalGifWithoutSubmittingOrFetchingExternalMedia",
    "$suite#messageAndMemberSignaturePlayEmoticonsWithoutFetchingExternalImages"
)
adb -s $serial shell am instrument -w -e class ($cases -join ',') app.kf.mobile.shared.test/androidx.test.runner.AndroidJUnitRunner
```

## 边界

以上帧证据来自独立 Android 测试宿主。R8 归档还会检查两个解码器的映射，这项检查本身无法证明帧变化。未逐项实测 API 27、动画 WebP、APNG、超大尺寸与高帧率动图、真机后台功耗和 iOS 播放。媒体失败保留原地重试或文字占位，不会改用论坛会话下载。
