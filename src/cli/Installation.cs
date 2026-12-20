using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using Microsoft.Win32;

[assembly: AssemblyProduct("Salt Enhancement CLI")]

internal static class Installation
{
    private static readonly StringComparer WindowsPath = StringComparer.OrdinalIgnoreCase;

    public static string Run(string action)
    {
        var home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (home.Length == 0 || local.Length == 0) throw new IOException("无法定位当前用户目录。");
        using (var mutex = new System.Threading.Mutex(false, @"Local\SaltEnhancement.CliSetup"))
        {
            try
            {
                if (!mutex.WaitOne(0)) throw new IOException("另一项命令行工具操作正在进行，请稍后重试。");
            }
            catch (System.Threading.AbandonedMutexException) { /* The previous process exited. */ }
            try
            {
                return Run(action, Registry.CurrentUser, home, local, NotifyEnvironmentChanged,
                    Environment.GetEnvironmentVariable("Path"),
                    Environment.GetEnvironmentVariable("Path", EnvironmentVariableTarget.Machine));
            }
            finally { mutex.ReleaseMutex(); }
        }
    }

    internal static string Run(string action, RegistryKey profile, string home, string local,
        Action notify, params string[] otherPaths)
    {
        var source = Assembly.GetExecutingAssembly().Location;
        var userBin = Path.Combine(home, ".local", "bin");
        var appBin = Path.Combine(local, "Programs", "Salt Enhancement", "bin");
        using (var key = profile.OpenSubKey("Environment", action != "install-status"))
        {
            var path = new UserPath(profile, key);
            var directories = path.Directories();
            var folder = directories.Contains(userBin) && !directories.Contains(appBin) ? userBin : appBin;
            var target = Path.Combine(folder, "spw.exe");
            bool inPath = directories.Contains(folder);
            bool installed = File.Exists(target);
            if (installed) CheckFile(target);

            if (action == "uninstall")
            {
                if (WindowsPath.Equals(source, target))
                    throw new IOException("请在插件设置中卸载，或从插件目录运行 .\\spw.exe uninstall。");
                if (installed) File.Delete(target);
                if (folder == appBin && path.RemoveOwned(appBin))
                {
                    notify();
                    return "已卸载 spw 并移除添加的 PATH 项，请重新打开终端。";
                }
                return installed ? "已卸载 spw，保留原有 PATH。" : "未安装 spw。";
            }

            directories.Add(folder);
            foreach (var extra in otherPaths) directories.UnionWith(UserPath.Parse(extra));
            CheckConflicts(directories, source, target);
            bool current = installed && File.ReadAllBytes(source).SequenceEqual(File.ReadAllBytes(target));
            if (action == "install-status")
            {
                if (!installed) return "未安装 spw。";
                var status = !inPath ? "未加入用户 PATH" : current ? "已加入用户 PATH" : "已加入用户 PATH，可更新";
                return status + "：" + target;
            }
            if (action != "install") throw new ArgumentException("未知安装操作。");

            if (!current) InstallFile(source, target);
            if (!inPath)
            {
                path.Append(folder);
                notify();
                return "已安装 " + target + "\n已添加到用户 PATH，请重新打开终端后运行 spw --help。";
            }
            return (current ? "已是当前版本 " : installed ? "已更新 " : "已安装 ") + target;
        }
    }

    private static void CheckConflicts(IEnumerable<string> directories, string source, string target)
    {
        foreach (var directory in directories)
        {
            foreach (var name in new[] { "spw.exe", "spw.com", "spw.cmd", "spw.bat", "spw.ps1", "spw" })
            {
                var file = Path.Combine(directory, name);
                if (WindowsPath.Equals(file, source) || WindowsPath.Equals(file, target)) continue;
                if (File.Exists(file)) throw new IOException("PATH 中已有同名命令：" + file);
            }
        }
    }

    private static void CheckFile(string target)
    {
        if ((File.GetAttributes(target) & FileAttributes.ReparsePoint) != 0 ||
            FileVersionInfo.GetVersionInfo(target).ProductName != "Salt Enhancement CLI")
            throw new IOException("已有同名文件，已保留：" + target);
    }

    private static void InstallFile(string source, string target)
    {
        var directory = Path.GetDirectoryName(target);
        Directory.CreateDirectory(directory);
        if (!File.Exists(target))
        {
            File.Copy(source, target);
            return;
        }

        CheckFile(target);
        // Publish a complete replacement only after the copy succeeds.
        var pending = Path.Combine(directory, "spw-" + Guid.NewGuid() + ".tmp");
        File.Copy(source, pending);
        try { File.Replace(pending, target, null); }
        finally { if (File.Exists(pending)) File.Delete(pending); }
    }

    private static void NotifyEnvironmentChanged()
    {
        const int HWND_BROADCAST = 0xffff, WM_SETTINGCHANGE = 0x1a, SMTO_ABORTIFHUNG = 2;
        IntPtr result;
        SendMessageTimeout(new IntPtr(HWND_BROADCAST), WM_SETTINGCHANGE, IntPtr.Zero,
            "Environment", SMTO_ABORTIFHUNG, 1000, out result);
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr SendMessageTimeout(IntPtr window, uint message, IntPtr parameter,
        string name, uint flags, uint timeout, out IntPtr result);
}
