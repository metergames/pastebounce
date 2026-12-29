using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;

namespace PasteBounce
{
    /// <summary>One thing waiting for a phone.</summary>
    internal sealed class WaitingItem
    {
        public Guid Id = Guid.NewGuid();
        /// <summary>Guid.Empty means any phone.</summary>
        public Guid Phone;
        public byte Kind;
        public string Name;
        public long Size;

        public string Path;
        public DateTime ModifiedUtc;
        /// <summary>A picture taken from the clipboard. Our own copy, deleted once it's delivered or removed.</summary>
        public bool OurCopy;

        /// <summary>May be a password: only ever kept in memory, never written to a file or the log.</summary>
        public byte[] Text;

        public string Problem;
        /// <summary>Name of the phone that confirmed it, or null while it is waiting.</summary>
        public string DeliveredTo;
        public bool Delivered { get { return DeliveredTo != null; } }

        public bool IsFor(Guid phone) { return !Delivered && Problem == null && (Phone == Guid.Empty || Phone == phone); }
    }

    /// <summary>
    /// What the user put aside for the phone. A phone can only collect what is in here, by its random id.
    /// An item leaves the list once the phone confirms that it has saved it.
    /// </summary>
    internal sealed class Outbox
    {
        private const int KeepDelivered = 20;

        private readonly object _lock = new object();
        private readonly List<WaitingItem> _items = new List<WaitingItem>();
        private readonly Dictionary<Guid, object> _waiting = new Dictionary<Guid, object>();
        private readonly string _file;
        private readonly string _pictures;
        private long _revision = 1;

        /// <summary>Raised on whichever thread made the change.</summary>
        public event Action Changed;

        public Outbox(string dir)
        {
            _file = Path.Combine(dir, "waiting.txt");
            _pictures = Path.Combine(dir, "pictures");
            Load();
        }

        // ---- Used by the window and the menu ----

        public WaitingItem[] Snapshot() { lock (_lock) return _items.ToArray(); }

        public static WaitingItem FromFile(string path)
        {
            var info = new FileInfo(path);
            return new WaitingItem { Kind = Protocol.KindFile, Name = info.Name, Size = info.Length, Path = info.FullName, ModifiedUtc = info.LastWriteTimeUtc };
        }

        public static WaitingItem FromText(string text)
        {
            byte[] bytes = Encoding.UTF8.GetBytes(text);
            return new WaitingItem { Kind = Protocol.KindText, Name = "Text", Size = bytes.Length, Text = bytes };
        }

        public WaitingItem FromPicture(byte[] png)
        {
            Directory.CreateDirectory(_pictures);
            string name = "Clipboard " + DateTime.Now.ToString("yyyy-MM-dd HH.mm.ss", CultureInfo.InvariantCulture) + ".png";
            string path = Path.Combine(_pictures, Guid.NewGuid().ToString("N") + ".png");
            File.WriteAllBytes(path, png);
            WaitingItem item = FromFile(path);
            item.Name = name;
            item.OurCopy = true;
            return item;
        }

        public void Add(IEnumerable<WaitingItem> items, Guid phone)
        {
            Change(() =>
            {
                foreach (WaitingItem item in items)
                {
                    item.Phone = phone;
                    // Sending the same file again replaces the one that was still waiting.
                    if (item.Path != null)
                        _items.RemoveAll(i => !i.Delivered && i.Phone == phone && string.Equals(i.Path, item.Path, StringComparison.OrdinalIgnoreCase));
                    _items.Add(item);
                }
            });
        }

        public void Remove(IEnumerable<Guid> ids)
        {
            var set = new HashSet<Guid>(ids);
            Change(() =>
            {
                foreach (WaitingItem item in _items.Where(i => set.Contains(i.Id))) DeleteOurCopy(item);
                _items.RemoveAll(i => set.Contains(i.Id));
            });
        }

        /// <summary>For items that end up not being sent.</summary>
        public static void Discard(WaitingItem item) { DeleteOurCopy(item); }

        /// <summary>After forgetting a phone, or all of them (null), any phone can collect what was waiting for it.</summary>
        public void ReleaseFrom(Guid? phone)
        {
            Change(() => { foreach (WaitingItem item in _items) if (phone == null || item.Phone == phone) item.Phone = Guid.Empty; });
        }

        // ---- Used by the server ----

        public WaitingItem[] ListFor(Guid phone, out long revision)
        {
            lock (_lock)
            {
                revision = _revision;
                return _items.Where(i => i.IsFor(phone)).ToArray();
            }
        }

        public WaitingItem Find(Guid id, Guid phone) { lock (_lock) return _items.FirstOrDefault(i => i.Id == id && i.IsFor(phone)); }

