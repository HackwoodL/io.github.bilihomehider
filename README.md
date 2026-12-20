# B站首页屏蔽（Bili Home Hider）

**简体中文** | [English](README_EN.md)

一个 LSPosed / Xposed 自律模块：统一支持哔哩哔哩手机版（`tv.danmaku.bili`）与平板 HD 版（`tv.danmaku.bilibilihd`），屏蔽首页被动推荐信息流，避免打开就刷个不停；主动搜索、视频播放与弹幕、动态、私信、收藏与个人主页均不受影响。

<p align="center">
  <img src="docs/screenshots/shield.png" width="240" alt="日间极简纸白遮罩" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/cooldown.png" width="240" alt="2 小时冷静期锁定" />
</p>

## 功能

- **深浅自适应屏蔽**：统一屏蔽直播、推荐、热门、动画、影视与活动页，自动跟随 B 站日间纸白 / 夜间纯黑主题（可强制全天纯黑）；默认屏蔽搜索栏热搜与 UP 主更新联想词，并静音首页预览与直播防止后台漏音，切入视频详情立即恢复出声。
- **限时放风 / 永久屏蔽**：默认单次放风 15 分钟、结束后锁定 2 小时，支持随时提前结束；亦可开启「永久屏蔽模式」彻底移除放风入口。
- **可选约束**：支持每日总配额、夜间/专注宵禁，以及底栏精简（隐藏会员购 / `+` 发布 / 关注动态，均默认关闭，永远保留首页与我的）。
- **原生体验与轻量日志**：Material 3 界面、中英双语切换，基于 LSPosed `XSharedPreferences` 免重启直读同步（无需自启动权限），内置可配置日志策略（关闭 / 仅错误 / 完整诊断及条数上限），并适配平板/横屏宽屏弹窗。

## 使用

1. 前往 [Releases](../../releases) 下载安装 APK。
2. 在 LSPosed 启用模块，作用域勾选 **哔哩哔哩** 或 **哔哩哔哩 HD**（平板端）。
3. 彻底退出并重启哔哩哔哩即可生效。

## 编译

需要 JDK 17+ 与 Android SDK（API 35）：

```bash
./gradlew testDebugUnitTest assembleDebug
```

## 说明与协议

- 支持 Android 8.1 至 17、LSPosed v1.9 至 v2.x；已在哔哩哔哩 `9.21.0` 与哔哩哔哩 HD `2.5.1`（`tv.danmaku.bilibilihd`）实机验证通过。
- 第三方个人开源工具，与哔哩哔哩官方无任何关联；零联网、零数据收集，仅供个人数字健康使用。
- 开源协议：[GPL-3.0](LICENSE)
