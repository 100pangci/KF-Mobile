# 首轮网页回调与客户端判据

第四轮的实现、证据与限制见[第四轮记录](ROUND4.md)。[第三轮矩阵](ROUND3.md)和下方首轮表格保留当时的结果，不能将此前的站点观察直接计入本轮。

|第四轮涉及的入口|判定依据|防重与终止条件|
|---|---|---|
|New、Reply、Quote|发表回执、审核或唯一匹配分开处理。原主题末楼边界与新楼编号用于回复归属，附件扩展名与数量不能证明字节|无唯一证据保留原文。迟到结果只跟随未离开的原阅读会话，滚动或开始新创作后不跳转|
|Edit|本人同楼直接回执或原楼当前内容符合。编辑定位不占用原回复的新楼编号|确认为更晚版本后才能解除同楼旧 Partial 的拦截，不丢历史和附件取舍|
|Mail|受理回执或唯一新增跟踪，保留副本时另核对指定新增发件详情。仅凭标题和收件人无法区分并发的不同正文|即时、后台、正常浏览和保存时均检查候选及编号占用。不能据此推断送达或已读，不自动打开来信|
|Favorite、Unfavorite、Move|加入是写入 GET，移除和移动走表单 POST。加入、移除查完整清单，移动还查指定分类。仅判当前符合|未决同方向加入或移除、同主题同目标移动均不重发。无可靠选中标志时须完整分区，目标为全集还要写前对照|
|Claim|独立回执与当天已领分开。新鲜每日资格下丢失或无法识别回执时，只读本人无参数等级页。五项规则末尾的明确已领提示只证当前状态|R4-030 真实独立提示未命中，R4-032、035 已见当日状态。核验中阻止重复领取，过期、同日、换票或无日期不解除旧保护|
|Buy 及其他有后台核验的入口|保留原业务证据要求。临时传输异常后只在原账号、原目标按预算恢复|支付后只读原楼。无可信依据的交易不从余额或次数推断结果，不因重连重新写入|

下表保留首轮基线。第二轮变更、真实动作与未决项见[第二轮矩阵](ROUND2.md)。

以 `Composition.kt` 的 `Operation` 为清单，31 项中有 3 个查询、28 个可能写入的入口。`ForumClient.submit` 对其中 15 个入口只处理直接结果。缺乏肯定回执的入口仍可能返回未知。通用失败、限频和验证提示也必须来自可信位置。HTTP 200、302、AJAX `success`、直接展示 HTML、页面跳走、按钮消失、余额差、空白和裸「操作完成」均不能单独确认业务成功。

本轮私信有实站提交证据，其余操作的实站证据仅限注明的页面、表单或脚本。编号指[本轮记录](SITE.md)。旧版指 [1.2.0](../v1.2/SITE.md) 的实站界面结果，无法反推网页原始响应。离线列均为虚构样本，`OperationRecoveryTest` 逐项检查通用成功干扰和拒绝。无单独标注的正向文字仅经离线测试。此次没有用优化 APK 访问实站。

