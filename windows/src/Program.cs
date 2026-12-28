using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net.Sockets;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

[assembly: AssemblyTitle("PasteBounce")]
[assembly: AssemblyProduct("PasteBounce")]
[assembly: AssemblyVersion("1.0.0.0")]

namespace PasteBounce
{
    internal static class Program
    {
        [DllImport("user32.dll")]
        private static extern bool SetProcessDPIAware();

        [STAThread]
        private static void Main()
        {
            bool first;
            using (var mutex = new Mutex(true, "PasteBounce-running", out first))
            using (var show = new EventWaitHandle(false, EventResetMode.AutoReset, "PasteBounce-show"))
            {
                // Opening it a second time just brings up the window of the one already running.
                if (!first) { show.Set(); return; }

                try { SetProcessDPIAware(); } catch (Exception) { }
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.ThreadException += (s, e) => Log.Write("Error: " + e.Exception);
                Application.Run(new TrayApp(show));
                GC.KeepAlive(mutex);
            }
        }
    }

    internal sealed class TrayApp : ApplicationContext
    {
        private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        private const string RunName = "PasteBounce";

        private readonly Settings _settings = Settings.Load();
        private readonly Control _ui = new Control();
        private readonly NotifyIcon _tray;
        private readonly ToolStripMenuItem _copyLast;
        private readonly ToolStripMenuItem _autoCopy;
        private SetupForm _setup;
        private Received _last;

        public Icon AppIcon { get; private set; }

        public TrayApp(EventWaitHandle showRequested)
        {
            _ui.CreateControl();
            IntPtr force = _ui.Handle; // Incoming files are handed to this control's (STA) thread.

            AppIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath) ?? SystemIcons.Application;

            var menu = new ContextMenuStrip();
            menu.Items.Add("Open folder", null, delegate { OpenFolder(); });
            _copyLast = new ToolStripMenuItem("Copy last item again", null, delegate { CopyLast(); }) { Enabled = false };
            menu.Items.Add(_copyLast);
            _autoCopy = new ToolStripMenuItem("Copy automatically") { Checked = _settings.AutoCopy };
            _autoCopy.Click += delegate { SetAutoCopy(!_settings.AutoCopy); };
            menu.Items.Add(_autoCopy);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("Phone setup and settings", null, delegate { ShowSetup(); });
            menu.Items.Add("Quit", null, delegate { Quit(); });

            _tray = new NotifyIcon { Icon = AppIcon, Text = "PasteBounce", ContextMenuStrip = menu, Visible = true };
            _tray.DoubleClick += delegate { ShowSetup(); };
            _tray.BalloonTipClicked += delegate { ShowLastFile(); };

            if (_settings.FirstRun) StartsWithWindows = true;
            else if (StartsWithWindows) StartsWithWindows = true; // Refresh the path if the exe was moved.

            // The rule has to exist before listening starts, or Windows pops up its own firewall question.
            if (!string.Equals(_settings.FirewallPath, Application.ExecutablePath, StringComparison.OrdinalIgnoreCase)) SetUpFirewall();

            try { new Server(_settings, Deliver).Start(); }
            catch (SocketException e)
            {
                Log.Write("Couldn't listen: " + e.Message);
                MessageBox.Show("PasteBounce can't use port " + _settings.Port + ". Another program is probably using it.\n\n" + e.Message,
                    "PasteBounce", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }

            var wait = new Thread(() => { while (showRequested.WaitOne()) _ui.BeginInvoke((Action)ShowSetup); }) { IsBackground = true };
            wait.Start();

            if (_settings.FirstRun) ShowSetup();
        }

        // ---- Receiving ----

        /// <summary>Called on a network thread, once everything has been saved.</summary>
        private Outcome Deliver(Received r)
        {
            return (Outcome)_ui.Invoke((Func<Outcome>)(() =>
            {
                _last = r;
                _copyLast.Enabled = true;
                Outcome outcome = Outcome.SavedOnly;
                bool copyFailed = false;
                if (_settings.AutoCopy || r.Text != null) // Text isn't saved anywhere, so it is always copied.
                {
                    try { outcome = ClipboardWriter.Put(r); }
                    catch (Exception e) { copyFailed = true; Log.Write("Clipboard: " + e.Message); }
                }
                Notify(r, outcome, copyFailed);
                return outcome;
            }));
        }

