using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

namespace PasteBounce
{
    internal static class Program
    {
        [DllImport("user32.dll")]
        private static extern bool AllowSetForegroundWindow(int processId);

        [STAThread]
        private static int Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Log.File = Path.Combine(Settings.DefaultDir, "log.txt");

            if (args.Contains(App.UninstallCommand)) { Install.Uninstall(); return 0; }
            if (args.FirstOrDefault() == App.CheckUpdateCommand) return UpdateCheck.Run(args);
            Order order = Order.From(args);
            if (Install.HandOver(order.ToWords())) return 0;

            bool first;
            using (var running = new Mutex(true, App.Instance, out first))
            {
                if (!first) return PassOn(order);
                if (order.Command == App.QuitCommand) return 0;
                Application.ThreadException += (s, e) => Log.Write("Error: " + e.Exception);
                Application.Run(new TrayApp(order));
                running.ReleaseMutex();
                return 0;
            }
        }

        /// <summary>Hands the order to the copy that is already running. The exit code says whether it was accepted.</summary>
        private static int PassOn(Order order)
        {
            AllowSetForegroundWindow(-1); // Lets the other copy bring its window to the front.
            try
            {
                string problem = Pipe.Send(order.ToWords());
                if (problem == "") return 0;
                Console.Error.WriteLine(problem);
            }
            catch (Exception e) when (e is TimeoutException || e is IOException || e is UnauthorizedAccessException)
            {
                Log.Write("The running copy didn't answer: " + e.Message);
                if (!Settings.IsTest)
                    MessageBox.Show(App.Name + " is already running, but it isn't answering.\n\nEnd it in Task Manager, then open it again.", App.Name, MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
            return 1;
        }
    }

    /// <summary>What the app was started for. No command means "show the window".</summary>
    internal sealed class Order
    {
        public string Command = "";
        /// <summary>Name of the phone. Empty: ask if there is more than one.</summary>
        public string Phone = "";
        public readonly List<string> Files = new List<string>();

        public static Order From(string[] words)
        {
            var order = new Order();
            for (int i = 0; i < words.Length; i++)
            {
                if (words[i] == App.PhoneOption && i + 1 < words.Length) order.Phone = words[++i];
                else if (words[i].StartsWith("--")) order.Command = words[i];
                else order.Files.Add(FullPath(words[i]));
            }
            // Files dropped onto the exe itself arrive without a command.
            if (order.Command == "" && order.Files.Count > 0) order.Command = App.SendCommand;
            return order;
        }

        public string[] ToWords()
        {
            var words = new List<string>();
            if (Command != "") words.Add(Command);
            if (Phone != "") { words.Add(App.PhoneOption); words.Add(Phone); }
            words.AddRange(Files);
            return words.ToArray();
        }

        private static string FullPath(string path)
        {
            try { return Path.GetFullPath(path); }
            catch (Exception) { return path; } // Reported later, as a file that can't be found.
        }
    }
}
