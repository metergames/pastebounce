using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Linq;
using System.Net.NetworkInformation;
using System.Windows.Forms;

namespace PasteBounce
{
    /// <summary>Three pages: what is waiting for the phone, what to type on the phone, and the few options there are.</summary>
    internal sealed class MainWindow : Form
    {
        private static readonly Color Accent = Color.FromArgb(0x25, 0x63, 0xEB);
        private static readonly Color Soft = Color.FromArgb(0xE9, 0xF0, 0xFD);
        private static readonly Color Muted = Color.FromArgb(0x5C, 0x63, 0x70);

        private readonly TrayApp _app;
        private readonly Settings _settings;
        private readonly Panel _pages = new Panel { Dock = DockStyle.Fill, Margin = Padding.Empty };
        private readonly FlowLayoutPanel _tabs = new FlowLayoutPanel { AutoSize = true, Margin = new Padding(0, 0, 0, 12), WrapContents = false };
        private readonly TableLayoutPanel _banner;
        private readonly Label _bannerText;
        private readonly Button _bannerButton;

        private WaitingList _list;
        private Button _remove;
        private Label _hint;
        private Control _choose;
        private Control _details;
        private TextBox _address;
        private TextBox _port;
        private TextBox _code;
        private TableLayoutPanel _phones;
        private TextBox _folder;
        private ComboBox _network;
        private CheckBox _autoCopy;
        private ComboBox _updateEvery;
        private CheckBox _updateInstall;
        private Label _updateStatus;
        private Button _updateNow;
        private bool _refreshing;

        public MainWindow(TrayApp app)
        {
            _app = app;
            _settings = app.Settings;
            // Everything is written for 96 dpi and scaled in one go by the layout at the end.
            SuspendLayout();
            AutoScaleDimensions = new SizeF(96f, 96f);
            AutoScaleMode = AutoScaleMode.Dpi;
            Text = App.Name;
            Icon = app.AppIcon;
            Font = new Font("Segoe UI", 9.75f);
            BackColor = Color.White;
            ForeColor = Color.FromArgb(0x1C, 0x1F, 0x26);
            ClientSize = new Size(580, 580);
            MinimumSize = new Size(520, 480);
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            KeyPreview = true;
            AllowDrop = true;
            Padding = new Padding(18, 14, 18, 14);

            _bannerText = new Label { AutoSize = true, Anchor = AnchorStyles.Left | AnchorStyles.Right, Margin = new Padding(10, 9, 6, 9) };
            _bannerButton = MakeButton("Allow", delegate { _app.AllowThroughFirewall(); });
            _bannerButton.Margin = new Padding(3, 5, 8, 5);
            _banner = Grid(2);
            _banner.BackColor = Color.FromArgb(0xFF, 0xF3, 0xD6);
            _banner.Margin = new Padding(0, 0, 0, 12);
            _banner.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            _banner.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            _banner.Controls.Add(_bannerText, 0, 0);
            _banner.Controls.Add(_bannerButton, 1, 0);

            var root = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 3 };
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            root.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            root.Controls.Add(_tabs, 0, 0);
            root.Controls.Add(_banner, 0, 1);
            root.Controls.Add(_pages, 0, 2);
            Controls.Add(root);

            RadioButton send = AddPage("Send to phone", SendPage());
            RadioButton setup = AddPage("Phone setup", SetupPage());
            AddPage("Settings", SettingsPage());

            // Until a phone has connected, the only useful page is the one that explains how to set it up.
            (_settings.Phones().Length == 0 ? setup : send).Checked = true;

            ResumeLayout(false);
            PerformLayout();
            Height = Math.Min(Height, Screen.PrimaryScreen.WorkingArea.Height); // On a small laptop, the pages scroll.

            RefreshAll();
            NetworkChange.NetworkAddressChanged += OnNetworkChanged;
            FormClosed += delegate { NetworkChange.NetworkAddressChanged -= OnNetworkChanged; };
        }

        // ---- Pages ----

