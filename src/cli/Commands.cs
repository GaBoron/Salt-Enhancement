using System;
using System.Collections.Generic;
using System.Text;
using System.Text.RegularExpressions;

// Resolve aliases locally so help works without a running player. Only canonical names cross the pipe.
internal static class Commands
{
    private static readonly Dictionary<string, string> Names =
        new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
    private static readonly StringBuilder Guide = new StringBuilder();
    private static readonly Regex Compact = new Regex(@"^([a-zA-Z\u4e00-\u9fff]+)([+-]?[0-9][0-9:.%]*)$");

    static Commands()
    {
        Guide.AppendLine("spw <命令> [参数]    在 Salt Enhancement 的「命令行」中开启「允许命令行控制」");
        Guide.AppendLine("每行同组命令可互换，英文不区分大小写。示例  spw pp   spw v+5   spw j1:30   spw x1.25");
        Add("help -h --help h ? 帮助", "显示帮助");
        Add("install 安装", "为当前用户安装或更新 spw，必要时追加用户 PATH");
        Add("install-status 安装状态", "查看当前用户的客户端位置和 PATH 状态");
        Add("uninstall 卸载", "从插件目录运行，卸载当前用户的命令行工具");
        Add("status s now info 状态 正在播放", "读取 JSON 状态");
        Add("play p resume 播放 继续", "继续播放，带曲库 ID 时点播");
        Add("pause pa 暂停", "暂停");
        Add("toggle pp t playpause play-pause 切换", "切换播放或暂停");
        Add("stop st 停止", "停止播放");
        Add("previous prev b back 上一首 上首", "上一首");
        Add("next n 下一首 下首", "下一首");
        Add("seek j jump 进度 跳转", "秒、分:秒、百分比或相对秒数，如 90、1:30、50%、+10、-5");
        Add("seek-start restart home 重播 曲首", "回到曲首");
        Add("seek-back-30 rw 快退", "快退 30 秒");
        Add("seek-forward-30 ff 快进", "快进 30 秒");
        Add("volume vol v 音量", "查询或设置播放器音量，如 50、+5、-5（0–100）");
        Add("mute 静音", "将播放器音量设为 0");
        Add("speed rate x 倍速 速度", "查询或设置倍速（0.5–4，最多两位小数）");
        Add("speed-up faster 加速", "提高 0.1 倍");
        Add("speed-down slower 减速", "降低 0.1 倍");
        Add("speed-reset normal 原速", "恢复原速");

        Guide.AppendLine("\n播放模式    直接输入或加 mode、m、模式 前缀，如 spw m r1");
        Add("cycle-mode cycle 切换模式", "切换模式");
        Add("sequential order seq 顺序 顺序播放", "顺序播放");
        Add("repeat-all loop ra 列表循环", "列表循环");
        Add("repeat-one repeat r1 单曲 单曲循环", "单曲循环");
        Add("shuffle random sh 随机 随机播放", "随机播放");

        Guide.AppendLine("\n曲库    需要「允许读取曲库」");
        Add("search find q f 搜索 搜歌", "按歌名、歌手或专辑搜索，返回最多 20 首的 JSON 数组");
        Add("play-next pn 插播", "将指定曲库 ID 插到下一首");
        Add("enqueue add en 入队", "将指定曲库 ID 加到队尾");

        Guide.AppendLine("\n歌词");
        Add("lyric line l 当前歌词", "输出当前歌词");
        Add("lyrics ly 歌词", "输出整首歌词，可选 text、lrc、elrc 或 ttml");
        Add("previous-lyric pl 上一句", "跳到上一句");
        Add("current-lyric cl 当前句", "回到当前句开头");
        Add("next-lyric nl 下一句", "跳到下一句");
        Add("desktop-lyrics dl 桌面歌词", "切换桌面歌词，或指定 on、off、开、关");
        Add("toggle-next-line 双行", "切换桌面歌词下一句");

        Guide.AppendLine("\n窗口");
        Add("show 显示", "显示主窗口");
        Add("hide 隐藏", "隐藏主窗口");
        Add("toggle-topmost top pin 置顶", "切换置顶");
        Add("toggle-sidebar sidebar sb 侧栏", "展开或收起侧栏");
        Add("toggle-floating-bar mini 迷你", "切换浮动胶囊迷你播放条");
        Add("collapse-player collapse 收起", "收起播放页");

        Guide.AppendLine("\n页面    直接输入或加 open、o、打开 前缀，如 spw o settings");
        Add("open-tracks tracks 音轨", "打开音轨");
        Add("open-albums albums 专辑", "打开专辑");
        Add("open-artists artists 歌手 艺术家", "打开艺术家");
        Add("open-folders folders 文件夹", "打开文件夹");
        Add("open-effects effects eq 音效", "打开音效");
        Add("open-settings settings cfg 设置", "打开设置");
        Add("open-workshop workshop 创意工坊", "打开创意工坊");
        Add("open-shortcuts shortcuts keys 快捷键", "打开快捷键设置");
        Guide.Append("\n退出码  0 成功   1 执行失败   2 参数错误   3 连接失败或超时");
    }

    private static void Add(string aliases, string usage)
    {
        var words = aliases.Split(' ');
        foreach (string word in words) Names.Add(word, words[0]);
        int width = aliases.Length;
        foreach (char ch in aliases) if (ch > 127) width++;
        Guide.Append("  ").Append(aliases).Append(' ', Math.Max(2, 41 - width)).AppendLine(usage);
    }

    public static string Help { get { return Guide.ToString(); } }

    public static string Parse(string[] args)
    {
        if (args.Length == 0) return "help";
        string command;
        if (!Names.TryGetValue(args[0], out command))
        {
            string prefix = args[0].ToLowerInvariant();
            if (args.Length == 2 && Names.TryGetValue(args[1], out command))
            {
                switch (prefix)
                {
                    case "mode": case "m": case "模式":
                        if (command == "sequential" || command == "shuffle" || command == "cycle-mode" ||
                            command == "repeat-one" || command == "repeat-all") return command;
                        break;
                    case "open": case "o": case "打开":
                        if (command.StartsWith("open-", StringComparison.Ordinal)) return command;
                        break;
                }
            }
            var match = Compact.Match(args[0]);
            if (args.Length == 1 && match.Success && Names.TryGetValue(match.Groups[1].Value, out command) &&
                (command == "volume" || command == "speed" || command == "seek"))
                return command + " " + match.Groups[2].Value;
            return null;
        }

        if (Array.Exists(args, String.IsNullOrWhiteSpace)) return null;
        if (command == "search" && args.Length > 1) return "search " + String.Join(" ", args, 1, args.Length - 1);
        if (args.Length == 1)
        {
            if (command == "search" || command == "play-next" || command == "enqueue" || command == "seek") return null;
            return command;
        }
        if (args.Length != 2 || Regex.IsMatch(args[1], @"\s")) return null;
        switch (command)
        {
            case "play": case "play-next": case "enqueue":
            case "volume": case "speed": case "seek": case "lyrics": case "desktop-lyrics":
                return command + " " + args[1];
            default:
                return null;
        }
    }
}
