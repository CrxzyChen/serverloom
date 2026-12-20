# NodeTern 巡燕 · Android 工程

桌面启动名称由系统语言决定。中文显示「巡燕」，其他语言显示「NodeTern」。构建 115 沿用 `dev.serverloom.android` 及原签名库。修改图标请在仓库根目录执行 `npm run brand:render`，参见[图标规范](../docs/brand.md)。

[Android Beta.11 使用指南](../docs/android-beta.11.md)说明如何记住和清除助手登录、按 IP 前缀选主机并检查磁盘、左滑编辑或删除主机，以及如何为已有主机补充 SSH 私钥。导入的主机公钥会传给 SSH 核心，只有与已固定指纹匹配的公钥才能影响协商顺序。主机认证仍要求实际指纹命中已固定列表。

[Android Beta.10 预发布版指南](../docs/android-beta.10.md)介绍浏览器登录、监控中断、后台诊断、维护静默、批量管理、按主机关注、后台服务监控、异常与恢复通知、变化记录、Docker 与 systemd 服务状态、运维总览、处理备注、只读复查、版本检查、安装包核对、手机直连、AI 诊断、定时巡检、文件编辑和桌面告警配对。[路线图](../docs/roadmap.md)列出与 Windows 版的能力对照，[初版方案](../docs/android.md)保留立项记录。

## 项目布局

| 目录或脚本 | 用途 |
| --- | --- |
| `android/app` | Kotlin、Compose、Android Keystore、通知、系统文档选择器和离线终端 |
| `android/codex-runtime.json`、`scripts/android-core.py` | 固定两种架构的 Codex、OpenSSL、原生库和模型目录摘要，校验、提取和适配运行路径 |
| `mobilecore` | 独立 Go 模块。SSH、SFTP、采集器查询、加密包与通知协议，经 gomobile 绑定到 Android |
| `mobilecore/cmd/relay` | 可选的 Windows x64 桌面告警转发器，独立于 Electron 更新包 |
| `mobilecore/internal/testhost` | 仅在回环地址监听的合成数据源。真实 SSH 握手，模拟终端只回显，文件系统使用内存样本 |
| `scripts/build-android.ps1` | 独立构建、测试和生成开发产物 |
| `scripts/sign-android.ps1`、`scripts/check-android.ps1` 和 `scripts/package-android.ps1` | 签名、成品校验、生成带使用说明与校验清单的 ZIP |

连接、离线快照、通知、手机计划和助手记录按用途隔离，使用 Keystore、AES-GCM 和 AtomicFile 保存在应用的 noBackup 目录。后台收件箱只读取消息配对。额外启用手机巡检时，Worker 读取已授权的连接并校验版本和指纹。只接受无需交互解锁的身份，连接变化时暂停。SSH 私钥签名时有短暂的进程内明文。

助手启动 APK 原生库目录中的 Codex app-server，通过标准输入输出通信。对话和操作摘要独立加密保存。每轮使用临时线程，恢复时只重放允许的消息。模型目录必须与锁文件中的原始摘要一致，每次启动重新应用工具限制。内置 Shell、补丁和委托工具均关闭。服务器工具在应用侧根据权限、目标代号和连接版本校验。操作与输出分享分别审批，手机后台计划不接收模型下发的命令。

