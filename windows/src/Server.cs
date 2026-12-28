using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;

namespace PasteBounce
{
    internal sealed class Received
    {
        public readonly List<string> Files = new List<string>();
        public string Text;
        public int Expected;
        public bool Any { get { return Files.Count > 0 || Text != null; } }
    }

    /// <summary>Waits for the phone. Blocks in Accept, so it uses no CPU while idle.</summary>
    internal sealed class Server
    {
        private const int MaxConnections = 8;

        private readonly Settings _settings;
        private readonly Func<Received, Outcome> _deliver;
        private readonly object _nameLock = new object();
        private TcpListener _listener;
        private int _connections;

        public Server(Settings settings, Func<Received, Outcome> deliver)
        {
            _settings = settings;
            _deliver = deliver;
        }

        public void Start()
        {
            _listener = new TcpListener(IPAddress.Any, _settings.Port);
            _listener.Server.ExclusiveAddressUse = true;
            _listener.Start(8);
            new Thread(AcceptLoop) { IsBackground = true, Name = "accept" }.Start();
        }

        private void AcceptLoop()
        {
            while (true)
            {
                TcpClient client;
                try { client = _listener.AcceptTcpClient(); }
                catch (ObjectDisposedException) { return; }
                catch (InvalidOperationException) { return; }
                catch (SocketException) { Thread.Sleep(500); continue; }

                if (!IsPrivate(((IPEndPoint)client.Client.RemoteEndPoint).Address) || _connections >= MaxConnections)
                {
                    client.Close();
                    continue;
                }
                Interlocked.Increment(ref _connections);
                new Thread(() =>
                {
                    try { Handle(client); }
                    catch (Exception e) { Log.Write("Connection ended: " + e.Message); }
                    finally
                    {
                        client.Close();
                        Interlocked.Decrement(ref _connections);
                    }
                }) { IsBackground = true, Name = "phone" }.Start();
            }
        }

        /// <summary>Home, VPN and loopback addresses only, even if the port is ever exposed by mistake.</summary>
        internal static bool IsPrivate(IPAddress a)
        {
            byte[] b = a.GetAddressBytes();
            if (b.Length != 4) return false;
            return b[0] == 10 || b[0] == 127
                || (b[0] == 172 && b[1] >= 16 && b[1] <= 31)
                || (b[0] == 192 && b[1] == 168)
                || (b[0] == 100 && b[1] >= 64 && b[1] <= 127);
        }

        private void Handle(TcpClient client)
        {
            client.NoDelay = true;
            client.ReceiveTimeout = 10000;
            client.SendTimeout = 10000;
            NetworkStream net = client.GetStream();

            // --- Prove both sides know the pairing code ---
            var nonceS = new byte[Protocol.NonceLength];
            using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(nonceS);
            net.Write(Protocol.Magic, 0, Protocol.Magic.Length);
            net.Write(nonceS, 0, nonceS.Length);

            byte[] nonceC = Protocol.ReadExactly(net, Protocol.NonceLength);
            byte[] mac = Protocol.ReadExactly(net, Protocol.MacLength);
            string code = _settings.Code;
            if (!Protocol.SameBytes(mac, Protocol.Mac(code, "client", nonceS, nonceC)))
            {
                Log.Write("Refused a connection with the wrong pairing code.");
                Thread.Sleep(1000);
                net.WriteByte(2);
                return;
            }
            using (var hello = new MemoryStream())
            {
                hello.WriteByte(1);
                byte[] proof = Protocol.Mac(code, "server", nonceC, nonceS);
                hello.Write(proof, 0, proof.Length);
                Protocol.WriteString(hello, Environment.MachineName);
                net.Write(hello.ToArray(), 0, (int)hello.Length);
            }

            client.ReceiveTimeout = 60000;
            int count = Protocol.ReadInt32(net);
            if (count < 0 || count > Protocol.MaxItems) throw new InvalidDataException("Bad item count.");
            if (count == 0) { net.WriteByte((byte)Outcome.SavedOnly); return; }

            // --- Receive ---
            var got = new Received { Expected = count };
            try
            {
                for (int i = 0; i < count; i++) ReceiveItem(net, got);
            }
            catch (Exception)
            {
                // Keep what did arrive in full, then let the connection end.
                if (got.Any) _deliver(got);
                throw;
            }
            Outcome outcome = got.Any ? _deliver(got) : Outcome.SavedOnly;
            net.WriteByte((byte)outcome);
        }

