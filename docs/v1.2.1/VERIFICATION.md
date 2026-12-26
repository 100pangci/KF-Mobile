# 复现与覆盖升级

## 第二轮复现与验收方法

`7a15cbf` 的 14 项测试有 4 项失败。通用回执测试复现新提交被标成历史结果，不能证明存在任何肯定模板。后续另以穿戴回执、父单元格颜色、收藏提示、跨页限频和预留时切号分别复现失败。当前判据与实站边界见[第二轮矩阵](ROUND2.md)。

|问题|实现|离线复查|
|---|---|---|
|直接结果缺失|绑定当次请求和完整独立页或穿戴片段。配点只比较同账号八项摘要|ComposerTest、ActivityTest 和 CommunityDeviceTest 检查错操作、冲突提示、过期表单、按钮和重启后的结果|
|暂时限频后永久停止|按账号保存最早读取时间，区分临时退避与验证挑战。服务端有有效期限时遵循该期限，否则本地退避封顶五分钟|OperationRecoveryTest 用可控时钟检查秒数、日期、过期边界、重连、登录及切号。FavoriteSyncTest 检查批量中途限制|
|后台丢失表情表|仅保存用到的编号和站内图片映射。旧记录有合法根目录才允许按固定路径补表|OperationRecoveryTest 检查丢回执、重启、跨页、错包、错序、重复和歧义。未执行脚本、未取媒体|
|同文不同附件误拦|以选择完成后的实际字节、位置、保留或删除的原附件及目标生成带盐摘要。旧数据缺字节时保守阻止|ComposerTest 将 A 归档、重启、重选 A 拦截，改选同大小不同字节 B 并双击只多一次发送。纯图、顺序和原附件另测|

每条记录最多三轮，首轮后等待 30 秒，第二轮后等待 5 分钟。每个 Reader 的初始请求额度为 4，用尽后等 5 分钟补充。记录次数持久化，每个 Reader 的额度在内存中。跨页、补表和同页合并分别计算实际请求，已付款的记录耗尽预算后仍只允许加载原楼。验证挑战需本人登录核实。旧交易没有唯一凭据时继续保留风险提示。

第二轮用四份相互隔离的空白数据盘，覆盖顺序为 134 → 候选、134 → 168 → 候选、168 → 候选和 168 → 174 → 候选。第四份先经过首轮 1.2.1，核对其迁移状态后再覆盖。每次 `adb install -r` 前核对包名、同一临时证书、飞行模式及无线网络关闭。检查记录数、归档、旧转账和已付款状态，重启后打开普通草稿、缓存收藏及操作记录。四次候选必须有相同 SHA-256。实际结果、截图、包摘要和 CI 状态见 [Draft PR #5](../../../../pull/5)。

## 首轮基线与可复查样本

从 `c702478`（1.2.0，168）开始。`a5c26ba` 先加入失败用例 `legacyRoundTripDoesNotLockAnEntireBusiness`。旧版恢复五类记录，关闭再重启后，转账、缺楼层购买和奖励错误地锁住了新操作。账表返回不能给旧交易增加唯一凭据。新版分开判断历史结果、相同内容和新操作风险。

`python tools/recovery_seed.py --out .local/v121` 从 `1b07d07` 和 `c702478` 导出隔离宿主，使用原版本数据类、序列化器和 Android Keystore，宿主无网络权限。测试仅用虚构账号，先写入旧格式、打开主题生成进度，再用同一临时证书分别覆盖安装原版优化包和新优化包。所有包的 applicationId 均为 `app.kf.mobile`。测试在空白临时数据盘上进行，不卸载原安装、不提取私有文件、不清理用户数据。

每组基础数据有一条转账、两条不同私信、一条缺楼层的购买、一个缺末楼边界的图文回复、一条缺周期奖励、一篇主题，另有一条普通草稿、收藏、历史及纯文字设置。第三组增加一条已付未加载。下列证据为 `0df957f` 的 171 优化包，不能代替后续提交的最终包验收。

|覆盖顺序|数据来源|已完成或拒绝|已付只恢复|无法核实并归档|需用户决定|普通草稿|
|---|---|---:|---:|---:|---:|---:|
|134 → 171|1.1 pending Draft|0|0|7|0|1|
|134 → 168 → 171|经 1.2 转出的 v11- 记录|0|0|7|0|1|
|168 → 171|1.2 原生 Attempt|0|1|7|0|1|

前两组为此前 `kf_v11_verify` 的隔离实例，之后已退出。第三组为官方 Android Emulator 启动的只读 `kf_test`，API 36，飞行模式并禁用 Wi-Fi。此处共 22 条是三份独立测试样本的合计，其中 21 条无法核实，1 条已付款。没有把归档当成成功，未接触用户实际设备。重启后可从收藏打开缓存正文。未逐字段核对所有阅读位置与设置。

|1.1 旧入口|直接升级|经 1.2 升级前|经 1.2 升级后|
|---|---|---|---|
|![七条旧记录](screens/direct11-11-account.png)|![直接升级](screens/direct11-records.png)|![旧未完成列表](screens/via12-12-account.png)|![经中间版本](screens/via12-records.png)|

|旧转账查看账表|原生 1.2|升级后我的|八项结果|
|---|---|---|---|
|![离线账表](screens/via12-old-review.png)|![原生未决](screens/direct12-12-account.png)|![新入口](screens/direct12-121-account.png)|![记录](screens/direct12-records.png)|

|转账保护|已付只恢复|普通草稿|重启后缓存正文|
|---|---|---|---|
|![转账](screens/direct12-transfer.png)|![已付](screens/direct12-paid.png)|![草稿](screens/direct12-drafts.png)|![缓存](screens/direct12-cached.png)|

独立签名样本 SHA-256 如下。正式签名、临时私钥、用户数据和实站响应均不随证据提交。

|版本|SHA-256|
|---|---|
|134|`f230b8dcab1594b66789a6d752c2bd2b3ac36f8c5e2affcfe65e2bad7a090a17`|
|168|`596fb8c523b739f594aa384bc3819efe6c2f5de67d388dcff298cbe27609c5d8`|
|171|`aa8c12bc8a3446f1f48e9f3e962ff71e476741275ac536b3c3fdca1022c091ea`|

## 回归检查

`OperationRecoveryTest` 以 0、1、35、140 条序列化记录检查数量、来源、时间和再次迁移，另测混合重复、同编号冲突、发送中断、预算、归档竞态、已付保护、跟踪隔离及跨页图文。`AccountActionsTest` 检查独立回执和分页。`FavoriteSyncTest` 覆盖 1、10、100 项的批处理。`CommunityDeviceTest` 在独立测试 APK 中用虚构请求验证可见控件、归档、磁盘失败、重启与换号。

执行 `./gradlew :shared:testAndroidHostTest :shared:assembleAndroidDeviceTest :shared:compileCommonMainKotlinMetadata :androidApp:check :androidApp:assembleDebug :androidApp:assembleRelease`，再运行 `python tools/release_check.py archive --out .local/v121/r8`。Android 设备套件使用独立测试包。优化 APK 和测试宿主是不同构建，设备套件通过不能证明实站提交或用户手机迁移。最终提交的测试结果和包摘要见 PR 验证记录。
