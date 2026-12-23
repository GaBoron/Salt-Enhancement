# 贡献指南

[项目首页](README.md) · [功能与设置](docs/features.md) · [命令行手册](docs/cli.md) · [第三方声明](THIRD_PARTY_NOTICES.md)

## 从源码构建

在 64 位 Windows 上准备 JDK 25。命令行客户端使用系统的 .NET Framework 4.x C# 编译器，构建脚本从 `%SystemRoot%\Microsoft.NET\Framework64\v4.0.30319\csc.exe` 调用它。

在仓库根目录打开 PowerShell，运行 Gradle Wrapper。

```powershell
.\gradlew.bat plugin
```

构建产物在 `build/libs/`。

- `salt-enhancement-<版本号>.spmod` 可直接导入 SPW 创意工坊。包内根目录包含 `spw.exe`。
- `spw.exe` 是同一份客户端。只改客户端时，可运行 `.\gradlew.bat buildCli`。要在本地试用，运行 `.\build\libs\spw.exe --help` 即可，无需安装到 PATH。

## 修改入口

| 要修改的部分 | 对应文件或目录 |
| --- | --- |
| 插件生命周期、开关和权限 | [EnhancementPlugin.kt](src/main/kotlin/dev/gaboron/enhancement/EnhancementPlugin.kt)、[配置菜单](src/main/resources/preference_config.json) |
| 命令名称、别称、安装及帮助 | [C# 客户端](src/cli) |
| 命令执行、曲库访问和本机通信 | [插件侧 CLI](src/main/kotlin/dev/gaboron/enhancement/cli) |
| 构建、依赖、插件清单和检查任务 | [build.gradle.kts](build.gradle.kts) |
| 回归检查与测试用的宿主替身 | [test/](test/) |

客户端将简写和中文别称转换成标准命令后再发送给插件。新增命令时，检查客户端帮助、插件侧参数校验和[命令行手册](docs/cli.md)是否一致。修改开关时，也请核对[功能与设置](docs/features.md)中的权限、启用条件和关闭后的行为。

## 运行检查

当前适配 SPW 1.20.0。将 `$app` 改为本机 SPW 安装目录中的 `app` 文件夹，其中应包含 `ffmpeg-x64.dll`。下列检查使用 SPW 的运行时文件，省略 `-PspwApp` 会跳过宿主相关任务。

```powershell
$app = 'D:\SteamLibrary\steamapps\common\Salt Player for Windows\app'
.\gradlew.bat check "-PspwApp=$app"
```

`check` 包含播放条与进度、设备选择与音量记忆、歌词复制、封面居中、播放页常亮、侧栏、快捷键、命令行、播放位置、曲库刷新、插件更新和 SMTC 检查。可将 `check` 换成单项任务，例如 `.\gradlew.bat checkCli "-PspwApp=$app"`。

| 任务 | 运行条件与检查范围 |
| --- | --- |
| `checkCli` | 在临时目录和独立的当前用户注册表测试项中验证安装、更新和卸载按钮。另用真实客户端和独立测试管道检查别称、参数、JSON 输出、权限和插件启停。曲库和播放操作使用模拟数据 |
| `checkAudio` | 单独运行。验证音频 Hook、解码和纯音频筛选。需在 PATH 中提供 FFmpeg，测试会在系统临时目录生成样本并输出目录路径 |
| `identityCheck` | 单独运行。验证开机自启动、「打开方式」「发送到」和 SMTC 修复的注册与撤回。使用随机文件后缀、临时目录和独立的当前用户注册表测试项，保留现有音频关联和快捷方式 |

涉及实际窗口、音频设备或播放队列的改动，还可将构建出的 `.spmod` 导入 SPW，开启对应功能并检查实际效果，再关闭功能确认行为恢复。反馈问题时，请附上 SPW 版本、发行渠道、相关开关、复现步骤和预期结果。
