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

    public static string Install()
    {
        var source = Assembly.GetExecutingAssembly().Location;
        var home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var userBin = Path.Combine(home, ".local", "bin");
        var appBin = Path.Combine(local, "Programs", "Salt Enhancement", "bin");

        using (var key = Registry.CurrentUser.OpenSubKey("Environment", true))
        {
            if (key == null) throw new IOException("无法访问当前用户的环境变量。");
            // Keep existing %VARIABLE% references, entry order and registry type intact.
            var raw = key.GetValue("Path", null, RegistryValueOptions.DoNotExpandEnvironmentNames);
            var kind = raw == null ? RegistryValueKind.ExpandString : key.GetValueKind("Path");
            if (kind != RegistryValueKind.ExpandString && kind != RegistryValueKind.String)
                throw new IOException("用户 PATH 的类型异常，已保留原值。");
            var path = (string)raw ?? "";
            var directories = Directories(kind == RegistryValueKind.ExpandString
                ? Environment.ExpandEnvironmentVariables(path) : path);
            var folder = directories.Contains(userBin) && !directories.Contains(appBin) ? userBin : appBin;
            var target = Path.Combine(folder, "spw.exe");
            bool addPath = !directories.Contains(folder);

            directories.UnionWith(Directories(Environment.GetEnvironmentVariable("Path")));
            directories.UnionWith(Directories(Environment.GetEnvironmentVariable("Path", EnvironmentVariableTarget.Machine)));
            CheckConflicts(directories, source, target);
            InstallFile(source, target);
            if (addPath)
            {
                if (!Object.Equals(raw, key.GetValue("Path", null, RegistryValueOptions.DoNotExpandEnvironmentNames)))
                    throw new IOException("用户 PATH 已被其他程序修改，请重新运行安装命令。");
                var separator = path.Length == 0 || path.EndsWith(";") ? "" : ";";
                key.SetValue("Path", path + separator + folder, kind);
                NotifyEnvironmentChanged();
            }
            return "已安装 " + target + (addPath ? "\n已添加到用户 PATH，请重新打开终端后运行 spw --help。" : "");
        }
    }

    private static HashSet<string> Directories(string path)
    {
        var result = new HashSet<string>(WindowsPath);
        foreach (var part in (path ?? "").Split(';'))
        {
            var entry = part.Trim().Trim('"').TrimEnd('\\', '/');
            if (!String.IsNullOrEmpty(entry)) result.Add(entry.Replace('/', '\\'));
        }
        return result;
    }

    private static void CheckConflicts(IEnumerable<string> directories, string source, string target)
    {
        foreach (var directory in directories)
        {
            foreach (var name in new[] { "spw.exe", "spw.com", "spw.cmd", "spw.bat", "spw.ps1", "spw" })
            {
                var file = Path.Combine(directory, name);
                if (WindowsPath.Equals(file, source) || WindowsPath.Equals(file, target)) continue;
                if (File.Exists(file)) throw new IOException("PATH 中已有同名命令，已取消安装：" + file);
            }
        }
    }

    private static void InstallFile(string source, string target)
    {
        if (WindowsPath.Equals(source, target)) return;
        var directory = Path.GetDirectoryName(target);
        Directory.CreateDirectory(directory);
        if (!File.Exists(target))
        {
            File.Copy(source, target);
            return;
        }

        if ((File.GetAttributes(target) & FileAttributes.ReparsePoint) != 0 ||
            FileVersionInfo.GetVersionInfo(target).ProductName != "Salt Enhancement CLI")
            throw new IOException("已有同名文件，已保留：" + target);
        if (File.ReadAllBytes(source).SequenceEqual(File.ReadAllBytes(target))) return;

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
