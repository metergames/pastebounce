using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net.Sockets;
using System.Runtime;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Windows.Forms;

namespace PasteBounce
{
    /// <summary>The icon next to the clock, and everything that has to happen on the UI thread.</summary>
    internal sealed class TrayApp : ApplicationContext
    {
        public const string HowToCollect = "Open " + App.Name + " on your phone or tap Get from PC.";

        private readonly Control _ui = new Control();
        private readonly Server _server;
        private readonly Shortcut _shortcut = new Shortcut();
        private readonly NotifyIcon _tray;
        private readonly ToolStripMenuItem _copyLast;
        private readonly ToolStripMenuItem _autoCopy;
        private MainWindow _window;
        private Received _last;
        /// <summary>Sent while the question about which phone is still open.</summary>
        private readonly List<WaitingItem> _undecided = new List<WaitingItem>();
        private Action _balloonClicked;
        private readonly Timer _tidy = new Timer { Interval = 5000 };

        public readonly Settings Settings = Settings.Load();
        public readonly Outbox Outbox;
        public readonly Updates Updates;
        public readonly Icon AppIcon;
        /// <summary>Why no phone can connect, or null when all is well.</summary>
        public string ListenProblem { get; private set; }

        public TrayApp(Order order)
        {
            _ui.CreateControl();
            IntPtr force = _ui.Handle; // Network threads hand their work to this control's (STA) thread.

            AppIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath) ?? SystemIcons.Application;
            Outbox = new Outbox(Settings.Dir);

            var menu = new ContextMenuStrip();
            menu.Items.Add("Send clipboard to phone", null, delegate { SendClipboard(); });
            menu.Items.Add("Send files to phone...", null, delegate { ChooseFiles(null); });
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("Open folder", null, delegate { OpenFolder(); });
            _copyLast = new ToolStripMenuItem("Copy last item again", null, delegate { CopyLast(); }) { Enabled = false };
            menu.Items.Add(_copyLast);
            _autoCopy = new ToolStripMenuItem("Copy automatically", null, delegate { SetAutoCopy(!Settings.AutoCopy); }) { Checked = Settings.AutoCopy };
            menu.Items.Add(_autoCopy);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(new ToolStripMenuItem("Open " + App.Name, null, delegate { ShowWindow(); }) { Font = new Font(menu.Font, FontStyle.Bold) });
            menu.Items.Add("Quit", null, delegate { Quit(); });

            _tray = new NotifyIcon { Icon = TrayIcon() ?? AppIcon, Text = App.Name, ContextMenuStrip = menu, Visible = true };
            _tray.DoubleClick += delegate { ShowWindow(); };
            _tray.BalloonTipClicked += delegate { if (_balloonClicked != null) _balloonClicked(); };

            try { _server = new Server(Settings, Outbox, Deliver); }
            catch (CryptographicException e)
            {
                Log.Write("No encryption key: " + e);
                ListenProblem = "Windows couldn't make an encryption key, so phones can't connect. " + e.Message;
            }
            if (_server != null && !Settings.NeedsSetup) ListenProblem = Listen(Settings.Port);

            _tidy.Tick += delegate { Tidy(); };
            Outbox.Changed += () => Later(RefreshWindow);
            Settings.PhoneAdded += phone => Later(() =>
            {
                Tell(phone.Name + " is connected", "You can now send things both ways.", ShowWindow);
                RefreshWindow();
            });
            _shortcut.Pressed += () => SendClipboard();
            if (!SetShortcut(Settings.ShortcutKeys)) Log.Write("The keyboard shortcut is used by another program.");
            Pipe.Listen(words => (string)_ui.Invoke((Func<string>)(() => Handle(Order.From(words)))));

            Updates = new Updates(this);

            bool quietly = order.Command == App.StartupCommand;
            if (order.Command == "" || (!quietly && (Settings.NeedsSetup || ListenProblem != null))) ShowWindow();
            else if (Settings.NeedsSetup) Tell("Almost ready", "Choose how your phone connects.", ShowWindow);
            else if (ListenProblem != null) Tell("Phones can't connect", ListenProblem, ShowWindow);
            if (order.Command != "") Handle(order);
        }

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr LoadImage(IntPtr module, IntPtr name, uint type, int width, int height, uint flags);
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr GetModuleHandle(string name);

        /// <summary>The size drawn for the taskbar. Shrinking the big icon would make it blurry.</summary>
        private static Icon TrayIcon()
        {
            const int appIcon = 32512, icon = 1, shared = 0x8000;
            Size size = SystemInformation.SmallIconSize;
            IntPtr handle = LoadImage(GetModuleHandle(null), (IntPtr)appIcon, icon, size.Width, size.Height, shared);
            return handle == IntPtr.Zero ? null : Icon.FromHandle(handle);
        }

