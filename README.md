# NodeTern · 巡燕

![NodeTern logo, Windows and Android icons](docs/images/nodetern-brand.png)

**Manage servers, work over SSH and SFTP, and investigate alerts on Windows and Android.**

[Windows x64 安装包](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/NodeTern-Setup-0.11.0-beta.12-x64.exe) · [便携 ZIP](https://github.com/CrxzyChen/serverloom/releases/download/v0.11.0-beta.12/NodeTern-0.11.0-beta.12-x64.zip) · [Android ARM64](https://github.com/CrxzyChen/serverloom/releases/download/v0.1.0-beta.16/NodeTern-Android-0.1.0-beta.16-arm64.apk) · [Android 通用包](https://github.com/CrxzyChen/serverloom/releases/download/v0.1.0-beta.16/NodeTern-Android-0.1.0-beta.16.apk) · [Windows Beta.12](https://github.com/CrxzyChen/serverloom/releases/tag/v0.11.0-beta.12) · [Android Beta.16 说明与校验文件](https://github.com/CrxzyChen/serverloom/releases/tag/v0.1.0-beta.16)

**Beta.12 · 局域网扫码迁移**　电脑端点 **迁移到我的设备 → 扫码迁移到手机**，选择 1–100 台主机。需要沿用私钥文件时，勾选 **包含私钥**。手机点 **＋ → 扫一扫**，核对两端的六位数字，在电脑上确认发送，最后在手机上核实指纹并导入。原有 `.servers` 加密文件仍可使用。[扫码与补钥指南](docs/lan-migration.md) · [Beta.12 升级说明](docs/beta.12.md)

**Android Beta.16 · 构建 120**　从指定回复继续、压缩后追问，或确认一台主机的只读范围后交给助手持续巡检。运行中可按模型能力调整推理强度和 Fast。SSH 命令与结果回传仍分别审批。[使用与升级指南](docs/android-beta.16.md) · [移动端构建和验证](android/README.md)

Both platforms support service monitoring, incident tracking and maintenance windows. [服务监控与验收说明](docs/beta.9.md) · [构建空间](docs/build-space.md).

NodeTern was previously called ServerLoom. The new name starts with Windows x64 `0.11.0-beta.2` and Android `0.1.0-beta.2` build 103. Both keep the existing application identities, saved connections and pairing formats. See the [logo and upgrade guide / 品牌与升级说明](docs/brand.md).

> The Windows Beta is unsigned. Start with a non-production server. Remote commands run with the permissions of your SSH account. NodeTern is an independent project and has no affiliation with OpenAI.

**Android 0.1.0-beta.16** supports Android 10+ on ARM64 and x86-64. The assistant uses CMR 0.5.0 and Codex Core 0.180.0. Chat sends the text you enter, including typed addresses, to your selected model. To inspect a host locally, open the host picker and review the readings before sending anything. Commands and sharing their output require separate approval. Import servers from Windows Beta.12 by QR code or use an encrypted `.servers` file. See the [Android guide](docs/android-beta.16.md), [desktop feature comparison](docs/roadmap.md) and [build and test instructions](android/README.md).

[Android turn controls](android/README.md#android-助手与原生轮次) let you branch from a selected reply, compact context on a new branch, or start a read-only objective for one host. Adjust reasoning and Fast on a supported active turn. Persistent reasoning grants no SSH permissions. Windows stays on Beta.12.

## Windows download

Download the installer for in-app updates or choose a portable ZIP from [Windows Beta.12](https://github.com/CrxzyChen/serverloom/releases/tag/v0.11.0-beta.12). Extract the **entire archive** and open `NodeTern.exe`. The previous [ServerLoom 0.11.0-beta.1 release](https://github.com/CrxzyChen/serverloom/releases/tag/v0.11.0-beta.1) uses `ServerLoom.exe`. Its [release notes](docs/beta.1.md) describe that build.

Windows Beta.12 bundles the public [Codex 0.177.4](https://github.com/openai/codex/releases/tag/rust-v0.177.4) runtime. Sign in with your own supported account. Model access and usage limits depend on that account. The bundle contains no accounts, credentials, API keys or server connections.

## Features

- Persistent network monitoring: modular Linux collector, server-local SQLite history, existing-SSH queries, installation/maintenance and historical Copilot analysis. Closing the PC does not stop remote collection. [Architecture, scope and development](docs/collector.md).
- Stable, Beta and Alpha update channels, cancelable installer downloads, SHA-256 verification for portable downloads, restart coordination and preserved queued tasks. [Update behavior and publishing](docs/updates.md).
- [Encrypted local snapshots and recovery](docs/workspace.md#备份与故障恢复), optional protected file drafts, target-bound approvals and a searchable tool activity history. New chats default to per-operation approval. A historical restore suspends scheduling and interrupts unfinished work.
- Server inventory, groups, direct SSH/SFTP/bandwidth tabs and encrypted connection export/import.
- **多服务器巡检** checks a group on demand, ranks collector errors and stale samples, and lets you retry failed checks. The group check needs no Codex sign-in.
- **关注服务** lets you follow services across hosts and optionally check them about every 15 minutes. Manual refreshes have their own history. Open a notification to see the matching events and inspect the past 24 hours or seven days. [Monitoring guide](docs/beta.9.md).
- **资源阈值** lets you set separate alert and recovery thresholds per plan for CPU, memory, disk usage and inbound and outbound traffic rates. Collector `0.1.0-alpha.4` supports snapshots. Version `0.1.0-alpha.5` also records CPU, memory and per-mount disk usage history alongside network traffic. Existing plans keep their current coverage until you opt in. [Threshold settings](docs/workspace.md#自定义资源告警).
- Review an incident in **告警记录 → 复盘**. Acknowledge it, mute notifications temporarily by host or rule, inspect the original time window or preview a read-only AI request. Local diagnostic exports also require an explicit preview and save.
- **定时巡检** runs opt-in, read-only checks on selected servers while NodeTern is open or in the tray. It groups new alerts and recoveries into local notifications and keeps the last 200 events. No Codex login is required. [Setup and alert rules](docs/workspace.md#定时巡检和后台通知).
- **对照系统指标** aligns load and memory with the selected network history. Review the exact summary before requesting an isolated AI diagnosis. See the [Chinese operations guide](docs/workspace.md) for thresholds, data sharing and limitations.
- Open independent terminals on the same host, search scrollback with **Ctrl+Shift+F** and check OpenSSH, the interactive shell and SFTP separately in **分项诊断**.
- In an SSH terminal, select a command or output and press **Ctrl+C**, **Ctrl+Shift+C** or **Ctrl+Insert**. You can also right-click the selection or use **复制选区**. With no selection, **Ctrl+C** still interrupts the remote command.
- Paste text with **Ctrl+V**, **Ctrl+Shift+V**, **Shift+Insert**, the **粘贴** button or a right-click with no selection. The terminal asks for confirmation before sending text containing line breaks or control characters, including a trailing newline.
- Search large SFTP directories, open multiple file tabs on one server and work with local and remote files side by side. Use the context menu or keyboard to copy, move, inspect permissions, move items to the remote recycle bin and restore them.
- Preview folder transfers before confirming. Use **传输中心** to pause, cancel or retry selected items. **结果核对** checks ambiguous saves and transfers against the original connection without writing anything. Interrupted transfers can resume from a verified checkpoint for up to ten minutes while the app stays open. Remote uploads require the SFTP `hardlink@openssh.com` extension and owner-only staging.
- Edit complete UTF-8 files up to 256 KiB with line numbers, highlighting, find and replace, a change preview and optional private remote backups. Restoring a backup loads an editable draft. Changing a connection disables old tabs and preserves unsaved drafts for copying.
- Open **查看日志** to page through UTF-8 logs, follow a growing file and filter the current page. Review a locally masked selection before creating a read-only Copilot draft. [File manager guide](docs/workspace.md#文件管理).
- Independent Copilot panel with conversation history, Markdown, attachments, model/reasoning selectors and Agent/Plan modes. Use the Composer's permissions menu to choose standard permissions, per-operation approval, fixed read-only checks or full local access for each conversation. Full access applies to manual Agent turns and uses the current Windows account's permissions.
- Native plan/goal status and account usage in the status bar, when supported by the runtime/account.
- Local Scheduler: once, interval, daily or weekly, explicit timezone, skip/catch-up-once policy and run history.
- One serial queue for manual and scheduled turns. Scheduled tasks can start a new conversation or resume an existing one.
- Scheduled checks support fixed read-only operations or per-operation approval. Scheduled tools list only the authorized servers and the current schedule's status and run summaries. A reused conversation must be global or bound to an authorized server.
- Tray operation, single instance, optional Windows login startup and hidden startup. Closing the window keeps tasks running; **Exit** stops the application.

## Quick start / 快速开始

1. Start NodeTern. Sign in to Codex when you want AI assistance.
2. Add a server, for example `demo-server`, `192.0.2.10`, SSH user `admin`. Replace these documentation values with your own connection details.
3. Choose an SSH Agent or select your private key locally. Private key bytes are not sent to the model. In the overview, open **分项诊断 → 核对主机指纹**. Match the full SHA256 fingerprint against your provider or administrator's trusted record.
4. Click the server to open its overview; use its menu for SSH, files or bandwidth. Ask Copilot to perform work within the intended scope.
5. Open **Scheduler** to create a task. Keep the PC powered on and the application running; closing to tray is supported, shutting down the PC is not.

简体中文界面。服务器支持分组、直接打开终端和文件管理器。Copilot 可创建连接配置、执行运维任务和安排定时任务。通过 **多服务器巡检 → 定时巡检 → 新建计划** 可单独启用后台检查，关闭窗口后留在托盘继续运行。点 [**资源阈值**](docs/workspace.md#自定义资源告警) 分别设置 CPU、内存、磁盘、入站和出站网速的告警值与恢复值。远端采集器需单独升级。资源告警从 `0.1.0-alpha.4` 起可用，CPU、内存和分区使用率历史从 `0.1.0-alpha.5` 起记录。托盘菜单可查看告警、暂停调度或完全退出。在 **迁移到我的设备** 中可以选择[局域网扫码迁移到手机](docs/lan-migration.md)或导出 `.servers` 加密连接包。两种方式均需主动勾选才会包含私钥。文件与口令请分开传递。

文件管理、终端快捷键、断线恢复和监控异常的处理步骤见[工作台使用指南](docs/workspace.md)。

## Development

**Android 对话与本机巡检**　「仅对话」下点发送会把输入内容交给已选模型，包括自己输入的地址。要在本机找主机，点「选主机巡检」。可以用当前草稿里的单个 IPv4 地址或前缀筛选。选定主机并点「只读检查并预览」后才会读取采集器。「带到新对话」只生成可编辑草稿，匹配的地址可在预览中看到已替换为 S1。核对后再手动发送。空草稿不会沿用上一条问题或添加默认检查任务。多地址或不匹配的地址可能保留在原文中，发送前请核对。

The [iteration plan / 下一步迭代提案](docs/roadmap.md) tracks Beta validation and remaining field tests.

Development requires Windows x64, Node.js 22.12+ (22.x) or a newer LTS, npm, Go (the collector module pins its toolchain), and network access for the public runtime and locked Go dependencies. The collector targets Linux amd64/arm64 with systemd.

```sh
npm ci
npm run runtime:fetch
npm run runtime:check
go -C collector mod download all
npm run collector:build
npm run collector:test
npm test
npm run build
npm run dev
```

`runtime:fetch` verifies the public archive and all four Windows x64 executables against the [pinned SHA-256 digests](scripts/codex-runtime.cjs) before installation. Packaging checks the installed files against the same pins.

`runtime:check` starts the bundled app-server in a fresh home and checks its model catalog, modes and tool registration. A local test provider simulates model replies to exercise tool calls, resume a conversation after restart and verify diagnostic isolation without signing in or connecting to an SSH server.

After building the UI and provisioning the runtime, run the [isolated Electron checks](scripts/check-workspace.mjs). They cover startup, SSH clipboard behavior, file transfers and recovery, group checks, custom resource thresholds, scheduled alerts and recovery notifications, monitoring, Copilot permissions, approvals and Markdown. The tests use fixture data and simulated SSH and model operations.

```sh
npm run test:workspace
```

```sh
npm run notices
npm run privacy:check
npm run dist
npm run release:check
npm run release:rehearse
```

Live integration scripts under `scripts/` are opt-in. They may use your account quota or connect to a server; read the script and provide explicit test inputs. CI runs unit tests/build/privacy checks; the release workflow also builds distributable assets and creates a draft for tagged versions. SSH tests use `TEST_SSH_HOST`, `TEST_SSH_USER`, `TEST_SSH_KEY` or explicit CLI arguments; they never contain a real endpoint.

## Privacy and security

- Local account authentication, server inventory, private keys, attachments, run history and exports are **not part of this repository or release**.
- Application data lives in your OS application-data directory under `serverloom` and is separate from the portable installation. NodeTern does not silently import another application's login data.
- Prompts, selected attachments and tool results may be sent to your model provider. Do not paste secrets into chat.
- General manual `servers_exec` can change remote systems. A local read-only sandbox does not sandbox a remote SSH account. Use restricted server accounts and review requested changes.
- Host-key verification is strict. Scheduled arbitrary commands require approval; fixed read-only tasks reject them. Interrupting SSH does not guarantee remote-process termination or rollback.
- The scheduler is a desktop background process, not a Windows service. Interrupted runs are recorded and never automatically replayed.
- Encrypted exports may include private keys **only when explicitly selected**; protect the file and passphrase accordingly.

See [SECURITY.md](SECURITY.md) for reporting guidance and [Beta validation](docs/beta.1.md) for tested scope and limitations.

## License

NodeTern is MIT licensed. Codex is distributed separately under its upstream Apache-2.0 license. Electron and other dependencies retain their own licenses; copies/notices are included in `resources/third-party` and the portable distribution. No ownership of third-party components is claimed.
