using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Windows.Forms;

namespace PasteBounce
{
    /// <summary>Must be called on the UI (STA) thread.</summary>
    internal static class ClipboardReader
    {
        /// <summary>A copied picture as PNG, or null when there is none.</summary>
        public static byte[] Picture()
        {
            // Browsers and screenshot tools often offer the PNG itself, which keeps transparency.
            var png = Clipboard.GetData("PNG") as MemoryStream;
            if (png != null && png.Length > 0) return png.ToArray();
            using (Image picture = Clipboard.GetImage())
            {
                if (picture == null) return null;
                using (var ms = new MemoryStream())
                {
                    picture.Save(ms, ImageFormat.Png);
                    return ms.ToArray();
                }
            }
        }
    }
}
