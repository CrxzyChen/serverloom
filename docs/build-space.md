# NodeTern 本地构建与空间复核

Windows PowerShell 7.2 以上版本在仓库根目录执行。安装说明见[桌面工作台](workspace.md)和[Android 构建与测试](../android/README.md)。

## 选择构建盘

两个 PowerShell 构建入口都按以下顺序选择工作目录。参数 `-WorkDir` 指定本次新目录，环境变量 `NODETERN_BUILD_ROOT` 指定多个构建共用的上级目录。都未指定时，优先选择 `F:\NodeTernBuilds`，没有 F 盘时才采用 `%LOCALAPPDATA%\NodeTernBuilds`。

| 构建阶段 | 所在卷最低可用空间 |
| --- | ---: |
| 独立 Windows 构建目录 | 8 GiB |
| 独立 Android 构建目录 | 12 GiB |
| 现有工程直接执行 `npm run dist` | 4 GiB |

以上为启动检查，实际占用随依赖、缓存、系统临时文件和测试规模变化。盘符已存在但空间不足时，脚本会停止并报告可用量。可显式选择另一卷，原有文件保持不变。直接运行 `npm run dist` 会在当前检出目录打包。需要把构建移至独立目录时，使用下面的 PowerShell 入口。

```powershell
$desktop = node scripts/build-space.mjs plan desktop
if ($LASTEXITCODE) { throw 'Windows 构建空间不足' }
& ./scripts/build-desktop.ps1 -WorkDir $desktop
$android = node scripts/build-space.mjs plan android
if ($LASTEXITCODE) { throw 'Android 构建空间不足' }
& ./scripts/build-android.ps1 -WorkDir $android
```

- `plan` 只检查路径和可用空间，不创建目录。实际构建还会核对目标不存在、位于项目外部且路径只含 ASCII 字符。
- Windows 默认按锁文件安装依赖。若当前检出已经用同一份锁文件安装依赖，可加 `-UseInstalledDependencies`。构建会核验内置运行库、重建 Linux 采集器、运行自动化测试、生成安装包和便携包，并在回环环境演练更新。发布始终关闭。隔离工作流还可在这份构建目录中运行 `npm run test:workspace`。
- Android 示例默认生成未签名测试包。签名流程见 [Android 开发说明](../android/README.md)。签名身份留在原有位置，构建目录只保存输出和中间文件。
- 两个入口都把临时文件放在工作目录。若已指定 Go 缓存，沿用其位置。系统用户目录、Gradle 共享缓存、已安装的 SDK 和模拟器不会被迁移。模拟器单独使用 `ANDROID_AVD_HOME` 指定测试位置。

## 生成复核清单

```powershell
npm run build:review -- $desktop
npm run build:review -- $android
```

也可给出同时包含 `desktop`、`desktop-final`、`signed`、`signed-release` 或 `signed-final` 的本轮工作目录绝对路径。工具只报告可重建的依赖、前端输出、解包目录以及 Gradle 中间文件。它不会删除文件。遇到盘符根目录、工程检出、链接、包含链接或无法核实的目录会拒绝检查或单独标明。

数字为文件逻辑大小，实际可释放量受分配单元、压缩和缓存影响。安装包、版本归档、模拟器、测试状态、签名材料、未知目录和共享缓存不列为清理候选。复核前先确认构建与测试已结束，检查成品和校验清单。保留需要继续调试的目录。
