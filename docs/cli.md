# 用 spw 控制 Salt Player for Windows

[返回项目首页](../README.md) · [功能与设置](features.md)

[安装与连接](#安装与连接) · [播放控制](#播放控制) · [曲库与队列](#曲库与队列) · [歌词](#歌词) · [窗口与页面](#窗口与页面) · [脚本调用](#脚本调用) · [退出码与排错](#退出码与排错)

## 安装与连接

1. 在 SPW 中[安装并启用 Salt Enhancement](../README.md#安装与权限)。在插件配置的「命令行」中开启 **允许命令行控制**，保持 SPW 运行。
2. 点击 **安装或更新命令行工具**，等待安装结果。若提示已添加到用户 PATH，请重新打开终端。
3. 在任意目录运行 `spw status`。收到包含 `playing` 和 `positionMs` 的 JSON 对象，就表示已连上播放器。

只想试用时可跳过安装，在已解压的插件目录中运行 `.\spw.exe status`。也可用压缩软件从 `.spmod` 根目录取出 `spw.exe`，用它的完整路径替换下文示例中的 `spw`。

### 谁能控制播放器

**允许命令行控制** 默认关闭。开启后，本机同一 Windows 账户下的其他桌面程序也能调用这些命令。插件通过本地命名管道接收请求，拒绝远程连接，不对每个程序单独弹窗授权。

| 授权状态 | 可用操作 |
| --- | --- |
| 仅开启命令行控制 | 播放、切歌、调音量和倍速、查询进度、读取歌词、切换窗口和页面 |
| 另授予「允许读取曲库」 | 在状态中读取当前曲目信息、搜索曲库、按 ID 点歌或入队 |

上述操作无需 Hook、注册快捷键或写入曲库的权限。只想禁止其他程序查曲库时，可以撤回读取权限，但这也会影响插件的播放位置记忆。要停止全部命令行控制，请关闭开关或停用插件。移除 PATH 中的 `spw.exe` 只会影响命令查找，仍有其他程序可以连接已开启的接口。

### 管理客户端

在插件配置的「命令行」中点击 **查看命令行工具安装状态**，可查看安装位置和 PATH 状态。提示「可更新」时，再次点击 **安装或更新命令行工具** 即可。点击 **卸载命令行工具** 可移除当前用户安装的客户端。这些操作都不会改变播放控制授权。

也可以在插件目录打开 PowerShell，使用以下命令。它们在 SPW 未运行时也可用。

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `help` | `-h`、`--help`、`h`、`?`、`帮助` | 查看全部命令。直接运行 `spw` 也会显示帮助 |
| `install` | `安装` | 为当前 Windows 用户安装或更新客户端 |
| `install-status` | `安装状态` | 查看安装状态，与当前运行的客户端比较 |
| `uninstall` | `卸载` | 从插件目录执行 `.\spw.exe uninstall`，卸载已安装的副本 |

安装程序会复用已在用户 PATH 中的 `%LOCALAPPDATA%\Programs\Salt Enhancement\bin` 或 `%USERPROFILE%\.local\bin`。如果两个目录都不在 PATH 中，会将客户端安装到前者并追加用户 PATH。遇到其他同名命令时会停止安装。

手动更新时，在**新版客户端所在目录**运行 `.\spw.exe install`。直接输入 `spw install` 会调用 PATH 中已有的版本。

卸载时只清理有安装记录、未被修改且没有其他工具使用的专用 PATH 项。已有的 `.local\bin`、手动添加的目录和旧版未记录来源的 PATH 项会保留。

## 播放控制

运行 `spw 命令 [参数]`。方括号表示可选参数，输入时省略括号。命令和别称可以互换，英文命令不区分大小写。比如 `spw next`、`spw n` 和 `spw 下一首` 的效果相同。

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `status` | `s`、`now`、`info`、`状态`、`正在播放` | 读取 [JSON 状态](#脚本调用) |
| `play [ID]` | `p`、`resume`、`播放`、`继续` | 不带参数时继续播放，指定曲库 ID 时立即点播 |
| `pause` | `pa`、`暂停` | 暂停播放 |
| `toggle` | `pp`、`t`、`playpause`、`play-pause`、`切换` | 在播放与暂停之间切换 |
| `stop` | `st`、`停止` | 停止播放 |
| `previous` | `prev`、`b`、`back`、`上一首`、`上首` | 上一首 |
| `next` | `n`、`下一首`、`下首` | 下一首 |

### 进度、音量和倍速

`seek`、`volume`、`speed` 及其别称支持把数值紧接在命令后面，如 `spw j1:30`、`spw v+5`、`spw x1.25`。

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `seek 位置` | `j`、`jump`、`进度`、`跳转` | 跳到指定时间或百分比，带正负号的时间表示相对跳转 |
| `seek-start` | `restart`、`home`、`重播`、`曲首` | 回到曲首 |
| `seek-back-30` | `rw`、`快退` | 快退 30 秒 |
| `seek-forward-30` | `ff`、`快进` | 快进 30 秒 |
| `volume [数值]` | `vol`、`v`、`音量` | 查询或设置播放器音量。可用 `+5`、`-5` 增减 5 个百分点 |
| `mute` | `静音` | 将播放器音量设为 0。恢复声音时请指定音量，如 `spw v20` |
| `speed [倍速]` | `rate`、`x`、`倍速`、`速度` | 查询或设置 0.5–4 倍速，最多两位小数 |
| `speed-up` | `faster`、`加速` | 提高 0.1 倍 |
| `speed-down` | `slower`、`减速` | 降低 0.1 倍 |
| `speed-reset` | `normal`、`原速` | 恢复 1 倍速 |

- `spw seek 90` 和 `spw j1:30` 都跳到 1 分 30 秒。秒数最多保留三位小数，如 `spw j1:30.250`。
- `spw j-5` 后退 5 秒，`spw j+10` 前进 10 秒。超出曲目范围时停在曲首或曲尾。`spw j50%` 跳到曲目中点。
- `spw v5` 把音量设为 5%，`spw v+5` 则在当前音量上增加 5 个百分点。音量范围是 0–100 的整数，不改变 Windows 系统音量。

### 播放模式

可直接输入模式，也可加 `mode`、`m` 或 `模式` 前缀。`spw repeat-one`、`spw m r1` 和 `spw 模式 单曲` 都会开启单曲循环。

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `cycle-mode` | `cycle`、`切换模式` | 切换到下一种播放模式 |
| `sequential` | `order`、`seq`、`顺序`、`顺序播放` | 顺序播放到列表末尾 |
| `repeat-all` | `loop`、`ra`、`列表循环` | 循环播放列表 |
| `repeat-one` | `repeat`、`r1`、`单曲`、`单曲循环` | 循环当前歌曲 |
| `shuffle` | `random`、`sh`、`随机`、`随机播放` | 随机播放 |

## 曲库与队列

需要「允许读取曲库」权限。`spw q 歌名 歌手` 会按空白拆分关键词。每个词都要在歌名、歌手或专辑中匹配，多个词可以分布在不同字段中。搜索本身不会改变播放。

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `search 关键词` | `find`、`q`、`f`、`搜索`、`搜歌` | 返回最多 20 首匹配曲目 |
| `play-next ID` | `pn`、`插播` | 插到当前歌曲之后 |
| `enqueue ID` | `add`、`en`、`入队` | 加到队尾 |

将搜索结果的 `id` 传给 `spw play ID`、`spw pn ID` 或 `spw en ID`。这三种操作只接受曲库 ID。要直接打开本地文件，Steam 版可使用[打开方式和发送到](features.md#windows-集成)。

## 歌词

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `lyric` | `line`、`l`、`当前歌词` | 输出当前歌词。歌词空档可能没有结果 |
| `lyrics [格式]` | `ly`、`歌词` | 输出整首歌词，默认纯文本 |
| `previous-lyric` | `pl`、`上一句` | 跳到上一句开头 |
| `current-lyric` | `cl`、`当前句` | 回到当前句开头 |
| `next-lyric` | `nl`、`下一句` | 跳到下一句开头 |
| `desktop-lyrics [状态]` | `dl`、`桌面歌词` | 不带参数或传入 `toggle` 时切换。用 `on`、`开`、`1` 开启，用 `off`、`关`、`0` 关闭 |
| `toggle-next-line` | `双行` | 显示或隐藏桌面歌词的下一句 |

按句跳转需要带时间轴的歌词。`spw l` 只读取当前句，`spw cl` 会改变播放进度。整首歌词可选 `text` 或 `txt`（纯文本）、`lrc`、`elrc`（增强 LRC）和 `ttml`。例如 `spw 歌词 lrc` 会将 LRC 输出到终端。可保留的时间和副歌词信息见[歌词格式说明](features.md#提供更多歌词复制格式)。

## 窗口与页面

| 命令 | 别称 | 用途 |
| --- | --- | --- |
| `show` | `显示` | 显示主窗口 |
| `hide` | `隐藏` | 隐藏主窗口 |
| `toggle-topmost` | `top`、`pin`、`置顶` | 切换窗口置顶 |
| `toggle-sidebar` | `sidebar`、`sb`、`侧栏` | 展开或收起侧栏 |
| `toggle-floating-bar` | `mini`、`迷你` | 切换浮动胶囊迷你播放条 |
| `collapse-player` | `collapse`、`收起` | 收起播放页 |

打开页面时可直接使用下表中的命令，也可加 `open`、`o` 或 `打开` 前缀。例如 `spw settings`、`spw o cfg` 和 `spw 打开 设置` 都会打开设置页。

| 命令 | 别称 | 目标页面 |
| --- | --- | --- |
| `open-tracks` | `tracks`、`音轨` | 音轨 |
| `open-albums` | `albums`、`专辑` | 专辑 |
| `open-artists` | `artists`、`歌手`、`艺术家` | 艺术家 |
| `open-folders` | `folders`、`文件夹` | 文件夹 |
| `open-effects` | `effects`、`eq`、`音效` | 音效 |
| `open-settings` | `settings`、`cfg`、`设置` | 设置 |
| `open-workshop` | `workshop`、`创意工坊` | 创意工坊 |
| `open-shortcuts` | `shortcuts`、`keys`、`快捷键` | 键盘快捷键 |

## 脚本调用

其他程序可直接启动 `spw.exe`，将命令和参数分别传入，读取退出码和标准输出。重定向时使用 UTF-8。先检查退出码，再解析结果。播放控制成功时通常输出 `ok`，查询命令则返回数据。

### 读取播放状态

`spw status` 返回一个 JSON 对象。

| 字段 | 含义 |
| --- | --- |
| `playing` | 是否正在播放 |
| `positionMs`、`durationMs` | 当前进度和总时长，单位为毫秒 |
| `volume`、`speed` | 播放器音量百分比和倍速。没有当前曲目时，倍速可为 `null` |
| `libraryRead` | 插件是否已获得读取曲库权限 |
| `id`、`title`、`artist`、`album` | 曲库 ID、歌名、歌手和专辑。未获读库权限或无法取得当前曲目时为 `null` |

以下 Python 示例只查询状态，不改变播放。

```python
import json
import subprocess

result = subprocess.run(["spw", "status"], capture_output=True, text=True, encoding="utf-8")
if result.returncode:
    raise SystemExit(result.stderr.strip())

state = json.loads(result.stdout)
print(state["title"] or "未取得歌名", state["positionMs"] / 1000, "秒")
```

### 搜索并加入队尾

`spw search` 返回 JSON 数组。每项包含 `id`、`title`、`artist`、`album`，没有匹配时返回 `[]`。以下 PowerShell 示例会把第一个匹配项加入队尾，请先替换关键词。

```powershell
$result = spw search "歌名 歌手"
if ($LASTEXITCODE -eq 0) {
    $songs = $result | ConvertFrom-Json
    if ($songs) { spw enqueue $songs[0].id }
}
```

### 指定播放器实例

同一 Windows 用户默认连接一个 SPW 实例。需要区分多个实例时，在启动各实例前分别设置环境变量 `SPW_CLI_INSTANCE`。调用客户端的进程也要使用对应的值。名称最长 48 个字符，可用英文字母、数字、下划线和连字符。实例名仅用于选择连接目标。

## 退出码与排错

| 退出码 | 含义 | 处理方法 |
| --- | --- | --- |
| `0` | 成功 | 按命令类型读取标准输出 |
| `1` | 操作失败 | 查看标准错误。检查曲库权限、曲目是否可用、歌词是否有时间轴或安装目标是否冲突 |
| `2` | 参数无效 | 用 `spw --help` 核对命令和参数，检查数值范围及实例名 |
| `3` | 无法连接或通信失败 | 确认 SPW 正在运行、插件已启用且允许命令行控制。检查 Windows 账户及实例名是否一致 |

- **找不到 `spw`**　重新打开终端，用 PowerShell 的 `Get-Command spw -All` 检查解析到的路径。若客户端目录中的 `.\spw.exe --help` 可用，请检查安装提示和用户 PATH。
- **能看帮助但控制失败**　帮助可离线显示。用 `spw status` 检查与播放器的连接。
- **能控制播放但查不到歌名**　查看 `libraryRead`。如果为 `false`，请授予「允许读取曲库」权限。如果为 `true`，确认 SPW 当前播放的是曲库中可识别的歌曲。
- **命令超时**　播放器可能已执行操作。先检查当前状态或播放队列，再决定是否重试，避免连续切歌、重复入队或把开关切回原状。
