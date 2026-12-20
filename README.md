# Salt Enhancement

为 Salt Player for Windows（SPW）提供易用性增强。各项功能默认关闭，可在插件配置中独立开启。

## 安装

1. 在 SPW 的「设置 → 创意工坊」中导入 `.spmod` 文件。
2. 授予修改宿主界面（Hook）权限，启用 Salt Enhancement。
3. 打开插件配置，选择需要的功能。

## 导航

**收起侧栏时保留图标**　开启后，点击 SPW 的侧栏按钮会将侧栏收成一列图标。可以滚动列表、直接点击图标切换页面，再次点击侧栏按钮可查看完整名称。关闭此选项后，收起侧栏会将其完全隐藏。

## 从源码构建

使用 JDK 25，在 Windows 上运行 `.\gradlew.bat plugin`。插件包位于 `build/libs/`。

当前适配 SPW 1.20.0。检查本机版本的侧栏接口和布局时，将下面的路径替换为 SPW 安装目录下的 `app` 文件夹。

```powershell
.\gradlew.bat checkSidebar "-PspwApp=D:\SteamLibrary\steamapps\common\Salt Player for Windows\app"
```

插件通过 [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api) 接入宿主。侧栏交互参考了微软 [NavigationView 的紧凑模式](https://learn.microsoft.com/windows/apps/design/controls/navigationview#leftcompact)。
