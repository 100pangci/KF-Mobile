# 架构与边界

`androidApp` 负责 Activity、系统返回与颜色、网络恢复信号和应用生命周期。`shared` 是一个 KMP 库，承载共享界面、状态、数据、领域与站点协议。宿主将 [AndroidFiles](../shared/src/androidMain/kotlin/app/kf/data/AndroidFiles.kt) 注入共享模型。私有路径、Android Keystore 和图片缓存清理位于 `androidMain`，独立设备测试 APK 可复用同一实现。iOS 保留 arm64 设备与模拟器目标，平台宿主独立接入。

## 依赖与选择

- 界面使用 Compose Multiplatform 与 Material 3 Expressive。状态经协程和 StateFlow 发布，事件交给状态持有者。路由由领域标识构成，页面无需理解 HTML、URL 或登录协议。
- 领域只保留有用信息。版块、主题引用、楼层、正文块与可继续读取的页分开表达。导航所需的站点定位信息作为不透明值传递。服务端文本不可执行。
- Repository 是页面加载入口。内存命中先呈现，SQLite 负责重启后的恢复，过期快照仍可阅读。相同请求共享，翻页按实体去重。取消与失败单独处理，过期会话回到认证界面。手动刷新只在新数据可用时替换当前页。
- 使用 AndroidX SQLite Bundled 和 Kotlinx Serialization 存储版本化的页快照，通过参数绑定查询和淘汰。长期记录单独加密写入版本化文件。网络、解析、数据库和文件操作离开主线程。
- 站点层统一使用 Ktor 和 Ksoup 的多平台实现。只接收预期站点的页面，独立处理表单、Cookie、异常响应和语义提取。页面解析为纯函数。变更时先用最小脱敏片段复现，再调整适配器。
- 图片使用 Coil 3，独立于会话请求。默认只自动读取可信站内表情，用户可按账号改为纯文字或自动加载。缓存按会话隔离，长期记录按已确认的账号隔离。正式包不读取开发者环境文件。

Compose 1.13 的 Android 依赖要求编译 SDK 至少为 37.1。图片库选择 Coil 3.7，与 Compose 在 Apple 目标上使用相同的 Skiko 版本。其原生库要求 Kotlin 2.5 编译器。所有直接依赖版本集中在 `gradle/libs.versions.toml`。共享业务代码不直接使用 Java 或 Android 类型。

## 维护约束

避免把个人信息、会话值和完整 HTML 带入日志与测试。书签与收藏列表共用论坛记录，旧版本地项目仅在用户操作后上传。站点没有返回的字段保持未知。整页关键结构消失时返回可见错误，保留上次成功数据。iOS 共享测试可在 macOS 上链接并运行，应用宿主仍需补齐凭据保护、文件生命周期和系统交互。

## 实际数据路径

```mermaid
flowchart LR
    UI[Compose] -->|事件| R[Reader / PageLoader]
    R -->|请求页| Repo[ForumRepository]
    R -->|阅读位置与跳转| Journey[ReadingJourney]
    Journey --> Library
    R -->|历史与进度| Library[Library]
    R -->|同步或改变收藏| Favorites[FavoriteSync]
    Favorites -->|清单和单项操作| Client
    Favorites -->|账号副本| Library
    R -->|个人页面与搜索| Frame[CommunityFrame]
    Frame -->|本机搜索| Repo
    Frame -->|会话内读取| Client
    R -->|编辑和确认| Composer
    Composer -->|草稿与待核对标记| Library
    Composer -->|一次性表单和独立回读| Client
    Composer -->|标记过期| Repo
    Library --> Records[AccountRecords]
    Records --> Profile[独立加密文件]
    Repo --> Memory[内存]
    Repo --> DB[加密快照 / SQLite]
    Repo --> Client[ForumClient / Ktor]
    Client --> Parser[ForumParser / Ksoup]
    Parser --> Model[ForumPage]
    Model --> Repo
    Repo -->|Flow| R
    R -->|StateFlow| UI
```

### 会话与账号