        private RadioButton AddPage(string title, Control page)
        {
            page.Dock = DockStyle.Fill;
            page.Visible = false;
            _pages.Controls.Add(page);
            // Radio buttons that look like tabs: arrow keys and screen readers work without extra code.
            var tab = new RadioButton
            {
                Text = title,
                Appearance = Appearance.Button,
                AutoSize = true,
                FlatStyle = FlatStyle.Flat,
                Padding = new Padding(8, 3, 8, 3),
                Margin = new Padding(0, 0, 6, 0),
                TextAlign = ContentAlignment.MiddleCenter,
                Cursor = Cursors.Hand
            };
            tab.FlatAppearance.BorderSize = 0;
            tab.FlatAppearance.CheckedBackColor = Soft;
            tab.FlatAppearance.MouseOverBackColor = Color.FromArgb(0xF3, 0xF5, 0xF9);
            tab.CheckedChanged += delegate
            {
                page.Visible = tab.Checked;
                tab.ForeColor = tab.Checked ? Accent : Muted;
            };
            tab.ForeColor = Muted;
            _tabs.Controls.Add(tab);
            return tab;
        }

        private Control SendPage()
        {
            var drop = new DropArea { Dock = DockStyle.Fill, Height = 104, Margin = new Padding(0, 0, 0, 12), Edge = Accent, BackColor = Color.FromArgb(0xF8, 0xFA, 0xFE) };
            var inside = Grid(1);
            inside.Anchor = AnchorStyles.None;
            inside.BackColor = Color.Transparent;
            inside.Dock = DockStyle.None;
            inside.Controls.Add(new Label { Text = "Drop files here", AutoSize = true, Anchor = AnchorStyles.None, Font = new Font("Segoe UI Semibold", 12f), Margin = new Padding(3, 0, 3, 8) });
            var buttons = new FlowLayoutPanel { AutoSize = true, Anchor = AnchorStyles.None, Margin = Padding.Empty, WrapContents = false };
            buttons.Controls.Add(MakeButton("Choose files...", delegate { _app.ChooseFiles(this); }));
            buttons.Controls.Add(MakeButton("Send clipboard", delegate { _app.SendClipboard(); }));
            inside.Controls.Add(buttons);
            var center = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 1, BackColor = Color.Transparent };
            center.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            center.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            center.Controls.Add(inside);
            drop.Controls.Add(center);

            _list = new WaitingList { Dock = DockStyle.Fill, Margin = new Padding(0, 0, 0, 8) };
            _list.SelectedIndexChanged += delegate { _remove.Enabled = _list.SelectedItems.Count > 0; };
            _list.KeyDown += (s, e) => { if (e.KeyCode == Keys.Delete) RemoveSelected(); };

            _hint = new Label { AutoSize = true, ForeColor = Muted, Anchor = AnchorStyles.Left | AnchorStyles.Right, Margin = new Padding(0, 3, 8, 0) };
            _remove = MakeButton("Remove", delegate { RemoveSelected(); });
            _remove.Enabled = false;
            var bottom = Grid(2);
            bottom.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            bottom.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            bottom.Margin = Padding.Empty;
            bottom.Controls.Add(_hint, 0, 0);
            bottom.Controls.Add(_remove, 1, 0);

