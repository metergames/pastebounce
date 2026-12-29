using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading;

namespace PasteBounce
{
    internal sealed class Received
    {
        public readonly List<string> Files = new List<string>();
        public string Text;
        public string From;
        public int Expected;
        public bool Any { get { return Files.Count > 0 || Text != null; } }
    }

    /// <summary>Waits for the phone. Blocks in Accept, so it uses no CPU while idle.</summary>
    internal sealed class Server
    {
        /// <summary>Connections that haven't shown yet that they know the pairing code.</summary>
        private const int MaxStrangers = 8;
        private const int MaxPhones = 32;
        private static readonly TimeSpan SignOfLife = TimeSpan.FromMinutes(5);

        private readonly Settings _settings;
        private readonly Outbox _outbox;
        private readonly Func<Received, Outcome> _deliver;
        private readonly X509Certificate2 _certificate;
        private readonly byte[] _fingerprint;
        private readonly object _nameLock = new object();
        private TcpListener _listener;
        private int _strangers;
        private int _phones;
        private int _transfers;
        private int _lastTransfer = Environment.TickCount;

        /// <summary>Nothing is being transferred, and nothing was a minute ago.</summary>
        public bool IsQuiet { get { return _transfers == 0 && unchecked((uint)(Environment.TickCount - _lastTransfer)) > 60000; } }

        public Server(Settings settings, Outbox outbox, Func<Received, Outcome> deliver)
        {
            _settings = settings;
            _outbox = outbox;
            _deliver = deliver;
            _certificate = Identity.LoadOrCreate(settings);
            using (var sha = SHA256.Create()) _fingerprint = sha.ComputeHash(_certificate.RawData);
        }

        /// <summary>Starts listening, or moves to another port. Throws a SocketException if the port is taken.</summary>
        public void Listen(int port)
        {
            var next = new TcpListener(IPAddress.Any, port);
            next.Server.ExclusiveAddressUse = true;
            KeepToOurselves(next.Server);
            next.Start(64); // Connections in a burst that wait their turn. Too few, and Windows turns the rest away.
            Stop();
            _listener = next;
            new Thread(() => AcceptLoop(next)) { IsBackground = true, Name = "accept" }.Start();
        }

        [DllImport("kernel32.dll")]
        private static extern bool SetHandleInformation(IntPtr handle, uint mask, uint flags);

        /// <summary>
        /// Without this, every program that this one starts also gets its open connections. After an update, the new
        /// version would then find the port taken, by itself.
        /// </summary>
        private static void KeepToOurselves(Socket socket)
        {
            const uint inherit = 1;
            SetHandleInformation(socket.Handle, inherit, 0);
        }

        public void Stop()
        {
            TcpListener old = _listener;
            _listener = null;
            if (old != null) old.Stop();
        }