`ForumModel` 管理登录态。每次成功登录创建随机命名空间、数据库文件、网络客户端和监督协程。Cookie 仅用于固定 HTTPS 源，禁用自动重定向，保留相对时限和绝对时限，浏览器会话期值不落盘。先校验响应结构和可见身份，再接收会话更新。应用不保存密码，退出只操作本机，服务器端会话仍按网站策略失效。

首次关联要求成功登录后的首页或旧会话的在线首页。`ForumParser` 在顶部账号菜单查找唯一的同源资料入口，检查路径、参数和正整数 `uid`。无法确认时禁止同步收藏及提交，历史和进度仅属于本次会话。已验证的会话可从加密票据离线恢复。后续响应出现不同的有效标识会触发退出，首页缺失标识只报告页面变化。作者、昵称、输入名和链接中的 `sf` 均不用于关联。

Android 在免备份目录用 Keystore 分别管理会话、页、临时记录和每个账号的 AES-GCM 密钥。设备级 HMAC-SHA256 密钥将 `uid` 映射为本机文件名，管理界面只显示其前八位。加密的 `Ticket` 保存随机命名空间、可持久化会话值与已验证的身份。`AccountRecords` 以互斥锁串行读改写，`AtomicFile` 替换后回读核对。不可读记录和未知版本会阻止覆盖。应用只在关联成功后加载长期记录。这种锁定依赖客户端的会话检查与系统沙箱，密钥不由用户密码派生。

退出时先移除阅读界面并取消任务。持久化标记位于会话目录之外，包含可选的待删除账号编号。等待旧任务结束并关闭客户端和数据库后，依次清除会话、临时记录、页面与图片，按需删除指定账号，最后移除标记。启动优先恢复未完成的操作。旧版迁移和中断恢复见 [B 阶段记录](PHASE_2B.md)。

### 设备外观与账号偏好

[AndroidKfApp](../shared/src/androidMain/kotlin/app/kf/ui/AndroidKfApp.kt) 沿用 `appearance` 的 `dynamic` 键，另存主题模式、字号和行距级别。读取时限定数值范围。共享层的 [Appearance](../shared/src/commonMain/kotlin/app/kf/ui/Appearance.kt) 同时决定正文、引用和设置预览的字号与行高。宿主同步系统栏前景，并在 Android 12 以上提供动态色。设备外观不包含账号信息。

常用版块顺序和最近访问分别使用 `AccountData.boards` 和 `recentBoards`。后者以版块编号去重，最多八项，旧记录默认空列表。暂停历史也暂停最近访问与搜索历史。删除历史先撤销对应的待写入位置。筛选排序由 [LibraryList](../shared/src/commonMain/kotlin/app/kf/presentation/LibraryList.kt) 在本地计算。

[FavoriteSync](../shared/src/commonMain/kotlin/app/kf/presentation/FavoriteSync.kt) 属于当前 `Reader`。`AccountData.confirmedBookmarks` 标明已在论坛见过的主题，旧版本默认为空。只在全部清单总数、表格、逐行编号、分类与分页状态都可信时移除消失的副本。局部结果只补充，历史、进度和未合并项目独立保留。写入前先读取清单，比对目标状态，逐项执行并重新读取，遇到失败停止。不会在启动或重连时上传。

页面占用统计本会话 SQLite 目录的文件长度，包含数据库附属文件。图片磁盘与内存用量分别来自 Coil，未统计显示中的独立图片。清页面时先等待已经排队的账号写入，再关闭旧任务和数据库，销毁页面密钥并删除目录，沿用会话重建阅读器。单清图片只清理 Coil，不关闭数据库。退出和整组清理仍会清除两类缓存。

### 页面与媒体

前台按键读取内存中最近写入的 24 页，未命中查磁盘。SQLite 的页键和写入时间是应用私有目录中的明文索引，页面载荷加密。除首页外最多保留 240 页，其中优先保留最近 24 个收藏的首屏和最近 16 个续读页。首页、版块和主题新鲜期分别为 2、3、10 分钟，均为客户端策略。命中旧快照时先显示，再验证远端。带进度续读时，即使快照仍在新鲜期也会校验目标页。`ForumRepository.snapshots` 一并返回原始保存时间，读取缓存不会延长新鲜期。

