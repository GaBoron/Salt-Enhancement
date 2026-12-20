using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Microsoft.Win32;

// Work with the unexpanded user value. A process PATH may be stale or include machine entries.
internal sealed class UserPath
{
    private const string Settings = @"Software\GaBoron\Salt Enhancement";
    private const string Ownership = "CliPath";
    private readonly RegistryKey profile;
    private readonly RegistryKey environment;
    private readonly string original;
    private readonly RegistryValueKind kind;

    public UserPath(RegistryKey profile, RegistryKey environment)
    {
        this.profile = profile;
        this.environment = environment;
        if (environment == null) throw new IOException("无法访问当前用户的环境变量。");
        var raw = Read();
        kind = raw == null ? RegistryValueKind.ExpandString : environment.GetValueKind("Path");
        if (kind != RegistryValueKind.ExpandString && kind != RegistryValueKind.String)
            throw new IOException("用户 PATH 的类型异常，已保留原值。");
        original = (string)raw;
    }

    private object Read()
    {
        return environment.GetValue("Path", null, RegistryValueOptions.DoNotExpandEnvironmentNames);
    }

    public HashSet<string> Directories()
    {
        var path = original ?? "";
        return Parse(kind == RegistryValueKind.ExpandString ? Environment.ExpandEnvironmentVariables(path) : path);
    }

    public static HashSet<string> Parse(string path)
    {
        var result = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var part in (path ?? "").Split(';'))
        {
            var entry = part.Trim().Trim('"').TrimEnd('\\', '/');
            if (!String.IsNullOrEmpty(entry)) result.Add(entry.Replace('/', '\\'));
        }
        return result;
    }

    private void Write(string value)
    {
        if (!Object.Equals(original, Read()) || (original != null && environment.GetValueKind("Path") != kind))
            throw new IOException("用户 PATH 已被其他程序修改，请重试。");
        if (value == null) environment.DeleteValue("Path");
        else environment.SetValue("Path", value, kind);
    }

    public void Append(string folder)
    {
        if (folder.Contains(";")) throw new IOException("安装路径含有分号，无法添加到 PATH。");
        var path = original ?? "";
        var separator = path.Length == 0 || path.EndsWith(";") ? "" : ";";
        // Remember only the entry we added and how to restore an empty or trailing separator.
        var mode = original == null ? "missing" : path.EndsWith(";") ? "trailing" : "normal";
        using (var key = profile.CreateSubKey(Settings))
        {
            key.SetValue(Ownership, mode + "|" + folder);
            try { Write(path + separator + folder); }
            catch
            {
                key.DeleteValue(Ownership, false);
                throw;
            }
        }
    }

    public bool RemoveOwned(string folder)
    {
        using (var key = profile.OpenSubKey(Settings, true))
        {
            if (key == null) return false;
            var marker = key.GetValue(Ownership) as string;
            if (marker == null) return false;
            var record = marker.Split('|');
            if (record.Length != 2 || record[1] != folder) return false;

            var entries = (original ?? "").Split(';').ToList();
            // Preserve edited or duplicated entries and directories now shared with other tools.
            bool remove = entries.Count(item => item == folder) == 1 &&
                (!Directory.Exists(folder) || !Directory.EnumerateFileSystemEntries(folder).Any());
            if (remove)
            {
                if (record[0] == "trailing" && entries.Last() == folder) entries[entries.Count - 1] = "";
                else entries.Remove(folder);
                Write(record[0] == "missing" && entries.Count == 0 ? null : String.Join(";", entries));
            }
            key.DeleteValue(Ownership, false);
            return remove;
        }
    }
}
