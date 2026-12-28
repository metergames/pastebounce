using System;
using System.Collections.Generic;
using System.Drawing;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Windows.Forms;

namespace PasteBounce
{
    /// <summary>Shows what to type on the phone, plus the few options there are.</summary>
    internal sealed class SetupForm : Form
    {
        private readonly TrayApp _app;
        private readonly TextBox _code = Value("");
        private readonly TextBox _folder = Value("");

        public SetupForm(TrayApp app, Settings settings)
        {
            _app = app;
            Text = "PasteBounce";
            Icon = app.AppIcon;
            Font = new Font("Segoe UI", 10f);
            BackColor = SystemColors.Window;
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            AutoSize = true;
            AutoSizeMode = AutoSizeMode.GrowAndShrink;
            Padding = new Padding(20);

            var grid = new TableLayoutPanel { AutoSize = true, ColumnCount = 3, Dock = DockStyle.Fill };

            var heading = new Label { Text = "Type these into the phone app", AutoSize = true, Font = new Font("Segoe UI Semibold", 13f), Margin = new Padding(3, 0, 3, 12) };
            grid.Controls.Add(heading, 0, 0);
            grid.SetColumnSpan(heading, 3);

            string[] addresses = LocalAddresses();
            Row(grid, 1, "PC address", Value(addresses.Length > 0 ? string.Join("   or   ", addresses) : "No network found"), null);
            Row(grid, 2, "Port (TCP)", Value(settings.Port.ToString()), null);
            _code.Text = settings.Code;
            _code.Font = new Font("Consolas", 12f);
            Row(grid, 3, "Pairing code", _code, Button("New code", delegate
            {
                if (MessageBox.Show(this, "Your phone will stop working until you type the new code into it. Make a new code?",
                        "PasteBounce", MessageBoxButtons.OKCancel, MessageBoxIcon.Question) != DialogResult.OK) return;
                settings.Code = Settings.NewCode();
                settings.Save();
                _code.Text = settings.Code;
            }));
            _folder.Text = settings.Folder;
            Row(grid, 4, "Save files in", _folder, Button("Change", delegate
            {
                using (var d = new FolderBrowserDialog { SelectedPath = settings.Folder, Description = "Where should files from your phone go?" })
                {
                    if (d.ShowDialog(this) != DialogResult.OK) return;
                    settings.Folder = d.SelectedPath;
                    settings.Save();
                    _folder.Text = settings.Folder;
                }
            }));

            var copy = new CheckBox { Text = "Copy what arrives, ready for Ctrl+V", AutoSize = true, Checked = settings.AutoCopy, Margin = new Padding(3, 14, 3, 3) };
            copy.CheckedChanged += delegate { _app.SetAutoCopy(copy.Checked); };
            grid.Controls.Add(copy, 0, 5);
            grid.SetColumnSpan(copy, 3);

            var start = new CheckBox { Text = "Start with Windows", AutoSize = true, Checked = TrayApp.StartsWithWindows };
            start.CheckedChanged += delegate { TrayApp.StartsWithWindows = start.Checked; };
            grid.Controls.Add(start, 0, 6);
            grid.SetColumnSpan(start, 3);

            var note = new Label { Text = "Closing this window keeps PasteBounce running next to the clock.", AutoSize = true, ForeColor = SystemColors.GrayText, Margin = new Padding(3, 14, 3, 0) };
            grid.Controls.Add(note, 0, 7);
            grid.SetColumnSpan(note, 3);

            Controls.Add(grid);
            ActiveControl = heading;
        }

        private static TextBox Value(string text)
        {
            return new TextBox
            {
                Text = text, ReadOnly = true, BorderStyle = BorderStyle.None, BackColor = SystemColors.Window,
                Width = 330, Anchor = AnchorStyles.Left, TabStop = false
            };
        }

        private static Button Button(string text, EventHandler click)
        {
            var b = new Button { Text = text, AutoSize = true, FlatStyle = FlatStyle.System, Anchor = AnchorStyles.Left };
            b.Click += click;
            return b;
        }

        private static void Row(TableLayoutPanel grid, int row, string name, Control value, Control action)
        {
            grid.Controls.Add(new Label { Text = name, AutoSize = true, ForeColor = SystemColors.GrayText, Anchor = AnchorStyles.Left, Margin = new Padding(3, 8, 16, 8) }, 0, row);
            grid.Controls.Add(value, 1, row);
            if (action != null) grid.Controls.Add(action, 2, row);
        }

        /// <summary>Addresses on adapters that have a gateway, so WSL and Hyper-V switches don't show up.</summary>
        private static string[] LocalAddresses()
        {
            var found = new List<string>();
            var withoutGateway = new List<string>();
            try
            {
                foreach (NetworkInterface nic in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (nic.OperationalStatus != OperationalStatus.Up || nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                    IPInterfaceProperties p = nic.GetIPProperties();
                    bool gateway = false;
                    foreach (GatewayIPAddressInformation g in p.GatewayAddresses)
                        if (g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any)) gateway = true;
                    foreach (UnicastIPAddressInformation a in p.UnicastAddresses)
                        if (a.Address.AddressFamily == AddressFamily.InterNetwork) (gateway ? found : withoutGateway).Add(a.Address.ToString());
                }
            }
            catch (Exception e) { Log.Write("Addresses: " + e.Message); }
            return (found.Count > 0 ? found : withoutGateway).ToArray();
        }
    }
}
