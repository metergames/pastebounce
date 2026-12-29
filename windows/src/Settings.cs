using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Windows.Forms;

namespace PasteBounce
{
    internal sealed class Phone
    {
        public Guid Id;
        public string Name;
        public override string ToString() { return Name; }
    }

    /// <summary>Small key=value settings file in %APPDATA%\PasteBounce.</summary>
    internal sealed class Settings
    {
        public const string TestVariable = "PASTEBOUNCE_CONFIG";
        public const int DefaultPort = 45820;
        private const int MaxPhones = 50;

        // No 0/O, 1/I/L, so the code is easy to type on a phone.
        private const string CodeAlphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

        private readonly object _lock = new object();
        private readonly List<Phone> _phones = new List<Phone>();
        private readonly string _file;

        public readonly string Dir;
        public int Port = DefaultPort;
        public string Code = "";
        public string Folder = "";
        public bool AutoCopy = true;
        /// <summary>Id of the only network connection to use. Empty means automatic.</summary>
        public string Network = "";
        /// <summary>For "Send clipboard to phone". Off until the user picks one.</summary>
        public Keys ShortcutKeys = Keys.None;
        /// <summary>The exe and port that the firewall rule was made for.</summary>
        public string Firewall = "";
        public string KeyName = "";
        /// <summary>The port and connection haven't been chosen yet, so nothing listens.</summary>
        public bool NeedsSetup;
        /// <summary>Hours between two checks for a new version. 0 means only when asked.</summary>
        public int UpdateEvery = 24;
        /// <summary>Whether a new version is also installed, or only announced.</summary>
        public bool UpdateInstall = true;
        public DateTime UpdateChecked = DateTime.MinValue;
        /// <summary>Another place and key for updates. Only for test runs.</summary>
        public string UpdateFrom = "", UpdateKey = "";
        /// <summary>Raised on a network thread when a phone connects for the first time.</summary>
        public event Action<Phone> PhoneAdded;

        /// <summary>Set for test runs, which use their own folder and leave Windows alone.</summary>
        public static string TestDir { get { return Environment.GetEnvironmentVariable(TestVariable) ?? ""; } }
        public static bool IsTest { get { return TestDir != ""; } }
        public static string DefaultDir
        {
            get { return IsTest ? TestDir : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), App.Name); }
        }

        private Settings(string dir)
        {
            Dir = dir;
            _file = Path.Combine(dir, "settings.ini");
        }

        public static Settings Load()
        {
            var s = new Settings(DefaultDir);
            Directory.CreateDirectory(s.Dir);
            Log.File = Path.Combine(s.Dir, "log.txt");

            if (File.Exists(s._file))
            {
                foreach (string line in File.ReadAllLines(s._file, Encoding.UTF8))
                {
                    int eq = line.IndexOf('=');
                    if (eq > 0) s.Read(line.Substring(0, eq).Trim().ToLowerInvariant(), line.Substring(eq + 1).Trim());
                }
            }
            else s.NeedsSetup = true;

            if (Protocol.NormalizeCode(s.Code).Length < 16) s.Code = NewCode();
            if (s.Folder == "") s.Folder = Path.Combine(DownloadsFolder(), App.Name);
            s.Save();
            return s;
        }

        private void Read(string key, string value)
        {
            int port;
            Guid id;
            Keys keys;
            int hours;
            long ticks;
            switch (key)
            {
                case "port": if (int.TryParse(value, out port) && IsPort(port)) Port = port; break;
                case "code": Code = value; break;
                case "folder": Folder = value; break;
                case "autocopy": AutoCopy = value != "0"; break;
                case "network": Network = value; break;
                case "shortcut": if (Enum.TryParse(value, out keys)) ShortcutKeys = keys; break;
                case "firewall": Firewall = value; break;
                case "key": KeyName = value; break;
                case "setup": NeedsSetup = value == "0"; break;
                case "updateevery": if (int.TryParse(value, out hours) && Array.IndexOf(Updates.Choices, hours) >= 0) UpdateEvery = hours; break;
                case "updateinstall": UpdateInstall = value != "0"; break;
                case "updatechecked": if (long.TryParse(value, out ticks) && ticks > 0 && ticks <= DateTime.UtcNow.Ticks) UpdateChecked = new DateTime(ticks, DateTimeKind.Utc); break;
                case "updatefrom": UpdateFrom = value; break;
                case "updatekey": UpdateKey = value; break;
                case "phone":
                    int cut = value.IndexOf('|');
                    if (cut > 0 && Guid.TryParse(value.Substring(0, cut), out id)) _phones.Add(new Phone { Id = id, Name = value.Substring(cut + 1) });
                    break;
            }
        }

        public void Save()
        {
            lock (_lock)
            {
                var sb = new StringBuilder();
                Action<string, string> line = (k, v) => sb.Append(k).Append('=').Append(v).Append("\r\n");
                line("port", Port.ToString());
                line("code", Code);
                line("folder", Folder);
                line("autocopy", AutoCopy ? "1" : "0");
                line("network", Network);
                line("shortcut", ShortcutKeys.ToString());
                line("firewall", Firewall);
                line("key", KeyName);
                line("setup", NeedsSetup ? "0" : "1");
                line("updateevery", UpdateEvery.ToString());
                line("updateinstall", UpdateInstall ? "1" : "0");
                line("updatechecked", UpdateChecked.Ticks.ToString());
                if (UpdateFrom != "") line("updatefrom", UpdateFrom);
                if (UpdateKey != "") line("updatekey", UpdateKey);
                foreach (Phone p in _phones) line("phone", p.Id.ToString("N") + "|" + p.Name);
                WriteSafely(_file, sb.ToString());
            }
        }

        /// <summary>Never leaves a half-written file behind.</summary>
        public static void WriteSafely(string file, string text)
        {
            string tmp = file + ".tmp";
            File.WriteAllText(tmp, text, new UTF8Encoding(false));
            if (File.Exists(file)) File.Replace(tmp, file, null);
            else File.Move(tmp, file);
        }

        public static bool IsPort(int port) { return port > 0 && port < 65536; }

        // ---- Phones ----

        public Phone[] Phones() { lock (_lock) return _phones.ToArray(); }

        /// <summary>Called when a phone has proven that it knows the pairing code.</summary>
        public Phone Remember(Guid id, string name)
        {
            name = new string(name.Where(c => !char.IsControl(c)).Take(60).ToArray()).Trim();
            if (name == "") name = "Phone";
            Phone phone;
            bool added;
            lock (_lock)
            {
                phone = _phones.FirstOrDefault(p => p.Id == id);
                if (phone != null && phone.Name == name) return phone;
                added = phone == null;
                if (added)
                {
                    if (_phones.Count >= MaxPhones) _phones.RemoveAt(0);
                    _phones.Add(phone = new Phone { Id = id });
                }
                phone.Name = name;
                Save();
            }
            if (added && PhoneAdded != null) PhoneAdded(phone);
            return phone;
        }

        /// <summary>Only tidies up the list. The phone comes back if it connects again with the right code.</summary>
        public void Forget(Guid id)
        {
            lock (_lock)
            {
                _phones.RemoveAll(p => p.Id == id);
                Save();
            }
        }

        /// <summary>Every phone has to be set up again after this.</summary>
        public void ChangeCode()
        {
            lock (_lock)
            {
                Code = NewCode();
                _phones.Clear();
                Save();
            }
        }

        private static string NewCode()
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
