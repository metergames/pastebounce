using System;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;

namespace PasteBounce
{
    /// <summary>
    /// Wire format. All integers are big-endian; "str" is uint16 length + UTF-8.
    ///
    ///   PC    -> phone  "PBNC" 0x01 nonceS[16]
    ///   phone -> PC     nonceC[16] HMAC(code, "client" nonceS nonceC)[32]
    ///   PC    -> phone  1 HMAC(code, "server" nonceC nonceS)[32] str(pc name)   or   2 = wrong code
    ///   phone -> PC     int32 item count (0 = connection test)
    ///     per item      byte kind (0 file, 1 text) str(name) int64 size (-1 unknown)
    ///                   { int32 length, bytes }*  int32 0
    ///     PC -> phone   1   or   0 str(error)
    ///   PC    -> phone  byte outcome (see Outcome)
    ///
    /// The code itself never crosses the network, and both sides prove they know it.
    /// </summary>
    internal static class Protocol
    {
        public static readonly byte[] Magic = { (byte)'P', (byte)'B', (byte)'N', (byte)'C', 1 };
        public const int NonceLength = 16;
        public const int MacLength = 32;
        public const int MaxItems = 10000;
        public const int MaxChunk = 1 << 20;
        public const int MaxText = 4 << 20;

        public static string NormalizeCode(string code)
        {
            var sb = new StringBuilder();
            foreach (char c in code.ToUpperInvariant())
                if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) sb.Append(c);
            return sb.ToString();
        }

        public static byte[] Mac(string code, string role, byte[] first, byte[] second)
        {
            using (var h = new HMACSHA256(Encoding.UTF8.GetBytes(NormalizeCode(code))))
            using (var ms = new MemoryStream())
            {
                byte[] r = Encoding.ASCII.GetBytes(role);
                ms.Write(r, 0, r.Length);
                ms.Write(first, 0, first.Length);
                ms.Write(second, 0, second.Length);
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

        public static string ReadString(Stream s)
        {
            byte[] len = ReadExactly(s, 2);
            return Encoding.UTF8.GetString(ReadExactly(s, (len[0] << 8) | len[1]));
        }

        public static void WriteString(Stream s, string text)
        {
            byte[] b = Encoding.UTF8.GetBytes(text.Length > 500 ? text.Substring(0, 500) : text);
            s.WriteByte((byte)(b.Length >> 8));
            s.WriteByte((byte)b.Length);
            s.Write(b, 0, b.Length);
        }
    }

    /// <summary>What ended up on the clipboard. Sent back so the phone can say it.</summary>
    internal enum Outcome : byte { SavedOnly = 0, ImageCopied = 1, FilesCopied = 2, TextCopied = 3 }
}