        /// <summary>From this launch, or passed on by a second one. Returns what went wrong, or nothing.</summary>
        private string Handle(Order order)
        {
            switch (order.Command)
            {
                case App.StartupCommand: return "";
                case App.QuitCommand: Later(Quit); return "";
                case App.SendCommand: return order.Files.Count > 0 ? SendFiles(order.Files, order.Phone) : "";
                case App.SendClipboardCommand: return SendClipboard(order.Phone);
                default: ShowWindow(); return "";
            }
        }

        public void Later(Action action)
        {
            try { _ui.BeginInvoke(action); }
            catch (InvalidOperationException) { } // Quitting.
        }

        /// <summary>
        /// A photo can take 100 MB for a moment, and .NET only clears that away when it needs more memory. An app that
        /// waits never does, so this asks for it: once, a few seconds after the last picture or after closing the window.
        /// </summary>
        private void TidySoon()
        {
            _tidy.Stop();
            _tidy.Start();
        }

        private void Tidy()
        {
            _tidy.Stop();
            GCSettings.LargeObjectHeapCompactionMode = GCLargeObjectHeapCompactionMode.CompactOnce;
            GC.Collect();
        }

        // ---- PC to phone ----

        public void ChooseFiles(IWin32Window owner)
        {
            using (var dialog = new OpenFileDialog { Title = "Send to phone", Multiselect = true, CheckFileExists = true })
                if (dialog.ShowDialog(owner) == DialogResult.OK) SendFiles(dialog.FileNames);
        }

        public string SendFiles(IEnumerable<string> paths, string phone = "")
        {
            var items = new List<WaitingItem>();
            string problem = null;
            foreach (string path in paths)
            {
                if (Directory.Exists(path))
                {
                    problem = "Folders can't be sent. Zip \"" + Path.GetFileName(path.TrimEnd('\\')) + "\" first, then send the zip file.";
                    continue;
                }
                try { items.Add(Outbox.FromFile(path)); }
                catch (Exception e)
                {
                    Log.Write("Not sent: " + e.Message);
                    problem = "\"" + Path.GetFileName(path) + "\" couldn't be read, so it wasn't sent.";
                }
            }
            return Send(items, phone, problem);
        }

        public string SendText(string text, string phone = "")
        {
            WaitingItem item = Outbox.FromText(text);
            if (item.Size > Protocol.MaxText) return Send(new List<WaitingItem>(), phone, "That text is too long. Save it as a file and send that.");
            return Send(new List<WaitingItem> { item }, phone, null);
        }

        public string SendClipboard(string phone = "")
        {
            TidySoon();
            try
            {
                if (Clipboard.ContainsFileDropList()) return SendFiles(Clipboard.GetFileDropList().Cast<string>().ToArray(), phone);
                string text = Clipboard.ContainsText() ? Clipboard.GetText(TextDataFormat.UnicodeText) : "";
                if (text != "") return SendText(text, phone);
                byte[] png = ClipboardReader.Picture();
                if (png != null) return Send(new List<WaitingItem> { Outbox.FromPicture(png) }, phone, null);
                return Send(new List<WaitingItem>(), phone, "There is nothing on the clipboard to send. Copy a text, a picture or files first.");
            }
            catch (Exception e) when (e is ExternalException || e is IOException || e is ArgumentException)
            {
                Log.Write("Reading the clipboard: " + e.Message);
                return Send(new List<WaitingItem>(), phone, "Another program was blocking the clipboard. Try again.");
            }
        }

        private string Send(List<WaitingItem> items, string phone, string problem)
        {
            Phone[] phones = Settings.Phones();
            if (items.Count == 0) { }
            else if (phone != "")
            {
                Phone match = phones.FirstOrDefault(p => string.Equals(p.Name, phone, StringComparison.OrdinalIgnoreCase));
                if (match == null)
                {
                    items.ForEach(Outbox.Discard);
                    return "No phone called \"" + phone + "\" is set up.";
                }
                Add(items, match.Id);
            }
            // With one phone there is nothing to choose, and "any" still works after its app has been reinstalled.
            else if (phones.Length < 2) Add(items, Guid.Empty);
            else
            {
                _undecided.AddRange(items);
                if (_undecided.Count == items.Count) Later(() => AskWhichPhone(phones)); // Otherwise the question is already on screen.
            }

            if (problem != null) Tell("Not everything was sent", problem, ShowWindow);
            return problem ?? "";
        }

