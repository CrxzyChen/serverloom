# NodeTern 巡燕 · Android 工程

桌面启动名称由系统语言决定。中文显示「巡燕」，其他语言显示「NodeTern」。Beta.16 构建 120 沿用 `dev.serverloom.android` 及原签名库。修改图标请在仓库根目录执行 `npm run brand:render`，参见[图标规范](../docs/brand.md)。

[Android Beta.16 指南](../docs/android-beta.16.md)介绍原生分支、当轮调参和单机只读持续目标。[Android Beta.15 指南](../docs/android-beta.15.md)说明直接提问、本机预览、地址披露和手动发送。[Android Beta.14 指南](../docs/android-beta.14.md)介绍原生对话、逐轮引用和单台主机的持续巡检。[Android Beta.13 指南](../docs/android-beta.13.md)介绍推理档位、规划、本轮巡检范围和审批记录。[Android Beta.12 预发布版指南](../docs/android-beta.12.md)说明升级后重新授权、记住登录、按 IP 前缀选主机、分别审批操作与回传，以及核实失联命令的步骤。[P4 接入与验收说明](../docs/android-cmr-p4.md)记录首次切换。[P6 联合验收](../docs/android-cmr-p6.md)记录当时的签名和升级范围。上一代见 [CMR 0.3 接入与验证](../docs/android-cmr-03.md)。

[Beta.11 使用指南](../docs/android-beta.11.md)仍可用于左滑管理主机及补充 SSH 私钥。导入的主机公钥只有与已固定指纹匹配时才能影响协商顺序。主机认证仍要求实际指纹命中已固定列表。

[Android Beta.10 预发布版指南](../docs/android-beta.10.md)介绍浏览器登录、监控中断、后台诊断、维护静默、批量管理、按主机关注、后台服务监控、异常与恢复通知、变化记录、Docker 与 systemd 服务状态、运维总览、处理备注、只读复查、版本检查、安装包核对、手机直连、AI 诊断、定时巡检、文件编辑和桌面告警配对。[路线图](../docs/roadmap.md)列出与 Windows 版的能力对照，[初版方案](../docs/android.md)保留立项记录。

[局域网扫码迁移](../docs/lan-migration.md)支持从桌面一次导入多台服务器或仅给已有连接补充私钥。可从主机列表 **＋ → 扫一扫** 进入。选择 `.servers` 文件导入仍然可用，无需相机权限。

## Android 助手与原生轮次

Android 0.1.0-beta.16（120）使用 CMR 0.5.0 正式版和 Codex Core 0.180.0。运行库摘要、ABI、内核文件和对应的提交由[依赖锁](cmr.lock.json)固定。Windows 保持 [Beta.12](../docs/beta.12.md)。

- **提问和资料**　「仅对话」按原文发送问题。正文里出现地址也不会连主机。手动打开「选主机巡检」才会用草稿中的单个 IPv4 地址或前缀筛选。核对预览后，原问题留在编辑框，读数作为单独的资料带入新对话。发送前可撤下资料。主机、账号或接收模型改变时重新核对。日志和读数没有授权效力。
- **原生分支**　指定一条历史回复，可从该轮继续提问，或选择压缩该分支后再提问。压缩可能额外消耗额度。原生线程含已同意回传的结果。后来的同级回复不会加入指定的历史分支。当前列表中的资料不会自动变成执行计划的输入。旧版记录缺少可验证的运行依据时仍可在本地查看，用户可明确选取文字重新核对后发送。
- **持续巡检**　仅一台主机的只读范围可开启。可独立新建或从指定回复另开分支，确认范围后由内核决定是否跨轮推进。选择逐次询问也能运行持续目标。可在支持时钟时单独允许等待，等待计入前台时长。Persistent、Fast 和目标模式均不授予后台、命令或文件权限。
- **进行中**　回答模型提问、追加要求、调整当轮推理和批准操作各用独立入口。补充草稿绑定开始输入时的轮次和推理设置。按住「追加」时换轮、修改当轮设置或发送失败，未送达的内容保留在编辑框。轮次或设置变化后须先点「改到本轮」，再点「追加」。调参不改变下轮默认值。本轮委托下不开放调参。原生轮次、用量、压缩和主机操作回执分别显示，读数以实际回执为准。
- **资料保留**　巡燕的加密对话、操作记录和 CMR 运行记录单独管理。应用私有目录中的原生线程可能包含已发送文字和工具结果。移除本机对话不会移除运行记录。在「运行记录」中核对目标、共享线程和依赖后才能永久移除指定记录。未决回执和存在外部依赖的分组受保护。移除后保留主机、操作记录和对话文字，无法从已移除的线程继续。
- **核验结果**　按主机区分采样、缺测、过期、命令退出码、拒绝及是否回传。请求了多台主机但只取得部分读数时显示缺口。操作回执不证明诊断结论正确，命令返回非零需单独核对。

