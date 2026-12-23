# 社区客户端界面与设备操作

以下画面来自专用的 API 36 x86_64 模拟器，默认分辨率 1080 × 2400，密度 420 dpi。使用 [ResumeFixtureActivity](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/ResumeFixtureActivity.kt) 与[虚构响应](../shared/src/androidDeviceTest/kotlin/app/kf/presentation/CommunityFixtures.kt)。账号、正文、账本和交易都是示例。所有页面由共享 Compose 界面绘制，图片和站点响应均来自进程内。测试宿主不打进应用 APK。截图可点击查看原图。

## 入口、版块与资料

|我的|深色模式|版内筛选|作者主页|
|---|---|---|---|
|![我的](screenshots/community-account.png)|![深色](screenshots/community-dark.png)|![摄影分类](screenshots/community-listing.png)|![示例资料](screenshots/community-profile.png)|

## 搜索

|本机搜索|论坛表单|首次查询确认|
|---|---|---|
|![范围](screenshots/community-search.png)|![论坛检索](screenshots/community-remote.png)|![费用提示](screenshots/community-charge.png)|

|第一页|续页确认|合并结果|
|---|---|---|
|![三项结果](screenshots/community-results.png)|![第二页风险](screenshots/community-page-charge.png)|![四项结果](screenshots/community-combined.png)|

样本第一页 3 项，第二页 2 项，其中 1 项重复。合并后共 4 项，返回后从「上次论坛结果」重新打开仍有 4 项。真实查询请求、分页格式和费用均未验证。

## 消息、草稿和编辑器

|收件箱|打开未读前确认|写私信|草稿箱和待核对记录|
|---|---|---|---|
|![收件箱](screenshots/community-inbox.png)|![已读风险](screenshots/community-unread.png)|![私信副本选择](screenshots/community-mail.png)|![草稿和锁](screenshots/community-locked.png)|

|恢复草稿|站内表情|本机预览|窄屏深色|
|---|---|---|---|
|![编辑](screenshots/community-editor.png)|![虚构表情](screenshots/community-faces.png)|![预览](screenshots/community-preview.png)|![窄屏](screenshots/community-narrow.png)|

## 图片与附件

|原图预览|保存前确认|系统取消|保存成功|
|---|---|---|---|
|![图片](screenshots/community-gallery.png)|![来源与容量](screenshots/community-export.png)|![取消保存](screenshots/community-export-cancel.png)|![保存完成](screenshots/community-export-done.png)|

|选入附件|提交前警告|进程重建后|
|---|---|---|
|![本机附件](screenshots/community-upload.png)|![元数据提示](screenshots/community-upload-warning.png)|![重选提示](screenshots/community-reselect.png)|

实际调起 Android 系统文档选择器，先取消，再将虚构 PNG 保存到下载目录。回读文件并完整解码，得到 1200 × 800、30923 字节。通过系统选择器将同一文件选为附件，在提交确认框取消。强停后重开，原草稿恢复，附件需要重选，提交保持禁用。已按文件摘要核实并清理本次临时图片，没有上传或打开真实资源。

## 资产和站内活动

|银行|转账确认|结果待核对|
|---|---|---|
|![银行](screenshots/community-bank.png)|![转账风险](screenshots/community-confirm.png)|![不明结果](screenshots/community-unknown.png)|

|神秘等级与奖励|争夺属性|背包|
|---|---|---|
|![等级](screenshots/community-growth.png)|![配点与单次战斗](screenshots/community-game.png)|![装备与开盒](screenshots/community-bag.png)|

转账使用虚构的未确认响应。重启后能从草稿箱回到同一锁定记录。背包里的一次性操作需另行确认。以上画面不代表已发生交易、领取奖励或变更站内状态。
