using System;
using System.IO;
using System.IO.Pipes;
using System.Security.Principal;
using System.Text;
using System.Text.RegularExpressions;

internal static class Spw
{
    private static int Main(string[] args)
    {
        string request = Commands.Parse(args);
        if (request == "help")
        {
            Print(Commands.Help, false);
            return 0;
        }
        if (request == "install" || request == "install-status" || request == "uninstall")
        {
            try
            {
                Print(Installation.Run(request), false);
                return 0;
            }
            catch (Exception error)
            {
                Print("spw 操作失败。" + error.Message, true);
                return 1;
            }
        }
        if (request == null || Encoding.UTF8.GetByteCount(request) > 512 || Array.Exists(request.ToCharArray(), Char.IsControl))
        {
            Print("参数错误，请运行 spw --help。", true);
            return 2;
        }

        var instance = Environment.GetEnvironmentVariable("SPW_CLI_INSTANCE") ?? "";
        if (!Regex.IsMatch(instance, @"\A[a-zA-Z0-9_-]{0,48}\z"))
        {
            Print("SPW_CLI_INSTANCE 只能使用英文字母、数字、下划线和连字符，最多 48 个字符。", true);
            return 2;
        }
        bool connected = false;
        try
        {
            string name;
            using (var identity = WindowsIdentity.GetCurrent())
                name = "SaltEnhancement.v1." + identity.User.Value;
            if (instance.Length != 0) name += "." + instance;

            using (var pipe = new NamedPipeClientStream(".", name, PipeDirection.InOut,
                PipeOptions.Asynchronous, TokenImpersonationLevel.Identification))
            {
                pipe.Connect(1000);
                pipe.ReadMode = PipeTransmissionMode.Message;
                connected = true;
                var bytes = Encoding.UTF8.GetBytes(request);
                var write = pipe.WriteAsync(bytes, 0, bytes.Length);
                if (!write.Wait(1000)) throw new TimeoutException();

                var buffer = new byte[1024 * 1024];
                var read = pipe.ReadAsync(buffer, 0, buffer.Length);
                if (!read.Wait(5000)) throw new TimeoutException();
                int count = read.Result;
                if (!pipe.IsMessageComplete || count < 3 || buffer[1] != ' ' ||
                    buffer[0] < '0' || buffer[0] > '2') throw new InvalidDataException();

                int code = buffer[0] - '0';
                Print(Encoding.UTF8.GetString(buffer, 2, count - 2), code != 0);
                return code;
            }
        }
        catch (Exception)
        {
            Print(connected
                ? "未收到有效响应，请先检查播放状态再决定是否重试。"
                : "无法连接 SPW。请确认播放器正在运行，并在 Salt Enhancement 中开启「允许命令行控制」。", true);
            return 3;
        }
    }

    // Keep the console code page intact and emit UTF-8 without a BOM to scripts.
    private static void Print(string text, bool error)
    {
        if (error ? Console.IsErrorRedirected : Console.IsOutputRedirected)
        {
            var data = Encoding.UTF8.GetBytes(text + Environment.NewLine);
            var output = error ? Console.OpenStandardError() : Console.OpenStandardOutput();
            output.Write(data, 0, data.Length);
        }
        else
        {
            // Lyrics can originate in external files. Do not interpret terminal escape sequences.
            var plain = Regex.Replace(text, @"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]", "");
            (error ? Console.Error : Console.Out).WriteLine(plain);
        }
    }
}
