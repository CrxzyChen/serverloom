# 巡燕 Android Beta.13

版本 `0.1.0-beta.13`，构建 117，最低 Android 10。助手接入 CMR 0.3.3 和 Codex Core 0.180.0。Windows 保持 [Beta.12](beta.12.md)。

## 安装与升级

从 [GitHub 预发布页](https://github.com/CrxzyChen/serverloom/releases/tag/v0.1.0-beta.13) 获取原签名 APK。大多数新手机使用 [ARM64 版](https://github.com/CrxzyChen/serverloom/releases/download/v0.1.0-beta.13/NodeTern-Android-0.1.0-beta.13-arm64.apk)。x86-64 设备或不确定架构时，使用[通用版](https://github.com/CrxzyChen/serverloom/releases/download/v0.1.0-beta.13/NodeTern-Android-0.1.0-beta.13.apk)。安装前可核对 [SHA-256 清单](https://github.com/CrxzyChen/serverloom/releases/download/v0.1.0-beta.13/SHA256SUMS-Android.txt)。

使用同包名、同签名覆盖安装。遇到签名冲突请停止，不要卸载或清除数据。调试版与发行版的主机、凭据、对话和操作记录各自独立。首次从 Beta.11 或更早版本升级时，助手可能需要重新登录。SSH、SFTP 和常规监控均可独立使用。

## 如何使用新助手

1. **选择模型和推理设置**。打开助手中的模型选项。可选项取决于当前账号、模型目录和服务能力。开启 Persistent 可持续推进当前目标，关闭后恢复上一个普通档位。Fast 请求优先服务，可能增加消耗。自建 Responses 服务只返回模型 ID 时，保留模型默认设置和标准速度。
2. **先看计划**。选择规划模式，只开放获准的监控读取。模型给出完整原生计划后，点「核对计划并执行」。执行在同一对话新建目标，重新核对主机、权限和预算。旧计划文字、旧回执和历史对话不能授权新动作。
3. **连续查状态与趋势**。选择一台已解锁主机，可分别委托一次当前状态和一次历史趋势查询。趋势限定一个指标和 1、6 或 24 小时的时间窗。在「确认本轮巡检」核对主机、模型、问题和范围。允许回传统计摘要时，模型才能收到对应的过滤结果。
4. **核对操作记录**。委托只在前台有效，最多 120 秒。熄屏、切出应用、停止或主机资料变化后需要重新确认。SSH 命令仍须逐条查看原文并批准，是否回传结果另行决定。文件操作需单独授权。若命令结果未知，先核对主机和本机回执，避免重复执行。

## 迁移与历史功能

从 Windows Beta.12 可[扫码迁移主机](android-beta.12.md)，也可继续导入加密连接包。SSH 私钥、主机信任和登录故障排查见 [Beta.11 指南](android-beta.11.md)。助手的权限和验证范围见 [CMR 接入说明](android-cmr-03.md)。
