using System.Diagnostics;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Looks for a pairing code with the camera of this PC until it is disposed.</summary>
internal sealed class CameraScanner : IDisposable
{
    public const int Width = 640, Height = 480;
    private readonly Process _camera;

    public static bool IsPossible => Camera is not null && Tools.Has("ffmpeg");

    private static string? Camera => Directory.Exists("/dev") ? Directory.GetFiles("/dev", "video*").Order().FirstOrDefault() : null;

    /// <param name="show">Gets each picture, one byte of gray for each pixel. Comes on another thread.</param>
    /// <param name="ended">The camera cannot be used, or another program took it.</param>
    public static CameraScanner? Start(Action<byte[]> show, Action<string> found, Action ended)
    {
        if (Camera is not { } device) return null;
        var process = Tools.Start("ffmpeg",
            ["-loglevel", "error", "-f", "v4l2", "-i", device, "-vf", $"fps=10,scale={Width}:{Height}:force_original_aspect_ratio=increase,crop={Width}:{Height}", "-f", "rawvideo", "-pix_fmt", "gray", "pipe:1"], reads: true);
        return process is null ? null : new CameraScanner(process, show, found, ended);
    }

    private CameraScanner(Process camera, Action<byte[]> show, Action<string> found, Action ended)
    {
        _camera = camera;
        new Thread(() =>
        {
            var picture = new byte[Width * Height];
            try
            {
                while (true)
                {
                    camera.StandardOutput.BaseStream.ReadExactly(picture);
                    show(picture);
                    if (QrReader.Read(picture, Width, Height) is { } text) found(text);
                }
            }
            catch (Exception e) when (e is IOException or ObjectDisposedException or InvalidOperationException)
            {
                ended();
            }
        }) { IsBackground = true, Name = "EcoLink camera" }.Start();
    }

    public void Dispose()
    {
        Tools.Stop(_camera);
        _camera.Dispose();
    }
}
