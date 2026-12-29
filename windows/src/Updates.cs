using System;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Timer = System.Windows.Forms.Timer;

namespace PasteBounce
{
    /// <summary>
    /// Asks GitHub now and then whether there is a newer version of the PC app, and installs it at a quiet moment.
    /// Asking happens in a second process that ends right away, so in between it costs neither memory nor processor time.
    /// </summary>
    internal sealed class Updates
    {
        /// <summary>In hours. 0 means only when the user asks.</summary>
        public static readonly int[] Choices = { 6, 12, 24, 168, 0 };

        private readonly TrayApp _app;
        private readonly Settings _settings;
        private readonly Timer _timer = new Timer();
        /// <summary>What went wrong last time, or null.</summary>
        private string _problem;

        public bool Checking { get; private set; }
        /// <summary>A version that has been downloaded and checked, or null.</summary>
        public string Ready { get; private set; }
        public string Status
        {
            get
            {
                if (Checking) return "Checking...";
                if (_problem != null) return _problem;
                if (Ready != null) return "Version " + Ready + " is ready." + (_settings.UpdateInstall ? " It installs itself when you're not using " + App.Name + "." : "");
                if (_settings.UpdateChecked == DateTime.MinValue) return "Not checked yet.";
                DateTime at = _settings.UpdateChecked.ToLocalTime();
                return "You have the latest version. Checked " + (at.Date == DateTime.Today ? "today" : at.ToString("d MMMM", CultureInfo.InvariantCulture)) + " at " + at.ToString("t") + ".";
            }
        }

        public Updates(TrayApp app)
        {
            _app = app;
            _settings = app.Settings;
            _timer.Tick += delegate
            {
                if (Ready == null) Check(false);
                else if (!InstallIfQuiet()) Schedule();
            };
            Schedule();
        }

        /// <summary>Sets one alarm for the next time there is something to do. Nothing runs until then.</summary>
        public void Schedule()
        {
            _timer.Stop();
            TimeSpan wait;
            if (Ready != null)
            {
                if (!_settings.UpdateInstall) return;
                wait = TimeSpan.FromMinutes(10); // Waiting for a quiet moment.
            }
            else
            {
                if (_settings.UpdateEvery == 0 || (Settings.IsTest && _settings.UpdateFrom == "")) return;
                wait = _settings.UpdateChecked + TimeSpan.FromHours(_settings.UpdateEvery) - DateTime.UtcNow;
                TimeSpan least = _problem != null ? TimeSpan.FromHours(1) : TimeSpan.FromMinutes(2); // Not while Windows is still starting.
                if (wait < least) wait = least;
                if (wait > TimeSpan.FromDays(7)) wait = TimeSpan.FromDays(7); // The clock was changed.
            }
            _timer.Interval = (int)wait.TotalMilliseconds;
            _timer.Start();
        }

        public void Check(bool asked)
        {
            if (Checking) return;
            Checking = true;
            _app.RefreshWindow();
            new Thread(() =>
            {
                string answer;
                try { answer = Ask(); }
                catch (Exception e) { answer = e.Message; }
                _app.Later(() => Answered(answer, asked));
            })
            { IsBackground = true, Name = "update" }.Start();
        }

        private string Ask()
        {
            string test = Settings.IsTest ? " \"" + _settings.UpdateFrom + "\" \"" + _settings.UpdateKey + "\"" : "";
            var info = new ProcessStartInfo(Application.ExecutablePath, App.CheckUpdateCommand + test)
            { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, StandardOutputEncoding = Encoding.UTF8 };
            using (Process p = Process.Start(info))
            using (new System.Threading.Timer(delegate { try { p.Kill(); } catch (Exception) { } }, null, TimeSpan.FromMinutes(5), Timeout.InfiniteTimeSpan))
            {
                string said = p.StandardOutput.ReadToEnd().Trim();
                p.WaitForExit();
                return said == "" ? "No answer." : said;
            }
        }

        private void Answered(string answer, bool asked)
        {
            Checking = false;
            bool ready = answer.StartsWith(UpdateCheck.ReadyWord + " ");
            _problem = ready || answer == UpdateCheck.LatestWord ? null : "Couldn't check. " + answer;
            if (_problem != null) Log.Write("Update: " + answer);
            else
            {
                _settings.UpdateChecked = DateTime.UtcNow;
                _settings.Save();
                Ready = ready ? answer.Substring(UpdateCheck.ReadyWord.Length + 1) : null;
            }
            Schedule();
            _app.RefreshWindow();
            if (ready && !asked && !_settings.UpdateInstall) _app.TellAboutUpdate(Ready);
            else if (ready && !asked) InstallIfQuiet();
        }

        private bool InstallIfQuiet()
        {
            if (!_app.IsQuiet) return false;
            Install(App.StartupCommand);
            return true;
        }

        /// <summary>The new version does the rest: it closes this one, takes its place and starts. See Install.HandOver.</summary>
        public void Install(string command = "")
        {
            try { using (Process.Start(new ProcessStartInfo(PasteBounce.Install.DownloadedUpdate, command) { UseShellExecute = false })) { } }
            catch (Exception e)
            {
                Log.Write("Update: " + e.Message);
                Ready = null;
                _problem = "The update couldn't be started. " + e.Message;
                Schedule();
                _app.RefreshWindow();
            }
        }
    }

    /// <summary>
    /// The part that runs in a process of its own. It only accepts a program that was signed with the key that also signs
    /// the phone app, so nobody who gets hold of the download page can slip in something else.
    /// </summary>
    internal static class UpdateCheck
    {
        public const string LatestWord = "latest";
        public const string ReadyWord = "ready";

