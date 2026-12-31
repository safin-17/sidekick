using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Windows.Forms;

static class Program
{
    [STAThread]
    static void Main(string[] args)
    {
        string baseDir = AppDomain.CurrentDomain.BaseDirectory;
        string targetExe = Path.Combine(baseDir, "SideKick-app", "SideKick.exe");
        if (!File.Exists(targetExe))
        {
            MessageBox.Show(
                "Could not find SideKick-app\\SideKick.exe next to this launcher.",
                "SideKick Companion",
                MessageBoxButtons.OK,
                MessageBoxIcon.Error
            );
            return;
        }

        var psi = new ProcessStartInfo
        {
            FileName = targetExe,
            WorkingDirectory = Path.GetDirectoryName(targetExe),
            UseShellExecute = false
        };

        if (args != null && args.Length > 0)
        {
            var sb = new StringBuilder();
            for (int i = 0; i < args.Length; i++)
            {
                if (i > 0) sb.Append(' ');
                string arg = args[i];
                if (arg.IndexOfAny(new[] { ' ', '\t', '"' }) >= 0)
                {
                    sb.Append('"').Append(arg.Replace("\"", "\\\"")).Append('"');
                }
                else
                {
                    sb.Append(arg);
                }
            }
            psi.Arguments = sb.ToString();
        }

        try
        {
            Process.Start(psi);
        }
        catch (Exception ex)
        {
            MessageBox.Show(
                "Failed to launch SideKick: " + ex.Message,
                "SideKick Companion",
                MessageBoxButtons.OK,
                MessageBoxIcon.Error
            );
        }
    }
}