`Reader` 为首页、版块主题列表和主题正文分别持有 [PageLoader](../shared/src/commonMain/kotlin/app/kf/presentation/PageLoader.kt)。版块和正文各持有最多五页内容，以首个可见条目所属页为刷新目标。视口前后各留至多两页，跨页时优先保留可见页。列表从两端接近边界时才预取，用户也可手动翻页。仅接受同一实体的相邻链接。旧快照缺少上页链接时，可回到当前列表中实际访问过的页，最多保留 240 个不含正文的入口。退出列表清空这些入口。

刷新、缓存补回、错误和重试均按页管理，旧页在刷新失败时继续可见。加载器以协程任务身份检查迟到响应。进入主题暂停版块请求，返回后沿用版块窗口。撤销最后一位订阅者时取消仓库请求，已取消的下载在写盘前再次检查任务状态。网络恢复时只重试当前列表中离视口最近的断网页，暂停中的列表在返回时再处理。限流、服务繁忙或人工验证会暂停该列表两侧的预取和联网自动重试，滚出失败页也不会解除限制。用户主动请求成功，且当前窗口没有其他限流或验证错误后，才恢复自动请求。

[PageRows](../shared/src/commonMain/kotlin/app/kf/presentation/PageRows.kt) 将窗口投影为主题和楼层行。主题以编号为键，楼层以主题内的首楼或回复标识为键，缺失时用楼号。两者都缺失时仅在本页内分配独立序号，不跨页合并。重叠、缺口或相邻链接变化先在本地核对。无法确认衔接时由用户选择是否重新加载相邻两页。`PagedColumn` 记录旧布局中首个仍存在的可见条目和像素偏移，用新索引恢复位置。确认单帖无权访问时移除这个主题的正文窗口、内存页和 SQLite 快照，其他主题和账号记录保留。

单页没有相邻入口时仍在数据更新时核对锚点，但不逐帧计算分页范围。刷新得到下一页入口时恢复范围跟踪。页尾提示与加载行共用 56 dp 的最小高度，避免贴底阅读时因切换加载状态而移动楼层。

每个页键的读取者共用一个延迟任务，最后一个订阅者离开时取消。同一会话的站点页面串行，发起间隔至少 900 毫秒。Android 在前台监听系统已验证的网络，连接恢复时只重试标记为断网失败的页面。

### 原生正文与图片

[BodyParser](../shared/src/commonMain/kotlin/app/kf/site/BodyParser.kt) 在楼层正文中按顺序收集文字、换行和表情占位。同一文字区间可以携带链接、删除线、粗体、斜体及代码样式。预格式段落保留缩进，旧快照缺少的样式默认关闭。引用和普通折叠共享三层嵌套上限，更深的引用展平后继续过滤。异常 DOM 深度达到 40 时用显式栈提取安全文字，未展开容器只取标题。权限提示不保存内部资源和动作。旧版扁平引用、独立链接和没有区间的文字仍可解码。

[Routes](../shared/src/commonMain/kotlin/app/kf/site/Routes.kt) 把正文链接分为可靠的版块、主题或回复目标、需确认的外部 HTTPS 地址和不可操作的文字。Compose 只分派这些操作，外链不直接交给自动打开 URL 的文本组件。检测到损坏楼层结构时报告页面变化，避免把单楼提示误读为整帖撤权。

[ReadingMedia](../shared/src/commonMain/kotlin/app/kf/ui/ReadingMedia.kt) 给 Coil 指定[独立的 Ktor 客户端](../shared/src/commonMain/kotlin/app/kf/site/MediaClient.kt)，关闭自动重定向，不注入会话或来源页。站内表情的内存与磁盘缓存键包含随机会话命名空间。独立图片禁用 Coil 内存与磁盘缓存，界面持有已解码的当前图片。按需模式下，预览复用入口图片，翻页停稳后仍需点按才能加载其他图片。收起的折叠区不参加图库。图片偏好随账号记录加密，读取偏好之前使用纯文字模式。

