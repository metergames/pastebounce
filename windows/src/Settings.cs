using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;

namespace PasteBounce
{
    /// <summary>Small key=value settings file in %APPDATA%\PasteBounce.</summary>
    internal sealed class Settings
    {
        public const int DefaultPort = 45820;

        // No 0/O, 1/I/L, so the code is easy to type on a phone.
        private const string CodeAlphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

        private readonly string _file;

        public int Port = DefaultPort;
        public string Code = "";
        public string Folder = "";
        public bool AutoCopy = true;
        public string FirewallPath = "";
        public bool FirstRun;

        private Settings(string file) { _file = file; }

        public static Settings Load()
        {
            string dir = Environment.GetEnvironmentVariable("PASTEBOUNCE_CONFIG");
            if (string.IsNullOrEmpty(dir))
                dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PasteBounce");
            Directory.CreateDirectory(dir);
            Log.File = Path.Combine(dir, "log.txt");

            var s = new Settings(Path.Combine(dir, "settings.ini"));
            var values = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            if (File.Exists(s._file))
            {
                foreach (string line in File.ReadAllLines(s._file, Encoding.UTF8))
                {
                    int eq = line.IndexOf('=');
                    if (eq > 0) values[line.Substring(0, eq).Trim()] = line.Substring(eq + 1).Trim();
                }
            }
            else s.FirstRun = true;

            string v;
            int port;
            if (values.TryGetValue("port", out v) && int.TryParse(v, out port) && port > 0 && port < 65536) s.Port = port;
            if (values.TryGetValue("code", out v)) s.Code = v;
            if (values.TryGetValue("folder", out v)) s.Folder = v;
            if (values.TryGetValue("autocopy", out v)) s.AutoCopy = v != "0";
            if (values.TryGetValue("firewall", out v)) s.FirewallPath = v;

            if (Protocol.NormalizeCode(s.Code).Length < 16) s.Code = NewCode();
            if (s.Folder == "") s.Folder = Path.Combine(DownloadsFolder(), "PasteBounce");
            s.Save();
            return s;
        }

        public void Save()
        {
            string text =
                "port=" + Port + "\r\n" +
                "code=" + Code + "\r\n" +
                "folder=" + Folder + "\r\n" +
                "autocopy=" + (AutoCopy ? "1" : "0") + "\r\n" +
                "firewall=" + FirewallPath + "\r\n";
            string tmp = _file + ".tmp";
            File.WriteAllText(tmp, text, new UTF8Encoding(false));
            if (File.Exists(_file)) File.Delete(_file);
            File.Move(tmp, _file);
        }

        public static string NewCode()
        {
            var sb = new StringBuilder();
            var one = new byte[1];
            using (var rng = RandomNumberGenerator.Create())
            {
                while (sb.Length < 16)
                {
                    rng.GetBytes(one);
                    // Reject the tail so every character is equally likely.
                    if (one[0] < 256 - 256 % CodeAlphabet.Length)
                        sb.Append(CodeAlphabet[one[0] % CodeAlphabet.Length]);
                }
            }
            return sb.ToString(0, 4) + "-" + sb.ToString(4, 4) + "-" + sb.ToString(8, 4) + "-" + sb.ToString(12, 4);
        }

        [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
        private static extern int SHGetKnownFolderPath([MarshalAs(UnmanagedType.LPStruct)] Guid id, uint flags, IntPtr token, out IntPtr path);

        private static string DownloadsFolder()
        {
            try
            {
                IntPtr p;
                if (SHGetKnownFolderPath(new Guid("374DE290-123F-4565-9164-39C4925E467B"), 0, IntPtr.Zero, out p) == 0)
                {
                    string path = Marshal.PtrToStringUni(p);
                    Marshal.FreeCoTaskMem(p);
                    if (!string.IsNullOrEmpty(path)) return path;
                }
            }
            catch (Exception) { }
            return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
        }
    }
}
