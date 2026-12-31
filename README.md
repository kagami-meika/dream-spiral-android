# 梦幻螺旋路线搜索器 Android 版（内置无线调试配对）

独立于 Windows WPF 版的 Android 移植工程（Android 11+ / API 30+），通过内置 `libadb-android`（mDNS + SPAKE2 + TLSv1.3）在 App 内直接获取本地 ADB Shell 权限读取 `/sdcard/Android/data/*/files/_bcdb0_/`，无需 Root、无需电脑、无需安装 Shizuku。

## 核心交互流程
1. 打开 App 点击 **「一键配对引导」**（首次会申请悬浮窗与通知权限）。
2. App 自动弹出悬浮引导窗并跳转至系统 **「开发者选项」**，同时在后台监听 `_adb-tls-pairing._tcp` 与 `_adb-tls-connect._tcp` mDNS 广播。
3. 开启 **「无线调试」→「使用配对码配对」** 后，悬浮窗与通知栏都会自动出现 6 位配对码输入框；填入即完成配对并自动连接本地 ADB。
4. 证书持久化在 App 私有目录中，后续只需开启无线调试后点 **「自动连接」** 即可秒连。

## 零本地安卓环境打包 APK
1. 先把 PC 版的 `data/*.json` 复制到 `app/src/main/assets/data/`。
2. 将本目录推送到任意 GitHub 仓库，`.github/workflows/build-apk.yml` 会自动在云端构建 `DreamSpiralAndroid-debug.apk`，在 Actions 页面下载安装即可。

## 开源协议与免责声明
- 本项目源代码基于 **GNU General Public License v3.0 (GPL-3.0)** 开源，详见 [LICENSE](LICENSE)。
- 本工具为非官方同人辅助工具，仅做本地存档只读解析与离线演算，不修改任何游戏内存或文件。`assets/data/` 目录下的游戏词条与地图数据版权归原著作权方所有。