        private void ReceiveItem(Stream net, Received got)
        {
            int kind = Protocol.ReadExactly(net, 1)[0];
            string name = Protocol.ReadString(net);
            Protocol.ReadInt64(net); // Declared size, only a hint. The chunks decide.

            string error = null;
            if (kind == 1)
            {
                using (var ms = new MemoryStream())
                {
                    CopyChunks(net, ms, Protocol.MaxText, ref error);
                    if (error == null) got.Text = Encoding.UTF8.GetString(ms.ToArray());
                }
            }
            else
            {
                string part = null;
                FileStream file = null;
                bool complete = false;
                try
                {
                    try
                    {
                        Directory.CreateDirectory(_settings.Folder);
                        part = Path.Combine(_settings.Folder, "." + Guid.NewGuid().ToString("N") + ".part");
                        file = new FileStream(part, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1 << 16);
                    }
                    catch (Exception e) { error = "The PC can't write to its folder: " + e.Message; }

                    CopyChunks(net, file, long.MaxValue, ref error);
                    if (file != null)
                    {
                        try { file.Dispose(); }
                        catch (Exception e) { if (error == null) error = "The PC couldn't save the file: " + e.Message; }
                        file = null;
                    }
                    if (error == null)
                    {
                        try { got.Files.Add(MoveIntoPlace(part, _settings.Folder, name)); complete = true; }
                        catch (Exception e) { error = "The PC couldn't save the file: " + e.Message; }
                    }
                }
                finally
                {
                    if (file != null) try { file.Dispose(); } catch (Exception) { }
                    if (!complete && part != null) try { File.Delete(part); } catch (Exception) { }
                }
            }

            if (error == null) net.WriteByte(1);
            else
            {
                Log.Write(error);
                net.WriteByte(0);
                Protocol.WriteString(net, error);
            }
        }

        /// <summary>Always reads the item to its end, even after an error, so the phone gets a clear answer.</summary>
        private static void CopyChunks(Stream net, Stream target, long max, ref string error)
        {
            var buf = new byte[1 << 16];
            long total = 0;
            while (true)
            {
                int len = Protocol.ReadInt32(net);
                if (len == 0) return;
                if (len < 0 || len > Protocol.MaxChunk) throw new InvalidDataException("Bad chunk.");
                if (len > buf.Length) buf = new byte[len];
                Protocol.ReadExactly(net, buf, len);
                total += len;
                if (total > max && error == null) error = "That text is too long.";
                if (error == null && target != null)
                {
                    try { target.Write(buf, 0, len); }
                    catch (IOException e) { error = "The PC couldn't save the file: " + e.Message; }
                }
            }
        }

        private string MoveIntoPlace(string part, string folder, string name)
        {
            string clean = CleanName(name);
            string stem = Path.GetFileNameWithoutExtension(clean);
            string ext = Path.GetExtension(clean);
            lock (_nameLock)
            {
                string path = Path.Combine(folder, clean);
                for (int n = 2; File.Exists(path) || Directory.Exists(path); n++)
                    path = Path.Combine(folder, stem + " (" + n + ")" + ext);
                File.Move(part, path);
                return path;
            }
        }

        /// <summary>The name comes from the network, so it can never pick a folder or a device name.</summary>
        internal static string CleanName(string name)
        {
            int cut = name.LastIndexOfAny(new[] { '/', '\\' });
            if (cut >= 0) name = name.Substring(cut + 1);
            var sb = new StringBuilder();
            foreach (char c in name)
                sb.Append(c < 32 || c == 127 || "<>:\"/\\|?*".IndexOf(c) >= 0
                    // Direction-flipping characters can disguise a file's real extension.
                    || (c >= '\u202A' && c <= '\u202E') || (c >= '\u2066' && c <= '\u2069') ? '_' : c);
            name = sb.ToString().Trim().TrimEnd('.', ' ');
            if (name.Length > 150)
            {
                string ext = Path.GetExtension(name);
                if (ext.Length > 20) ext = "";
                name = name.Substring(0, 150 - ext.Length) + ext;
            }
            if (name.Trim('.', ' ', '_') == "") name = "file";
            string first = name.Split('.')[0].Trim().ToUpperInvariant();
            if (first == "CON" || first == "PRN" || first == "AUX" || first == "NUL"
                || (first.Length == 4 && (first.StartsWith("COM") || first.StartsWith("LPT")) && char.IsDigit(first[3])))
                name = "_" + name;
            return name;
        }
    }

    internal static class Log
    {
        private static readonly object Gate = new object();
        public static string File;

        public static void Write(string message)
        {
            lock (Gate)
            {
                try
                {
                    if (File == null) return;
                    var info = new FileInfo(File);
                    if (info.Exists && info.Length > 512 * 1024) info.Delete();
                    System.IO.File.AppendAllText(File, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss ") + message + "\r\n");
                }
                catch (Exception) { }
            }
        }
    }
}
