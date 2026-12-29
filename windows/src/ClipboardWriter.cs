using System;
using System.Collections.Specialized;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace PasteBounce
{
    /// <summary>Must be called on the UI (STA) thread.</summary>
    internal static class ClipboardWriter
    {
        public static Outcome Put(Received r)
        {
            if (r.Files.Count == 0)
            {
                if (string.IsNullOrEmpty(r.Text)) return Outcome.SavedOnly;
                var text = new DataObject();
                text.SetData(DataFormats.UnicodeText, true, r.Text);
                Set(text);
                return Outcome.TextCopied;
            }

            // One picture goes on as a picture, exactly like a screenshot taken on the PC.
            // It is deliberately not added as a file as well: some apps would then paste it twice.
            if (r.Files.Count == 1 && PutImage(r.Files[0])) return Outcome.ImageCopied;

            var list = new StringCollection();
            list.AddRange(r.Files.ToArray());
            var files = new DataObject();
            files.SetFileDropList(list);
            Set(files);
            return Outcome.FilesCopied;
        }

        private static bool PutImage(string path)
        {
            string ext = Path.GetExtension(path).ToLowerInvariant();
            if (ext != ".png" && ext != ".jpg" && ext != ".jpeg" && ext != ".bmp") return false;

            var data = new DataObject();
            try
            {
                bool isPng;
                using (Stream file = File.OpenRead(path))
                using (Image picture = Image.FromStream(file, false, false))
                {
                    isPng = picture.RawFormat.Guid == ImageFormat.Png.Guid;
                    Straighten(picture);
                    data.SetData(DataFormats.Dib, false, new MemoryStream(Pixels(picture)));
                }
                // Browsers and Electron apps prefer the untouched PNG when it is there.
                if (isPng) data.SetData("PNG", false, new MemoryStream(File.ReadAllBytes(path)));
            }
            catch (Exception e)
            {
                // Not a picture Windows can decode. Fall back to copying the file.
                Log.Write("Couldn't read " + Path.GetFileName(path) + " as a picture: " + e.Message);
                return false;
            }
            Set(data);
            return true;
        }

        /// <summary>
        /// The plain format that every Windows program can paste (CF_DIB), drawn only once. Handing Windows a Bitmap
        /// object instead takes two to three times as long, because it is then converted on the way.
        /// </summary>
        private static byte[] Pixels(Image picture)
        {
            const int header = 40, pixelsPerMeter = 3780; // 96 dpi, like a screenshot.
            int width = picture.Width, height = picture.Height, row = (width * 3 + 3) & ~3;
            var dib = new byte[checked(header + row * height)];
            using (var start = new BinaryWriter(new MemoryStream(dib)))
            {
                start.Write(header);
                start.Write(width);
                start.Write(height);
                start.Write((short)1);
                start.Write((short)24);
                start.Write(0); // Not compressed.
                start.Write(row * height);
                start.Write(pixelsPerMeter);
                start.Write(pixelsPerMeter);
            }
            GCHandle pin = GCHandle.Alloc(dib, GCHandleType.Pinned);
            try
            {
                // Drawn straight into place. The rows go from the bottom up, so the top one is the last.
                IntPtr top = pin.AddrOfPinnedObject() + header + row * (height - 1);
                using (var target = new Bitmap(width, height, -row, PixelFormat.Format24bppRgb, top))
                using (Graphics g = Graphics.FromImage(target))
                {
                    g.Clear(Color.White);
                    g.DrawImage(picture, new Rectangle(0, 0, width, height), 0, 0, width, height, GraphicsUnit.Pixel);
                }
            }
            finally { pin.Free(); }
            return dib;
        }

        /// <summary>Phone photos are often stored sideways with a "rotate me" tag.</summary>
        private static void Straighten(Image image)
        {
            const int Orientation = 0x0112;
            if (Array.IndexOf(image.PropertyIdList, Orientation) < 0) return;
            byte[] tag = image.GetPropertyItem(Orientation).Value;
            if (tag == null || tag.Length < 2) return;
            switch (tag[0] | tag[1]) // 1 to 8, in whichever byte order it was handed over.
            {
                case 2: image.RotateFlip(RotateFlipType.RotateNoneFlipX); break;
                case 3: image.RotateFlip(RotateFlipType.Rotate180FlipNone); break;
                case 4: image.RotateFlip(RotateFlipType.Rotate180FlipX); break;
                case 5: image.RotateFlip(RotateFlipType.Rotate90FlipX); break;
                case 6: image.RotateFlip(RotateFlipType.Rotate90FlipNone); break;
                case 7: image.RotateFlip(RotateFlipType.Rotate270FlipX); break;
                case 8: image.RotateFlip(RotateFlipType.Rotate270FlipNone); break;
            }
        }

        private static void Set(DataObject data)
        {
            // Another program can hold the clipboard for a moment, so retry for up to 2 seconds.
            Clipboard.SetDataObject(data, true, 20, 100);
        }
    }
}
