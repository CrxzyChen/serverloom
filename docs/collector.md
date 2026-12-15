# ServerLoom Collector 首轮交付

当前采集器源码版本为 `0.1.0-alpha.6`，查询协议 1，数据库结构 2，配置结构 1。

安装器支持 systemd 219 及以上版本。安装时先启用再启动服务，停用与卸载时先停止再禁用服务，兼容不支持 `--now` 的版本。启用或启动失败均触发回退。

systemd 219–234 使用 `ProtectSystem=full` 和 `MemoryLimit`。安装器显式创建数据目录并设置专用账户权限，`RuntimeDirectory` 在重启后重建查询目录。235 及以上版本另启用 `StateDirectory`、`ProtectSystem=strict`、`ProtectKernelTunables`、`ProtectControlGroups`、`MemoryMax` 和 `TasksMax`。旧版兼容测试使用隔离的命令替身，覆盖参数检查、目录权限和失败回退。

桌面版 `0.11.0-alpha.12` 的原始发布包内置 `0.1.0-alpha.5`。采集器 `0.1.0-alpha.6` 修复内存历史请求在 128 字节边界触发查询连接重置的问题。指标目录改为按现有索引读取各精度的首尾时间，避免对整库分组和排序。协议、数据结构和配置保持兼容。同一指标和实体的单位与类型需保持稳定。

若服务器已升级到 `0.1.0-alpha.6`，桌面版 alpha.12 仍可查询。该版的保存配置操作会一并安装内置采集器，防降级检查会阻止这次写入。需要调整采集间隔或存储预算时，请使用包含同版或更新采集器的客户端。

## 安装与巡检排障

- SSH 私钥用于登录选定的账户。安装需要在系统目录写文件并管理 systemd 服务。普通账户可以在目标机执行 `sudo -n true` 检查免交互授权。若提示需要密码，应由管理员在该机终端完成验证。不要向聊天或终端日志写入密码。
- 旧服务停止较慢时，安装阶段最多等待 4 分钟。超时意味着客户端未确认最终状态。先刷新监控并核对运行版本、服务状态和最新采样，再决定是否重试。不要同时发起第二次安装。
- 当多台服务器同时显示 **时钟待核对**，先检查本机时间同步，再分别对照服务器的当前时间和最后采样时间。时间偏差超过 5 秒且采样时间在未来时，客户端会等待时间恢复再判断健康状态。
- 采集器报告 `low_disk_space` 时，可用 `df -h /var/lib/serverloom-collector` 核对普通账户可用空间。预留给管理员的空间可能仍然存在。排查数据目录和系统日志的占用，恢复余量后确认采样时间连续推进。间断期间的历史不会补写。

## 产品行为

每台 Linux 服务器独立采集和存储，PC 通过已有 SSH 查询。无需监控中心、Codex runtime 或公网监听端口。关闭客户端、关闭监控 Tab 或断开 SSH，不会停止服务器采集。

服务器工作台 → 网络监控 → 安装并启用 → 确认配置并安装。用户需要 root 或已经配置好的免交互 sudo；程序不会写入 sudoers，也不接收 sudo 密码。查询使用当前 SSH 账户，安装器将该账户加入只读查询组 `serverloom-monitor`，随后重新 SSH 连接使组权限生效。查询组可读取该服务器全部监控指标，第一版没有租户隔离。

采集器安装到 `/usr/local/lib/serverloom-collector/collector`，配置位于 `/etc/serverloom-collector/config.json`，数据位于 `/var/lib/serverloom-collector`，查询 socket 位于 `/run/serverloom-collector/query.sock`。运行账户为 `serverloom-collector`。基础模块无 root 权限或 Linux capabilities。

设置支持采集间隔、存储预算、安装内置版本、启动、停止、取消开机启动及卸载；首轮 UI 默认启用两个模块。配置文件支持按模块启停。卸载需确认具体程序/服务文件清单，检查安装标记及规范路径后只删除这些文件，保留配置、历史、账户和组。首轮没有“一键删除全部历史”操作。安装上传的临时文件保留用于诊断，不自动递归删除任何目录。