        private void AskWhichPhone(Phone[] phones)
        {
            Phone chosen = null;
            using (var picker = new PhonePicker(this, phones))
                if (picker.ShowDialog() == DialogResult.OK) chosen = picker.Chosen;
            List<WaitingItem> items = _undecided.ToList();
            _undecided.Clear();
            if (chosen != null) Add(items, chosen.Id);
            else items.ForEach(Outbox.Discard);
        }

        private void Add(List<WaitingItem> items, Guid phone)
        {
            Outbox.Add(items, phone);
            // A phone that is listening collects within a moment, so wait before saying how it went.
            var wait = new Timer { Interval = 2500 };
            wait.Tick += delegate
            {
                wait.Dispose();
                if (_window != null && Form.ActiveForm == _window) return; // Already visible in the list.
                string title = items.Count == 1 ? items[0].Name : items.Count + " files";
                WaitingItem failed = items.FirstOrDefault(i => i.Problem != null);
                if (failed != null) Tell(title, failed.Problem, ShowWindow);
                else if (items.All(i => i.Delivered)) Tell(title, "Delivered to " + items[0].DeliveredTo + ".", ShowWindow);
                else Tell(title, Settings.Phones().Length == 0 ? "Set up your phone to collect it." : "Waiting for your phone. " + HowToCollect, ShowWindow);
            };
            wait.Start();
        }

        // ---- Phone to PC ----

        /// <summary>Called on a network thread, once everything has been saved.</summary>
        private Outcome Deliver(Received r)
        {
            return (Outcome)_ui.Invoke((Func<Outcome>)(() =>
            {
                _last = r;
                _copyLast.Enabled = true;
                TidySoon();
                Outcome outcome = Outcome.SavedOnly;
                bool copyFailed = false;
                if (Settings.AutoCopy || r.Text != null) // Text isn't saved anywhere, so it is always copied.
                {
                    try { outcome = ClipboardWriter.Put(r); }
                    catch (Exception e) { copyFailed = true; Log.Write("Clipboard: " + e.Message); }
                }

                string title = r.Files.Count == 0 ? "Text from " + r.From : r.Files.Count == 1 ? Path.GetFileName(r.Files[0]) : r.Files.Count + " files from " + r.From;
                int got = r.Files.Count + (r.Text != null ? 1 : 0);
                if (got < r.Expected) title += " (" + got + " of " + r.Expected + " arrived)";
                string body = outcome != Outcome.SavedOnly ? "Copied. Press Ctrl+V to paste."
                    : copyFailed ? (r.Files.Count > 0 ? "Saved, but another program" : "Another program") + " was blocking the clipboard. Right-click the icon and choose Copy last item again."
                    : "Saved.";
                if (r.Files.Count > 0) body += "\nClick to open the folder.";
                Tell(title, body, ShowLastFile);
                return outcome;
            }));
        }

        private void CopyLast()
        {
            if (_last == null) return;
            _last.Files.RemoveAll(f => !File.Exists(f));
            if (!_last.Any) { Tell("Nothing to copy", "The last item was moved or deleted.", OpenFolder); return; }
            TidySoon();
            try { ClipboardWriter.Put(_last); }
            catch (Exception e) { Log.Write("Clipboard: " + e.Message); }
        }

        private void OpenFolder()
        {
            try { Directory.CreateDirectory(Settings.Folder); }
            catch (Exception e) { Log.Write("Folder: " + e.Message); }
            Open("explorer.exe", "\"" + Settings.Folder + "\"");
        }

        private void ShowLastFile()
        {
            string file = _last == null ? null : _last.Files.LastOrDefault();
            if (file != null && File.Exists(file)) Open("explorer.exe", "/select,\"" + file + "\"");
            else if (file != null) OpenFolder();
        }

        /// <summary>For Explorer and the project's web page. Never used on a received file itself.</summary>
        public static void Open(string program, string arguments = "")
        {
            try { using (Process.Start(program, arguments)) { } }
            catch (Exception e) { Log.Write(program + ": " + e.Message); }
        }

        // ---- Settings ----

        public void SetAutoCopy(bool on)
        {
            Settings.AutoCopy = on;
            Settings.Save();
            _autoCopy.Checked = on;
            RefreshWindow();
        }

        /// <summary>False when another program already uses it.</summary>
        public bool SetShortcut(Keys keys)
        {
            if (!_shortcut.Set(keys)) return false;
            Settings.ShortcutKeys = keys;
            return true;
        }

