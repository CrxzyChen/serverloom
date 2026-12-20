# 巡燕 Android · CMR 接入与 P4 验收

**2026-12-20，P4 本地验收通过。** 本次从 Android Beta.11（115，`2a235e0`）切换到 Beta.12 候选版（116）。Android 最低 API 29、目标 API 37，应用 ID 仍为 `dev.serverloom.android`。仅在独立模拟器上使用合成数据。尚未发布，也未进入三个产品共同签收的 G2。

[升级与操作图解](android-beta.12.md) · [构建和回归命令](../android/README.md) · [固定的 SDK 与分架构摘要](../android/cmr.lock.json)

## 接入后的职责

| 位置 | 负责的工作 |
| --- | --- |
| [AssistantRuntime](../android/app/src/main/java/dev/serverloom/android/AssistantRuntime.kt) | 由应用持有唯一的 CMR 实例。串行管理开启、账号切换与关闭。浏览器授权、模型目录、会话、目标、续问、停止及审批票据均使用 SDK。以目标快照为准，订阅通知用于触发重读。 |
| [Assistant](../android/app/src/main/java/dev/serverloom/android/Assistant.kt) | 把对话、主机详情、巡检预览、告警复盘送到同一入口。处理前台可见性、草稿、用户选择和审计展示。离开诊断、锁屏、连接修订变化时撤销未用授权。 |
| [OperationsWorkspace](../android/app/src/main/java/dev/serverloom/android/OperationsWorkspace.kt) | 按账号、主机标识集合、修订号、顺序和本次授权绑定工作空间。给模型的目标为 `S1` 至 `S8`。通过 Go SSH/SFTP 核心履行已审批的操作。每次操作前重新核对当前绑定。 |
| [OperationJournal](../android/app/src/main/java/dev/serverloom/android/OperationJournal.kt) | 加密记录目标号、操作号、对象绑定、摘要、执行和回传决定。发送 SSH 命令前先落盘待核实状态。保留全部未决记录和最近 200 条其他记录。操作账不保存完整命令、输出、凭据或审批票据。 |
| [AssistantBook](../android/app/src/main/java/dev/serverloom/android/AssistantBook.kt) | 保留原有业务台账的用户可见文字和审计。打开历史时创建新对话，只在用户再次发送时附上有长度限制的历史文本。此前的模型选择失效时须手动重选。 |

仅对话不注册主机工具。只读巡检开放 `read_status`、`read_history`。逐次审批增加 `list_directory`、`preview_file`、`run_command`。规划模式会收回文件与命令工具。操作与回传各需一次决定，前者不授权后者。定时巡检继续按用户的独立配置运行，助手没有创建、修改或触发计划的工具。

生产依赖锁定 G1 冻结件 CMR `0.1.0-p3`（`c5202ef`）。AAR 的 SHA-256 为 `e54f81d5a11a74d83890ad43de4aa9276fe0807de17fff81320b412934751b7b`。构建只需要经过校验的发布件。已删除旧内核构建脚本、模型目录生成器、进程和原始协议处理、旧网页登录及凭据读写路径。没有双引擎开关、旧任务续跑或 Chat Completions 翻译层。SDK 或目录不可用时保留手动运维功能。[源码边界检查](../scripts/check-android-cmr.mjs)已接入 CI。

## 升级证据

| 路径 | 实际验证 |
| --- | --- |
| 原签名通用 APK | Android 10 / API 29 / x86_64 / 4 KiB 和 Android 17 / API 37 / x86_64 / 16 KiB 各自安装 115，导入本地生成的加密连接包，保存测试登录、巡检审计、收藏和加密文件草稿。用 `adb install -r` 覆盖到 116。两台应用 UID 和首次安装时间均未变。 |
| 签名版数据和功能 | 两台均能打开原连接，重新取得磁盘读数，读回收藏、巡检审计和文件草稿，使用 SSH 终端、中文复制粘贴及 SFTP 列表，查看 Docker 与 systemd 服务。旧助手登录没有生效。新版勾选记住后强停重启可恢复，退出后再启动保持未登录。 |
| 独立调试包跨版本对话 | 两台各运行 Beta.11 原有巡检用例，通过旧版界面和回环模型实际生成两段加密对话，共三轮。使用相同调试身份覆盖到 116。[验证程序](../android/app/src/androidTest/java/dev/serverloom/android/AssistantUpgradeTest.kt)直接读取原数据，核对 8 台主机、普通问答、巡检读数与审计绑定。点击打开旧巡检对话，在模型不匹配时手动选择新模型后追问。请求中没有主机工具、标识或另一段对话。再次读盘确认两段原文和审计仍完整。 |

旧模型凭据、授权和未完成的旧任务不导入。旧加密登录文件可能仍在原应用私有存储中。新版退出账号只处理 CMR 登录。本轮没有清空用户数据或验证旧文件擦除。签名版使用真实系统升级和测试身份，模型对话写入与跨版本追问使用另一个测试包名，两条证据分开记录。

**升级注意**　已在 Beta.11 复现内置检查器按旧原生库名误报「此安装包不适合本机」。请先核对包名、SHA-256、证书和架构，再从系统文件管理器打开安装包。若 Android 系统拒绝安装，请保留原应用并停止。卸载会清除本机数据。构建 116 的检查器使用锁文件中的运行库清单。API 29 回归覆盖有效、缺失与错误摘要、旧版本、同版本、错误架构和其他包名。