图片和折叠项按正文对象区分。同地址图片可以有不同位置与加载授权。`TopicScreen` 在缓存核验只改变时间戳时沿用原行，组合成功后才更新媒体列表。复制与分享按展开状态取楼层文字，分享只增加主题标题，系统分享器由 Android 宿主提供。Android 的 `coil-gif` 按平台自动注册解码器。加载成功后由 `LifecycleStartEffect` 在正文和预览间移交播放，详见[媒体验证](v1.1/MEDIA.md)。

### 阅读位置与返回

[AndroidReaderHost](../shared/src/androidMain/kotlin/app/kf/ui/AndroidReaderHost.kt) 接收系统返回进度，取消时复位，完成时调用最新的返回动作。应用和测试宿主共用实现。普通导航让列表直接在最终坐标布局。`Reader` 记录书架的来源，首页与「我的」共用书架，`SaveableStateHolder` 分别保留各一级入口的列表与筛选状态。

宿主 ViewModel 在配置变更时保留控制器。页面从可感知生命周期的 StateFlow 收集状态，版块和标签页列表使用 Compose 可保存状态。[ReadingJourney](../shared/src/commonMain/kotlin/app/kf/presentation/ReadingJourney.kt) 在当前阅读路径内为跳转保留最多 24 个出发位置，每个位置记录主题、实际页入口和定位信息。从正文进入版块时额外记录父版块及其页入口。打开该版块中的主题再返回，先显示版块，再恢复原文。返回栈不保留正文。进程终止后从首页恢复会话，可点击「继续阅读」恢复最近一次停留。

[ReadingViewport](../shared/src/commonMain/kotlin/app/kf/ui/ReadingViewport.kt) 只在界面层持有已排版楼层的坐标。正文块和显式换行构成段落索引，记录段落内比例与楼层像素偏移。视口落在段间留白时另存 `gap`，按新布局的实际间距限制恢复范围，旧记录默认 0。恢复时按回复标识、唯一楼号和邻近位置依次定位。恢复完成前暂停边缘预取，用户开始滚动后停止追踪旧目标。顶栏折叠状态随位置保存，返回和跨进程续读时复用，从头打开时默认展开。预取和程序定位不会触发折叠。

只有主动跳转且精确命中的楼层才显示定位标记。读取跳转后的实际坐标，拖动、无障碍滚动导致坐标变化或目标离屏时收起标记。这项临时状态不写入历史和返回栈。

[Library](../shared/src/commonMain/kotlin/app/kf/presentation/Library.kt) 串行更新同一账号的收藏、历史、最近位置和最远位置。常规阅读停稳 750 毫秒后合并写入，离开主题或进入后台时立即尝试提交待写位置。短暂查看引用时保留原位置，停留 5 秒或主动滚动后才作为新进度。`AccountData` 版本仍为 1，新增字段提供兼容默认值。数据库按页原子替换，无法解码的快照视为未命中。采样缓存与真实登录都不是构建输入。验证过程见 [D 阶段记录](PHASE_2D.md)。

### 内容发现与社区页面

`PageKey.Listing` 把分类、排序加入页键、相邻页判断和主题来源。默认条件沿用原键。切换筛选时重新建立窗口，表头选项只能来自当前站点链接。版内搜索通过页面表单独立处理。正文中经过核验的用户链接交给资料页，文件直链进入确认框。

[CommunityFrame](../shared/src/commonMain/kotlin/app/kf/presentation/CommunityFrame.kt) 保存来源、查询、滚动位置、加载任务和代数。取消或离开后拒收迟到结果。同一栏目的翻页替换当前层，跨栏目保留来源，进入主题复用阅读导航。收发件箱、私信、资料、评分、银行、活动和远端结果不写入页面库。只有用户主动打开的普通主题会继续走正常缓存和阅读记录路径。

消息的五个栏目在当前 `Reader` 内按需建立和保留。只有明确未读的收件标记色点。点按直接读取，离开可能改变已读状态的详情时重读对应收件箱。离开发件或删除流程后，已失效的可见邮箱立即刷新，隐藏邮箱只在下次打开时刷新。切换栏目不会提前打开详情。