页面提供安装引导、实时模式、1 小时/24 小时/7 天/30 天历史、网卡切换、采集健康、模块状态和已记录流量。当前页面保留上次查询结果，连接失败明确标为旧数据。关闭客户端后不会保留监控曲线缓存。

**多服务器巡检** 只探测安装状态和读取 `status`。进入单机监控后才查询完整指标目录和历史。点 **对照系统指标** 时，主进程按相同起止时间读取 `system.load1`、`system.load5`、`system.load15`、`system.MemAvailable` 与 `system.MemTotal`，在本地筛查异常。可先审阅固定摘要，确认后交由独立的只读会话诊断。选择目标、阈值、时效和发送范围见[工作台使用指南](workspace.md)。

## 架构与扩展合同

`collector/core.go` 定义 `Module`，`modules.go` 包含首批网络与系统模块，`storage.go` 统一管理历史、基线、迁移和聚合，`main.go` 管理服务、socket 与查询。模块只返回指标，不能直接操作数据库或实现任意命令执行。

增加模块步骤：

1. 实现 `Name()` 和 `Collect(context.Context)`，注册到配置校验及服务模块工厂。
2. 声明稳定指标名、单位、实体、类型和身份字段。网卡实体名称用于展示，identity 用于区分接口重建。
3. 收集系统原始数据并返回指标；累计计数使用 uint64，先做整数差值再转为速率，避免大累计值浮点相减。
4. 遵守取消信号和有界读取，控制每轮输出量。当前内置模块顺序采样、捕获 panic，失败不提交该模块的数据。2 秒 context 是协作超时，并不能强行中断任意阻塞的第三方代码；第三方动态插件不在首轮范围。
5. 用故障、计数重置、数据缺失和独立模块测试证明兼容性，再添加相应客户端展示。

首轮 system 模块采集负载均值、总内存和可用内存，证明新模块复用核心链路。负载不冒充 CPU 利用率。network 模块通过 Linux sysfs 读取各接口的字节、包、错误、丢弃和状态；读取不到字段时报告模块不可用。优先保证明确的接口级统计，不抓包、不保存连接明细、不提供进程带宽归因。

## 最新资源快照

自 `0.1.0-alpha.4` 起，`status` 的 `capabilities` 包含 `resources.v1`。桌面端沿用同一条状态查询。快照保存在服务进程内，采样事务成功提交后才发布。没有有效快照时 `resources` 为 `null`，缺测字段省略，真实的零值正常返回。桌面端检查 `resources.sampledAt` 与 `lastSample` 一致，并检查时间、存储错误和对应模块的状态。仅提供快照的旧版仍可用于阈值告警。

| `resources` 字段 | 来源和换算 |
| --- | --- |
| `sampledAt` | 本次采样的 Unix 秒 |
| `cpuPercent` | `/proc/stat` 的总 CPU 行，相邻采样中 user、nice、system、irq、softirq 的增量之和除以前八项增量之和，再乘 100。分子排除 idle、iowait 和 steal，guest 两项已包含在前两项中。首次启动、重启、计数回退或长断档后重新建立基线。 |
| `memoryPercent` | `/proc/meminfo` 中 `100 × (MemTotal − MemAvailable) / MemTotal`，可用内存缺失或越界时留空。 |
| `disks[]` | 每个 `mount` 的 `usedPercent` 为 `100 × 已用块 / (已用块 + 普通用户可用块)`。检查根目录和挂载表中受支持的本地文件系统，按设备去重，不遍历文件。 |
| `network[]` | 按网卡 `name` 返回 `rxBytesPerSecond` 和 `txBytesPerSecond`。沿用历史计算的有效速率，排除 `lo`。桌面端除以 125,000 得到 Mbps，两个方向分别取峰值。 |
| `diskPartial`、`networkPartial` | 各类型最多返回 64 个设备，读取受限时标记覆盖不完整。桌面端还会逐方向检查速率缺失。有效高值仍可触发，缺测不能确认恢复。 |