## 工作空间与中断回归

两台模拟器均运行真实 CMR 原生库。模型输入输出来自隔离的 Responses 流式样本，外网关闭。SSH 使用本机回环服务、真实握手和合成文件系统。以下结果验证宿主行为与数据边界，不评估在线模型的诊断准确性。

| 场景 | 观察结果 |
| --- | --- |
| S1 选主机 | 单元测试覆盖 `80.` 等地址表达。设备上 `80.` 无匹配，`127.` 多匹配，需点选后才能预览。核对磁盘 94% 与历史趋势。请求不包含完整清单、指纹、密钥或未选主机。从主机详情进入只读模式时没有自动发送。 |
| S2 审批 | 核准一次 `uptime` 后单独批准回传。拒绝后续命令，拒绝分享目录结果，编辑文件预览后仅存入本机草稿。验证模型请求没有收到拒绝分享的内容。离开助手、修改连接、切后台及模拟器实际熄屏均使未用审批失效。 |
| S3 失联 | 测试服务接到命令后在回执前断开 SSH，服务端执行计数只增加 1。锁定后重连、重复提议、强停后更换账号均不会重发。同一身份可用只读授权核对原回执，其他身份只记录本机核验。核对不会恢复旧任务。另测模型断流后手动继续，计数没有再次增加。 |
| 告警与后台巡检 | API 37 在满足网络约束后运行实际 WorkManager 任务，核对连接修订失效及告警范围。随后断网，在新进程从「待复查」打开复盘草稿。仅纳入本机统计的关键词行数，发送前无推理请求，发送后无日志原文、主机名、地址、处置备注或主机工具。 |
| 登录与退出 | 两台均验证浏览器意图单次发起、取消与锁定、仅本次登录、主动记住后的跨进程恢复及退出。截获浏览器意图，API Key 使用离线无效测试值。没有提交真实账号、访问个人服务器或使用计费模型。 |

测试入口包括 [助手流程](../android/app/src/androidTest/java/dev/serverloom/android/AssistantWorkflowTest.kt)、[身份流程](../android/app/src/androidTest/java/dev/serverloom/android/CmrIdentityTest.kt)、[告警流程](../android/app/src/androidTest/java/dev/serverloom/android/PatrolWorkflowTest.kt)和[签名版回归](../android/app/src/androidTest/java/dev/serverloom/android/InstalledReleaseTest.kt)。每台执行 9 个助手用例，另跑失联写入与进程重建两阶段。JVM 77 项无失败、无跳过。Go 移动核心竞态测试、`go vet`、7 项连接包迁移测试、隐私与架构检查通过。篡改 AAR 被构建校验拒绝。Release lint 无错误，唯一警告是 Gradle 有新版，保留 9.4.1。

## 本地交付与待验收项

两个安装包均验证 v1、v2、v3 使用同一原签名证书，校验各 ABI 的运行库摘要、ELF 16 KiB 兼容性及 ZIP 对齐。生产源码与签名构建目录核对 83 个文件。签名证书 SHA-256 为 `196dfedc447d2b6c3749683e9b3ff096242f1cfb0bcf7f5eaa21ebabe9c5f0ac`。

| 构件 | 字节 | SHA-256 |
| --- | ---: | --- |
| `NodeTern-Android-0.1.0-beta.12-arm64.apk` | 131095445 | `a7a556292b95866ae5114856026749c932eeab1ecce1e1f79406799b262f09c4` |
| `NodeTern-Android-0.1.0-beta.12.apk` | 267021556 | `a533151dbb0bb6fd6b9a5c86128350bd9b9014d0b32b8f64209dc848320e2375` |
| `NodeTern-Android-0.1.0-beta.12-kit.zip` | 267678955 | `b8c52322afc52e4f0a82f6f8092d3c98de4a4b1f5712b2bfc57e5b902b8a92ae` |

**留待产品端到端验收**　ARM64 实机覆盖升级、真实 ChatGPT 浏览器回调与重启刷新、真实 Responses 推理和工具往返仍需用巡燕候选包验证。P3 独立宿主的在线结果不计入这些项目。本轮未触及 Windows、问雀、Novel Studio 或冻结的 CMR 源码。

### 给 CMR 的接入反馈

1. SDK 当前以 `answer(goal, ticket, allow)` 确认本次预览。巡燕在用户编辑时拒绝原结果，生成本机草稿供另行发送。若多个宿主都需要就地修改，建议为修改后的新内容提供可独立核对的披露票据。
2. `inspectReceipts` 应区分已结算、账号或授权不匹配、目标不可用等结果。巡燕在无法确认同步时保留本机事实，不声称已同步，不重放命令。
3. 接口提供模型目录和目标 token 数。账号剩余额度和推理强度没有对应的稳定接口。巡燕保留官方用量入口，未实现自行查询内部协议或伪造可用选项。
4. 原生库清单改变可能影响宿主升级检查器。建议后续 SDK 发布件提供带版本的 ABI 清单，并让宿主在发布前用上一版安装器实测。旧版巡燕无须为此携带第二套引擎。