- **推理与速度**　打开助手的模型选项。提供能力目录时，可选普通推理强度、Persistent 和 Fast。关闭 Persistent 会回到上次普通档位。Fast 请求优先处理，可能更快消耗额度。两者都不会扩大服务器权限。自建连接只提供模型名称时，使用模型默认与标准速度。
- **本轮连续巡检**　默认每个选中的项目可读一次。当前状态包括 CPU、内存、磁盘和网络，历史趋势限定一个指标和 1、6 或 24 小时窗口。读取与回传次数分开核对。未选择回传时不会代为批准披露。预批总读取次数不得超过工具预算，每项回传次数不得超过读取次数。超额需单独确认。前台委托默认 120 秒，最长 600 秒。离开前台、到期、停止或主机资料变化后不能沿用该委托。
- **工作区预算**　默认 24 次工具调用、10 分钟、180,000 tokens，工具超时 30 秒、单次审批 120 秒。新建会话时可选其他档位，工具调用最多 1,024 次。连接仍有自己的超时。增加次数不会授予命令执行或结果回传权限。
- **规划和执行**　规划阶段只读监控信息，不访问文件或执行命令。拿到完整原生计划后可点「核对计划并执行」。执行沿用本对话的原主机和权限上限，重新发起目标。原来只读的任务仍然只读。逐次审批范围内的命令需查看原文后单独确认，命令结果是否回传也需另行决定。文件操作需另开授权对话。
- **审计与恢复**　操作记录分别显示调用批准来源、执行状态与实际回传。拒绝回传不会撤销已经执行的操作。断连后有待核实命令时，应先核对回执，应用不会自动重发。恢复历史不会复用之前的本轮委托，旧版计划文字也无法直接触发执行。

### 已发布 Beta.15 的验证记录

