# Salt Enhancement

为 Salt Player for Windows（SPW）提供易用性增强。各项功能默认关闭，可在插件配置中独立开启。

## 安装

1. 在 SPW 的「设置 → 创意工坊」中导入 `.spmod` 文件。
2. 按需授予权限并启用 Salt Enhancement。音乐库和侧栏增强需要 Hook 权限，快捷键需要「允许注册快捷键」权限。
3. 打开插件配置，选择需要的功能。

## 音乐库

在插件配置中按需打开以下选项，再用 SPW 导入文件或重新扫描目录。两个开关可以独立使用。

| 选项 | 新增文件后缀 |
| --- | --- |
| 扩展音频格式 | `mp1`、`mp2`、`mpa`、`wma`、`m4b`、`m4r`、`alac`、`adts`、`oga`、`aifc`、`wave`、`bwf`、`rf64`、`amr`、`3ga`、`mka` |
| 导入纯音频 MP4 和 M4S | `mp4`、`m4s`。跳过含视频轨的文件和无法独立播放的分片。 |

**扩展音频格式** 还会在 SPW 无法打开 Apple Lossless 音频时尝试随播放器提供的 ALAC 解码器，包括常见的 `.m4a` 文件。

插件直接播放原文件，无需转码。能否导入取决于文件中的音频编码和本机解码能力。插件会检查时长并试读音频，读不到标签时用文件名作为标题。受加密保护的平台下载文件不支持导入。

关闭选项不会移除已入库的曲目。需要补充解码的曲目请保持对应选项开启。

## 键盘快捷键

打开 **提供更多快捷键**，重新启用插件或重启 SPW，再到「设置 → 键盘快捷键」中分配应用内或全局快捷键。新增操作默认不绑定按键。关闭开关后，这些操作立即停用。

- **播放**　单独播放或暂停、回到曲首、快进或快退 30 秒、切换或直接指定播放模式。可按 0.1 倍调速或恢复原速。
- **歌词**　跳到上一句、当前句或下一句的开头，切换桌面歌词是否显示下一句。按句跳转需要带时间轴的歌词。
- **界面**　切换窗口置顶、侧栏和浮动胶囊迷你播放条，收起播放页，直达音轨、专辑、艺术家、文件夹、音效、设置、创意工坊或键盘快捷键页面。

## 导航

**收起侧栏时保留图标**　开启后，点击 SPW 的侧栏按钮会将侧栏收成一列图标。可以滚动列表、直接点击图标切换页面，再次点击侧栏按钮可查看完整名称。关闭此选项后，收起侧栏会将其完全隐藏。

**纯色线条图标**　按图标的轮廓和内部色块边界重绘侧栏图标，线条颜色跟随主题。使用 SPW 标准侧栏布局的插件入口也会生效，歌单封面保持原样。可单独开启，也可与「收起侧栏时保留图标」一起使用。

## Windows 媒体控制

Steam 版在 Windows 媒体控制卡片中显示「未知应用」或缺少图标时，开启 **修复 SMTC 应用名称和图标**。微软商店版无需开启。歌曲信息、播放状态和媒体按键仍由椒盐处理。

> [!IMPORTANT]
> 从 [SPW SMTC Fix](https://github.com/GaBoron/SPW-SMTC-Fix) 迁移时，先在创意工坊停用独立插件并重启椒盐，再开启本功能。请保留 `%LOCALAPPDATA%\spw-smtc-fix` 中的恢复记录和原始快捷方式备份。

修复会为当前用户登记应用名称和图标，并复用开始菜单中的椒盐快捷方式。Steam 的 `.url` 入口会暂时换成同名 `.lnk`，没有入口时会创建一个。已固定到任务栏的图标可能需要重新固定。

手动开启并完成修复后，点击「知道了」关闭提示。请完全退出椒盐，再从 Steam 打开并播放一首歌，检查媒体卡片是否显示 **Salt Player for Windows** 和椒盐图标。插件不会主动重启椒盐。正常退出和更新插件会保留修复，下次加载时不再弹窗。

关闭开关或停用、删除插件时，会尝试还原注册值和原始入口。若快捷方式被其他程序改动，插件会保留现有文件和恢复记录。请通过创意工坊停用插件，直接移除插件文件会跳过还原。

## 从源码构建

使用 JDK 25，在 Windows 上运行 `.\gradlew.bat plugin`。插件包位于 `build/libs/`。

当前适配 SPW 1.20.0。将下面的路径替换为 SPW 安装目录下的 `app` 文件夹，即可检查快捷键、侧栏布局和 SaltUI 重启弹窗。

```powershell
.\gradlew.bat check "-PspwApp=D:\SteamLibrary\steamapps\common\Salt Player for Windows\app"
```

将 `check` 换成 `checkAudio` 可验证音频 Hook、解码和纯音频筛选。测试需要 PATH 中的 FFmpeg，会在系统临时目录生成样本并输出目录路径。

将 `check` 换成 `identityCheck` 可单独验证 Windows 身份修复和撤回。测试使用临时目录和独立的当前用户注册表测试项，不操作椒盐的真实快捷方式。

插件通过 [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api) 接入宿主。侧栏交互参考了微软 [NavigationView 的紧凑模式](https://learn.microsoft.com/windows/apps/design/controls/navigationview#leftcompact)。SMTC 功能改编自 GaBoron 的 [SPW SMTC Fix v0.1.1](https://github.com/GaBoron/SPW-SMTC-Fix/tree/v0.1.1)，保留其 [MIT 许可](src/main/resources/META-INF/LICENSE-SPW-SMTC-Fix.txt)。
