using System;
using System.Collections.Specialized;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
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

            Bitmap picture = null;
            try
            {
                byte[] bytes = File.ReadAllBytes(path);
                using (var ms = new MemoryStream(bytes))
                using (var decoded = Image.FromStream(ms))
                {
                    Straighten(decoded);
                    picture = new Bitmap(decoded.Width, decoded.Height, PixelFormat.Format24bppRgb);
                    using (Graphics g = Graphics.FromImage(picture))
                    {
                        g.Clear(Color.White);
                        g.DrawImage(decoded, new Rectangle(0, 0, decoded.Width, decoded.Height),
                            0, 0, decoded.Width, decoded.Height, GraphicsUnit.Pixel);
                    }
                }
                var data = new DataObject();
                data.SetData(DataFormats.Bitmap, true, picture);
                // Browsers and Electron apps prefer the untouched PNG when it is there.
                if (ext == ".png") data.SetData("PNG", false, new MemoryStream(bytes));
                Set(data);
                return true;
            }
            catch (System.Runtime.InteropServices.ExternalException e) { Log.Write("Clipboard: " + e.Message); throw; }
            catch (Exception e)
            {
                // Not a picture Windows can decode. Fall back to copying the file.
                Log.Write("Couldn't read " + Path.GetFileName(path) + " as a picture: " + e.Message);
                return false;
            }
            finally { if (picture != null) picture.Dispose(); }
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
