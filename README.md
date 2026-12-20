# Salt Enhancement

为 Salt Player for Windows（SPW）提供易用性增强。各项功能默认关闭，可在插件配置中独立开启。

## 安装

1. 在 SPW 的「设置 → 创意工坊」中导入 `.spmod` 文件。
2. 授予修改宿主界面（Hook）权限，启用 Salt Enhancement。
3. 打开插件配置，选择需要的功能。

## 导航

**收起侧栏时保留图标**　开启后，点击 SPW 的侧栏按钮会将侧栏收成一列图标。可以滚动列表、直接点击图标切换页面，再次点击侧栏按钮可查看完整名称。关闭此选项后，收起侧栏会将其完全隐藏。

## Windows 媒体控制

Steam 版在 Windows 媒体控制卡片中显示「未知应用」或缺少图标时，开启 **修复 SMTC 应用名称和图标**。微软商店版无需开启。歌曲信息、播放状态和媒体按键仍由椒盐处理。

> [!IMPORTANT]
> 从 [SPW SMTC Fix](https://github.com/GaBoron/SPW-SMTC-Fix) 迁移时，先在创意工坊停用独立插件并重启椒盐，再开启本功能。请保留 `%LOCALAPPDATA%\spw-smtc-fix` 中的恢复记录和原始快捷方式备份。

修复会为当前用户登记应用名称和图标，并复用开始菜单中的椒盐快捷方式。Steam 的 `.url` 入口会暂时换成同名 `.lnk`，没有入口时会创建一个。已固定到任务栏的图标可能需要重新固定。

修复完成后，可选择「立即重启」或「稍后」。重启椒盐并播放一首歌，检查媒体卡片是否显示 **Salt Player for Windows** 和椒盐图标。正常退出会保留修复，状态完整时不再弹窗。

关闭开关或停用、删除插件时，会尝试还原注册值和原始入口。若快捷方式被其他程序改动，插件会保留现有文件和恢复记录。请通过创意工坊停用插件，直接移除插件文件会跳过还原。

## 从源码构建

使用 JDK 25，在 Windows 上运行 `.\gradlew.bat plugin`。插件包位于 `build/libs/`。

当前适配 SPW 1.20.0。将下面的路径替换为 SPW 安装目录下的 `app` 文件夹，即可检查侧栏布局和 SaltUI 重启弹窗。

```powershell
.\gradlew.bat check "-PspwApp=D:\SteamLibrary\steamapps\common\Salt Player for Windows\app"
```

将 `check` 换成 `identityCheck` 可单独验证 Windows 身份修复和撤回。测试使用临时目录和独立的当前用户注册表测试项，不操作椒盐的真实快捷方式。

插件通过 [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api) 接入宿主。侧栏交互参考了微软 [NavigationView 的紧凑模式](https://learn.microsoft.com/windows/apps/design/controls/navigationview#leftcompact)。SMTC 功能改编自 GaBoron 的 [SPW SMTC Fix v0.1.1](https://github.com/GaBoron/SPW-SMTC-Fix/tree/v0.1.1)，保留其 [MIT 许可](src/main/resources/META-INF/LICENSE-SPW-SMTC-Fix.txt)。