        /// <summary>
        /// What the user chose the first time. Listening starts after the firewall question, or Windows would ask one of
        /// its own. Returns what went wrong, or null.
        /// </summary>
        public string FinishSetup(int port, string network)
        {
            if (Network.IsTaken(port)) return Taken(port);
            Settings.Port = port;
            Settings.Network = network;
            Settings.NeedsSetup = false;
            Settings.Save();
            if (!Install.FirewallIsReady(Settings)) Install.AllowThroughFirewall(Settings);
            ListenProblem = Listen(port);
            return null;
        }

        /// <summary>Returns what went wrong, or null.</summary>
        public string ChangePort(int port)
        {
            string problem = Listen(port);
            if (problem != null) return problem;
            ListenProblem = null;
            Settings.Port = port;
            Settings.Save();
            return null;
        }

        private string Listen(int port)
        {
            if (_server == null) return ListenProblem;
            try { _server.Listen(port); return null; }
            catch (SocketException e)
            {
                Log.Write("Port " + port + ": " + e.Message);
                return Taken(port);
            }
        }

        private static string Taken(int port) { return "Port " + port + " is already used by another program. Choose another one."; }

        /// <summary>The window shows a reminder for as long as the rule is missing.</summary>
        public void AllowThroughFirewall()
        {
            Install.AllowThroughFirewall(Settings);
            RefreshWindow();
        }

        public void NewCode()
        {
            Settings.ChangeCode();
            Outbox.ReleaseFrom(null);
        }

        public void Forget(Phone phone)
        {
            Settings.Forget(phone.Id);
            Outbox.ReleaseFrom(phone.Id);
        }

        /// <summary>
        /// Whether closing for an update would go unnoticed: no window, no transfer, and no text that is still waiting,
        /// because text is only kept in memory.
        /// </summary>
        public bool IsQuiet
        {
            get
            {
                return _window == null && _undecided.Count == 0 && (_server == null || _server.IsQuiet)
                    && Outbox.Snapshot().All(i => i.Text == null || i.Delivered);
            }
        }

        public void TellAboutUpdate(string version) { Tell("Version " + version + " is ready", "Click to install it.", ShowWindow); }

        // ---- Window and notifications ----

        private void ShowWindow()
        {
            if (_window == null)
            {
                _window = new MainWindow(this);
                _window.FormClosed += delegate { _window = null; TidySoon(); };
            }
            _window.Show();
            if (_window.WindowState == FormWindowState.Minimized) _window.WindowState = FormWindowState.Normal;
            _window.Activate();
        }

        public void RefreshWindow() { if (_window != null) _window.RefreshAll(); }

        private void Tell(string title, string body, Action clicked)
        {
            _balloonClicked = clicked;
            _tray.ShowBalloonTip(5000, title.Length > 60 ? title.Substring(0, 57) + "..." : title, body, ToolTipIcon.None);
        }

        private void Quit()
        {
            if (_window != null) _window.Close();
            if (_server != null) _server.Stop();
            _shortcut.Set(Keys.None);
            _tray.Visible = false;
            _tray.Dispose();
            ExitThread();
        }
    }

    /// <summary>One keyboard shortcut that works in every program.</summary>
    internal sealed class Shortcut : NativeWindow
    {
        private const int HotkeyMessage = 0x0312;
        private const uint Alt = 1, Control = 2, Shift = 4, NoRepeat = 0x4000;

        [DllImport("user32.dll")] private static extern bool RegisterHotKey(IntPtr window, int id, uint modifiers, uint key);
        [DllImport("user32.dll")] private static extern bool UnregisterHotKey(IntPtr window, int id);

        private Keys _current = Keys.None;
        public event Action Pressed;

        public Shortcut() { CreateHandle(new CreateParams()); }

        public bool Set(Keys keys)
        {
            if (keys == _current) return true;
            if (_current != Keys.None) UnregisterHotKey(Handle, 1);
            if (keys != Keys.None && !Register(keys))
            {
                if (_current != Keys.None) Register(_current);
                return false;
            }
            _current = keys;
            return true;
        }

        private bool Register(Keys keys)
        {
            uint modifiers = NoRepeat | ((keys & Keys.Alt) != 0 ? Alt : 0) | ((keys & Keys.Control) != 0 ? Control : 0) | ((keys & Keys.Shift) != 0 ? Shift : 0);
            return RegisterHotKey(Handle, 1, modifiers, (uint)(keys & Keys.KeyCode));
        }

        protected override void WndProc(ref Message m)
        {
            if (m.Msg == HotkeyMessage && Pressed != null) Pressed();
            base.WndProc(ref m);
        }
    }
}