        /// <summary>Three lines: version, SHA-256 of the program, signature. Written by .github/workflows/release.yml.</summary>
        private const string ListName = "update.txt";
        private const string ProgramName = "pastebounce-windows.exe";
        private const int MostBytes = 20 << 20;

        private const string From = "https://github.com/metergames/pastebounce/releases/latest/download/";
        /// <summary>The public half of the release key (RSA, 4096 bits).</summary>
        private const string Key =
            "qkT/4kOpDBVoLT/Uromtsr8sdVSbulhG32gKc9sSAuoRFhxnGidJAi2OVGpNvgtERRvFj5Rnp+uXLKFGEpERegdbHC5WPnUqOpmPfe1J+OTD6/sFaUWpPK/H" +
            "YyGUD59U+mVmPsk02+GyhjSGALoINwkuU0WW/K3is4tUY0mBHRvGM8gsazq1RL4Cg1Z+sfHGJ+zMLyblL/kGrdte6PJfPYRiT73din+VzSIpWPvV5N8viw/g" +
            "b2Uh8MQZ6UKFs2S7n10W3qbnGqjnEbMxm8k0VLVo51L5XTYwr0f8hygEAeYAnCoY0F5k2UfsH6lQzq/ZjD3XuOwOMmhQlYEDMRbEW6ymtZ5DnNZr1kdH0ZIm" +
            "rgIwmKrnD1l0Vm8eaGQyriESSo3qw6ojtrvjmtlY4AMoE8j/VvR8C9rilNcaUt/w7RgZtuDLjP8k6+eZQlSidJ0Areoyrq6lEiOdXpW8qCSBnFa8x7wZOGua" +
            "28L7AcQAdhitX3AuYKrMgGyxPlPUetc41pdTebFY/9N6sv4d5nlUNSHWEXid+9TEBkGsVtaDV+51ibPm3xEufLrCNEYEKuJFgWsUdC2xdJvpW7XyWlJlwX2r" +
            "Ju7PtT7WXuRqLOFdIvWaTkHJi9Z0I6liyMFt9h/UeiBH6NMI1uIN7MZAPityqI0uLCW4VtsoW1zCqYUGBHc=";

        public static int Run(string[] args)
        {
            bool test = Settings.IsTest && args.Length == 3;
            string answer;
            try { answer = Look(test ? args[1] : From, test ? args[2] : Key); }
            catch (WebException e)
            {
                var response = e.Response as HttpWebResponse;
                answer = response == null ? "Is this PC online? " + e.Message
                    : response.StatusCode == HttpStatusCode.NotFound ? "No version has been published yet."
                    : "GitHub answered: " + (int)response.StatusCode + " " + response.StatusDescription + ".";
            }
            catch (Exception e) { answer = e.Message; }
            using (var output = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false))) output.Write(answer);
            return 0;
        }

        private static string Look(string from, string key)
        {
            string[] lines = Encoding.ASCII.GetString(Download(from + ListName, 4096)).Replace("\r", "").Split('\n');
            Version version;
            if (lines.Length < 3 || !Version.TryParse(lines[0], out version)) throw new InvalidDataException("The list of versions can't be read.");
            if (!IsSigned(lines[0], lines[1], lines[2], key)) throw new InvalidDataException("The update isn't signed by " + App.Name + ", so it was ignored.");

            string target = Install.DownloadedUpdate;
            if (version <= Version.Parse(App.Version))
            {
                if (File.Exists(target)) File.Delete(target); // Left over from the last update.
                return LatestWord;
            }
            if (!File.Exists(target) || Hash(File.ReadAllBytes(target)) != lines[1])
            {
                byte[] program = Download(from + ProgramName, MostBytes);
                if (Hash(program) != lines[1]) throw new InvalidDataException("The download was damaged. Try again later.");
                Directory.CreateDirectory(Path.GetDirectoryName(target));
                File.WriteAllBytes(target, program);
            }
            return ReadyWord + " " + lines[0];
        }

        private static bool IsSigned(string version, string hash, string signature, string key)
        {
            using (var rsa = new RSACng())
            {
                rsa.ImportParameters(new RSAParameters { Modulus = Convert.FromBase64String(key), Exponent = new byte[] { 1, 0, 1 } });
                byte[] signed = Encoding.ASCII.GetBytes(ProgramName + "\n" + version + "\n" + hash + "\n");
                return rsa.VerifyData(signed, Convert.FromBase64String(signature), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
            }
        }

        private static string Hash(byte[] bytes)
        {
            using (var sha = SHA256.Create()) return BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-", "").ToLowerInvariant();
        }

        private static byte[] Download(string address, int most)
        {
            var request = (HttpWebRequest)WebRequest.Create(address);
            request.UserAgent = App.Name;
            request.Timeout = request.ReadWriteTimeout = 30000;
            using (WebResponse response = request.GetResponse())
            using (Stream body = response.GetResponseStream())
            using (var all = new MemoryStream())
            {
                if (response.ResponseUri.Scheme != Uri.UriSchemeHttps && !Settings.IsTest) throw new InvalidDataException("The download wasn't encrypted, so it was ignored.");
                var buf = new byte[1 << 16];
                int n;
                while ((n = body.Read(buf, 0, buf.Length)) > 0)
                {
                    all.Write(buf, 0, n);
                    if (all.Length > most) throw new InvalidDataException("The download is larger than it should be.");
                }
                return all.ToArray();
            }
        }
    }
}
