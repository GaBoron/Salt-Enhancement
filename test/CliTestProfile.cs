using System;
using System.IO;
using System.Reflection;
using System.Text;
using Microsoft.Win32;

// Substitute only the Windows profile and environment notification, never the install logic.
internal static class CliTestProfile
{
    private static int Main(string[] args)
    {
        Console.OutputEncoding = new UTF8Encoding(false);
        var source = Assembly.GetExecutingAssembly().Location;
        var root = Path.GetDirectoryName(source);
        var id = Path.GetFileName(root);
        if (!id.StartsWith("salt-cli-test-") || !root.StartsWith(Path.GetTempPath(), StringComparison.OrdinalIgnoreCase))
            return 2;
        using (var profile = Registry.CurrentUser.OpenSubKey(@"Software\" + id, true))
        {
            if (profile == null) return 2;
            try
            {
                Console.WriteLine(Installation.Run(Commands.Parse(args), profile, root, root, delegate { }));
                return 0;
            }
            catch (Exception error)
            {
                Console.WriteLine(error.Message);
                return 1;
            }
        }
    }
}
