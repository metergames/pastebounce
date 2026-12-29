using System;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;

namespace PasteBounce
{
    /// <summary>
    /// Wire format, version 3. PcClient.kt is the other half. How to change it without breaking anything: CONTRIBUTING.md.
    ///
    /// The phone always connects to the PC, never the reverse. Everything below travels inside TLS 1.2 or 1.3.
    /// There is no unencrypted mode. All integers are big-endian; "str" is uint16 length + UTF-8.
    ///
    /// Hello. "cert" is the SHA-256 of the certificate the PC showed in this TLS connection. It is self-signed, so on
    /// its own it proves nothing. Mixing it into both proofs is what stops someone in the middle: their certificate
    /// is a different one, so the proofs no longer match. (Same idea as "tls-server-end-point" in RFC 5929.)
    ///
    ///   PC    -> phone  "PBNC" newest oldest nonceS[16]
    ///   phone -> PC     newest oldest nonceC[16] HMAC(code, "client" cert nonceS nonceC)[32]
    ///   PC    -> phone  1 HMAC(code, "server" cert nonceC nonceS)[32] str(pc name)   or   2 = wrong code
    ///   phone -> PC     phone id[16] str(phone name)
    ///
    /// "newest" and "oldest" are one byte each: the versions of this format that the sender speaks. The PC app and the
    /// phone app are updated on different days, so both then use the newest version that both know. If there is none, the
    /// phone hangs up and says which app has to be updated. These two lines can never change, or an old app couldn't even
    /// tell that it is old.
    ///
    /// Then the phone sends any number of requests, one at a time, and closes the connection when it is done:
    ///
    ///   1 Send    int32 item count
    ///             per item        byte kind (0 file, 1 text) str(name) int64 size (-1 unknown) chunks
    ///               PC answers    1   or   0 str(error)
    ///             PC answers      byte outcome (see Outcome)
    ///   2 List    PC answers      int64 revision, int32 count, { id[16] byte kind str(name) int64 size }*
    ///   3 Get     id[16]
    ///             PC answers      1 chunks, then 1 = complete   or   0 str(error), in both places
    ///   4 Done    id[16]          The phone has saved it. PC answers 1, also when it was already gone.
    ///   5 Wait    int64 revision  PC answers 1 once the list differs from that revision. Until then it sends a 0
    ///                             every few minutes, so the phone can tell a quiet PC from a dead connection.
    ///
    ///   chunks = { int32 length, bytes }* int32 0
    ///
    /// Items are asked for by the random id the PC gave them. There is no way to ask for a file by its path.
    /// The code itself never crosses the network, and both sides prove they know it.
    /// </summary>
    internal static class Protocol
    {
        public static readonly byte[] Magic = { (byte)'P', (byte)'B', (byte)'N', (byte)'C' };
        /// <summary>Goes up by one, at most once per release, when something is added.</summary>
        public const byte Newest = 3;
        /// <summary>Raising this locks out everyone who hasn't updated yet. Only for security, or when there is no other way.</summary>
        public const byte Oldest = 3;
        public const int NonceLength = 16;
        public const int MacLength = 32;
        public const int IdLength = 16;
        public const int MaxItems = 10000;
        public const int MaxChunk = 1 << 20;
        public const int MaxText = 4 << 20;

        public const byte KindFile = 0;
        public const byte KindText = 1;

        public static string NormalizeCode(string code)
        {
            var sb = new StringBuilder();
            foreach (char c in code.ToUpperInvariant())
                if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) sb.Append(c);
            return sb.ToString();
        }

        public static byte[] Mac(string code, string role, params byte[][] parts)
        {
            using (var h = new HMACSHA256(Encoding.UTF8.GetBytes(NormalizeCode(code))))
            using (var ms = new MemoryStream())
            {
                byte[] r = Encoding.ASCII.GetBytes(role);
                ms.Write(r, 0, r.Length);
                foreach (byte[] part in parts) ms.Write(part, 0, part.Length); // Every part has a fixed length.
                return h.ComputeHash(ms.ToArray());
            }
        }

        public static bool SameBytes(byte[] a, byte[] b)
        {
            if (a.Length != b.Length) return false;
            int diff = 0;
            for (int i = 0; i < a.Length; i++) diff |= a[i] ^ b[i];
            return diff == 0;
        }

        // ---- Reading ----

        public static byte[] ReadExactly(Stream s, int count)
        {
            var buf = new byte[count];
            ReadExactly(s, buf, count);
            return buf;
        }

        public static void ReadExactly(Stream s, byte[] buf, int count)
        {
            int got = 0;
            while (got < count)
            {
                int n = s.Read(buf, got, count - got);
                if (n <= 0) throw new EndOfStreamException("The phone disconnected.");
                got += n;
            }
        }

        public static int ReadInt32(Stream s) { return IPAddress.NetworkToHostOrder(BitConverter.ToInt32(ReadExactly(s, 4), 0)); }
        public static long ReadInt64(Stream s) { return IPAddress.NetworkToHostOrder(BitConverter.ToInt64(ReadExactly(s, 8), 0)); }
        public static Guid ReadId(Stream s) { return new Guid(ReadExactly(s, IdLength)); }

        public static string ReadString(Stream s)
        {
            byte[] len = ReadExactly(s, 2);
            return Encoding.UTF8.GetString(ReadExactly(s, (len[0] << 8) | len[1]));
        }

        // ---- Writing. Answers are put together first, so each one leaves as a single TLS record. ----

        public static void WriteInt32(Stream s, int v) { s.Write(BitConverter.GetBytes(IPAddress.HostToNetworkOrder(v)), 0, 4); }
        public static void WriteInt64(Stream s, long v) { s.Write(BitConverter.GetBytes(IPAddress.HostToNetworkOrder(v)), 0, 8); }
        public static void WriteId(Stream s, Guid id) { s.Write(id.ToByteArray(), 0, IdLength); }

        public static void WriteString(Stream s, string text)
        {
            byte[] b = Encoding.UTF8.GetBytes(text.Length > 500 ? text.Substring(0, 500) : text);
            s.WriteByte((byte)(b.Length >> 8));
            s.WriteByte((byte)b.Length);
            s.Write(b, 0, b.Length);
        }

        public static void Answer(Stream net, Action<Stream> write)
        {
            using (var ms = new MemoryStream())
            {
                write(ms);
                net.Write(ms.GetBuffer(), 0, (int)ms.Length);
                net.Flush();
            }
        }

        public static void Ok(Stream net) { Answer(net, s => s.WriteByte(1)); }
        public static void Refuse(Stream net, string error) { Answer(net, s => { s.WriteByte(0); WriteString(s, error); }); }
    }

    /// <summary>PcClient.kt says which version each one came with. Numbers are never used again for something else.</summary>
    internal enum Request : byte { Send = 1, List = 2, Get = 3, Done = 4, Wait = 5 }

    /// <summary>What ended up on the clipboard. Sent back so the phone can say it.</summary>
    internal enum Outcome : byte { SavedOnly = 0, ImageCopied = 1, FilesCopied = 2, TextCopied = 3 }
}
