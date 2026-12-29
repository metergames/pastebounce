using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace PasteBounce
{
    /// <summary>
    /// Settles the app in the user's own Programs folder, so that cleaning out Downloads doesn't break it, and takes
    /// everything away again. Needs no admin rights, except for the firewall rule.
    /// </summary>
    internal static class Install
    {
        private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        /// <summary>Where Settings and Task Manager remember that the user switched a startup app off.</summary>
        private const string ApprovedKey = @"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run";
        private const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\" + App.Name;

        private static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", App.Name);
        private static readonly string InstalledExe = Path.Combine(Folder, App.Name + ".exe");
        private static readonly string SendToShortcut = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.SendTo), "Phone (" + App.Name + ").lnk");

        /// <summary>Where a new version waits until it takes over.</summary>
        public static string DownloadedUpdate { get { return Path.Combine(Settings.IsTest ? Settings.TestDir : Folder, "update", "pastebounce-windows.exe"); } }

        private static bool IsInstalledCopy { get { return string.Equals(Application.ExecutablePath, InstalledExe, StringComparison.OrdinalIgnoreCase); } }

        // ---- Installing and updating ----

        /// <summary>
        /// Opened from somewhere else, such as Downloads: puts itself in place, or updates the installed copy, and
        /// carries on from there. True when the installed copy has taken over and this one should close.
        /// </summary>
        public static bool HandOver(string[] args)
        {
            if (Settings.IsTest || IsInstalledCopy) return false;
            try
            {
                bool isNew = !File.Exists(InstalledExe);
                bool older = !isNew && VersionOf(InstalledExe) > VersionOf(Application.ExecutablePath);
                byte[] self = File.ReadAllBytes(Application.ExecutablePath);
                if (isNew || !older && !File.ReadAllBytes(InstalledExe).SequenceEqual(self))
                {
                    if (!CloseRunningCopy()) return false;
                    Directory.CreateDirectory(Folder);
                    PutInPlace(self);
                    Register();
                    if (isNew) SetStartsWithWindows(true); // Shown in Settings, so it can be turned off right away.
                }
                else if (!older && !IsRegistered) Register();
                Process.Start(new ProcessStartInfo(InstalledExe, Quote(args)) { UseShellExecute = false });
                return true;
            }
            catch (Exception e)
            {
                // Better to run from here than not at all.
                Log.Write("Couldn't install: " + e.Message);
                return false;
            }
        }

        /// <summary>Never leaves half a program behind. Security programs like to hold on to one that has just closed.</summary>
        private static void PutInPlace(byte[] program)
        {
            string next = InstalledExe + ".new";
            File.WriteAllBytes(next, program);
            for (int attempt = 1; ; attempt++)
            {
                try
                {
                    if (File.Exists(InstalledExe)) File.Replace(next, InstalledExe, null);
                    else File.Move(next, InstalledExe);
                    return;
                }
                catch (Exception e) when (attempt < 10 && (e is IOException || e is UnauthorizedAccessException)) { Thread.Sleep(300); }
            }
        }

        private static Version VersionOf(string exe)
        {
            Version v;
            return Version.TryParse(FileVersionInfo.GetVersionInfo(exe).FileVersion, out v) ? v : new Version(0, 0);
        }

        private static bool CloseRunningCopy()
        {
            Mutex running;
            if (!Mutex.TryOpenExisting(App.Instance, out running)) return true;
            using (running)
            {
                try { Pipe.Send(App.QuitCommand); }
                catch (Exception e) { Log.Write("The running copy didn't answer: " + e.Message); }
                try
                {
                    if (!running.WaitOne(10000)) return false;
                    running.ReleaseMutex();
                }
                catch (AbandonedMutexException) { running.ReleaseMutex(); }
            }
            Thread.Sleep(300); // Windows lets go of the exe a moment after the program ends.
            return true;
        }

        private static bool IsRegistered { get { using (RegistryKey k = Registry.CurrentUser.OpenSubKey(UninstallKey)) return k != null; } }

        /// <summary>Settings > Apps > Installed apps, and Send to in Explorer.</summary>
        private static void Register()
        {
            using (RegistryKey k = Registry.CurrentUser.CreateSubKey(UninstallKey))
            {
                k.SetValue("DisplayName", App.Name);
                k.SetValue("DisplayVersion", App.Version);
                k.SetValue("DisplayIcon", InstalledExe);
                k.SetValue("Publisher", App.Name);
                k.SetValue("InstallLocation", Folder);
                k.SetValue("UninstallString", "\"" + InstalledExe + "\" " + App.UninstallCommand);
                k.SetValue("URLInfoAbout", App.Website);
                k.SetValue("EstimatedSize", (int)(new FileInfo(InstalledExe).Length / 1024), RegistryValueKind.DWord);
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
            }
            try
            {
                var link = (IShellLinkW)new ShellLink();
                link.SetPath(InstalledExe);
                link.SetArguments(App.SendCommand);
                link.SetIconLocation(InstalledExe, 0);
                link.SetDescription("Puts files on the waiting list for your phone");
                ((System.Runtime.InteropServices.ComTypes.IPersistFile)link).Save(SendToShortcut, false);
            }
            catch (Exception e) { Log.Write("Send to: " + e.Message); }
        }

        // ---- Start with Windows ----

        public static bool StartsWithWindows
        {
            get
            {
                using (RegistryKey run = Registry.CurrentUser.OpenSubKey(RunKey))
                using (RegistryKey approved = Registry.CurrentUser.OpenSubKey(ApprovedKey))
                {
                    if (run == null || run.GetValue(App.Name) == null) return false;
                    var state = approved == null ? null : approved.GetValue(App.Name) as byte[];
                    return state == null || state.Length == 0 || (state[0] & 1) == 0; // Odd means switched off by the user.
                }
            }
        }

        /// <summary>Only called when the app is installed and when the user ticks or clears the box. A choice made in Windows is never undone.</summary>
        public static void SetStartsWithWindows(bool on)
        {
            if (Settings.IsTest) return;
            try
            {
                using (RegistryKey run = Registry.CurrentUser.CreateSubKey(RunKey))
                using (RegistryKey approved = Registry.CurrentUser.OpenSubKey(ApprovedKey, true))
                {
                    if (approved != null) approved.DeleteValue(App.Name, false);
                    if (on) run.SetValue(App.Name, "\"" + InstalledExe + "\" " + App.StartupCommand);
                    else run.DeleteValue(App.Name, false);
                }
            }
            catch (Exception e) { Log.Write("Startup entry: " + e.Message); }
        }

        // ---- Firewall ----

        private static string FirewallFor(int port) { return port + "|" + Application.ExecutablePath; }
        public static bool FirewallIsReady(Settings s) { return Settings.IsTest || string.Equals(s.Firewall, FirewallFor(s.Port), StringComparison.OrdinalIgnoreCase); }

        /// <summary>One rule: this program, this TCP port, from home and VPN addresses only.</summary>
        public static bool AllowThroughFirewall(Settings s)
        {
            string exe = Application.ExecutablePath;
            bool ok = AsAdmin(
                "netsh advfirewall firewall delete rule name=\"" + App.Name + "\" & " +
                "netsh advfirewall firewall delete rule name=all program=\"" + exe + "\" & " +
                "netsh advfirewall firewall add rule name=\"" + App.Name + "\" dir=in action=allow protocol=TCP localport=" + s.Port +
                " program=\"" + exe + "\" profile=any remoteip=LocalSubnet,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,100.64.0.0/10");
            if (ok)
            {
                s.Firewall = FirewallFor(s.Port);
                s.Save();
            }
            return ok;
        }

        private static bool AsAdmin(string command)
        {
            try
            {
                var info = new ProcessStartInfo("cmd.exe", "/c \"" + command + "\"") { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden };
                using (Process p = Process.Start(info))
                {
                    p.WaitForExit();
                    if (p.ExitCode == 0) return true;
                    Log.Write("Firewall rule: exit code " + p.ExitCode);
                }
            }
            catch (Exception e) { Log.Write("Firewall rule: " + e.Message); } // Also when the user says no.
            return false;
        }

        // ---- Removing ----

        /// <summary>Also reached from Settings > Apps > Installed apps. Received files are never touched.</summary>
        public static void Uninstall()
        {
            DialogResult answer = MessageBox.Show(
                "Remove " + App.Name + " from this PC?\n\nFiles you received stay where they are.\n\nYes: also delete the settings and the pairing code.\nNo: keep them for next time.",
                "Remove " + App.Name, MessageBoxButtons.YesNoCancel, MessageBoxIcon.Question, MessageBoxDefaultButton.Button3);
            if (answer == DialogResult.Cancel) return;
            CloseRunningCopy();

            Settings settings = Settings.Load();
            SetStartsWithWindows(false);
            try { File.Delete(SendToShortcut); } catch (Exception e) { Log.Write("Send to: " + e.Message); }
            try { Directory.Delete(Path.GetDirectoryName(DownloadedUpdate), true); } catch (IOException) { } // Usually not there.
            Registry.CurrentUser.DeleteSubKeyTree(UninstallKey, false);
            if (settings.Firewall != "" && AsAdmin("netsh advfirewall firewall delete rule name=\"" + App.Name + "\"")) settings.Firewall = "";
            if (answer == DialogResult.Yes)
            {
                Identity.Delete(settings);
                try { Directory.Delete(settings.Dir, true); }
                catch (Exception e) { MessageBox.Show("Some settings couldn't be deleted from " + settings.Dir + "\n\n" + e.Message, App.Name); }
            }
            else settings.Save();

            MessageBox.Show(App.Name + " has been removed.", App.Name, MessageBoxButtons.OK, MessageBoxIcon.Information);
            // A program can't delete itself while it runs, so this happens a moment after it has closed.
            if (IsInstalledCopy)
                Process.Start(new ProcessStartInfo("cmd.exe", "/c ping -n 3 127.0.0.1 >nul & del \"" + InstalledExe + "\" & rd \"" + Folder + "\"")
                { UseShellExecute = false, CreateNoWindow = true, WorkingDirectory = Path.GetTempPath() });
        }

        // ---- Small helpers ----

        /// <summary>The standard Windows quoting rules, so that every path arrives as one word.</summary>
        private static string Quote(string[] args)
        {
            var sb = new StringBuilder();
            foreach (string arg in args)
            {
                if (sb.Length > 0) sb.Append(' ');
                sb.Append('"');
                int slashes = 0;
                foreach (char c in arg)
                {
                    if (c == '\\') { slashes++; continue; }
                    sb.Append('\\', c == '"' ? slashes * 2 + 1 : slashes).Append(c);
                    slashes = 0;
                }
                sb.Append('\\', slashes * 2).Append('"');
            }
            return sb.ToString();
        }

        [ComImport, Guid("00021401-0000-0000-C000-000000000046")]
        private class ShellLink { }

        [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("000214F9-0000-0000-C000-000000000046")]
        private interface IShellLinkW
        {
            void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder file, int max, IntPtr data, uint flags);
            void GetIDList(out IntPtr list);
            void SetIDList(IntPtr list);
            void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder name, int max);
            void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string name);
            void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder dir, int max);
            void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string dir);
            void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder args, int max);
            void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string args);
            void GetHotkey(out short hotkey);
            void SetHotkey(short hotkey);
            void GetShowCmd(out int show);
            void SetShowCmd(int show);
            void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder path, int max, out int icon);
            void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string path, int icon);
            void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string path, uint reserved);
            void Resolve(IntPtr window, uint flags);
            void SetPath([MarshalAs(UnmanagedType.LPWStr)] string file);
        }
    }

    internal static class App
    {
        public const string Name = "PasteBounce";
        public const string Website = "https://metergames.github.io/pastebounce/";

        public const string StartupCommand = "--startup";
        public const string SendCommand = "--send";
        public const string PhoneOption = "--phone";
        public const string SendClipboardCommand = "--send-clipboard";
        public const string QuitCommand = "--quit";
        public const string UninstallCommand = "--uninstall";
        public const string CheckUpdateCommand = "--check-for-update";

        public static string Version { get { return Assembly.GetExecutingAssembly().GetName().Version.ToString(3); } }

        /// <summary>One copy per Windows user. Test runs get their own, so they can sit next to the real one.</summary>
        public static string Instance { get { return Name + (Settings.IsTest ? "-test-" + (uint)Settings.TestDir.ToLowerInvariant().GetHashCode() : ""); } }
    }
}
