<p align="center">
  <img src="docs/assets/logo.svg" width="128" height="128" alt="Salt Enhancement 图标">
</p>

<h1 align="center">Salt Enhancement</h1>

<p align="center">Salt Enhancement 是 Salt Player for Windows（SPW）的增强插件。</p>

<p align="center"><a href="https://github.com/GaBoron/Salt-Enhancement/releases/tag/v0.3.0"><img src="docs/badges/release.svg" alt="v0.3.0"></a> <a href="#安装与权限"><img src="docs/badges/spw-121.svg" alt="SPW 1.21.0"></a> <a href="#功能索引"><img src="docs/badges/features.svg" alt="功能索引"></a> <a href="docs/cli.md"><img src="docs/badges/cli.svg" alt="命令行"></a> <a href="CONTRIBUTING.md"><img src="docs/badges/contributing.svg" alt="贡献指南"></a> <a href="THIRD_PARTY_NOTICES.md"><img src="docs/badges/notices.svg" alt="第三方声明"></a> <a href="LICENSE"><img src="docs/badges/mit.svg" alt="MIT"></a></p>

## 安装与权限

当前适配 **SPW 1.21.0**。所有功能默认关闭，可按需开启。

1. 在 SPW 的「设置 → 创意工坊」中导入 `.spmod` 文件。
2. 按下表授予所需权限，启用 Salt Enhancement。
3. 打开插件配置，选择需要的功能。

| SPW 权限 | 哪些功能需要 |
| --- | --- |
| 允许读取曲库 | 记住播放位置，以及通过命令行读取当前歌曲信息、搜索、点歌和入队 |
| 允许写入曲库 | 启动时自动刷新音乐库 |
| 允许注册快捷键 | 提供更多快捷键 |
| Hook | 字母索引、扩展音频导入、随机播放顺序、进度条平滑移动与歌词预览、自动测量平衡增益、音量弹窗设备选择、导航、迷你播放条、歌词复制、播放页常亮、检查插件更新、SMTC 歌词 |

## 功能索引

点击分组可查看[功能与设置](docs/features.md)中的对应说明。

| 分组 | 可以做什么 |
| --- | --- |
| [音乐库](docs/features.md#音乐库) | 启动时扫描音乐文件夹，按字母跳转，导入更多音频格式和纯音频 MP4、M4S |
| [播放](docs/features.md#播放) | 查看随机顺序，在进度条预览歌词，自动测量平衡增益，切换设备并记住音量，重启后恢复进度 |
| [键盘快捷键](docs/features.md#键盘快捷键) | 绑定应用内或全局快捷键，调速、跳到歌词句首、打开常用页面 |
| [导航](docs/features.md#导航) | 扩大播放页点击区域，收起侧栏时保留图标，切换纯色线条图标 |
| [迷你播放条](docs/features.md#迷你播放条) | 在右侧显示歌曲进度，滚动长标题，隐藏按钮时展开歌曲信息 |
| [播放页](docs/features.md#播放页) | 无歌词时居中封面，复制多种歌词格式，前台播放页保持常亮 |
| [命令行](docs/features.md#命令行) | 安装、更新或卸载 `spw`，用[命令和脚本](docs/cli.md)控制播放、搜索歌曲和读取歌词 |
| [Windows 集成](docs/features.md#windows-集成) | 开机自启动，在 Windows 媒体卡片中显示歌词 |
| [Steam 版独占](docs/features.md#steam-版独占) | 自启动时绕过 Steam、「打开方式」「发送到」和 SMTC 应用名称与图标修复 |
| [微软商店版独占](docs/features.md#微软商店版独占) | 检查本地插件的 GitHub 更新 |
