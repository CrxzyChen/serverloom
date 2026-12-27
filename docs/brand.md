# NodeTern · 巡燕

![NodeTern 巡燕标志及系统图标](images/nodetern-brand.png)

Node 指服务器节点，Tern 指燕鸥。中文名「巡燕」取自巡检和飞行中的燕鸥。图形里，青色机翼与蓝色叉尾的夹角留出一个 `>`，对应 SSH 终端的提示符。

## 在哪里会看到新名字

| 入口 | 显示内容 |
| --- | --- |
| Windows 标题栏、关于与更新 | NodeTern 巡燕 |
| Windows 进程、安装和卸载 | `NodeTern.exe`、`NodeTern-Setup-<版本>-x64.exe`、`Uninstall NodeTern.exe` |
| Android 启动器 | 简体和繁体中文显示「巡燕」，其他语言显示「NodeTern」 |
| Android 首页 | NodeTern 巡燕 |
| Windows 告警转发器 | `NodeTern-Relay.exe` |

## 从 ServerLoom 升级

- **Windows**　先保存编辑内容并完全退出旧版，包括托盘进程。安装版沿用相同用户和原安装目录。便携版请解压到新的空目录，运行 `NodeTern.exe`。旧版与新版共用同一份配置，避免同时启动。
- **Android**　构建 103 与旧版使用相同应用 ID 和签名。直接覆盖安装。请保留旧应用和系统锁屏，卸载会清掉设备上的密钥。安装后可在设置中核对构建号。[安装包选择与配对](android-beta.2.md)
- **桌面告警**　如原来使用 Windows 转发器，先退出旧转发器，再用同一 Windows 账户运行新版。新进程能识别两代桌面程序。已配对设备继续使用原记录。
- **Linux 采集器**　服务名、数据库目录和查询协议不变。不必为此次改名重装采集器。

Windows 桌面数据仍在 `%APPDATA%\serverloom`。转发器保留 `%LOCALAPPDATA%\ServerLoom-Relay`。Android 包名是 `dev.serverloom.android`。原签名证书、密钥别名、连接包加密参数和 GitHub 仓库名保留旧标识。请勿手动改名或把这些目录放进公开发行包。

## 图标与字标

| 用途 | 色值 |
| --- | --- |
| 字标底色与深色单色版 | `#0B1321` |
| 深底主翼和叉尾 | `#32E2C6`、`#60B3FF` |
| 浅底主翼和叉尾 | `#008B79`、`#2672C8` |
| 深底字标 | `#F4F8FF` |

图形单独使用时应保留翼尖和叉尾。应用工具栏用透明标志，Windows 使用深海蓝 Veil 图标，16–32 px 使用简化稿。Android 启动图标分别提供浅色、夜间和系统单色资源，由系统裁切。通知图标仅保留单色轮廓。中英文并列时写作 **NodeTern · 巡燕**，英文保留两个大写字母。

## 从源码生成

[图形母版](../src/assets/servers-logo.svg)的 `tern`、`tail` 和 `monochrome` 路径分别用于翼身、叉尾和单色轮廓。[小尺寸母版](../src/assets/servers-logo-small.svg)用于小尺寸 ICO 和网页图标。[英文字标](images/nodetern-wordmark.svg)为矢量轮廓。修改母版后，在已安装依赖的仓库根目录运行下列命令。

```powershell
npm run brand:render
node --test tests/branding.test.cjs
npm run brand:kit
```

第一条命令生成桌面资源、Android 自适应图标入口及矢量标志。彩色前景 `veil_tern.png` 和无蒙版底图 `veil_glass.png` 是独立设计资源，存放在 `android/app/src/main/res/` 的 `drawable-xxxhdpi` 和 `drawable-night-xxxhdpi` 中。最后一条命令把深浅底、透明版、字标、图标、适配图层和品牌预览导出至 `artifacts/brand`。中英文组合的 SVG 依赖本地中文字体，需要固定字形时可直接用 PNG。

自适应图标以 108 dp 图层为基准，彩色翼尖距中心约 31.6 dp，落在直径 66 dp 的安全区内。尺寸和主题图标的约定见 [Android 自适应图标文档](https://developer.android.com/develop/ui/views/launch/icon_design_adaptive)。桌面端在取得单实例锁前设置数据与会话目录，相关接口见 [Electron 应用路径](https://www.electronjs.org/docs/latest/api/app#appsetpathname-path)。
