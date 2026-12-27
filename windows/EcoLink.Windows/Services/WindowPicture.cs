using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace EcoLink.App.Services;

internal static partial class WindowPicture
{
    private const uint ClientOnly = 1;
    private const uint FullContent = 2;

    /// <summary>Saves part of a window's content as PNG, even if other windows cover it.</summary>
    public static bool Save(nint window, Rectangle area, string file)
    {
        if (!GetClientRect(window, out var client)) return false;
        using var all = new Bitmap(client.Right, client.Bottom);
        using (var graphics = Graphics.FromImage(all))
        {
            var context = graphics.GetHdc();
            var printed = PrintWindow(window, context, ClientOnly | FullContent);
            graphics.ReleaseHdc(context);
            if (!printed) return false;
        }
        area.Intersect(new Rectangle(Point.Empty, all.Size));
        if (area.IsEmpty) return false;
        using var part = all.Clone(area, PixelFormat.Format24bppRgb);
        part.Save(file, ImageFormat.Png);
        return true;
    }

    private struct Rect
    {
        public int Left, Top, Right, Bottom;
    }

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool GetClientRect(nint window, out Rect rect);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool PrintWindow(nint window, nint context, uint flags);
}