计数器与内存字段定义参见 [Linux 内核 /proc 文档](https://docs.kernel.org/filesystems/proc.html)。文件系统空闲块与可用块的区别见 [statfs(2)](https://man7.org/linux/man-pages/man2/statfs.2.html)。桌面端的阈值、更新与恢复策略见[自定义资源告警](workspace.md#自定义资源告警)。

### 资源历史

`0.1.0-alpha.5` 增加 `resources.history.v1`。三类使用率和现有流量计数器在同一事务中写入，沿用既有保留策略、协议 1 和结构 2。更新客户端后，仍需在每台主机手动确认升级。不会补写旧时段。

| 历史指标 | 实体 | 单位 |
| --- | --- | --- |
| `system.cpu_percent`、`system.memory_percent` | `host` | 百分比 |
| `filesystem.used_percent` | `mount-` 加挂载点 UTF-8 字节的 SHA-256 小写十六进制摘要 | 百分比 |
| `network.rx_bytes`、`network.tx_bytes` | 网卡名 | 桶内总字节，速率为字节每秒 |

桌面端从当前快照或原告警取得挂载点，在本机计算查询标识。指标目录和历史表使用摘要，常见挂载点仍可能通过猜测匹配。资源图表显示桶内均值、峰值和样本数，缺失区间留空。百分比指标的 `coverageSeconds` 固定为 0，不能用样本计数替代网络有效覆盖时间。查询固定到原指标、实体和起止时间，一次最多返回 300 点。

## 数据语义

- 时间戳为 UTC Unix 秒，界面按客户端时区展示并携带明确查询范围。
- 速率由计数器差值/服务器单调时间间隔计算。基线与历史在同一 SQLite 事务中提交，服务重启可以继续比较。
- 服务器重启、网卡身份变化、计数归零、倒退/大幅跳变的系统时间、长采样断档均生成无效点，图表不跨断档连接。
- 首轮对长断档采取保守策略：不把累计增量分配给未知时间桶。因此区间流量只表示已完整记录的增量，不宣称恢复了全部流量。
- 每个指标分别保存 5 秒、1 分钟和1 小时桶，保留48小时、30天、365天。较慢采样仍按实际时长计算，不补造5秒样本。
- 聚合保存增量/值之和、权重、峰值、样本数和无效数。计数器平均值按有效覆盖秒数加权，gauge 按样本数平均。
- 按指标和实体检查实际保留的时间桶。预算提前淘汰高精度数据时，整个区间选用仍覆盖起始数据的最细一级，避免重复计数。按桶起点选取数据，部分边界流量为近似值，分钟和小时峰值仅代表采样峰值。
- 从查询范围内的首个对齐桶开始聚合，最多返回 `maxPoints` 个点。计数器的 `coverageSeconds` 为实际记录的有效秒数，缺失或全部无效的区间显示为未知。图表使用采集间隔和聚合步长判断断档，刷新失败时标注缓存的网卡和时间范围并暂停区间分析。
- 每块网卡独立展示，不把物理接口和 Docker/bridge 重复汇总。网卡流量不代表供应商计费流量。

## 存储与资源限制

SQLite 单写入者、WAL、FULL 同步；查询经本机服务返回，PC 不复制运行中的数据库。启动检查版本，拒绝未知的未来结构。结构迁移前通过 `VACUUM INTO` 生成一致性备份，DDL 在事务中提交。

默认1 GiB预算；数据库页上限取预算的75%，为WAL和元数据留余量。每分钟清理过期记录；接近预算时优先淘汰最旧高精度记录、回收空闲页并checkpoint。磁盘可用空间低于64 MiB时暂停写入并暴露错误。预算是数据库管理预算，不是整个操作系统目录的硬配额；迁移备份、安装暂存、旧程序和journald日志不计入该预算。对现有大型数据库调低预算不会立即抹除历史，也不保证瞬时缩到目标大小。

systemd 服务配置 128 MiB 内存和 10% CPU 配额。235 及以上版本还设置 32 个任务的上限。服务使用本机 Unix 套接字，无公网监听。具体性能需在目标服务器验证。客户端查询每15秒一次，一次刷新共用一个SSH连接；隐藏视图暂停查询。

## 查询协议

通过 SSH 启动固定命令 `/usr/local/lib/serverloom-collector/collector query`，JSON 请求经 stdin 传入，不拼入远程 shell。

```json
{"protocol":1,"op":"status"}
```

```json
{"protocol":1,"op":"catalog"}
```

```json
{"protocol":1,"op":"history","from":1700000000,"to":1700003600,"metric":"network.rx_bytes","entity":"eth0","maxPoints":300}
```

返回 envelope 为 `{protocol,ok,data,error}`。status 包含版本、协议、结构、配置、模块健康和最近采样；catalog 返回实际采到的指标/单位/实体/类型和时间边界；history 返回分辨率、查询步长及点集。

协议1只接受status、catalog和history，不接受任意SQL或命令。请求≤4 KiB、历史≤366天、请求点数≤1000、最多8个并发socket请求、连接读写超时。客户端进一步限制为300个目标点和256 KiB响应；超限明确报错。

`servers_monitor_query` 为Copilot提供同一只读接口，Agent、Plan以及授权服务器范围内的只读定时任务均可用。不会通过该工具安装采集器或改变配置。返回给模型的状态会移除新增的 `resources` 快照。

## 版本与升级

程序版本、查询协议、数据库结构、配置版本分别管理。新增兼容字段保持协议主版本；删除/更改语义时提升协议版本。先能力发现，再决定客户端功能。

客户端携带Linux amd64/arm64程序和安装脚本，构建时生成SHA-256清单。安装前验证本地产物，上传后复核哈希；不在远端执行在线下载脚本。SHA-256用于完整性检查，不单独提供发布者身份认证；当前可信边界是客户端安装包，独立签名分发属于后续发布能力。

同结构版本升级：先验证新程序与配置，备份旧程序/配置，停止服务，替换，启动并查询健康；失败恢复旧程序和配置，并恢复原先运行状态。拒绝降级。涉及不同数据库结构的自动部署会提前停止在检查阶段，必须新增并测试专用数据迁移/恢复流程后才能放行；不可用“只换回旧程序”冒充跨结构回滚。

首装失败保留诊断文件并取消开机启动。服务查询失败与“未安装”分开处理；停止服务后仍能从设置中启动和修复。

## 构建与验证

```text
npm run collector:test
go -C collector mod download all
npm run collector:build
npm test
npm run build
node scripts/smoke-monitor.mjs
node scripts/smoke-inspection-watch.mjs
node scripts/smoke-resource-alerts.mjs
npm run privacy:check
```

Linux实际进程测试：`python3 scripts/test-collector-linux.py <Linux程序路径>`。
安装回退隔离测试：`python3 scripts/test-collector-installer.py collector/install.sh`。
systemd权限测试（仅用于测试机，管理员运行）：`python3 scripts/test-collector-systemd.py <Linux程序路径>`。它使用随机命名的临时unit和专属临时目录，停止自己创建的服务，不操作实际采集器服务。

Windows Go单元测试覆盖存储和协议；Linux集成覆盖真实指标、断开客户端仍采集、服务重启、数据库完整性。Electron测试采用真实窗口/IPC和模拟远程响应验证交互，不将其描述为真实服务器部署。ARM64交叉构建不等于ARM64设备运行验收。

桌面端可通过[定时巡检](workspace.md#定时巡检和后台通知)只读查询多个采集器的 `status`，按模块的 `collectedAt` 和资源的 `sampledAt` 区分采样周期，确认异常与恢复并在本机通知。查询失败不能推断服务器宕机。桌面端完全退出时只保留服务端采集。

在 PowerShell 中设置 `$env:SERVERS_WATCH_WALL_CLOCK='1'` 后运行 `node scripts/smoke-resource-alerts.mjs`，可用四个真实的一分钟周期验证窗口关闭到托盘后的首次告警、去重、恢复确认与通知。该测试使用隔离数据、模拟服务器和拦截的桌面通知。

后续可评估 TCP 连接趋势、网络质量探测、按时间段应用不同阈值、Webhook、长期流量账期、Docker 或服务模块和外部离线探测。
