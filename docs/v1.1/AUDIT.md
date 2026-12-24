# v1.1.0 功能与风险审查

起点为 `main` 的 `13ae43e`。先按受控源码、构建和文档索引定位入口，再沿 UI、状态、协议、存储与测试检查。初始索引涉及 156 个文件，数量只说明扫描范围。下表列出实际检查过的行为。全部站点能力及权限缺口见[功能矩阵](../FEATURE_MATRIX.md)。

|优先级与入口|此前的风险|本版处理|证据与限制|
|---|---|---|---|
|P0 · 论坛搜索|搜索共用提交表单、确认与待核对草稿，真实表格与假设不一致|`CommunityFrame` 管理搜索任务与返回位置，`ForumClient.search` 校验作用域，`ForumSearch` 排除侧栏，旧搜索标记读取时过滤|实站标题、版内、本人主题及无结果。`VerificationTest` 和 `CommunityDeviceTest` 覆盖错误、键盘和返回|
|P0 · 下一页|重放查询、跨条件混入结果、滑动时重复加载|同源连续链接、会话内句柄、按主题与定位去重、单个在途请求、取消后暂停连续加载|实站全站第 2 页。其他条件保留手动续页，收费提示停止|
|P0 · 普通发送|无差别确认，通用锚点被误判，旧同文或楼层并发带来误判|普通回复直接发送，先读末页基线，回读匹配作者、目标和完整正文，成功定位|一次实站纯文本。`WritingTest`、`CommunityDeviceTest` 覆盖同文、他人、冲突回执、排版、表情与定位|
|P0 · 支付|成功后售价仍在，正文可能继续被过滤。重复提交可能重复扣款|`Prepared` 一次性消费，重取售价、余额和目标。`unlockedPrice` 核实同一可见售卖区，`Composer` 持久化锁定并只读复查|一次实站首楼。`WritingTest`、`ComposerTest`、`CommunityDeviceTest` 覆盖价变、余额、重启和原位刷新|
|P0 · 收藏|两套记录各自变化，升级自动推送会修改线上账号|`FavoriteSync` 单独同步，写入前后核对，列表和书签共用结果，旧版显式合并|实站加入和移除各一次。`ReadingDeviceTest`、`LibraryListTest`、`CommunityTest` 覆盖多点、残缺列表、历史隔离|
|P0 · 账号和隐私|切换后复用游标、表情地址、交易票据或旧草稿|账号绑定和加密记录，媒体请求不用登录客户端，退出关闭旧阅读器，搜索词可清除|`AccountDeviceTest`、`MigrationDeviceTest`、`SessionTest`、`MediaDeviceTest`。真实账号和原始页面不进入自动化|
|P1 · 私信|点开前重复确认，详情取消时未读状态可能过时|用户点按才加载，按需刷新原收件箱；正文复用安全解析器|本轮只读真实列表。未读、返回、发件副本与拒绝重复发送使用离线数据|
|P1 · 创作与管理|普通输入和危险动作使用相同的确认方式|`requiresConfirmation` 按操作和实际附加项决策，发红包、修改密码、删除私信等给出具体后果|`ToolsTest`、`AccountActionsTest`、`CommunityDeviceTest`。未实发新主题或附件|
|P1 · 动图|只有静态画面，加载成功不足以确认在播放|Android GIF 解码、可见界面接管播放、按需与纯文字策略、附件读取本机字节|[API 26 和 API 36 多帧记录](MEDIA.md)。其他动图格式单列限制|
|P1 · 阅读和缓存|付费内容刷新可能跳页，离线数据可能丢失|目标页失效并按原会话加载，已验证收藏与进度分开记录，保护已有缓存|`PageLoaderTest`、`ResumeDeviceTest`、旧包断网覆盖升级。未进行七天连续试用|
|P1 · 银行、评分和活动|费用、对象或结果不明，批量重试产生副作用|交易前重验当前表单、金额或库存，拒绝不明确目标。无法独立确认时保留待核对|账户及记录只读。`AccountPagesTest`、`ActivityTest` 仅代表离线覆盖|
|P1 · 构建和发布|历史版本号不足以区分构建，优化可能裁掉运行期类型|完整历史计数、默认优化规则、四组同源码比较、独立测试签名和诊断摘要|[Release 对照](RELEASE.md)。未动正式签名、未创建发布版本|
|P2 · 性能与跨端|错误地混用 Debug、基准宿主和实际 Release 数字|固定历史源、独立无网络宿主、Android 实包验证及 Apple 共享测试分开记录|[性能口径](PERFORMANCE.md)和[验证汇总](VERIFICATION.md)。模拟器数据不代表实体设备|

## 可复查位置

共享业务在 [presentation](../../shared/src/commonMain/kotlin/app/kf/presentation)、[site](../../shared/src/commonMain/kotlin/app/kf/site) 和 [data](../../shared/src/commonMain/kotlin/app/kf/data)。[共享测试](../../shared/src/commonTest/kotlin/app/kf)与[Android 设备测试](../../shared/src/androidDeviceTest/kotlin/app/kf)只使用替换内容和内存响应。对新的网站模板，先记录最小脱敏结构和反例，再决定能否自动确认。