ChatGPT 登录通过 [Codex App Server](https://learn.chatgpt.com/docs/app-server) 的 `account/login/start` 发起，类型为 `chatgpt`。应用核对授权页和本机回调地址后，用系统浏览器打开 Core 返回的原始链接。监听回调、校验 OAuth 状态和交换凭据由 Core 处理。收到匹配本次请求的 `account/login/completed` 后，应用在前台解锁状态下通过 `account/read` 确认账号，再刷新模型。链接只保留在内存中。取消、锁屏或 5 分钟超时会结束等待。

构建 115 默认勾选「在此设备记住登录」，适用于 ChatGPT 和 API Key。偏好只存布尔值。关闭时使用 [Codex 的内存凭据模式](https://developers.openai.com/codex/auth/)，不会保存本次凭据。开启时 `SavedLogin.kt` 在账号确认后将 Core 的凭据文档作为字节串，用独立的 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 密钥和 AES-GCM 加密，原子写入 `noBackupFilesDir/assistant-login.vault`。解锁后进入助手才恢复。后台巡检、导出和对话历史都不会读取该凭据。

Core 自行处理网页登录和令牌刷新。`file` 模式会在应用私有的 `noBackupFilesDir/codex-session` 中短暂使用明文 `auth.json`。浏览器回调完成后若仍在后台，客户端先将待确认的文档转到内存。启动、账号操作和对话期间按需还原，结束时加密写回变化并移除工作副本。异常终止可能留下副本，下次应用启动时丢弃，恢复只信任加密存档。锁屏和后台超时继续结束普通会话及审批。断网恢复失败时保留密文，允许重试或确认后清除。主动退出先清除本机登录，再请求 Core 退出。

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

需要 64 位 Windows、PowerShell 7.2+、Git、JDK 17、Node.js 22.12+、npm、Python 3.11+、curl.exe 和支持自动工具链选择的 Go。指定 `JAVA_HOME` 与 `ANDROID_HOME`。使用 Android SDK Platform 37、Build Tools 36.0.0、NDK 29.0.14206865 和 platform-tools。Gradle Wrapper 固定 9.4.1，构建脚本选择 Go 1.26.8 和模块锁定的 gomobile。首次构建需访问相应公共依赖仓库。

可把 `SERVERLOOM_ANDROID_CORE_CACHE` 指到独立的构建缓存，预先保存锁定的四个 `<sha256>.deb` 文件。默认缓存在本次工作目录的 `core-cache`，命中缓存时也校验摘要。脚本仅提取列出的 ELF，不执行包内安装脚本。Termux 仓库可能替换旧版本，建议保留经过核验的构建输入。升级 Core 时先核对仓库签名、包索引和归档摘要，再复核两个 ABI 的运行库摘要、模型目录、第三方声明和工具暴露测试。

在新的 Git 检出目录根部准备锁定的 npm 依赖。下面的示例在 Windows 的 PowerShell 7 中执行，使用一个尚不存在、位于仓库外的 ASCII 工作目录。

```powershell
npm ci --ignore-scripts
$work = node scripts/build-space.mjs plan android
& ./scripts/build-android.ps1 -WorkDir $work
```

该命令默认输出未签名 APK，供工程检查。构建会将 Git 可见的 Android 代码复制到 `$work/android`，生成临时绑定、第三方声明和终端资产，再运行 Go 测试、Android JVM 测试、Lint 和 R8 压缩。可用 `-Gradle` 指向已校验的本地 Gradle 9.4.1。不要从仓库内的空壳工程直接打包。开发时可在 Android Studio 打开生成的工程，修改源码仍以仓库为准。

构建默认优先使用 F 盘，预留 12 GiB。可通过环境变量 `NODETERN_BUILD_ROOT` 或参数 `-WorkDir` 指定独立位置。若系统默认 Python 较旧，可传入 `-Python` 指定 3.11 以上的解释器。参见[构建空间与复核清单](../docs/build-space.md)。

### 签名和更新

使用已有签名身份构建可安装版本。每次构建使用新的工作目录。发行物和文件摘要位于 `packages`。示例中的证书指纹属于本项目首个本地 Beta，其他派生项目应使用自己的预期证书。

```powershell
$work = node scripts/build-space.mjs plan android
& ./scripts/build-android.ps1 -WorkDir $work -Sign
$cert = '196dfedc447d2b6c3749683e9b3ff096242f1cfb0bcf7f5eaa21ebabe9c5f0ac'
& ./scripts/check-android.ps1 -Apk "$work/packages/NodeTern-Android-0.1.0-beta.11.apk" -ExpectedCertificate $cert -ExpectedVersion 0.1.0-beta.11 -ExpectedVersionCode 115 -RequireCertBasename
& ./scripts/check-android.ps1 -Apk "$work/packages/NodeTern-Android-0.1.0-beta.11-arm64.apk" -ExpectedCertificate $cert -ExpectedVersion 0.1.0-beta.11 -ExpectedVersionCode 115 -RequireCertBasename -Arm64Only
& ./scripts/package-android.ps1 -Packages "$work/packages" -OutputDirectory "$work/delivery" -ExpectedCertificate $cert
```

- 创建**全新应用身份**时才使用 `-Sign -InitializeSigning`。当前发布线复用原身份并递增 `versionCode`。Windows 包和 Android 包分别发布。
- 签名库位于 `%LOCALAPPDATA%\ServerLoomSigning\Android`。`serverloom-android.p12` 的随机口令用当前 Windows 账户的 DPAPI 保护，存放在 `password.dpapi`。两个文件单独复制到另一台电脑并不能保证恢复。请在原账户可用时做好能独立恢复的离线加密备份并演练。签名身份不得加入仓库、交付 ZIP、云同步目录或日志。
- 检查脚本分别校验 APK v1、v2 和 v3 的同一签名身份、构建号、启动入口、包名、目标 SDK、敏感权限、终端资源和原生库架构，同时检查 ZIP 对齐及 ELF 的每个加载段。保留该次构建的 `android/app/build/outputs/mapping/release/mapping.txt`，便于在本地还原崩溃栈。
- 通用 APK 包含 arm64-v8a 和 x86_64，另有同签名 ARM64 专用包。x86_64 上用通用包测试。系统提供 ARM 转译时，Go 的处理器特征查询可能超出转译层支持范围。专用包会提示覆盖安装通用包，后台入口也在加载原生库前检查。

## 可重复的隔离测试

常规测试不需要手机、登录账户或生产数据。在 Windows 上运行竞态检测还需要可用的 C 编译器。

```powershell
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
& $adb -s $serial reverse tcp:34228 tcp:34228
& "$work/android/gradlew.bat" -p "$work/android" :app:assembleDebug :app:assembleDebugAndroidTest
& $adb -s $serial install -t "$work/android/app/build/outputs/apk/debug/app-debug.apk"
& $adb -s $serial install -t "$work/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
$runner = 'dev.serverloom.android.debug.test/androidx.test.runner.AndroidJUnitRunner'
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.BrandingTest $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.UpdateWorkflowTest -e loomUpdates yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.MobileWorkflowTest -e loomFixture yes -e loomInbox yes -e loomExtended yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.MobileWorkflowTest -e loomKeyboard yes $runner
# 使用专用模拟器。此项拦截外部浏览器请求，并实际等待一次后台锁定。
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.BrowserCallbackTest,dev.serverloom.android.BrowserLoginWorkflowTest' -e loomLoginWait yes $runner
& $adb -s $serial shell am instrument -w -e class 'dev.serverloom.android.CodexCoreTest,dev.serverloom.android.AssistantWorkflowTest' -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.FileWorkflowTest -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.ServiceWorkflowTest -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.ServiceNotificationTest -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.PatrolWorkflowTest -e loomFixture yes $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.PatrolWorkflowTest -e loomHistory yes $runner
& $adb -s $serial install "$work/packages/NodeTern-Android-0.1.0-beta.11.apk"
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease fresh $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease brand $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease assistant $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease direct $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease services $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease draftSave $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease favoriteSave $runner
& $adb -s $serial install -r "$work/packages/NodeTern-Android-0.1.0-beta.11.apk"
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease draftRead $runner
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.InstalledReleaseTest -e loomRelease favoriteRead $runner
```

4. 分组检查每次输出末尾的 `OK` 和实际执行的用例。仪器测试需显式开关，漏掉参数时可能跳过。Core 测试使用真实原生进程、回环模型服务和虚构的测试凭据。`assistant` 验证成品的 Core 版本和登录入口。`direct` 通过系统选择器打开刚生成的测试包，检查签名版真实入口。`resume` 仅用于同一合成台账与同一模拟服务的后续回归。升级测试用独立空模拟器，先安装同签名 Beta.8，运行 `seed` 生成本地测试身份，再用 `adb install -r` 覆盖安装并运行 `upgrade`。

验证构建 115 的登录恢复时，只在专用空白模拟器运行以下调试测试。先验证锁屏、实际等待一次后台超时、关闭记住登录、凭据轮换、异常中断与清除确认。后四步使用合成的 ChatGPT 账号文档和回环工作区服务，在每步之间结束调试进程。依次验证保存、模拟工作区不可用、恢复并主动退出、再次启动仍为已退出。无需真实账号或外网。每步确认测试输出为成功后再继续。

```powershell
$login = 'dev.serverloom.android.SavedLoginTest'
$methods = @('rememberAcrossLockAndForgetOnLogout', 'optOutDoesNotSurviveLock', 'failedAndStaleOperationsCannotResurrectCredentials', 'unavailableLoginNeedsConfirmationToForget', 'backgroundExpiryKeepsOnlySavedLogin')
$cases = ($methods | ForEach-Object { "$login#$_" }) -join ','
& $adb -s $serial shell am instrument -w -e class $cases -e loomLoginWait yes $runner
foreach ($phase in 'save','offline','restore','signedOut') {
    & $adb -s $serial shell am force-stop dev.serverloom.android.debug
    & $adb -s $serial shell am instrument -w -e class "$login#restartManagedAccount" -e loomLoginPhase $phase $runner
}
```

构建 114 的 `AssistantWorkflowTest` 还验证从「仅对话」按 IPv4 前缀筛选、无匹配时保留原问题、多台匹配时手选、未安装采集器提示、本机分区预览、新对话绑定和历史查询。测试使用 `127.` 前缀和回环 SSH 样本。核对预览期间模型请求数不变，发送后只提供所选主机代号和脱敏指标。单独运行签名版构建 114 的 `seed` 后覆盖到 115，可用 `upgrade` 验证原测试身份。

在通过上述 `seed` 和 `upgrade` 的专用模拟器上断开所有外部网络，运行以下签名版测试。只在 `QA-loopback` 身份存在时填入随机生成的无效测试字符串。通过界面检查本地登录的保存和清除，不向服务发送推理请求。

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

5. `draftSave` 在签名版编辑区加密保存一段合成文本。`favoriteSave` 收藏测试主机，并在收藏范围内核对磁盘读数。上面的命令会在同版本重装后用 `draftRead` 和 `favoriteRead` 核对两项记录。跨版本测试在另一台空模拟器先安装原签名 Beta.10 构建 111，运行 `direct`、`draftSave`、`favoriteSave`、`followSave`，再用 `adb install -r` 覆盖到构建 113。运行 `draftRead` 在新进程中恢复并核对正文，运行 `favoriteRead` 核对收藏，运行 `resume` 检查原连接，再用 `services` 从详情打开容器与系统服务列表。全程使用回环样本。升级后仍只有测试身份时，可用 `afterUpgrade` 导入样本，按分组回归。已有这组样本时可运行 `resumeGroup`，跳过导入。两台从未授权的 API 37 专用模拟器完成 `direct` 后，分别以 `deny`、`lan` 运行局域网拒绝和允许用例，两者均测试拒绝系统通知。

升级后按顺序分别运行 `followRead`、`monitorSave`、`monitorPause`、`monitorRead`。两次测试间只在专用模拟器对 `dev.serverloom.android` 执行 `am force-stop`。检查星标和旧读数、升级后默认关闭监控、仅记录模式下首次异常待确认、重启后启用与暂停状态。在已启用监控时可用 `watchQuiet`、`watchResume`、`watchDoctor` 和 `watchHistory` 分别核对静默、结束静默、后台诊断与 7 天记录。要验证保留授权，在 Beta.8 上先执行 `monitorSave`，升级后核对有效读数再暂停。全新签名版先用 `direct` 导入，再用 `followSave` 新增星标。

验证跨重启的中断时，先让测试主机 `edge-01` 的 `jobs-worker` 处于已暂停监控状态。用 `watchContinue` 继续监控并取得一次异常读数，然后关闭这台专用模拟器。保持同一个回环测试服务运行，距离上次有效读数超过 30 分 10 秒后，正常启动同一模拟器并重新建立 `adb reverse`。等系统完成第一次成功补查后运行 `watchGap`，核对中断起止时间和重新开始的 1/2 异常确认。再等下一次调度，运行 `watchReport` 核对确认事件并暂停。此项观察期间保持系统时间不变，不对签名版执行 `force-stop`，也不强制运行系统任务。测试输出中的 `Signed service sample` 来自签名版界面，时间为模拟器本地时间。

`ServiceWorkflowTest` 验证跨主机关注、手动查询、启停确认、仅记录、批量清单、维护静默、读数历史、诊断和异常对照。随后运行 `ServiceNotificationTest`，用两台测试主机上同名的 systemd 服务预置第一次异常，再查询确认，核对系统通知内容、点击后的批次、各自的处理状态、过期前台保存和写入失败的处理。再用本机受限样本核对中断提醒、维护静默和不重发。两个测试需要调试包的合成主机列表。

6. 在已运行 `UpdateWorkflowTest` 的空白模拟器中验证签名版的系统选择器。下例的 `$prior` 为原签名 Beta.10 通用 APK 的绝对路径。若要实测升级前的文件核对，在 API 29 上先安装旧版。将下例的通用 APK 推送到 `sameApk.apk` 后，先运行以下检查，再安装新版。测试从模拟器中查询旧版的公开身份，使用本地发布样本核对新版 APK、无摘要和错误摘要三个分支。

```powershell
$files = '/sdcard/Android/data/dev.serverloom.android.debug/files'
$apk = "$work/packages/NodeTern-Android-0.1.0-beta.11.apk"
& $adb -s $serial push $apk "$files/sameApk.apk"
$sha = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
& $adb -s $serial shell am instrument -w -e class dev.serverloom.android.SignedUpdateTest -e loomCandidateSHA256 $sha $runner
```

覆盖升级后再运行以下用例。x86_64 模拟器应识别当前包、旧版、仅限 ARM 的包和不同包名的调试版。

```powershell
$files = '/sdcard/Android/data/dev.serverloom.android.debug/files'
& $adb -s $serial push "$work/packages/NodeTern-Android-0.1.0-beta.11.apk" "$files/sameApk.apk"
& $adb -s $serial push "$work/packages/NodeTern-Android-0.1.0-beta.11-arm64.apk" "$files/armApk.apk"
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