            var page = new TableLayoutPanel { ColumnCount = 1, RowCount = 3, Margin = Padding.Empty };
            page.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100)); // Long texts wrap instead of widening the page.
            page.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            page.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            page.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            page.Controls.Add(drop, 0, 0);
            page.Controls.Add(_list, 0, 1);
            page.Controls.Add(bottom, 0, 2);
            return page;
        }

        private Control SetupPage()
        {
            _choose = ChoosePage();
            _details = DetailsPage();
            var page = new Panel();
            foreach (Control part in new[] { _choose, _details })
            {
                part.Dock = DockStyle.Fill;
                part.Visible = false;
                page.Controls.Add(part);
            }
            return page;
        }

        /// <summary>Only the first time. Nothing listens and nothing is allowed until the user has decided this.</summary>
        private Control ChoosePage()
        {
            TableLayoutPanel grid = Form3();
            Heading(grid, "How should your phone connect to this PC?");
            TextBox port = PortBox();
            port.Text = _settings.Port.ToString();
            Row(grid, "Port (TCP)", port, null);
            ComboBox network = NetworkBox();
            FillNetworks(network, _settings.Network);
            Row(grid, "Connection", network, null);
            Note(grid, "Any free port works. Automatic uses every connection of this PC, and keeps working when a VPN goes on or off. You can change both later.");

            Action next = () =>
            {
                int number;
                if (!TryPort(port, out number)) return;
                string problem = _app.FinishSetup(number, ((Choice)network.SelectedItem).Id);
                if (problem != null) { Say(problem); port.Focus(); return; }
                RefreshAll();
            };
            port.KeyDown += (s, e) => { if (e.KeyCode == Keys.Enter) { e.SuppressKeyPress = true; next(); } };
            Button go = MakeButton("Continue", delegate { next(); });
            go.Margin = new Padding(3, 12, 3, 6);
            Wide(grid, go);
            Note(grid, "Windows then asks for permission once, so its firewall lets your phone in.");
            return Scrolling(grid);
        }

        private Control DetailsPage()
        {
            TableLayoutPanel grid = Form3();
            Heading(grid, "Type these into " + App.Name + " on your phone");
            _address = ReadOnlyBox("PC address");
            _address.Font = new Font("Consolas", 12f);
            Row(grid, "PC address", _address, null);

            _port = PortBox();
            _port.KeyDown += (s, e) => { if (e.KeyCode == Keys.Enter) { e.SuppressKeyPress = true; ChangePort(); } };
            Row(grid, "Port (TCP)", _port, MakeButton("Change", delegate { ChangePort(); }));

            _code = ReadOnlyBox("Pairing code");
            _code.Font = new Font("Consolas", 12f);
            Row(grid, "Pairing code", _code, MakeButton("New code", delegate
            {
                if (!Ask("Every phone will stop working until you type the new code into it. Make a new code?")) return;
                _app.NewCode();
                RefreshAll();
            }));
            Note(grid, "The code itself is never sent, and everything you send is encrypted. Your phone needs to be on the same network, or on a VPN to it.");

            Heading(grid, "Phones").Margin = new Padding(0, 16, 0, 6);
            _phones = Grid(2);
            _phones.Margin = Padding.Empty;
            grid.Controls.Add(_phones, 0, grid.RowCount++);
            grid.SetColumnSpan(_phones, 3);
            return Scrolling(grid);
        }

        private Control SettingsPage()
        {
            TableLayoutPanel grid = Form3();
            _folder = ReadOnlyBox("Folder for received files");
            Row(grid, "Save files in", _folder, MakeButton("Change", delegate
            {
                using (var d = new FolderBrowserDialog { SelectedPath = _settings.Folder, Description = "Where should files from your phone go?" })
                {
                    if (d.ShowDialog(this) != DialogResult.OK) return;
                    _settings.Folder = d.SelectedPath;
                    _settings.Save();
                    RefreshAll();
                }
            }));

            _network = NetworkBox();
            _network.SelectedIndexChanged += delegate
            {
                if (_refreshing) return;
                _settings.Network = ((Choice)_network.SelectedItem).Id;
                _settings.Save();
                RefreshAll();
            };
            Row(grid, "Connection", _network, null);
            Note(grid, "Automatic works with a VPN on this PC on or off. Pick one only to let phones in through that connection and no other.");

            TextBox keys = ReadOnlyBox("Shortcut for sending the clipboard");
            keys.TabStop = true;
            keys.BorderStyle = BorderStyle.FixedSingle;
            keys.ShortcutsEnabled = false;
            Action show = () => keys.Text = _settings.ShortcutKeys == Keys.None ? "Click here and press the keys" : new KeysConverter().ConvertToString(_settings.ShortcutKeys);
            keys.KeyDown += (s, e) =>
            {
                e.SuppressKeyPress = true;
                bool modifierOnly = e.KeyCode == Keys.ControlKey || e.KeyCode == Keys.ShiftKey || e.KeyCode == Keys.Menu || e.KeyCode == Keys.LWin || e.KeyCode == Keys.RWin;
                if (modifierOnly || !(e.Control || e.Alt)) return; // A plain letter would stop working everywhere else.
                if (_app.SetShortcut(e.KeyData)) _settings.Save();
                else Say("Another program already uses " + new KeysConverter().ConvertToString(e.KeyData) + ". Try other keys.");
                show();
            };
            show();
            Row(grid, "Send clipboard with", keys, MakeButton("Clear", delegate { _app.SetShortcut(Keys.None); _settings.Save(); show(); }));

            _autoCopy = new CheckBox { Text = "Copy what arrives, ready for Ctrl+V", AutoSize = true, Margin = new Padding(3, 14, 3, 3) };
            _autoCopy.CheckedChanged += delegate { if (!_refreshing) _app.SetAutoCopy(_autoCopy.Checked); };
            Wide(grid, _autoCopy);
            var start = new CheckBox { Text = "Start with Windows", AutoSize = true, Checked = Install.StartsWithWindows };
            start.CheckedChanged += delegate { Install.SetStartsWithWindows(start.Checked); };
            Wide(grid, start);
            Note(grid, "Closing this window keeps " + App.Name + " running next to the clock.");

            Heading(grid, "Updates").Margin = new Padding(0, 16, 0, 6);
            _updateNow = MakeButton("Check now", delegate { if (_app.Updates.Ready != null) _app.Updates.Install(); else _app.Updates.Check(true); });
            Row(grid, "This version", new Label { Text = App.Version, AutoSize = true, Anchor = AnchorStyles.Left }, _updateNow);
            _updateEvery = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Anchor = AnchorStyles.Left | AnchorStyles.Right, AccessibleName = "Check for updates" };
            foreach (int hours in Updates.Choices)
                _updateEvery.Items.Add(hours == 0 ? "Only when I click Check now" : hours == 168 ? "Every week" : hours == 24 ? "Every day" : "Every " + hours + " hours");
            _updateEvery.SelectedIndexChanged += delegate { if (!_refreshing) SaveUpdates(); };
            Row(grid, "Check", _updateEvery, null);
            _updateInstall = new CheckBox { Text = "Install updates automatically", AutoSize = true };
            _updateInstall.CheckedChanged += delegate { if (!_refreshing) SaveUpdates(); };
            Wide(grid, _updateInstall);
            _updateStatus = Note(grid, "");

            var links = new FlowLayoutPanel { AutoSize = true, Margin = new Padding(0, 14, 0, 0) };
            links.Controls.Add(Link("Website and help", delegate { TrayApp.Open(App.Website); }));
            links.Controls.Add(Link("Remove from this PC...", delegate { TrayApp.Open(Application.ExecutablePath, App.UninstallCommand); }));
            Wide(grid, links);
            return Scrolling(grid);
        }

        private void SaveUpdates()
        {
            _settings.UpdateEvery = Updates.Choices[_updateEvery.SelectedIndex];
            _settings.UpdateInstall = _updateInstall.Checked;
            _settings.Save();
            _app.Updates.Schedule();
            RefreshAll();
        }

        // ---- Keeping it up to date ----

        private void OnNetworkChanged(object sender, EventArgs e)
        {
            try { BeginInvoke((Action)RefreshAll); }
            catch (InvalidOperationException) { } // The window has just closed.
        }

        public void RefreshAll()
        {
            if (IsDisposed) return;
            _refreshing = true;
            try
            {
                bool firewall = Install.FirewallIsReady(_settings);
                _bannerText.Text = _app.ListenProblem ?? "Windows Firewall doesn't let your phone in yet.";
                _bannerButton.Visible = _app.ListenProblem == null;
                _banner.Visible = _app.ListenProblem != null || (!firewall && !_settings.NeedsSetup);
                _choose.Visible = _settings.NeedsSetup;
                _details.Visible = !_settings.NeedsSetup;

                WaitingItem[] items = _app.Outbox.Snapshot();
                RefreshList(items);
                _hint.Text = items.Any(i => !i.Delivered && i.Problem == null) ? TrayApp.HowToCollect
                    : "Nothing is waiting. In Explorer, you can also right-click files and choose Send to > Phone.";

                string[] addresses = Network.AddressesFor(_settings.Network).Select(a => a.ToString()).ToArray();
                _address.Text = addresses.Length > 0 ? string.Join("  or  ", addresses) : "Not connected to a network";
                if (!_port.Focused) _port.Text = _settings.Port.ToString();
                _code.Text = _settings.Code;
                _folder.Text = _settings.Folder;
                _autoCopy.Checked = _settings.AutoCopy;
                if (!_network.DroppedDown) FillNetworks(_network, _settings.Network);
                RefreshPhones();
                RefreshUpdates();
            }
            finally { _refreshing = false; }
        }

        private void RefreshList(WaitingItem[] items)
        {
            var selected = new HashSet<Guid>(_list.SelectedItems.Cast<ListViewItem>().Select(i => (Guid)i.Tag));
            Phone[] phones = _settings.Phones();
            _list.BeginUpdate();
            _list.Items.Clear();
            _list.ShowGroups = items.Any(i => i.Delivered || i.Problem != null); // Otherwise the only heading would say what every row says.
            foreach (WaitingItem item in items.Reverse())
            {
                Phone phone = phones.FirstOrDefault(p => p.Id == item.Phone);
                string status = item.Problem ?? (item.Delivered ? "Delivered to " + item.DeliveredTo : "Waiting for " + (phone == null ? "your phone" : phone.Name));
                _list.Items.Add(new ListViewItem(new[] { item.Name, SizeText(item.Size), status }, _list.GroupOf(item))
                {
                    Tag = item.Id,
                    ToolTipText = item.Problem ?? "",
                    ForeColor = item.Problem != null ? Color.Firebrick : item.Delivered ? Muted : ForeColor,
                    Selected = selected.Contains(item.Id)
                });
            }
            _list.FitColumns();
            _list.EndUpdate();
            _remove.Enabled = _list.SelectedItems.Count > 0;
        }

        private static void FillNetworks(ComboBox box, string chosen)
        {
            var choices = new List<Choice> { new Choice { Id = "", Text = "Automatic" } };
            choices.AddRange(Network.All().Select(n => new Choice { Id = n.Id, Text = n.ToString() }));
            if (choices.All(c => c.Id != chosen)) choices.Add(new Choice { Id = chosen, Text = "The one you picked isn't connected" });
            box.Items.Clear();
            box.Items.AddRange(choices.ToArray());
            box.SelectedItem = choices.First(c => c.Id == chosen);
        }

        private void RefreshUpdates()
        {
            Updates updates = _app.Updates;
            if (updates == null) return; // The app is still starting.
            _updateEvery.SelectedIndex = Array.IndexOf(Updates.Choices, _settings.UpdateEvery);
            _updateInstall.Checked = _settings.UpdateInstall;
            _updateStatus.Text = updates.Status;
            _updateNow.Text = updates.Ready != null ? "Install now" : "Check now";
            _updateNow.Enabled = !updates.Checking;
        }

        private void RefreshPhones()
        {
            _phones.SuspendLayout();
            foreach (Control old in _phones.Controls.Cast<Control>().ToArray()) old.Dispose();
            Phone[] phones = _settings.Phones();
            if (phones.Length == 0) _phones.Controls.Add(new Label { Text = "None yet. This changes as soon as your phone connects.", AutoSize = true, ForeColor = Muted, Margin = new Padding(3, 3, 3, 3) });
            for (int i = 0; i < phones.Length; i++)
            {
                Phone phone = phones[i];
                _phones.Controls.Add(new Label { Text = phone.Name, AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(3, 5, 12, 5) }, 0, i);
                _phones.Controls.Add(Link("Forget", delegate
                {
                    if (!Ask("Take " + phone.Name + " off this list? It comes back if it connects again. To lock a phone out, make a new pairing code.")) return;
                    _app.Forget(phone);
                    RefreshAll();
                }), 1, i);
            }
            _phones.ResumeLayout();
        }

        private void ChangePort()
        {
            int port;
            if (!TryPort(_port, out port)) return;
            if (port == _settings.Port && _app.ListenProblem == null) return;
            string problem = _app.ChangePort(port);
            if (problem != null) Say(problem);
            else
            {
                bool allowed = Install.FirewallIsReady(_settings);
                Say("Port " + port + " it is. Type it into your phone too." + (allowed ? "" : "\n\nWindows now asks for permission, so its firewall lets your phone in there."));
                if (!allowed) _app.AllowThroughFirewall();
            }
            ActiveControl = null;
            RefreshAll();
        }

        private void RemoveSelected()
        {
            Guid[] ids = _list.SelectedItems.Cast<ListViewItem>().Select(i => (Guid)i.Tag).ToArray();
            if (ids.Length > 0) _app.Outbox.Remove(ids);
        }

        // ---- Dropping and pasting ----

        protected override void OnDragEnter(DragEventArgs e)
        {
            e.Effect = (e.AllowedEffect & DragDropEffects.Copy) != 0 && (e.Data.GetDataPresent(DataFormats.FileDrop) || e.Data.GetDataPresent(DataFormats.UnicodeText))
                ? DragDropEffects.Copy : DragDropEffects.None;
        }

        protected override void OnDragDrop(DragEventArgs e)
        {
            var files = e.Data.GetData(DataFormats.FileDrop) as string[];
            var text = e.Data.GetData(DataFormats.UnicodeText) as string;
            ((RadioButton)_tabs.Controls[0]).Checked = true;
            // Let Explorer finish its side of the drop before anything else happens.
            BeginInvoke((Action)(() =>
            {
                if (files != null) _app.SendFiles(files);
                else if (!string.IsNullOrEmpty(text)) _app.SendText(text);
            }));
        }

        protected override void OnKeyDown(KeyEventArgs e)
        {
            if (e.KeyData == (Keys.Control | Keys.V) && ((RadioButton)_tabs.Controls[0]).Checked)
            {
                e.Handled = e.SuppressKeyPress = true;
                _app.SendClipboard();
            }
            else if (e.KeyData == Keys.Escape) Close();
            base.OnKeyDown(e);
        }

        // ---- Building blocks ----

        private void Say(string text) { MessageBox.Show(this, text, App.Name, MessageBoxButtons.OK, MessageBoxIcon.Information); }
        private bool Ask(string text) { return MessageBox.Show(this, text, App.Name, MessageBoxButtons.OKCancel, MessageBoxIcon.Question) == DialogResult.OK; }

        private static TableLayoutPanel Grid(int columns)
        {
            return new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = columns, Dock = DockStyle.Top };
        }

        /// <summary>Name, value, button.</summary>
        private static TableLayoutPanel Form3()
        {
            TableLayoutPanel grid = Grid(3);
            grid.RowCount = 0;
            grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            return grid;
        }

        private static Control Scrolling(Control content)
        {
            var panel = new Panel { AutoScroll = true };
            panel.Controls.Add(content);
            return panel;
        }

        private static void Row(TableLayoutPanel grid, string name, Control value, Control action)
        {
            int row = grid.RowCount++;
            grid.Controls.Add(new Label { Text = name, AutoSize = true, ForeColor = Muted, Anchor = AnchorStyles.Left, Margin = new Padding(3, 9, 16, 9) }, 0, row);
            grid.Controls.Add(value, 1, row);
            if (action != null)
            {
                action.Anchor = AnchorStyles.Left | AnchorStyles.Right; // All buttons as wide as the widest one.
                grid.Controls.Add(action, 2, row);
            }
            else grid.SetColumnSpan(value, 2);
        }

        private static void Wide(TableLayoutPanel grid, Control control)
        {
            grid.Controls.Add(control, 0, grid.RowCount++);
            grid.SetColumnSpan(control, 3);
        }

        private static TextBox PortBox()
        {
            var box = new TextBox { MinimumSize = new Size(80, 0), Anchor = AnchorStyles.Left, MaxLength = 5, AccessibleName = "Port" };
            box.KeyPress += (s, e) => { if (!char.IsDigit(e.KeyChar) && !char.IsControl(e.KeyChar)) e.Handled = true; };
            return box;
        }

        private bool TryPort(TextBox box, out int port)
        {
            if (int.TryParse(box.Text, out port) && Settings.IsPort(port)) return true;
            Say("Type a port between 1 and 65535.");
            box.Focus();
            return false;
        }

        private static ComboBox NetworkBox()
        {
            return new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Anchor = AnchorStyles.Left | AnchorStyles.Right, AccessibleName = "Connection" };
        }

        private static Label Heading(TableLayoutPanel grid, string text)
        {
            var label = new Label { Text = text, AutoSize = true, Font = new Font("Segoe UI Semibold", 12f), Margin = new Padding(0, 0, 0, 8) };
            Wide(grid, label);
            return label;
        }

        private static Label Note(TableLayoutPanel grid, string text)
        {
            var label = new Label { Text = text, AutoSize = true, ForeColor = Muted, Anchor = AnchorStyles.Left | AnchorStyles.Right, Margin = new Padding(3, 4, 3, 6) };
            Wide(grid, label);
            return label;
        }

        /// <summary>Text that can be selected and copied, but not changed.</summary>
        private static TextBox ReadOnlyBox(string name)
        {
            return new TextBox { ReadOnly = true, BorderStyle = BorderStyle.None, BackColor = Color.White, Anchor = AnchorStyles.Left | AnchorStyles.Right, TabStop = false, AccessibleName = name };
        }

        private static Button MakeButton(string text, EventHandler click)
        {
            var b = new Button { Text = text, AutoSize = true, FlatStyle = FlatStyle.System, Anchor = AnchorStyles.Left, Padding = new Padding(6, 0, 6, 0) };
            b.Click += click;
            return b;
        }

        private static LinkLabel Link(string text, Action click)
        {
            var link = new LinkLabel { Text = text, AutoSize = true, LinkColor = Accent, ActiveLinkColor = Accent, LinkBehavior = LinkBehavior.HoverUnderline, Anchor = AnchorStyles.Left, Margin = new Padding(3, 0, 12, 0) };
            link.LinkClicked += delegate { click(); };
            return link;
        }

        private static string SizeText(long bytes)
        {
            string[] units = { "bytes", "KB", "MB", "GB", "TB" };
            double size = bytes;
            int unit = 0;
            while (size >= 1024 && unit < units.Length - 1) { size /= 1024; unit++; }
            return size.ToString(unit == 0 || size >= 100 ? "0" : "0.#") + " " + units[unit];
        }

        private sealed class Choice
        {
            public string Id;
            public string Text;
            public override string ToString() { return Text; }
        }

        private sealed class DropArea : Panel
        {
            public Color Edge;

            public DropArea() { DoubleBuffered = true; ResizeRedraw = true; }

            protected override void OnPaint(PaintEventArgs e)
            {
                base.OnPaint(e);
                using (var pen = new Pen(Edge, 1.5f) { DashStyle = DashStyle.Dash })
                    e.Graphics.DrawRectangle(pen, 1, 1, Width - 3, Height - 3);
            }
        }

        private sealed class WaitingList : ListView
        {
            // Only the groups with something in them are shown.
            private readonly ListViewGroup _waiting = new ListViewGroup("Waiting for your phone");
            private readonly ListViewGroup _problem = new ListViewGroup("Can't be sent");
            private readonly ListViewGroup _delivered = new ListViewGroup("Delivered, won't be sent again");

            public ListViewGroup GroupOf(WaitingItem item) { return item.Delivered ? _delivered : item.Problem != null ? _problem : _waiting; }

            public WaitingList()
            {
                View = View.Details;
                FullRowSelect = true;
                HideSelection = false;
                ShowItemToolTips = true;
                HeaderStyle = ColumnHeaderStyle.Nonclickable;
                BorderStyle = BorderStyle.FixedSingle;
                AccessibleName = "Waiting for your phone";
                DoubleBuffered = true;
                Columns.Add("Item");
                Columns.Add("Size");
                Columns.Add("Status");
                Groups.AddRange(new[] { _waiting, _problem, _delivered });
            }

            protected override void OnResize(EventArgs e)
            {
                base.OnResize(e);
                FitColumns();
            }

            public void FitColumns()
            {
                if (Columns.Count < 3) return;
                int size = TextRenderer.MeasureText("1023.9 MB", Font).Width + 10;
                int rest = ClientSize.Width - size;
                Columns[2].Width = 0; // Or a scroll bar that Windows added while the list got narrower would stay.
                Columns[1].Width = size;
                Columns[0].Width = rest * 48 / 100;
                Columns[2].Width = rest - Columns[0].Width;
            }
        }
    }

    /// <summary>Only shown when more than one phone is set up.</summary>
    internal sealed class PhonePicker : Form
    {
        public Phone Chosen;

        public PhonePicker(TrayApp app, IEnumerable<Phone> phones)
        {
            SuspendLayout();
            AutoScaleDimensions = new SizeF(96f, 96f);
            AutoScaleMode = AutoScaleMode.Dpi;
            Text = "Send to which phone?";
            Icon = app.AppIcon;
            Font = new Font("Segoe UI", 9.75f);
            BackColor = Color.White;
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = MinimizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            TopMost = true;
            AutoSize = true;
            AutoSizeMode = AutoSizeMode.GrowAndShrink;
            Padding = new Padding(14);

            var stack = new FlowLayoutPanel { Location = new Point(14, 14), AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, FlowDirection = FlowDirection.TopDown, WrapContents = false };
            foreach (Phone phone in phones)
            {
                Phone mine = phone;
                var button = new Button { Text = phone.Name, Width = 280, Height = 36, FlatStyle = FlatStyle.System, UseMnemonic = false };
                button.Click += delegate { Chosen = mine; DialogResult = DialogResult.OK; };
                stack.Controls.Add(button);
            }
            Controls.Add(stack);
            ResumeLayout(false);
            PerformLayout();
            KeyPreview = true;
            KeyDown += (s, e) => { if (e.KeyCode == Keys.Escape) DialogResult = DialogResult.Cancel; };
            Shown += delegate { Activate(); };
        }
    }
}