        private void AcceptLoop(TcpListener listener)
        {
            while (true)
            {
                TcpClient client;
                try { client = listener.AcceptTcpClient(); }
                catch (ObjectDisposedException) { return; }
                catch (InvalidOperationException) { return; }
                catch (SocketException)
                {
                    if (listener != _listener) return; // Moved to another port, or quitting.
                    Thread.Sleep(500);
                    continue;
                }

                KeepToOurselves(client.Client);
                if (!IsPrivate(((IPEndPoint)client.Client.RemoteEndPoint).Address)
                    || !Network.Accepts(_settings.Network, ((IPEndPoint)client.Client.LocalEndPoint).Address)
                    || _strangers >= MaxStrangers || _phones >= MaxPhones)
                {
                    client.Close();
                    continue;
                }
                Interlocked.Increment(ref _strangers);
                new Thread(() => Serve(client)) { IsBackground = true, Name = "phone" }.Start();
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

        private void Serve(TcpClient client)
        {
            bool known = false;
            try
            {
                client.NoDelay = true;
                client.ReceiveTimeout = 10000;
                client.SendTimeout = 10000;
                using (var tls = new SslStream(client.GetStream(), false))
                {
                    if (!Encrypt(tls)) return;
                    Phone phone = Greet(tls);
                    if (phone == null) return;

                    known = true;
                    Interlocked.Increment(ref _phones);
                    Interlocked.Decrement(ref _strangers);
                    client.ReceiveTimeout = 60000;
                    client.SendTimeout = 60000;
                    Answer(tls, phone, client);
                }
            }
            catch (EndOfStreamException) { /* The phone hung up between two requests or gave up partway. */ }
            catch (Exception e) { Log.Write("Connection ended: " + e.Message); }
            finally
            {
                client.Close();
                if (known) Interlocked.Decrement(ref _phones);
                else Interlocked.Decrement(ref _strangers);
            }
        }

        /// <summary>There is deliberately no way around this: whoever doesn't speak TLS is sent away.</summary>
        private bool Encrypt(SslStream tls)
        {
            try
            {
                // Windows 10 doesn't offer TLS 1.3 and refuses when it is asked to.
                bool windows11 = Environment.OSVersion.Version.Build >= 20348;
                tls.AuthenticateAsServer(_certificate, false, windows11 ? SslProtocols.Tls12 | SslProtocols.Tls13 : SslProtocols.Tls12, false);
                return tls.IsEncrypted;
            }
            catch (Exception e) when (e is AuthenticationException || e is IOException || e is System.ComponentModel.Win32Exception)
            {
                Log.Write("Refused a connection that couldn't be encrypted: " + e.Message);
                return false;
            }
        }

        /// <summary>Both sides prove that they know the pairing code. Null when the phone didn't.</summary>
        private Phone Greet(Stream net)
        {
            var nonceS = new byte[Protocol.NonceLength];
            using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(nonceS);
            Protocol.Answer(net, s =>
            {
                s.Write(Protocol.Magic, 0, Protocol.Magic.Length);
                s.WriteByte(Protocol.Newest);
                s.WriteByte(Protocol.Oldest);
                s.Write(nonceS, 0, nonceS.Length);
            });

            byte[] speaks = Protocol.ReadExactly(net, 2);
            int version = Math.Min(speaks[0], Protocol.Newest);
            if (version < Protocol.Oldest || version < speaks[1])
            {
                Log.Write("Refused a phone app that speaks versions " + speaks[1] + " to " + speaks[0] + ".");
                return null;
            }
            byte[] nonceC = Protocol.ReadExactly(net, Protocol.NonceLength);
            byte[] mac = Protocol.ReadExactly(net, Protocol.MacLength);
            string code = _settings.Code;
            if (!Protocol.SameBytes(mac, Protocol.Mac(code, "client", _fingerprint, nonceS, nonceC)))
            {
                Log.Write("Refused a connection with the wrong pairing code.");
                Thread.Sleep(1000);
                Protocol.Answer(net, s => s.WriteByte(2));
                return null;
            }
            Protocol.Answer(net, s =>
            {
                s.WriteByte(1);
                byte[] proof = Protocol.Mac(code, "server", _fingerprint, nonceC, nonceS);
                s.Write(proof, 0, proof.Length);
                Protocol.WriteString(s, Environment.MachineName);
            });
            Guid id = Protocol.ReadId(net);
            return _settings.Remember(id, Protocol.ReadString(net));
        }

        private void Answer(Stream net, Phone phone, TcpClient client)
        {
            while (true)
            {
                var request = (Request)Protocol.ReadExactly(net, 1)[0];
                switch (request)
                {
                    case Request.Send: Transfer(() => Receive(net, phone)); break;
                    case Request.List: List(net, phone); break;
                    case Request.Get: Transfer(() => Get(net, phone)); break;
                    case Request.Done:
                        _outbox.Done(Protocol.ReadId(net), phone);
                        Protocol.Ok(net);
                        break;
                    case Request.Wait:
                        long revision = Protocol.ReadInt64(net);
                        while (true)
                        {
                            bool? changed = _outbox.WaitForChange(phone.Id, revision, client, SignOfLife);
                            if (changed == null) return;
                            Protocol.Answer(net, s => s.WriteByte((byte)(changed.Value ? 1 : 0)));
                            if (changed.Value) break;
                        }
                        break;
                    default: throw new InvalidDataException("Unknown request " + (byte)request + ".");
                }
            }
        }

        private void Transfer(Action action)
        {
            Interlocked.Increment(ref _transfers);
            try { action(); }
            finally
            {
                _lastTransfer = Environment.TickCount;
                Interlocked.Decrement(ref _transfers);
            }
        }

        // ---- PC to phone ----

        private void List(Stream net, Phone phone)
        {
            long revision;
            WaitingItem[] items = _outbox.ListFor(phone.Id, out revision);
            Protocol.Answer(net, s =>
            {
                Protocol.WriteInt64(s, revision);
                Protocol.WriteInt32(s, items.Length);
                foreach (WaitingItem item in items)
                {
                    Protocol.WriteId(s, item.Id);
                    s.WriteByte(item.Kind);
                    Protocol.WriteString(s, item.Name);
                    Protocol.WriteInt64(s, item.Size);
                }
            });
        }

        private void Get(Stream net, Phone phone)
        {
            WaitingItem item = _outbox.Find(Protocol.ReadId(net), phone.Id);
            byte[] text = item == null ? null : item.Text;
            if (item == null || (item.Kind == Protocol.KindText && text == null))
            {
                Protocol.Refuse(net, "That isn't on the PC's waiting list any more.");
                return;
            }
            string problem = null;
            using (Stream source = text != null ? new MemoryStream(text) : (Stream)Outbox.Open(item, out problem))
            {
                if (source == null)
                {
                    _outbox.SetProblem(item, problem);
                    Protocol.Refuse(net, problem);
                    return;
                }
                Protocol.Ok(net);

                // The length goes in front of the bytes in the same buffer, so each chunk is one write.
                var buf = new byte[4 + (1 << 16)];
                long sent = 0;
                while (true)
                {
                    int n;
                    try { n = source.Read(buf, 4, buf.Length - 4); }
                    catch (IOException e) { problem = "The PC couldn't read \"" + item.Name + "\": " + e.Message; break; }
                    if (n == 0) break;
                    BitConverter.GetBytes(IPAddress.HostToNetworkOrder(n)).CopyTo(buf, 0);
                    net.Write(buf, 0, 4 + n);
                    sent += n;
                }
                if (problem == null && sent != item.Size) problem = "\"" + item.Name + "\" changed while it was being sent.";
                Protocol.Answer(net, s => Protocol.WriteInt32(s, 0));
                if (problem == null) Protocol.Ok(net);
                else
                {
                    _outbox.SetProblem(item, problem);
                    Protocol.Refuse(net, problem);
                }
            }
        }

        // ---- Phone to PC ----

        private void Receive(Stream net, Phone phone)
        {
            int count = Protocol.ReadInt32(net);
            if (count < 1 || count > Protocol.MaxItems) throw new InvalidDataException("Bad item count.");
            var got = new Received { Expected = count, From = phone.Name };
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
            Protocol.Answer(net, s => s.WriteByte((byte)outcome));
        }

        private void ReceiveItem(Stream net, Received got)
        {
            int kind = Protocol.ReadExactly(net, 1)[0];
            string name = Protocol.ReadString(net);
            Protocol.ReadInt64(net); // Declared size, only a hint. The chunks decide.

            string error = null;
            if (kind == Protocol.KindText)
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

            if (error == null) Protocol.Ok(net);
            else
            {
                Log.Write(error);
                Protocol.Refuse(net, error);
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