|Operation|网页事件、提交方式或返回路径|客户端确认条件与反例|证据及缺口|
|---|---|---|---|
|New|发表表单 POST post.php，可能返回主题定位|匹配发帖提示或新主题首楼、版块、作者、标题和正文。审核、附件、红包分列|Writing、RichReply，缺实站提交|
|Reply|快捷或完整编辑 POST post.php，可能返回锚点|回复提示或末楼边界后的唯一本人图文。重名、错图、顺序不符不认|旧版 29、34 事后可见，缺当次回执|
|Quote|引用表单携原楼 POST post.php|同回复并核对引用来源。整段回显不足|RichReply，缺实站提交|
|Edit|本人原楼修改 POST post.php|编辑提示或原编号及新内容。延后仅判当前符合，不能凭作者推断编辑|Writing、Verification，缺实站提交|
|Mail|写信表单 POST message.php，05 的 checkCnt 防连点，15 独立提示页|严格模板仅受理。无副本查新增跟踪，有副本即时查新增发件记录与相同正文。都不证明送达|05、10、14–16，AccountActions、CommunityDevice。10 未取到提示正文|
|Block|屏蔽设置 POST message.php|重读当前名单逐字比对，不按跳转判断|AccountActions，缺实站修改|
|DeleteMail|指定箱的勾选表单 POST message.php|原箱完整且指定编号消失。其他页、缺行或跟踪框不能证明删除|04、16 仅列表，AccountActions|
|Favorite|阅读页收藏链接 GET kf_tidfavor.php，有写入|确认相同主题成员关系。批量的短提示只允许继续处理|旧版 12、18 列表，FavoriteSync|
|Unfavorite|表单 clear POST profile.php|仅以完整清单缺失为准，不用单类空页|旧版 13、18 表单，FavoriteSync|
|Folder|表单 addtype POST profile.php|回读新分类名与有效分类编号|18 表单，AccountActions，缺新增回执|
|Move|表单 change POST profile.php|目标分类处于选中态且含该主题。默认清单无法证明分类|18 未见可靠选中标记，AccountActions|
|Profile|资料修改 multipart POST profile.php|可比字段逐项回读。密码和头像不靠资料页推断|AccountActions，缺实站修改|
|Promote|read_tui POST diy_read_tui.php|核对主题和脚本字段。无可靠正向回执，不按排名变动判断|Verification，仅离线|
|Recommend|cztzyx POST diy_read_cztz.php|核对目标楼。不能以按钮或评分列表变化证明|Verification，仅离线|
|Search|全站或版内 POST search.php|结果结构、范围或明确空结果。收费及频控停止|旧版 03、10、25、27，Verification|
|ByMember|资料页作者链接 GET search.php|来源用户及结果范围一致，不按昵称归属|旧版历史入口，Verification|
|MoreSearch|站点给定后续页 GET search.php|同一查询和页码，过期不重发首个 POST|Verification、Composer，缺本轮实站|
|Transfer|form3 POST hack.php，未见内联结果回调|核对对象、金额、规则及余额。缺唯一交易号，不能从账表序号或余额推断|06、17 仅表单与账表，Composer|
|Withdraw|form2 POST hack.php，未见内联结果回调|核对账户类型、金额、存期。无独立凭证保持未知|06、17 只读，Writing|
|Rate|评分入口 GET kf_fw_1wkfb.php，可能立即生效|进入前确认，不因出现下一步表单认定已评分|Verification，缺后续页面|
|Buy|原楼按钮设置 location，GET job.php，有扣款风险|明确购买回执转已付，原楼、作者、价格及解锁正文一致才恢复。仅可读只判当前满足|旧版 18，Composer、Verification，缺实站原始回执|
|Claim|奖励链接 GET kf_growup.php|重新确认可领取条件。无原周期与发放凭据不认领成功|Activity，缺实站领取|
|NameColor|选择颜色 GET kf_growup.php|确认目标颜色，当前颜色不证明该次消耗|Activity，缺实站变更|
|Allocate|配点表单 POST kf_fw_ig_enter.php|校验只读属性、点数与次数。无独立结果证据|08 表单，Activity|
|Battle|jgjg POST kf_fw_ig_intel.php|网页非 no 时插入内容，部分模式还会连战。客户端只送单步，不推断战果|08 内联脚本，Activity|
|OpenBox|dkhz POST kf_fw_ig_mybpdt.php|核对盒子及数量，网页插入响应，不能据此断言获得物品|07 内联脚本，Activity|
|Equip|cdzb POST kf_fw_ig_mybpdt.php|核对装备，插入 HTML 不证明已穿戴|07 内联脚本，Activity|
|Smelt|rlzb_qr 确认后 POST kf_fw_ig_mybpdt.php|确认消耗，网页 confirm 只证明意图|07 内联脚本，Activity|
|BuyItem|gmwp POST kf_fw_ig_shop.php|核对商品、货币或普通盒子成本。不能按提示区域刷新断言入账|09 内联脚本，Activity|
|Aura|选项 GET kf_fw_ig_halo.php|确认价格和单位。随机效果与余额均不作凭证|Activity，缺实站购买|
|Dispute|先看指定评分详情，再以 GET 表单提交 kf_fw_1wkfb.php|仅接受所选记录及主题的当前表单。申请人工审核不等于通过|Verification，缺实站提交|

## 枚举之外的路径

按独立请求入口计 4 条，包含登录、独立收藏增删两条和打开来信。搜索的实际发起点是 `ForumClient.search`，其三个操作已经在表内。批量、快捷入口及同表单勾选项不重复计数。

|入口|触发和副作用|核验与保护|
|---|---|---|
|登录|登录表单 GET、POST、首页 GET，更新会话与在线状态|首页账号入口确认，同名资料或单个刷新标签不足。实站 01–03、11、13|
|独立加入收藏|阅读页书签、旧收藏合并、批量补差经 changeBookmark 发一次动作 GET|先完整同步，按主题逐项记意图，明确短回执只合并末次清单。可停止，无后台上传|
|独立移除收藏|书签、列表或批量用清单中相同主题的表单 POST|缺完整清单不提交。中断只查清单，重连不重放|
|打开来信|本人点入收件详情可能标记已读|返回刷新列表，自动核验不会打开来信。跟踪和发件列表不视为送达凭据|

其他隐式影响包括普通阅读的站点浏览记录、查询配额、登录刷新、媒体或外链访问及本地缓存和历史。自动核验不执行脚本、不下载附件、不打开外链，不请求带动作参数的地址。用户启用自动图片后正常显示的阅读页仍受其图片偏好控制。原生退出、清缓存、删除本机账号和归档都不能撤销远端动作。

网页另有背包使用 `sywp`、出售 `cswp`、熔炼前置 `rlzb` 与战斗连动模式，未移植或执行。`CheckAll` 是选择控件，`Checkinfo` 中的确认框不提供业务回执。未将单个复选框当成可删除能力。以上范围仅限普通账号可见入口及已获准页面，未探测隐藏接口。
