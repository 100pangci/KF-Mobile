# 0.4 界面走查与截图对照

2026-12-24，在同一台 Android 16 模拟器上安装 v0.3 基线 `4708c96` 和 `dev/v0.4` 的多轮构建。先看[阅读](#阅读与引用)，再看[导航与列表](#导航与列表)、[消息与我的](#消息与我的)、[创作](#创作与输入法)和[其他路径](#其他路径)。交互约定见[设计规范](DESIGN.md)，位置、请求和性能见[回归记录](PHASE_4I.md)。

空登录页来自实际 Android Debug 应用。登录后画面来自单独安装的[测试宿主](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/ResumeFixtureActivity.kt)，经过共享解析、数据库、导航和原生 UI。作者、帖子、图片、私信、余额和回执都是虚构样本。仅测试宿主执行模拟提交。没有使用真实账号截图、访问图床或发送业务请求。

使用系统 `screencap` 取 PNG，保留状态栏、手势区和键盘。常规尺寸为 1080 × 2400、420 dpi，窄屏为 840 × 1800，横屏为 2400 × 1080。仓库内的 [129 张截图](screenshots/v4/)包含 7 张 v0.3、4 张首轮画面和 118 张后续走查图，等比缩至竖屏宽 540 或横屏高 540 像素。各次试用的时间、最近访问、续读、权限和样本文字可能不同。对照用于检查布局与路径，位置另用原图及设备断言核对。

首轮走查保留[首页](screenshots/v4/first-home.png)、[主题列表](screenshots/v4/first-list.png)、[阅读首屏](screenshots/v4/first-read.png)和[图文混排](screenshots/v4/first-picture.png)。当时每个楼头都显示更多按钮，首屏尚未滚动就有回顶箭头。后续将常用的引用、复制留在近处，更多操作按权限出现，长按楼头也能打开。回顶箭头在离开开头后再出现。

## 阅读与引用

|v0.3 · 进入主题|v0.4 · 同帖按需加载|v0.4 · 加载第一张图后|
|---|---|---|
|![旧阅读页](screenshots/v4/v3-read.png)|![新阅读页](screenshots/v4/on-demand.png)|![正文与首图](screenshots/v4/read.png)|

版块移到顶栏，向下读时换成主题名。作者和时间放在一起，楼主有文字标记。点作者进入可核实的个人主页，长按楼头看操作，长按正文选字。没有可确认的回复入口时，底栏保留排版和定位。可对照[长标题与长正文](screenshots/v4/long.png)、[缺作者、时间与权限](screenshots/v4/missing.png)、[回复与缩栏](screenshots/v4/replies.png)、[展开折叠内容](screenshots/v4/fold.png)、[楼层长按](screenshots/v4/menu.png)和[阅读操作](screenshots/v4/reader-options.png)。

### 短帖跳转为什么需要标记

三楼引用二楼。两楼已在同一屏内，滚动到结尾后，点击「查看原回复」几乎没有位移。[初版定位](screenshots/v4/prior-target.png)很难判断跳到了哪里。改后只在确认目标时显示浅底、边线及「定位到的楼层」读屏状态。滚动后标记收起，普通续读、近似落点和按返回恢复时保持原样。将这次跳转前和返回后的两张 1080 × 2400 原图逐像素对比，差异只出现在系统状态栏，应用区域完全一致。

|三楼发起跳转|定位到二楼|按系统返回|
|---|---|---|
|![原位置](screenshots/v4/source.png)|![引用目标](screenshots/v4/target.png)|![回到原位置](screenshots/v4/return.png)|

多页检查还包括[跨页主题](screenshots/v4/multi.png)、[选择页码](screenshots/v4/pages.png)、[跳楼](screenshots/v4/floors.png)、[已加载的楼主回复](screenshots/v4/author.png)和[就地调整字号与行距](screenshots/v4/typo.png)。第 328 楼的引用、跨主题、按作者跳转及返回分别由 [ResumeDeviceTest](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/ResumeDeviceTest.kt) 验证。

### 图片手势

|进入预览|横滑到尚未授权的图|加载失败|重试成功|
|---|---|---|---|
|![原图预览](screenshots/v4/gallery.png)|![等待加载](screenshots/v4/unloaded.png)|![图片重试](screenshots/v4/retry.png)|![第二张图](screenshots/v4/second.png)|

从首页「继续阅读」进入时，缓存核验曾导致已显示图片无法打开。让画廊与正文沿用同一批内容对象，并按出现位置区分重复地址。复测[续读进入画廊](screenshots/v4/resumed-gallery.png)和[下滑退出后的正文](screenshots/v4/gallery-return.png)。切换图片须等待选中页稳定，未授权的外图不会随相邻页提前请求。

|长图全貌|双击后按宽度放大|放大后上下平移|
|---|---|---|
|![长图适屏](screenshots/v4/tall-fit.png)|![长图放大](screenshots/v4/tall-zoom.png)|![平移后仍留在预览](screenshots/v4/tall-pan.png)|

长图实测由 100% 放到 436%。放大后竖向拖动读图，恢复到 100% 后下滑关闭。导出原图需要另行确认并选择保存位置。

## 导航与列表

|页面|v0.3|v0.4|
|---|---|---|
|首页|![旧动态](screenshots/v4/v3-home.png)|![新首页](screenshots/v4/home-resume.png)|
|版块|![旧版块](screenshots/v4/v3-boards.png)|![新版块](screenshots/v4/boards.png)|
|主题|![旧列表](screenshots/v4/v3-listing.png)|![新列表](screenshots/v4/listing.png)|

首页的续读和常用入口随内容滚走，[返回主题列表](screenshots/v4/home.png)后直接显示读到的楼层。头像使用本地首字，不增加用户资料请求。分类和[排序](screenshots/v4/sort.png)分开，切换后核对[筛选结果](screenshots/v4/filtered.png)。版块列表按最近和分组去重。一级栏目独立记位，重复选择回顶。导航动效首轮出现列表回位偏移，改为只对部分标题和图标做过渡，列表首帧直接落在目标位置。

## 消息与我的

|页面|v0.3|v0.4|
|---|---|---|
|收件箱|![旧收件](screenshots/v4/v3-inbox.png)|![新收件](screenshots/v4/inbox.png)|
|我的|![旧个人页](screenshots/v4/v3-me.png)|![新个人页](screenshots/v4/me.png)|
|登录|![旧登录](screenshots/v4/v3-login.png)|![新登录](screenshots/v4/login.png)|

|走查路径|画面与检查点|
|---|---|
|读信|[可能改变已读状态](screenshots/v4/mail-consent.png) → [虚构来信](screenshots/v4/mail-detail.png)。收件状态不明也要求先确认，列表不预取详情|
|切换栏目|[空发件箱](screenshots/v4/empty.png)、[跟踪](screenshots/v4/tracking.png)、[提及](screenshots/v4/mentions.png)、[评分](screenshots/v4/scores.png)、[写信](screenshots/v4/compose-mail.png)。独立切换，写信不触发发送|
|个人资料|[个人主页](screenshots/v4/member.png)、[个人页下半部](screenshots/v4/me-lower.png)、[站内资料与偏好](screenshots/v4/profile.png)。区分只读资料、修改项和本机设置|
|论坛|[最新共享](screenshots/v4/share.png)、[会员排行](screenshots/v4/rank.png)、[帮助](screenshots/v4/help.png)。[结构不匹配](screenshots/v4/changed.png)时可以重试，补全虚构样本后复核正常列表|

## 创作与输入法

|紧凑引用|完整编辑|本机预览|
|---|---|---|
|![快捷引用](screenshots/v4/quote.png)|![完整引用](screenshots/v4/full.png)|![主题预览](screenshots/v4/preview.png)|

快捷与完整模式共享正文和选区。预览改用独立内容树，并忽略输入框卸载时的失焦回调，修复切换时崩溃和选区跳到末尾。打开[表情](screenshots/v4/faces.png)后[插入正文](screenshots/v4/face-insert.png)，恢复[带关键词的主题草稿](screenshots/v4/edit.png)后进入[提交前核对](screenshots/v4/post-review.png)。预览和核对不发送正文。

|问题|调整后|
|---|---|
|[横屏键盘上方几乎看不到正文](screenshots/v4/first-ime-horizontal.png)|[横屏将格式工具并入顶栏](screenshots/v4/landscape-ime.png)，同一输入法下正文可见高度从约 75 增至 201 像素，能看到文字和光标|
|[完整编辑时浅色背景上的系统图标不清楚](screenshots/v4/prior-full.png)|按弹窗背景选择图标明暗，复查[浅色](screenshots/v4/full.png)和[深色](screenshots/v4/full-dark.png)|
|[草稿摘要显示原始引用标签](screenshots/v4/prior-drafts.png)|[草稿箱](screenshots/v4/drafts.png)用本机格式化摘要，打开后保留可编辑原文|
|附件选取与移除|[系统选择器返回后](screenshots/v4/file.png) → [本机预览](screenshots/v4/file-preview.png) → [移除](screenshots/v4/removed.png)。仅使用当次选择的本地 PNG，退出后清理样本文件|
|提交结果无法确认|测试宿主返回[结果尚未确认](screenshots/v4/unknown.png)，返回[待核对草稿](screenshots/v4/pending.png)。避免重复发送，手动解除前需核对站内结果|

## 其他路径

|路径|实拍|
|---|---|
|书架|[本机收藏](screenshots/v4/saved.png)、[空收藏](screenshots/v4/empty-saved.png)、[历史](screenshots/v4/history.png)、[排序](screenshots/v4/book-sort.png)、[本地筛选](screenshots/v4/book-filter.png)、[站内收藏](screenshots/v4/site-saved.png)|
|搜索|[本机范围](screenshots/v4/search.png)、[站内查询](screenshots/v4/remote-search.png)、[费用不明时确认](screenshots/v4/search-consent.png)、[点说明文字勾选](screenshots/v4/search-accepted.png)、[模拟结果](screenshots/v4/results.png)。勾选和提交分两步，撤选后再次禁用提交|
|银行|[余额与条件](screenshots/v4/bank.png)、[操作记录](screenshots/v4/ledger.png)、[贡献转账](screenshots/v4/transfer.png)、[取款](screenshots/v4/withdraw.png)|
|成长|[等级与贡献](screenshots/v4/account.png)、[进度分](screenshots/v4/progress.png)、[加载过程](screenshots/v4/loading.png)、[神秘等级与奖励](screenshots/v4/growth.png)|
|争夺与物品|[属性和操作](screenshots/v4/game.png)、[战力光环](screenshots/v4/aura.png)、[背包与熔炼提示](screenshots/v4/items.png)、[开盒确认](screenshots/v4/box-review.png)|
|商店|[品名、说明和标价](screenshots/v4/shop.png) → [购买前核对](screenshots/v4/buy.png) → [数量与风险确认](screenshots/v4/buy-review.png)，到此取消|
|偏好|[阅读设置](screenshots/v4/settings.png)、[深色设置](screenshots/v4/settings-dark.png)、[动态色设置](screenshots/v4/settings-dynamic.png)、[恢复默认](screenshots/v4/reset.png)|
|数据与失败处理|[离线重试](screenshots/v4/offline.png)、[缓存用量](screenshots/v4/cache.png)、[清理选项](screenshots/v4/clean.png)、[退出](screenshots/v4/logout.png)、[删除本机数据](screenshots/v4/delete.png)|

## 显示适配

|深色首页|深色正文|系统动态色|
|---|---|---|
|![深色首页](screenshots/v4/dark.png)|![深色阅读](screenshots/v4/read-dark.png)|![动态色](screenshots/v4/dynamic.png)|

`44d980d` 减少整屏重复绘制后，分别全新安装改动前后的虚构宿主，重新走查浅色首页、按需阅读、首图加载后、深色设置、深色图文、动态色设置与动态色正文。逐对比较 1080 × 2400 原图，七组差异都在系统状态栏内，应用区域像素相同。此次复拍用于比对，没有将相同画面重复收入上面的截图索引。见[绘制试验](PHASE_4I.md#减少整屏重复绘制)。

|字号与方向|实拍与复查|
|---|---|
|窄屏 1.3 倍|[首页](screenshots/v4/home-130.png)、[阅读](screenshots/v4/narrow-130.png)，核对标题、作者、时间、引用与操作区|
|窄屏 2 倍|[阅读](screenshots/v4/narrow-200.png)隐藏装饰头像，楼头菜单仍有引用入口。[原首页](screenshots/v4/prior-home-200.png)截断离线说明，调整后[单独显示第 1 页可离线阅读](screenshots/v4/home-200.png)。[快捷回复原题头](screenshots/v4/prior-quick-200.png)省略最后一个字，改用[短标题](screenshots/v4/reply-200.png)|
|大字号输入|[原保存提示](screenshots/v4/prior-save-200.png)换行后推低正文。改动前后输入法不同，单独比较调整后同一键盘下的[输入前](screenshots/v4/reply-ime-200.png)与[自动保存后](screenshots/v4/saved-ime-200.png)，「正文」标签上沿都在原图第 354 像素。草稿状态与字节数并排显示，提示的可见高度为 82 像素|
|图片来源|[调整前](screenshots/v4/prior-host.png)域名挤在按钮右侧断行，改为[分行显示](screenshots/v4/scroll-200.png)，保留外部来源提示|
|横屏|[正文](screenshots/v4/landscape.png)限制行宽并居中，键盘弹出后保留[格式工具和正在编辑的文字](screenshots/v4/landscape-ime.png)|

这些截图覆盖实际走过的代表性场景。各业务页没有穷举全部字号、机型和输入法组合。实机触控、屏幕阅读器朗读顺序、不同厂商的动态色与多窗口仍需进一步验证。