- 在隔离模拟器上，助手工作流 21 项、用量面板 3 项、断线前和冷启动后两阶段分别通过。回执不明时不自动重发。若合成巡检报告采样超前，先比较测试机与合成主机的时钟，保持生产校验阈值不变。
- ARM64 独立副本使用 ChatGPT 浏览器授权和回环模拟主机。当前状态、6 小时磁盘趋势各读一次，分别核对回传。原生分支和 Fast 规划通过。拒绝命令后，服务端执行计数增量为 0。本次真实模型未提供 Persistent，未连接实际服务器。测试后已移除独立副本与回环转发。
- 本次使用正式 CMR 0.4.0。验证了普通提问中的地址按原文发送，未触发本机工具调用。手动开启巡检时，空草稿不引用上一条消息。详见 [Beta.15 验证说明](../docs/android-beta.15.md#验证范围)。

## 项目布局

| 目录或脚本 | 用途 |
| --- | --- |
| `android/app` | Kotlin、Compose、Android Keystore、通知、系统文档选择器和离线终端 |
| `android/cmr.lock.json`、`scripts/check-android-cmr.mjs` | 固定 CMR 发布 AAR 和两种 ABI 的运行库摘要，检查唯一智能体入口及生产源码边界 |
| `mobilecore` | 独立 Go 模块。SSH、SFTP、采集器查询、加密包与通知协议，经 gomobile 绑定到 Android |
| `mobilecore/cmd/relay` | 可选的 Windows x64 桌面告警转发器，独立于 Electron 更新包 |
| `mobilecore/internal/testhost` | 仅在回环地址监听的合成数据源。真实 SSH 握手，模拟终端只回显，文件系统使用内存样本 |
| `scripts/build-android.ps1` | 独立构建、测试和生成开发产物 |
| `scripts/sign-android.ps1`、`scripts/check-android.ps1` 和 `scripts/package-android.ps1` | 签名、成品校验、生成带使用说明与校验清单的 ZIP |

连接、离线快照、通知、手机计划和助手记录按用途隔离，使用 Keystore、AES-GCM 和 AtomicFile 保存在应用的 noBackup 目录。后台收件箱只读取消息配对。额外启用手机巡检时，Worker 读取已授权的连接并校验版本和指纹。只接受无需交互解锁的身份，连接变化时暂停。SSH 私钥签名时有短暂的进程内明文。

`LoomApp` 持有一个按需创建的 `AssistantRuntime`。模型账号、浏览器回调、推理、会话和审批票据由 CMR 统一管理。主机详情、告警、巡检和助手使用同一入口。巡燕提供有界的工作空间、授权界面、SSH/SFTP 工具和加密的业务记录。模型只能看到本次选择的主机代号。操作前和回传前分别审批。手机后台计划不接收模型下发的任务。

从旧助手迁移时需重新登录，默认仅本次使用。用户可在登录前勾选「在此设备记住登录」。CMR 处理 ChatGPT 系统浏览器授权、API Key、刷新和安全存储。自建 Responses 需先核对接收方，允许单独保存地址和选定的模型。自建密钥仅供当前进程使用，旧版模型凭据不导入。历史对话的原生续接和显式文字引用遵循上面的范围核对规则。

离开助手或切入后台立即停止进行中的目标并撤销未使用的授权。锁屏或进入后台 1 分钟后关闭普通会话。浏览器授权等待可跨短时页面切换，硬锁屏仍会取消。SSH 命令可能已发出却没有完整回执，应用会阻止对同一主机继续发命令，直到用户核实。核实入口只更新回执，不会再调用 SSH。

终端仅允许加载包内的 HTML、JS 和 CSS。构建时从锁定的 npm 依赖生成兼容 Android 10 的 xterm 资产。WebView 通过指定来源的 WebMessagePort 传递输入、选区、尺寸和写入确认。页面完成握手后才建立 SSH，重建页面只回放输出缓冲区。文件管理器不请求全盘访问权限。

编辑器默认不持久化内容。用户为本次编辑勾选加密草稿后，使用单独的 `file-drafts` 密钥和原子台账，最多 32 份、正文总量 2 MiB。恢复时检查连接标识、连接版本、路径、远端版本和原文 SHA-256。冲突只可载入为新文件。存储层串行处理写入和移除，避免延迟保存的草稿在移除后重新出现。

构建 104 将写入核对、下载进度和回收记录保存在单独加密的 `file-receipts` 台账中。记录只绑定原连接版本。下载记录保存文档标识的摘要，不保留授权 URI，续传须重新选择文档。确认批量清单后，由应用内私有的 `dataSync` 前台服务顺序执行。后台传输仅适用于免交互的连接，进程重启不会自动恢复清单。调试版的 `TestTreeProvider` 只访问隔离测试目录，发布包不包含此组件。

手机巡检和桌面转发各自保存事件，使用独立的短期提醒记录合并相同的跨来源通知。历史记录缺少来源时不会被当作成功的后台检查。通知点击定位原批次。用户正在编辑、导入、使用助手或传输文件时，应用会提示稍后查看，保留当前操作。

## 运维总览与告警处理

`FleetStatus.kt` 按当前连接版本合并最近检查和各计划的未恢复事件。收藏绑定同一版本。状态计数按主机去重，规则与阈值仍归属各自的计划。`IncidentHandling.kt` 按计划、目标、规则、来源及触发标识关联事件。旧数据沿用原来源和触发时间。处理记录保存在设备的加密巡检台账中。后台计划负责确认恢复，手动复查只取一次采集器状态，不改变计划计数。

`ServiceMonitoring.kt` 以独立的 WorkManager 唯一周期任务检查已启用的关注项，周期约 15 分钟。到期时先核对默认网络，离线则只保存失联记录。主机按最早检查时间排序，最多并发三台。同一连接本轮只读查询已选来源。任务参数中不保存身份、主机或服务。连接或授权变化时取消旧任务，提交前核对连接与监控版本。前台保存关注列表时，保留最新的后台状态。

`ServiceWatch.kt` 和桌面版共用 [判定样本](app/src/test/resources/service-watch.json)。`ServiceHealth.kt` 和桌面端还共用 [读数和中断样本](app/src/test/resources/service-health.json)。Beta.8 已授权的监控保留原状态，普通星标仍默认关闭监控。每项独立选择通知或仅记录，按同一连接和批次发送数量摘要，不参与电脑转发告警的合并。详见[监控规则](../docs/beta.9.md)。监控历史最多保留 7 天、896 条采样与启停标记，另存一个边界时间用来判断跨窗口的中断。

## 手动更新

`AndroidUpdates.kt` 管理检查和取消。通道偏好保存在应用内，不与服务器、连接包或 Windows 同步。`ReleaseIndex.kt` 读取 [GitHub Releases API](https://docs.github.com/en/rest/releases/releases#list-releases) 返回的公开列表，限制为最近 100 项、最多 4 MiB。按 APK 文件名排序和筛选，验证精确仓库、标签、名称与下载地址。只保留所选文件的公开信息，最多 24 小时。切换通道、版本或架构后作废。

`ApkReview.kt` 对系统文件选择器返回的内容流作一次有界复制，读取副本时核对系统返回的包名、当前签名集合、版本与原生库架构。文件上限为 384 MiB。证书取自 [SigningInfo.getApkContentsSigners](https://developer.android.com/reference/android/content/pm/SigningInfo#getApkContentsSigners())。为兼容 [Android 10 的归档解析器](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/core/java/android/content/pm/PackageManager.java#L5134-L5155)，请求证书信息时同时设置旧标志，仅比较当前签名集合。应用不接管系统安装，不持久化所选 URI 或本地核对结果。

## Windows 本地构建

需要 64 位 Windows、PowerShell 7.2+、Git、JDK 17、Node.js 22.12+、npm 和支持自动工具链选择的 Go。指定 `JAVA_HOME` 与 `ANDROID_HOME`。使用 Android SDK Platform 37、Build Tools 36.0.0、NDK 29.0.14206865 和 platform-tools。Gradle Wrapper 固定 9.4.1，构建脚本选择 Go 1.26.8 和模块锁定的 gomobile。首次构建需访问相应公共依赖仓库。

从 CMR 0.5.0 正式版获取 `runtime-release.aar`，将 `CMR_SDK_DIR` 指向包含该文件的目录，或通过 `-CmrSdkDir` 指定。脚本和 Gradle 均按[依赖锁](cmr.lock.json)校验。构建不下载或修改模型引擎，无需检出其他应用。巡燕 APK 已包含所需运行库。

在新的 Git 检出目录根部准备锁定的 npm 依赖。下面的示例在 Windows 的 PowerShell 7 中执行，使用一个尚不存在、位于仓库外的 ASCII 工作目录。

```powershell
npm ci --ignore-scripts
$env:CMR_SDK_DIR = 'F:\SDK\cmr\0.5.0'  # 改为实际的正式 SDK 目录
$work = node scripts/build-space.mjs plan android
& ./scripts/build-android.ps1 -WorkDir $work -DebugOnly
```

本命令生成 `packages/NodeTern-debug.apk` 和工程内配套测试 APK，使用调试签名。若 NDK 在 SDK 目录之外，调试构建可从 `ANDROID_NDK_HOME` 读取相同修订版。正式签名构建只接受发行依赖锁。构建会将 Git 可见的 Android 代码复制到 `$work/android`，生成临时绑定、第三方声明和终端资产，再运行 Go 测试、Android JVM 测试和 Lint。正式发布构建另执行 R8 压缩。可用 `-Gradle` 指向已校验的本地 Gradle 9.4.1。不要从仓库内的空壳工程直接打包。开发时可在 Android Studio 打开生成的工程，修改源码仍以仓库为准。

构建默认优先使用 F 盘，预留 12 GiB。可通过环境变量 `NODETERN_BUILD_ROOT` 或参数 `-WorkDir` 指定独立位置。参见[构建空间与复核清单](../docs/build-space.md)。

### 签名和更新

以下命令用于已锁定正式 SDK 的发行构建。仅在本机使用项目既有签名。开发锁会拒绝签名及正式构建。

使用已有签名身份构建可安装版本。每次构建使用新的工作目录。发行物和文件摘要位于 `packages`。示例中的证书指纹属于本项目首个本地 Beta，其他派生项目应使用自己的预期证书。

```powershell
$work = node scripts/build-space.mjs plan android
& ./scripts/build-android.ps1 -WorkDir $work -Sign
$cert = '196dfedc447d2b6c3749683e9b3ff096242f1cfb0bcf7f5eaa21ebabe9c5f0ac'
& ./scripts/check-android.ps1 -Apk "$work/packages/NodeTern-Android-0.1.0-beta.16.apk" -ExpectedCertificate $cert -ExpectedVersion 0.1.0-beta.16 -ExpectedVersionCode 120 -RequireCertBasename
& ./scripts/check-android.ps1 -Apk "$work/packages/NodeTern-Android-0.1.0-beta.16-arm64.apk" -ExpectedCertificate $cert -ExpectedVersion 0.1.0-beta.16 -ExpectedVersionCode 120 -RequireCertBasename -Arm64Only
& ./scripts/package-android.ps1 -Packages "$work/packages" -OutputDirectory "$work/delivery" -ExpectedCertificate $cert
```

- 创建**全新应用身份**时才使用 `-Sign -InitializeSigning`。当前发布线复用原身份并递增 `versionCode`。Windows 包和 Android 包分别发布。
- 签名库位于 `%LOCALAPPDATA%\ServerLoomSigning\Android`。`serverloom-android.p12` 的随机口令用当前 Windows 账户的 DPAPI 保护，存放在 `password.dpapi`。两个文件单独复制到另一台电脑并不能保证恢复。请在原账户可用时做好能独立恢复的离线加密备份并演练。签名身份不得加入仓库、交付 ZIP、云同步目录或日志。
- 检查脚本分别校验 APK v1、v2 和 v3 的同一签名身份、构建号、启动入口、包名、目标 SDK、敏感权限、终端资源和原生库架构，同时检查 ZIP 对齐及 ELF 的每个加载段。保留该次构建的 `android/app/build/outputs/mapping/release/mapping.txt`，便于在本地还原崩溃栈。
- 通用 APK 包含 arm64-v8a 和 x86_64，另有同签名 ARM64 专用包。x86_64 上用通用包测试。系统提供 ARM 转译时，Go 的处理器特征查询可能超出转译层支持范围。专用包会提示覆盖安装通用包，后台入口也在加载原生库前检查。

## 可重复的隔离测试

常规测试不需要手机、登录账户或生产数据。在 Windows 上运行竞态检测还需要可用的 C 编译器。

```powershell
node scripts/check-android-cmr.mjs
npm test
npm run privacy:check
$env:GOTOOLCHAIN = 'go1.26.8'
go -C mobilecore vet ./...
go -C mobilecore test -race -count=1 ./...
```

### 设备流程

只使用专用、空白的 x86_64 模拟器和测试目录。本测试会生成合成的加密包、测试证书、临时下载文档和模拟器内截图。测试进程需通过显式开关启用，拒绝在普通真机运行。模拟器必须能通过 adb reverse 访问本机。每个新的 SSH 模拟服务都生成不同的密钥，请配合新的空测试配置使用。

1. 在上面的构建目录中生成仪器测试资产。以下各窗口从仓库根目录运行，设定相同的 `$work`，将 `$serial` 改为专用模拟器的实际编号。第一个窗口启动 SSH 与 SFTP 样本，它不会执行发送给终端的命令。

```powershell
$assets = Join-Path $work 'android/app/src/androidTest/assets'
[IO.Directory]::CreateDirectory($assets) | Out-Null
$env:GOTOOLCHAIN = 'go1.26.8'
go -C mobilecore run ./cmd/fixture -port 34227 -bundle "$assets/isolated.servers" -module "$PWD/electron/migration.cjs"
```

回归多主机密钥协商时，在启动样本的命令中加上 `-multi-key`。服务同时提供 ECDSA 与 Ed25519，连接包只携带 Ed25519 主机公钥。用这个样本执行新版的 `importInspectReadAndUsePty`，可验证指纹探测、认证和终端。旧版可能因选择另一把主机密钥而报告指纹变化。

2. 第二个窗口启动仅供调试测试使用的 HTTPS 消息服务。证书固定在测试进程中。不会修改系统信任或发布包。

```powershell
$env:LOOM_QA_CERT_DIR = Join-Path $work 'android/app/src/androidTest/assets'
$env:GOTOOLCHAIN = 'go1.26.8'
go -C mobilecore test -count=1 -v -timeout 130m -run '^TestLocalInbox$' ./internal/relay
```

3. 等待两个窗口各自显示 ready。在第三个窗口运行以下命令，其中 `$serial` 必须是空白专用模拟器。调试应用、测试 APK 和签名成品各有独立包名。

```powershell
$serial = 'emulator-5676'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
& $adb -s $serial emu avd name
& $adb -s $serial reverse tcp:34227 tcp:34227
$env:CMR_SDK_DIR = Join-Path $work 'android/app/libs'
& $adb -s $serial reverse tcp:34228 tcp:34228
& "$work/android/gradlew.bat" -p "$work/android" :app:assembleDebug :app:assembleDebugAndroidTest
& $adb -s $serial install -t "$work/android/app/build/outputs/apk/debug/app-debug.apk"
& $adb -s $serial install -t "$work/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
$runner = 'dev.serverloom.android.debug.test/androidx.test.runner.AndroidJUnitRunner'
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.BrandingTest $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.UpdateWorkflowTest -e loomUpdates yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.MobileWorkflowTest -e loomFixture yes -e loomInbox yes -e loomExtended yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.MobileWorkflowTest -e loomKeyboard yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.FileWorkflowTest -e loomFixture yes $runner
# 服务监控会先检查默认网络。若为 none，只记录离线状态，无法采到本用例期望的异常读数。
& $adb -s $serial shell dumpsys connectivity | Select-String "Active default network"
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.ServiceWorkflowTest -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.ServiceNotificationTest -e loomFixture yes $runner
# 此步需要满足 WorkManager 的 CONNECTED 约束。先确认专用模拟器已联网。
& $adb -s $serial shell dumpsys connectivity | Select-String "Active default network"
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.PatrolWorkflowTest#realPeriodicJobHasScopedAlertsAndRejectsRevisedHosts' -e loomFixture yes $runner
& $adb -s $serial install "$work/packages/NodeTern-Android-0.1.0-beta.16.apk"
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease fresh $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease brand $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease assistant $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease direct $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease services $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease draftSave $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease favoriteSave $runner
& $adb -s $serial install -r "$work/packages/NodeTern-Android-0.1.0-beta.16.apk"
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease draftRead $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease favoriteRead $runner
```

4. 核对每个分组实际执行的方法数及 `OK`。缺少显式开关可能跳过用例。`AssistantWorkflowTest` 调用真实 CMR 原生进程和回环 Responses 样本。`loomScreen yes` 会让专用模拟器实际熄屏并唤醒。`assistant` 核对签名包中的 CMR 版本和登录入口。`direct` 通过系统选择器导入回环样本。`resume` 仅用于同一合成台账和同一模拟服务。

巡检任务完成后关闭专用模拟器的外网，保留回环映射。先在新进程中打开待复查告警，检查日志摘要和复盘草稿。再运行助手用例，在两个进程之间验证失联命令的拦截与核对。共用一个 SSH 样本时，按顺序运行各台设备的命令测试，以便精确核对服务端计数。

```powershell
& $adb -s $serial shell cmd connectivity airplane-mode enable
& $adb -s $serial shell svc wifi disable
& $adb -s $serial shell svc data disable
& $adb -s $serial shell dumpsys connectivity | Select-String "Active default network"
# 等到默认网络变成 none 后继续
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.PatrolWorkflowTest#resumeHistoryFromPreviousProcess' -e loomHistory yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.UsagePanelTest -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.AssistantWorkflowTest -e loomFixture yes -e loomScreen yes $runner
$drop = 'dev.serverloom.android.AssistantWorkflowTest#disconnectAfterExecutionFencesRetriesUntilManualInspection'
foreach ($phase in 'save','read') {
    & $adb -s $serial shell am force-stop dev.serverloom.android.debug
    & $adb -s $serial shell am instrument -w -e class $drop -e loomFixture yes -e interruptionPhase $phase $runner
}
```

`UsagePanelTest` 只注入本地配额样本，覆盖按需查询、刷新和关闭后丢弃迟到结果。`AssistantWorkflowTest` 用实际运行时核对同账号切换后的模型与历史、上一轮存储占用、拒绝切换后保留原会话、回执核对和审批防重。跨版覆盖时，使用同一份合成主机包、同一调试签名与同一模拟服务。在旧版执行 `save`，用 `install -t -r` 覆盖应用和测试 APK，再执行对应的 `read`。每组分阶段用例先完成读取再开始下一组。身份用例要求没有待核实命令。

继续保持断网。身份测试拦截浏览器意图，只向本机运行时输入随机无效测试值，不提交推理目标。先验证浏览器只打开一次、锁屏取消和仅本次登录，再在两个进程之间验证主动保存和退出。

```powershell
$login = 'dev.serverloom.android.CmrIdentityTest'
$cases = "$login#browserLinkIsSingleUseAndCancelledOnLock,$login#sessionOnlyLoginIsNotRestored"
& $adb -s $serial shell am instrument -w -e class $cases -e loomFixture yes $runner
foreach ($phase in 'save','read') {
    & $adb -s $serial shell am force-stop dev.serverloom.android.debug
    & $adb -s $serial shell am instrument -w -e class "$login#accountSurvivesProcessDeathOnlyIfOptedIn" -e loomFixture yes -e loginPhase $phase $runner
}
```

历史 Beta.11 到 Beta.12 覆盖升级时先在两台空白模拟器安装同签名 Beta.11 通用包并运行 `direct`。用合成身份验证旧版登录可恢复，留下 `edge-01` 的手动巡检预览、收藏和加密文件草稿。再用 `adb install -r` 安装构建 116，依次运行 `assistant`、`audit`、`favoriteRead`、`draftRead`、`resume`、`services`。旧登录需要重新授权，已保存业务数据仍能读取。

复测 Beta.15 到 Beta.16 时在空白专用模拟器安装同签名通用包构建 119，使用回环测试主机运行 `direct`、`draftSave` 和 `favoriteSave`。覆盖安装构建 120，再运行 `draftRead`、`favoriteRead` 和 `resume`。使用各版本相配套的测试 APK。

对话保全单独使用一组断网调试包。两个版本使用同一调试签名和同一应用 ID，测试 APK 也要随版本一起覆盖。先用 Beta.11 源码 `2a235e0` 在空白配置运行旧版的 `selectPreviewAndInspectWithoutSharingTheInventory`，留下两段对话。保持同一模拟器、回环样本和应用数据，换装新版。以下 `$runner`、`$debugPackage` 取这组调试包的真实值，默认调试包名为 `dev.serverloom.android.debug`。

```powershell
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.AssistantWorkflowTest#selectPreviewAndInspectWithoutSharingTheInventory' -e loomFixture yes $runner
& $adb -s $serial shell am force-stop $debugPackage
& $adb -s $serial install -r -t $newDebugApk
& $adb -s $serial install -r -t $newTestApk
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.AssistantUpgradeTest#previousVersionKeepsBothDiscussionsWithoutReactivatingTheHost' -e loomConversationUpgrade yes $runner
```

从 Beta.12 覆盖到 Beta.13 时，用提交 `7c03121` 生成旧调试包和配套测试包，最后一行改用 `-e loomConversationUpgrade beta12`。Beta.12 保留最初的对话和重新打开后的副本，另有一段主机诊断对话。测试服务在新版只提供 `synthetic-upgrade`，明确模拟旧模型下架。

从 Beta.13 覆盖到 Beta.14 时，用 `v0.1.0-beta.13` 生成旧调试包和配套测试包，最后一行传 `-e loomConversationUpgrade beta13`。新界面默认只查看本机文字。先选定接收模型，再勾选一轮并确认引用，核对请求没有带回历史主机权限或其他对话。

测试核对问答、主机版本与审计，实际打开一段对话，确认旧授权未恢复、选择新模型前不能发送。手动选择可用模型后发送追问并再次读盘。新版测试不会补写缺失的旧数据。

以下签名版登录测试要求已导入 `edge-01` 且没有活动的默认网络。输入随机生成的无效字符串，覆盖保存、进程结束后恢复和主动退出。

在空白测试配置使用 `loginSave`。该步骤会切换一次「在此设备记住登录」。如果重用已退出的测试配置，请先核对勾选状态。验证跨版本审计时，先在旧版助手里点「选主机巡检」，选择 `edge-01` 并点「只读检查并预览」。退出合成身份后在原版和新版分别运行 `audit`。

```powershell
foreach ($step in 'loginSave','loginRead','assistant') {
    & $adb -s $serial shell am force-stop dev.serverloom.android
    & $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease $step $runner
}
```

验证主机左滑时，请在不含任何连接的专用模拟器上安装上述调试版和测试 APK，单独执行下列用例。测试使用虚构主机，不需要 SSH 样本。它检查短滑回弹、左右滑动、长按、返回键、筛选、收藏、编辑目标、取消与确认删除、台账落盘和纵向滚动。

```powershell
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.MobileWorkflowTest#swipeHostActions' -e loomHostSwipe yes $runner
```

要单独验证无私钥连接的恢复流程，请在另一台空白模拟器上安装调试版及测试 APK，使用上文的 `$runner`。以下用例导入一条无私钥连接，从 8 条记录中匹配并补充这一条，检查原连接标识、指纹和 SSH 入口。该用例会保留一台合成主机，不能与要求初始台账为空的流程共用测试配置。

```powershell
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.MobileWorkflowTest#supplementKeyFromOverview' -e loomKeyRecovery yes $runner
```

5. `draftSave` 在签名版编辑区加密保存一段合成文本。`favoriteSave` 收藏测试主机，并在收藏范围内核对磁盘读数。上面的命令会在同版本重装后用 `draftRead` 和 `favoriteRead` 核对两项记录。跨版本测试在另一台空模拟器先安装原签名 Beta.11 构建 115，运行 `direct`、`draftSave`、`favoriteSave`、`followSave`，再用 `adb install -r` 覆盖到构建 116。运行 `draftRead` 在新进程中恢复并核对正文，运行 `favoriteRead` 核对收藏，运行 `resume` 检查原连接，再用 `services` 从详情打开容器与系统服务列表。全程使用回环样本。升级后仍只有测试身份时，可用 `afterUpgrade` 导入样本，按分组回归。已有这组样本时可运行 `resumeGroup`，跳过导入。两台从未授权的 API 37 专用模拟器完成 `direct` 后，分别以 `deny`、`lan` 运行局域网拒绝和允许用例，两者均测试拒绝系统通知。

升级后按顺序分别运行 `followRead`、`monitorSave`、`monitorPause`、`monitorRead`。两次测试间只在专用模拟器对 `dev.serverloom.android` 执行 `am force-stop`。检查星标和旧读数、升级后默认关闭监控、仅记录模式下首次异常待确认、重启后启用与暂停状态。在已启用监控时可用 `watchQuiet`、`watchResume`、`watchDoctor` 和 `watchHistory` 分别核对静默、结束静默、后台诊断与 7 天记录。要验证保留授权，在 Beta.8 上先执行 `monitorSave`，升级后核对有效读数再暂停。全新签名版先用 `direct` 导入，再用 `followSave` 新增星标。

验证跨重启的中断时，先让测试主机 `edge-01` 的 `jobs-worker` 处于已暂停监控状态。用 `watchContinue` 继续监控并取得一次异常读数，然后关闭这台专用模拟器。保持同一个回环测试服务运行，距离上次有效读数超过 30 分 10 秒后，正常启动同一模拟器并重新建立 `adb reverse`。等系统完成第一次成功补查后运行 `watchGap`，核对中断起止时间和重新开始的 1/2 异常确认。再等下一次调度，运行 `watchReport` 核对确认事件并暂停。此项观察期间保持系统时间不变，不对签名版执行 `force-stop`，也不强制运行系统任务。测试输出中的 `Signed service sample` 来自签名版界面，时间为模拟器本地时间。

`ServiceWorkflowTest` 验证跨主机关注、手动查询、启停确认、仅记录、批量清单、维护静默、读数历史、诊断和异常对照。随后运行 `ServiceNotificationTest`，用两台测试主机上同名的 systemd 服务预置第一次异常，再查询确认，核对系统通知内容、点击后的批次、各自的处理状态、过期前台保存和写入失败的处理。再用本机受限样本核对中断提醒、维护静默和不重发。两个测试需要调试包的合成主机列表。

6. 在已运行 `UpdateWorkflowTest` 的空白模拟器中验证签名版的系统选择器。下例的 `$prior` 为原签名 Beta.11 通用 APK 的绝对路径。若要实测升级前的文件核对，在 API 29 上先安装旧版。将下例的通用 APK 推送到 `sameApk.apk` 后，先运行以下检查，再安装新版。测试从模拟器中查询旧版的公开身份，使用本地发布样本核对新版 APK、无摘要和错误摘要三个分支。

```powershell
$files = '/sdcard/Android/data/dev.serverloom.android.debug/files'
$apk = "$work/packages/NodeTern-Android-0.1.0-beta.16.apk"
& $adb -s $serial push $apk "$files/sameApk.apk"
$sha = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.SignedUpdateTest -e loomCandidateSHA256 $sha $runner
```

覆盖升级后再运行以下用例。x86_64 模拟器应识别当前包、旧版、仅限 ARM 的包和不同包名的调试版。

```powershell
$files = '/sdcard/Android/data/dev.serverloom.android.debug/files'
& $adb -s $serial push "$work/packages/NodeTern-Android-0.1.0-beta.16.apk" "$files/sameApk.apk"
& $adb -s $serial push "$work/packages/NodeTern-Android-0.1.0-beta.16-arm64.apk" "$files/armApk.apk"
& $adb -s $serial push $prior "$files/oldApk.apk"
foreach ($mode in 'sameApk','oldApk','armApk','debugApk') {
    & $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease $mode $runner
}
```

7. 测试完在前两个窗口用 Ctrl+C 结束本次服务，逐个移除专用模拟器的 `tcp:34227` 和 `tcp:34228` 反向端口映射。请勿在真实设备安装这些调试测试包。

### 服务监控的真实后台周期

使用一台未导入台账的专用模拟器。按上文第 1 步准备一份刚启动的回环服务和与之匹配的 `isolated.servers`，按第 3 步安装调试和仪器测试 APK。只需映射 34227，不使用转发器。确认 `$serial` 对应专用模拟器后执行以下命令。

```powershell
& $adb -s $serial emu avd name
& $adb -s $serial reverse tcp:34227 tcp:34227
& $adb -s $serial shell am instrument -w -r -e class dev.serverloom.android.ServicePeriodTest -e loomServicePeriod yes $runner
```

任务通过专用合成账号 `service-cycle` 连续读到三次异常、两次正常。约一小时内等待五次 WorkManager 回调，检查累计事件数依次为 0、1、1、1、2，以及通知内容、对应异常时间和任务唯一性。测试进程保持运行，不强制调度或修改时钟。重新验证需用新建样本服务和另一台空白模拟器。

### 资源巡检的真实后台周期

使用另一台空白测试模拟器和新的样本服务。先在独立窗口启动以下回环进程，保持运行。样本文件必须位于仪器测试的 assets 目录。

```powershell
$assets = Join-Path $work 'android/app/src/androidTest/assets'
[IO.Directory]::CreateDirectory($assets) | Out-Null
$env:GOTOOLCHAIN = 'go1.26.8'
go -C mobilecore run ./cmd/fixture -port 34230 -bundle "$assets/periodic.servers" -module "$PWD/electron/migration.cjs"
```

等样本服务就绪后，设置新的专用模拟器编号，使用同一个 `$work`、`$adb`、`$runner` 运行以下命令。该项验证需要实际等待一个周期。

```powershell
$serial = 'emulator-5690'
& $adb -s $serial emu avd name
& $adb -s $serial reverse tcp:34230 tcp:34230
& "$work/android/gradlew.bat" -p "$work/android" :app:assembleDebug :app:assembleDebugAndroidTest
& $adb -s $serial install -t "$work/android/app/build/outputs/apk/debug/app-debug.apk"
& $adb -s $serial install -t "$work/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.PatrolPeriodTest -e loomPeriod yes $runner
& $adb -s $serial reverse --remove tcp:34230
```

首次后台采样与一次手动复查形成两次 94% 读数。手动读取第一次 63% 后，等待 WorkManager 在后台触发下一次 63% 读数。断言告警、恢复、事件关联及通知隐私。测试期间不修改时钟或强制执行任务，超时上限为 30 分钟。结束后用 Ctrl+C 停止这次样本服务。

### Linux 采集器互通

Linux 环境下，将 `LOOM_TEST_COLLECTOR` 指向从本仓库构建的 Linux 采集器可执行文件的绝对路径，再运行 `go -C mobilecore test -count=1 -run '^TestLiveCollector$' -v .`。该用例在临时目录使用合成 proc/sys、真实 SQLite 和私有 Unix socket，检查五项读数、网卡目录和三种时段的历史查询。没有安装系统服务。历史查询窗口达到 7 天，实际样本为短时间生成。

## 公开发布前

保留两款不同厂商 arm64 设备的 7 天观察记录。分别测量采样、桌面判断、发送、分发和到达时间，检查拒绝通知、省电、重启、网络切换、VPN 和桌面休眠。还需核对真实消息服务的权限与保留策略、大文件磁盘不足、辅助功能及不同输入法。试用阶段不要把手机当成唯一告警通道。