[LocalSearch](../shared/src/commonMain/kotlin/app/kf/data/LocalSearch.kt) 在后台按需解密收藏、历史和按时间排列的至多 241 份快照，按主题编号去重。搜索不占阅读窗口、不创建明文全文索引。论坛查询由 `CommunityFrame` 调用 `ForumClient.search`，独立于编辑和交易。结果页句柄与请求地址的映射只保存在当前客户端，最多 12 项，按账号、条件、同源地址、结果标识及连续页码校验，成功后消费。查询和续页不进入自动联网恢复。最近 12 个关键词可写入加密账号记录，结果列表、用户名条件与翻页参数仅在内存中。读取旧记录时过滤旧版搜索待核对项。

### 写入、结果与恢复

快捷回复、完整编辑和本机预览使用同一次 `Composer` 编辑。`EditorScreen` 在内存中保存输入法组合与选区，配置变化只额外保存起止下标。预览使用独立子树，避免关闭输入框时的选区回调覆盖原范围。缩略图只读取本次选择的字节，禁用图片请求的内存、磁盘及网络缓存。

1. [Composer](../shared/src/commonMain/kotlin/app/kf/presentation/Composer.kt) 等待账号记录恢复，优先展示同一目标的待核对标记。每次只保留一个编辑器。创作草稿编辑后约 550 毫秒保存，离开或转后台立即请求写入。密码、附件字节和交易选项不进入长期记录。
2. [WriteForms](../shared/src/commonMain/kotlin/app/kf/site/WriteForms.kt) 解析当前账号可见的表单、链接与有限的脚本模式，不执行脚本。`Prepared` 绑定客户端、账号和目标，校验操作、路径、字段与权限。超过 120 秒、交易或关键设置变化时重新取表单核对条件。过期的续页句柄拒绝提交。
3. `Composer` 发送前先在同一账号的加密文件中写入待核对标记并回读。普通回复直接提交，支付按钮一次确认金额，其余敏感操作按目标和风险确认。书签加入和移除由 `FavoriteSync` 依据独立读取的站内清单核对，不创建编辑草稿。`androidForum` 关闭 OkHttp 连接失败重试、自动跳转和 503 立即重放。具有副作用的 GET 和 POST 使用相同的提交路径，和普通读取共用账号互斥锁与请求间隔。
4. `ForumClient` 区分明确拒绝、已核实、结果不明。回复核对提交前末页、回执、本人身份和新增正文，购买比对目标楼层、标价和解锁区。证据不足则保留待核对标记。再次打开待核对的购买只查原楼，手动解除锁定不会重发。详见[实站记录](v1.1/SITE.md)。
5. 对可能改变状态的操作，`ForumRepository.invalidate` 在索引锁内摘除相关在途任务，清除对应内存项，并将 SQLite 时间标为过期，保留离线数据。范围包括首页、目标主题及相关版块的筛选页。资料改变影响分页偏好，整库标为过期。确认成功后可见页更新，已暂停页恢复时更新。站内个人页面单独刷新。

Android 文件选择与导出位于 [AttachmentPicker](../shared/src/androidMain/kotlin/app/kf/ui/AttachmentPicker.kt)。只接受系统选择的内容 URI，限制读取字节数，使用生成的上传文件名。可导出的静态直链由 [DirectFile](../shared/src/commonMain/kotlin/app/kf/site/DirectFile.kt) 核对协议、路径、状态、长度、媒体类型与文件头。使用独立无账号凭据的媒体客户端，用户通过系统文件选择器决定保存位置。

## Android 基准隔离

仅当显式传入允许的 `-PkfBenchmark` 参数时，[Gradle 设置](../settings.gradle.kts)加入 `benchApp` 与 `benchmark`。`--release-upgrade` 配对 `baseline4` 和 `v5`，从 `13ae43e` 取出 v1.0.0 源码。同组前后两个版本在同一个独立包名下运行，拥有自己的 Android UID、Keystore 和 SQLite 文件。[基准宿主](../benchApp/src/main/kotlin/app/kf/bench/BenchActivity.kt)只接收进程内的虚构响应，清单移除了联网权限。另一个包通过 UI Automator 操作实际界面。常规客户端和共享库不依赖这两个模块。构建方法和计量范围见[基准说明](../benchmark/README.md)。
