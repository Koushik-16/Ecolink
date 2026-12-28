using System.Runtime.InteropServices;
using System.Text;

namespace EcoLink.Linux.Services;

/// <summary>Which cameras Linux knows, and what they give. Nothing here turns a camera on.</summary>
internal static partial class V4l2
{
    private const uint QueryAbilities = 0x80685600, TryFormat = 0xC0D05640;
    private const uint Captures = 1, HasDeviceAbilities = 0x80000000;
    private const uint Mjpeg = 0x47504A4D, Yuyv = 0x56595559;
    private const int ReadWrite = 2, DoNotWait = 0x800;

    /// <param name="Path">Such as /dev/video0.</param>
    public sealed record Camera(string Path, string Name);

    [StructLayout(LayoutKind.Sequential)]
    private unsafe struct Abilities
    {
        public fixed byte Driver[16];
        public fixed byte Card[32];
        public fixed byte Bus[32];
        public uint Version, All, Device;
        public fixed uint Reserved[3];
    }

    /// <summary>The union in it is aligned to 8 bytes.</summary>
    [StructLayout(LayoutKind.Explicit, Size = 208)]
    private struct Format
    {
        [FieldOffset(0)] public uint Type;
        [FieldOffset(8)] public uint Width;
        [FieldOffset(12)] public uint Height;
        [FieldOffset(16)] public uint Pixels;
    }

    /// <summary>A camera has several files; only the ones with pictures count.</summary>
    public static List<Camera> Find()
    {
        List<Camera> found = [];
        if (!Directory.Exists("/dev")) return found;
        foreach (var path in Directory.GetFiles("/dev", "video*").OrderBy(p => p.Length).ThenBy(p => p))
        {
            if (NameOf(path) is not { } name) continue;
            // Two cameras of the same kind.
            var number = found.Count(c => c.Name == name || c.Name.StartsWith($"{name} ")) + 1;
            found.Add(new Camera(path, number == 1 ? name : $"{name} {number}"));
        }
        return found;
    }

    private static unsafe string? NameOf(string path)
    {
        var file = open(path, ReadWrite | DoNotWait);
        if (file < 0) return null;
        try
        {
            Abilities abilities = default;
            if (ioctl(file, QueryAbilities, &abilities) < 0) return null;
            var here = (abilities.All & HasDeviceAbilities) != 0 ? abilities.Device : abilities.All;
            if ((here & Captures) == 0) return null;
            var name = Encoding.UTF8.GetString(new ReadOnlySpan<byte>(abilities.Card, 32)).TrimEnd('\0').Trim();
            // Many cameras say it twice: "Integrated Camera: Integrated C".
            if (name.IndexOf(':') is > 2 and var end) name = name[..end];
            return name.Length > 0 ? name : "Camera";
        }
        finally
        {
            close(file);
        }
    }

    /// <summary>The best picture that a camera gives 30 times in a second, in the name that ffmpeg has for it.</summary>
    /// <param name="most">The longer side that is wanted. 0: as large as possible.</param>
    public static unsafe (string Pixels, int Width, int Height)? BestPicture(string path, uint most)
    {
        var file = open(path, ReadWrite | DoNotWait);
        if (file < 0) return null;
        try
        {
            (uint Pixels, string Name, uint Width, uint Height)[] wishes =
                [(Mjpeg, "mjpeg", 1920, 1080), (Mjpeg, "mjpeg", 1280, 720), (Mjpeg, "mjpeg", 640, 480), (Yuyv, "yuyv422", 640, 480)];
            foreach (var (pixels, name, width, height) in wishes)
            {
                if (most > 0 && width > most) continue;
                var format = new Format { Type = 1, Width = width, Height = height, Pixels = pixels };
                // The driver changes it to the nearest one that the camera has.
                if (ioctl(file, TryFormat, &format) >= 0 && format.Pixels == pixels && format.Width is >= 160 and <= 4096 && format.Height is >= 120 and <= 4096)
                    return (name, (int)format.Width & ~1, (int)format.Height & ~1);
            }
            return null;
        }
        finally
        {
            close(file);
        }
    }

    [LibraryImport("libc", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int open(string path, int flags);

    [LibraryImport("libc")]
    private static unsafe partial int ioctl(int file, nuint request, void* data);

    [LibraryImport("libc")]
    private static partial int close(int file);
}