        private void Notify(Received r, Outcome outcome, bool copyFailed)
        {
            string title;
            if (r.Files.Count == 0) title = "Text from your phone";
            else if (r.Files.Count == 1) title = Path.GetFileName(r.Files[0]);
            else title = r.Files.Count + " files from your phone";
            int got = r.Files.Count + (r.Text != null ? 1 : 0);
            if (got < r.Expected) title += " (" + got + " of " + r.Expected + " arrived)";

            string body = outcome != Outcome.SavedOnly ? "Copied. Press Ctrl+V to paste."
                : copyFailed ? "Saved, but another program was blocking the clipboard." : "Saved.";
            if (r.Files.Count > 0) body += "\nClick to open the folder.";
            _tray.ShowBalloonTip(5000, title.Length > 60 ? title.Substring(0, 57) + "..." : title, body, ToolTipIcon.None);
        }

        private void CopyLast()
        {
            if (_last == null) return;
            _last.Files.RemoveAll(f => !File.Exists(f));
            try { ClipboardWriter.Put(_last); }
            catch (Exception e) { Log.Write("Clipboard: " + e.Message); }
        }

        // ---- Menu and windows ----

        private void OpenFolder()
        {
            Directory.CreateDirectory(_settings.Folder);
            Explore("\"" + _settings.Folder + "\"");
        }

        private void ShowLastFile()
        {
            if (_last == null || _last.Files.Count == 0) return;
            string file = _last.Files[_last.Files.Count - 1];
            if (File.Exists(file)) Explore("/select,\"" + file + "\"");
            else OpenFolder();
        }

        private static void Explore(string arguments)
        {
            try { Process.Start("explorer.exe", arguments); }
            catch (Exception e) { Log.Write("Explorer: " + e.Message); }
        }

        private void ShowSetup()
        {
            if (_setup == null || _setup.IsDisposed) _setup = new SetupForm(this, _settings);
            _setup.Show();
            _setup.Activate();
        }

        public void SetAutoCopy(bool on)
        {
            _settings.AutoCopy = on;
            _settings.Save();
            _autoCopy.Checked = on;
        }

        private void Quit()
        {
            _tray.Visible = false;
            _tray.Dispose();
            ExitThread();
        }

        // ---- Windows integration ----

        public static bool StartsWithWindows
        {
            get
            {
                using (RegistryKey k = Registry.CurrentUser.OpenSubKey(RunKey))
                    return k != null && k.GetValue(RunName) != null;
            }
            set
            {
                try
                {
                    using (RegistryKey k = Registry.CurrentUser.CreateSubKey(RunKey))
                    {
                        if (value) k.SetValue(RunName, "\"" + Application.ExecutablePath + "\"");
                        else k.DeleteValue(RunName, false);
                    }
                }
                catch (Exception e) { Log.Write("Startup entry: " + e.Message); }
            }
        }

        private void SetUpFirewall()
        {
            if (Environment.GetEnvironmentVariable("PASTEBOUNCE_CONFIG") != null) return; // Test runs.
            if (MessageBox.Show("PasteBounce needs Windows Firewall to let your phone in on TCP port " + _settings.Port
                    + ", from home and VPN addresses only.\n\nWindows will ask for permission next.",
                    "PasteBounce", MessageBoxButtons.OKCancel, MessageBoxIcon.Information) != DialogResult.OK) return;

            string exe = Application.ExecutablePath;
            string command =
                "netsh advfirewall firewall delete rule name=\"PasteBounce\" & " +
                "netsh advfirewall firewall delete rule name=all program=\"" + exe + "\" & " +
                "netsh advfirewall firewall add rule name=\"PasteBounce\" dir=in action=allow protocol=TCP localport=" + _settings.Port +
                " program=\"" + exe + "\" profile=any remoteip=LocalSubnet,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16";
            try
            {
                var info = new ProcessStartInfo("cmd.exe", "/c \"" + command + "\"") { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden };
                using (Process p = Process.Start(info))
                {
                    p.WaitForExit();
                    if (p.ExitCode == 0)
                    {
                        _settings.FirewallPath = exe;
                        _settings.Save();
                        return;
                    }
                    Log.Write("Firewall rule: exit code " + p.ExitCode);
                }
            }
            catch (Exception e) { Log.Write("Firewall rule: " + e.Message); }
            MessageBox.Show("The firewall rule wasn't added, so your phone may not get through. PasteBounce will offer again next time it starts.",
                "PasteBounce", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }
}
