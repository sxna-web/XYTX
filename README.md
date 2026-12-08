# XYTX Agent（安卓客服端）

给两个独立客服使用的安卓 WebView 壳，主要解决：

- 后台前台服务保活
- 状态栏新消息通知
- 通知图标、声音、震动
- 点通知进入客服页
- 单顶栏：自动回复、刷新、提醒设置收在右上角菜单
- 首次启动保活引导
- 通知数字角标（支持该功能的启动器）
- 一个 APK，两个客服登录各自的站点
- 主页面是客服聊天窗口，菜单可直接打开商品后台和前台商品页

## 站点

- 第一套：`https://navshop.xingchi.work/support`
- 第二套：`https://navshop2.xingchi.work/support`

App 菜单里可以切换站点，也可以填自定义客服地址。

> 聊天后端已经上线：`/support`、`/chat`、`/api/support/notifications` 均可用。

## 构建

GitHub Actions 会在 push 到 `main` 时自动构建：

- Actions → Build Agent APK
- 下载 `XYTX-agent-debug` artifact
- 打 tag（例如 `v1.0.0`）会自动创建 Release 并附 APK

本地构建需要 JDK 17 + Android SDK 34 + Gradle 8.9：

```bash
gradle assembleDebug
```

## 安装

APK 不上架应用商店。安卓手机允许“未知来源”后直接安装。

第一次打开：

1. 允许通知、麦克风、相机
2. 选择第一套/第二套站点
3. 用该站点的管理员账号登录
4. App 会启动前台服务，显示常驻通知
5. 新消息会出现在状态栏，点击进入对应会话

## 保活说明

- 前台服务 + 常驻通知
- 每 8 秒轮询一次通知接口
- 建议在系统设置里给 App 开“自启动/后台运行/电池不优化”

Android 无法保证永不被杀；国产 ROM 需要手动加白名单。

## 通知接口约定

App 轮询：

```http
GET /api/support/notifications
Cookie: 管理员登录 Cookie
```

期望返回：

```json
{
  "unread": 3,
  "preview": "访客：这个还有货吗？",
  "conversation": "conv_xxx"
}
```

聊天后端完成后，这个接口由 Cloudflare Worker 提供。
