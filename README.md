# 梦幻螺旋路线搜索器 Android 版（内置无线调试配对）

独立于 Windows WPF 版的 Android 移植工程（Android 11+ / API 30+），通过内置 `libadb-android`（mDNS + SPAKE2 + TLSv1.3）在 App 内直接获取本地 ADB Shell 权限读取 `/sdcard/Android/data/*/files/_bcdb0_/`，无需 Root、无需电脑、无需安装 Shizuku。

## 核心交互流程
1. 打开 App 点击 **「一键配对引导」**（首次会申请悬浮窗与通知权限）。
2. App 自动弹出悬浮引导窗并跳转至系统 **「开发者选项」**，同时在后台监听 `_adb-tls-pairing._tcp` 与 `_adb-tls-connect._tcp` mDNS 广播。
3. 开启 **「无线调试」→「使用配对码配对」** 后，悬浮窗与通知栏都会自动出现 6 位配对码输入框；填入即完成配对并自动连接本地 ADB。
4. 证书持久化在 App 私有目录中，后续只需开启无线调试后点 **「自动连接」** 即可秒连。

## 零本地安卓环境打包 APK（推荐）
1. 先把 PC 版的 `data/*.json` 复制到 `app/src/main/assets/data/`。
2. 将本目录推送到任意 GitHub 仓库（公开或私有均可），仓库内的 `.github/workflows/build-apk.yml` 会自动在云端安装 JDK 17 + Android SDK + Gradle 并构建 `DreamSpiralAndroid-debug.apk`，构建完成后在 Actions 页面直接下载安装到手机即可。
