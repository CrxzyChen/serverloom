# 巡燕 Beta.12 · Windows 与 Android

Windows x64 `0.11.0-beta.12` 和 Android `0.1.0-beta.12`（构建 116）共用[同一发布页](https://github.com/CrxzyChen/serverloom/releases/tag/v0.11.0-beta.12)。两个客户端都能按自己的版本号检查更新。

## 从电脑扫码添加服务器

1. 让手机和电脑接入同一可信的私网 IPv4 子网。电脑点 **迁移到我的设备 → 扫码迁移到手机**，选择 1–100 台主机。
2. 勾选 **包含私钥** 才会传输私钥文件。私钥和备注默认关闭。Windows SSH Agent 的密钥无法导出。受口令保护的私钥仍需原口令。
3. 在手机的主机列表点 **＋ → 扫一扫**。二维码两分钟有效，限一台手机。两端数字一致时才在电脑上确认发送。手机核对主机指纹、勾选需要的连接后确认导入。
4. 已有主机缺少私钥时，打开主机详情，点 **从连接包补充私钥 → 扫码补充私钥**。已有连接默认跳过，指纹冲突的条目无法导入。

二维码仅包含临时配对信息。电脑通过加密通道发送加密连接包，无需云端中转。网络隔离或无法使用相机时，继续使用 `.servers` 文件和单独传递的口令。[完整操作与故障处理](lan-migration.md)

## 其他变化

- Windows 和 Android 更新了图标和界面。Windows 设置页保留了关于与更新等入口。
- Android 助手接入 Codex Mobile Runtime 0.3.2，使用 Codex Core 0.180.0。可在 **账号和用量** 手动查询 ChatGPT 套餐余量和重置时间。切换模型后可继续当前对话。远程命令执行与结果回传分别审批。
- Windows 继续使用随包提供的 Codex 0.177.4。手机端模型登录和主机授权独立管理，扫码不会复制账号、命令记录或巡检计划。

## 安装和升级

| 平台 | 下载 | 注意事项 |
| --- | --- | --- |
| Windows x64 | [安装版](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/NodeTern-Setup-0.11.0-beta.12-x64.exe) · [便携 ZIP](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/NodeTern-0.11.0-beta.12-x64.zip) | 安装版支持应用内更新。便携版须完整解压。Windows 公测包没有 Authenticode 签名，请核对 [SHA-256](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/SHA256SUMS.txt)。 |
| Android 10 及以上 | [ARM64 手机](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/NodeTern-Android-0.1.0-beta.12-arm64.apk) · [通用包](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/NodeTern-Android-0.1.0-beta.12.apk) | 通用包包含 ARM64 和 x86_64。请核对 [SHA-256](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/SHA256SUMS-Android.txt)。 |

**从 Android Beta.11 升级**　原签名安装包可以覆盖安装。请保留原应用。旧版内置 APK 检查器依赖旧引擎的库名，可能误报「此安装包不适合本机」。核对下载来源、文件摘要、设备架构和签名后，使用系统文件管理器打开 APK。系统提示签名冲突时请停止安装。

首次从旧助手迁移到 CMR，使用助手时需重新登录。SSH、文件管理和巡检可以独立使用。[Android 升级和使用指南](android-beta.12.md)
