using System.Diagnostics;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>
/// Decodes a live video stream with ffmpeg, which knows every format and uses the graphics card where it can.
/// </summary>
internal sealed class VideoLink : IDisposable
{
    public const string H264 = "video/avc", Hevc = "video/hevc", Av1 = "video/av01", Vp9 = "video/x-vnd.on2.vp9";
    /// <summary>More frames than this wait: jump to the next key frame.</summary>
    private const int MaxWaiting = 20;

    /// <summary>Best first. The name is the one of ffmpeg for the plain stream.</summary>
    private static readonly (string Mime, string Name, string Format)[] All =
        [(Hevc, "HEVC (H.265)", "hevc"), (H264, "H.264", "h264")];

    /// <summary>
    /// A decoder can only tell that a picture is complete when the next one starts. These empty units start the next
    /// one at once, so that nothing waits, not even the last picture before the screen stands still.
    /// </summary>
    private static readonly Dictionary<string, byte[]> Ends = new()
    {
        [H264] = [0, 0, 0, 1, 0x09, 0xF0],
        [Hevc] = [0, 0, 0, 1, 0x46, 0x01, 0x50],
    };

    public static bool IsPossible => Tools.Has("ffmpeg");

    public static IEnumerable<(string Mime, string Name)> Formats => All.Select(f => (f.Mime, f.Name));

    /// <param name="wanted">What the user chose, or empty.</param>
    public static string[] InOrder(string? wanted) => [.. All.Select(f => f.Mime).OrderByDescending(m => m == wanted)];

    private readonly MediaReceiver _stream;
    private readonly string _codec;
    private readonly Process _decoder;
    private readonly Action _askForKeyFrame;
    private readonly Action<byte[]> _show;
    private readonly int _frameBytes;
    private readonly Queue<byte[]> _waiting = new();
    private bool _ended;

    /// <param name="show">Gets each picture as BGRA. Comes on another thread; the buffer is used again after it returns.</param>
    /// <returns>Null if this PC cannot decode the format.</returns>
    public static VideoLink? Start(MediaReceiver stream, StreamInfo info, Action askForKeyFrame, Action<byte[]> show)
    {
        var format = All.FirstOrDefault(f => f.Mime == info.Codec).Format;
        if (format is null || info.Width is 0 or > 8192 || info.Height is 0 or > 8192) return null;
        var (width, height) = SizeOf(info);
        var turn = info.Rotation switch { 90 => "transpose=clock,", 180 => "hflip,vflip,", 270 => "transpose=cclock,", _ => "" };
        var decoder = Tools.Start("ffmpeg",
            [
                "-loglevel", "error", "-hwaccel", "auto", "-flags", "low_delay", "-fflags", "nobuffer", "-probesize", "32", "-analyzeduration", "0",
                // Threads that each decode a whole picture would keep pictures back.
                "-thread_type", "slice", "-f", format, "-i", "pipe:0",
                "-vf", $"{turn}scale={width}:{height}", "-fps_mode", "passthrough", "-f", "rawvideo", "-pix_fmt", "bgra", "pipe:1",
            ], reads: true, writes: true);
        return decoder is null ? null : new VideoLink(stream, info.Codec, decoder, width * height * 4, askForKeyFrame, show);
    }

    /// <summary>As it is shown: turned, and with even sides.</summary>
    public static (int Width, int Height) SizeOf(StreamInfo info)
    {
        var (width, height) = info.Rotation is 90 or 270 ? (info.Height, info.Width) : (info.Width, info.Height);
        return ((int)width & ~1, (int)height & ~1);
    }

    private VideoLink(MediaReceiver stream, string codec, Process decoder, int frameBytes, Action askForKeyFrame, Action<byte[]> show)
    {
        (_stream, _codec, _decoder, _frameBytes, _askForKeyFrame, _show) = (stream, codec, decoder, frameBytes, askForKeyFrame, show);
        foreach (var (name, work) in new (string, ThreadStart)[] { ("receive", Receive), ("decode", Feed), ("show", Read) })
        {
            new Thread(work) { IsBackground = true, Name = $"EcoLink video {name}" }.Start();
        }
    }

    private void Receive()
    {
        var needsKey = true;
        while (_stream.Next() is { } frame)
        {
            var ask = false;
            lock (_waiting)
            {
                if (_ended) break;
                if (_waiting.Count >= MaxWaiting)
                {
                    _waiting.Clear();
                    needsKey = ask = true;
                }
                if (frame.Key) needsKey = false;
                if (!needsKey)
                {
                    _waiting.Enqueue(frame.Data);
                    Monitor.Pulse(_waiting);
                }
            }
            if (ask && needsKey) _askForKeyFrame();
        }
        Dispose();
        _stream.Dispose();
    }

    private void Feed()
    {
        var input = _decoder.StandardInput.BaseStream;
        try
        {
            while (true)
            {
                byte[] data;
                lock (_waiting)
                {
                    while (_waiting.Count == 0 && !_ended) Monitor.Wait(_waiting);
                    if (_ended) return;
                    data = _waiting.Dequeue();
                }
                input.Write(data);
                input.Write(Ends[_codec]);
                input.Flush();
            }
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException)
        {
            // The decoder ended.
        }
    }

    private void Read()
    {
        var picture = new byte[_frameBytes];
        var output = _decoder.StandardOutput.BaseStream;
        try
        {
            while (true)
            {
                output.ReadExactly(picture);
                _show(picture);
            }
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException)
        {
            // The decoder ended.
        }
    }

    public void Dispose()
    {
        lock (_waiting)
        {
            if (_ended) return;
            _ended = true;
            Monitor.PulseAll(_waiting);
        }
        _stream.Stop();
        Tools.Stop(_decoder);
    }
}