        /// <summary>Opens the file, or explains why what's there now isn't what the user put on the list.</summary>
        public static FileStream Open(WaitingItem item, out string problem)
        {
            problem = null;
            FileStream file = null;
            try
            {
                // Nobody can change it while it is being sent.
                file = new FileStream(item.Path, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16, FileOptions.SequentialScan);
                if (file.Length == item.Size && File.GetLastWriteTimeUtc(item.Path) == item.ModifiedUtc) return file;
                problem = "\"" + item.Name + "\" was changed on the PC after it was added. Add it again there.";
            }
            catch (Exception e) when (e is FileNotFoundException || e is DirectoryNotFoundException)
            {
                problem = "\"" + item.Name + "\" was moved or deleted on the PC. Add it again there.";
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException)
            {
                problem = "The PC couldn't open \"" + item.Name + "\". It may be open in another program.";
            }
            if (file != null) file.Dispose();
            return null;
        }

        public void SetProblem(WaitingItem item, string problem) { Change(() => item.Problem = problem); }

        public void Done(Guid id, Phone phone)
        {
            WaitingItem item = Find(id, phone.Id);
            if (item == null) return; // Already confirmed. The phone just never got to hear it.
            Change(() =>
            {
                item.DeliveredTo = phone.Name;
                item.Text = null;
                DeleteOurCopy(item);
                int tooMany = _items.Count(i => i.Delivered) - KeepDelivered;
                if (tooMany > 0)
                    foreach (WaitingItem old in _items.Where(i => i.Delivered).Take(tooMany).ToArray()) _items.Remove(old);
            });
        }

        /// <summary>Blocks until the list differs from that revision. False: nothing yet. Null: a newer connection took over.</summary>
        public bool? WaitForChange(Guid phone, long revision, object connection, TimeSpan timeout)
        {
            DateTime until = DateTime.UtcNow + timeout;
            lock (_lock)
            {
                object current;
                if (!_waiting.TryGetValue(phone, out current) || current != connection)
                {
                    _waiting[phone] = connection;
                    Monitor.PulseAll(_lock);
                }
                while (_revision == revision)
                {
                    TimeSpan left = until - DateTime.UtcNow;
                    if (left <= TimeSpan.Zero) return false;
                    Monitor.Wait(_lock, left);
                    if (_waiting[phone] != connection) return null;
                }
                return true;
            }
        }

        // ---- Keeping it across restarts ----

        private void Change(Action change)
        {
            lock (_lock)
            {
                change();
                _revision++;
                Save();
                Monitor.PulseAll(_lock);
            }
            Action changed = Changed;
            if (changed != null) changed();
        }

        /// <summary>Only files are written down. Text is gone when the app closes.</summary>
        private void Save()
        {
            try
            {
                var sb = new StringBuilder();
                foreach (WaitingItem i in _items)
                    if (i.Path != null && !i.Delivered && i.Problem == null)
                        sb.Append(i.Id.ToString("N")).Append('\t').Append(i.Phone.ToString("N")).Append('\t').Append(i.Size).Append('\t')
                          .Append(i.ModifiedUtc.Ticks).Append('\t').Append(i.OurCopy ? '1' : '0').Append('\t').Append(i.Name).Append('\t').Append(i.Path).Append("\r\n");
                Settings.WriteSafely(_file, sb.ToString());
            }
            catch (Exception e) { Log.Write("The waiting list couldn't be saved: " + e.Message); }
        }

        private void Load()
        {
            if (!File.Exists(_file)) return;
            try
            {
                foreach (string line in File.ReadAllLines(_file, Encoding.UTF8))
                {
                    string[] f = line.Split('\t'); // File names can't contain tabs.
                    if (f.Length != 7) continue;
                    _items.Add(new WaitingItem
                    {
                        Id = Guid.ParseExact(f[0], "N"),
                        Phone = Guid.ParseExact(f[1], "N"),
                        Kind = Protocol.KindFile,
                        Size = long.Parse(f[2], CultureInfo.InvariantCulture),
                        ModifiedUtc = new DateTime(long.Parse(f[3], CultureInfo.InvariantCulture), DateTimeKind.Utc),
                        OurCopy = f[4] == "1",
                        Name = f[5],
                        Path = f[6]
                    });
                }
            }
            catch (Exception e) { Log.Write("The waiting list couldn't be read: " + e.Message); }
        }

        private static void DeleteOurCopy(WaitingItem item)
        {
            if (!item.OurCopy) return; // Never touch the user's own files.
            try { File.Delete(item.Path); }
            catch (Exception e) { Log.Write("A delivered picture couldn't be cleaned up: " + e.Message); }
        }
    }
}
