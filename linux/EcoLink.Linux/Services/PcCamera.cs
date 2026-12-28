using System.Collections.Concurrent;
using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>The cameras of this PC, read with ffmpeg.</summary>
internal sealed class PcCameras : ICameraSource
{
    private static string[] _files = [];
    private static string? _encoder;

    /// <summary>After <see cref="LookAsync"/>.</summary>
    public static bool HasAny { get; private set; }

    /// <summary>Whether a camera was connected or removed since the last time.</summary>
    public static async Task<bool> LookAsync()
    {
        var files = Directory.Exists("/dev") ? Directory.GetFiles("/dev", "video*").Order().ToArray() : [];
        if (files.SequenceEqual(_files) && (HasAny || files.Length == 0)) return false;
        _files = files;
        var had = HasAny;
        HasAny = files.Length > 0 && await FindEncoderAsync() is not null && await Task.Run(() => V4l2.Find().Count > 0);
        return HasAny != had;
    }

    /// <summary>Not every Linux may bring the first one.</summary>
    internal static async Task<string?> FindEncoderAsync()
    {
        if (_encoder is not null || !Tools.HasNow("ffmpeg")) return _encoder;
        var known = await Tools.AskAsync("ffmpeg", "-hide_banner", "-encoders") ?? "";
        return _encoder = new[] { "libx264", "libopenh264" }.FirstOrDefault(name => known.Contains($" {name} "));
    }

    public Task<CameraLens[]> FindAsync() => Task.Run(() =>
        V4l2.Find().Select(c => new CameraLens(c.Path, c.Name, "external", 1, PcCamera.MaxZoom, false)).ToArray());

    public async Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed)
    {
        var encoder = await FindEncoderAsync() ?? throw new IOException("This PC cannot make videos: ffmpeg is missing, or it was built without H.264.");
        if (await Task.Run(() => V4l2.BestPicture(lens.Id, wanted.MaxSize)) is not { } best) throw new IOException($"The camera {lens.Name} gives no picture that EcoLink can use.");
        string[] input = ["-f", "v4l2", "-input_format", best.Pixels, "-framerate", $"{PcCamera.Fps}", "-video_size", $"{best.Width}x{best.Height}", "-i", lens.Id];
        return await PcCamera.OpenAsync(input, best.Width, best.Height, wanted, encoder, received, failed);
    }
}

/// <summary>
/// A camera that is on. One ffmpeg reads it; each picture goes through EcoLink, which changes it and gives it to a
/// second one for the live video, and to a third one while a video is recorded.
/// </summary>
internal sealed partial class PcCamera : ICamera
{
    public const int Fps = 30;
    public const float MaxZoom = 4;
    private const float MaxExposure = 2, ExposureStep = 0.25f;
    private const int Interrupt = 2;
    private static readonly TimeSpan StartTime = TimeSpan.FromSeconds(8), EndTime = TimeSpan.FromSeconds(6), PhotoTime = TimeSpan.FromSeconds(5);

    private readonly Process _camera;
    private readonly int _width, _height;
    private readonly string _encoder;
    private readonly CameraPicture _picture;
    private readonly Action<MediaFrame> _received;
    private readonly Action<string> _failed;
    private readonly TaskCompletionSource _started = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly Lock _rate = new();
    private readonly uint _kbps;
    private float _level = 1;
    private volatile Feed? _live;
    private volatile Feed? _video;
    private volatile TaskCompletionSource<byte[]>? _photo;
    private volatile bool _isClosed;

    /// <param name="input">What ffmpeg needs to read the camera.</param>
    /// <exception cref="IOException">The text is for the user.</exception>
    public static async Task<PcCamera> OpenAsync(string[] input, int width, int height, StreamOptions wanted, string encoder, Action<MediaFrame> received, Action<string> failed)
    {
        var process = Tools.Start("ffmpeg",
            ["-loglevel", "error", .. input, "-vf", $"scale={width}:{height}", "-fps_mode", "passthrough", "-f", "rawvideo", "-pix_fmt", "yuv420p", "pipe:1"], reads: true)
            ?? throw new IOException("This PC cannot use its camera: ffmpeg is missing.");
        var camera = new PcCamera(process, width, height, wanted, encoder, received, failed);
        if (await Task.WhenAny(camera._started.Task, Task.Delay(StartTime)) == camera._started.Task && camera._started.Task.IsCompletedSuccessfully) return camera;
        await camera.DisposeAsync();
        throw new IOException("The camera of this PC cannot be used now. Another program may be using it.");
    }

    private PcCamera(Process camera, int width, int height, StreamOptions wanted, string encoder, Action<MediaFrame> received, Action<string> failed)
    {
        (_camera, _width, _height, _encoder, _received, _failed) = (camera, width, height, encoder, received, failed);
        _picture = new CameraPicture(width, height);
        var usual = (uint)(width * height >= 1920 * 1080 ? 6000 : width * height >= 1280 * 720 ? 3500 : 1500);
        _kbps = Math.Clamp(wanted.BitrateKbps > 0 ? wanted.BitrateKbps : usual, 300, 20_000);
        StartLive(_kbps);
        new Thread(ReadCamera) { IsBackground = true, Name = "EcoLink camera" }.Start();
    }

    private void StartLive(uint kbps)
    {
        var process = Tools.Start("ffmpeg",
            [
                "-loglevel", "error", "-fflags", "nobuffer", "-probesize", "32", "-analyzeduration", "0", .. RawInput(), "-i", "pipe:0", "-an",
                .. Encoding(kbps), "-g", $"{Fps}", "-fps_mode", "passthrough", "-flush_packets", "1", "-f", "flv", "-flvflags", "no_duration_filesize", "pipe:1",
            ], reads: true, writes: true);
        if (process is null) return;
        var live = new Feed(process, CameraPicture.SizeOf(_width, _height));
        var old = _live;
        _live = live;
        old?.Dispose();
        new Thread(() => ReadLive(live)) { IsBackground = true, Name = "EcoLink camera video" }.Start();
    }

    /// <summary>
    /// ffmpeg cannot change the rate while it works, so a new one takes over. It begins with a key frame, which is
    /// needed then anyway. Few levels, so that this is rare.
    /// </summary>
    public void SetRate(float share)
    {
        var level = share switch { >= 0.95f => 1, >= 0.55f => 0.6f, >= 0.3f => 0.35f, _ => 0.18f };
        _ = Task.Run(() =>
        {
            lock (_rate)
            {
                if (_isClosed || level == _level) return;
                _level = level;
                StartLive(Math.Max((uint)(_kbps * level), 250));
            }
        });
    }

    private string[] RawInput() => ["-f", "rawvideo", "-pix_fmt", "yuv420p", "-video_size", $"{_width}x{_height}", "-framerate", $"{Fps}"];

    private string[] Encoding(uint kbps) =>
    [
        "-c:v", _encoder, "-b:v", $"{kbps}k", "-maxrate", $"{kbps * 3 / 2}k", "-bufsize", $"{kbps}k", "-pix_fmt", "yuv420p",
        .. _encoder == "libx264" ? ["-preset", "veryfast", "-tune", "zerolatency", "-sc_threshold", "0"] : Array.Empty<string>(),
    ];

    public StreamInfo Info => new(VideoLink.H264, (uint)_width, (uint)_height, 0, 0, 0);

    public CameraState Abilities => new([], "", -MaxExposure, MaxExposure, ExposureStep, CameraPicture.Balances, true, null, null, "");

    /// <summary>One comes every second. ffmpeg cannot make one in between.</summary>
    public void WantKeyFrame()
    {
    }

    public Task<CameraOptions> ApplyAsync(CameraOptions options)
    {
        var used = options with
        {
            Zoom = Usual(options.Zoom, 1, MaxZoom, 1), Exposure = Usual(options.Exposure, -MaxExposure, MaxExposure, 0),
            WhiteBalance = CameraPicture.Balances.Contains(options.WhiteBalance) ? options.WhiteBalance : "auto", Torch = false, Flash = "off", Focus = null,
        };
        _picture.Set(used.Zoom, used.Exposure, used.WhiteBalance);
        return Task.FromResult(used);
    }

    private static float Usual(float value, float least, float most, float otherwise) => float.IsFinite(value) ? Math.Clamp(value, least, most) : otherwise;

    // ---- Pictures ----------------------------------------------------------

    private void ReadCamera()
    {
        var picture = new byte[CameraPicture.SizeOf(_width, _height)];
        var clock = Stopwatch.StartNew();
        try
        {
            var pictures = _camera.StandardOutput.BaseStream;
            while (true)
            {
                pictures.ReadExactly(picture);
                var shown = _picture.Apply(picture);
                _live?.Offer(shown, clock.ElapsedTicks * 1_000_000 / Stopwatch.Frequency);
                _video?.Offer(shown, 0);
                if (Interlocked.Exchange(ref _photo, null) is { } photo) photo.TrySetResult([.. shown]);
                _started.TrySetResult();
            }
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException)
        {
            if (!_started.TrySetException(new IOException()) && !_isClosed) _failed("The camera was unplugged, or another program took it.");
        }
    }

    /// <summary>FLV says how long each picture is, so that none has to wait for the next one.</summary>
    private void ReadLive(Feed live)
    {
        try
        {
            FlvVideo.Read(live.Process.StandardOutput.BaseStream, (data, isKey) =>
            {
                var time = live.Taken.TryDequeue(out var taken) ? taken : 0;
                // Nothing of an old encoder may come after the first picture of the new one.
                if (live == _live) _received(new MediaFrame(data, time, isKey));
            });
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException)
        {
            // Without the encoder there is no picture any more.
            if (!_isClosed && live == _live && _started.Task.IsCompletedSuccessfully) _failed("The video of the camera ended.");
        }
    }

    // ---- Photos and videos -------------------------------------------------

    public async Task TakePhotoAsync(string file, CameraOptions options)
    {
        var next = _photo = new TaskCompletionSource<byte[]>(TaskCreationOptions.RunContinuationsAsynchronously);
        if (await Task.WhenAny(next.Task, Task.Delay(PhotoTime)) != next.Task) throw new IOException("The camera gave no picture.");
        using var writer = Tools.Start("ffmpeg", ["-loglevel", "error", .. RawInput(), "-i", "pipe:0", "-frames:v", "1", "-q:v", "2", "-pix_fmt", "yuvj420p", "-update", "1", "-y", file], writes: true)
            ?? throw new IOException("ffmpeg is missing.");
        await writer.StandardInput.BaseStream.WriteAsync(await next.Task);
        writer.StandardInput.Close();
        await writer.WaitForExitAsync();
        if (!File.Exists(file)) throw new IOException("The photo could not be saved.");
    }

    public async Task StartVideoAsync(string file, bool withSound)
    {
        if (withSound && Tools.Has("parec") && await RecordAsync(file, ["-thread_queue_size", "1024", "-f", "pulse", "-i", "default"])) return;
        // Not every ffmpeg can record sound, and not every PC has a microphone.
        if (!await RecordAsync(file, [])) throw new IOException("The video could not be started.");
    }

    private async Task<bool> RecordAsync(string file, string[] sound)
    {
        var process = Tools.Start("ffmpeg",
            [
                // The real time of each picture, so that picture and sound stay together.
                "-loglevel", "error", "-use_wallclock_as_timestamps", "1", .. RawInput(), "-i", "pipe:0", .. sound, .. Encoding(10_000), "-g", $"{Fps * 2}",
                "-fps_mode", "cfr", "-r", $"{Fps}", .. sound.Length > 0 ? ["-c:a", "aac", "-b:a", "160k", "-shortest"] : Array.Empty<string>(),
                "-movflags", "+faststart", "-y", file,
            ], writes: true);
        if (process is null) return false;
        var video = new Feed(process, CameraPicture.SizeOf(_width, _height));
        _video = video;
        using var early = new CancellationTokenSource(TimeSpan.FromMilliseconds(900));
        try
        {
            await process.WaitForExitAsync(early.Token);
        }
        catch (OperationCanceledException)
        {
            return true;
        }
        _video = null;
        video.Dispose();
        return false;
    }

    public async Task StopVideoAsync()
    {
        if (_video is not { } video) throw new IOException("The video ended early.");
        _video = null;
        video.Finish();
        if (!await HasEndedAsync(video.Process))
        {
            // The sound goes on by itself. This is like pressing Ctrl+C: ffmpeg completes the file.
            kill(video.Process.Id, Interrupt);
            await HasEndedAsync(video.Process);
        }
        video.Dispose();
    }

    private static async Task<bool> HasEndedAsync(Process process)
    {
        using var end = new CancellationTokenSource(EndTime);
        try
        {
            await process.WaitForExitAsync(end.Token);
            return true;
        }
        catch (OperationCanceledException)
        {
            return false;
        }
    }

    public async ValueTask DisposeAsync()
    {
        _isClosed = true;
        if (_video is not null) await StopVideoAsync();
        Tools.Stop(_camera);
        lock (_rate)
        {
            _live?.Dispose();
            _live = null;
        }
        _photo?.TrySetCanceled();
        _camera.Dispose();
    }

    [LibraryImport("libc")]
    private static partial int kill(int process, int signal);

    /// <summary>
    /// Gives pictures to an ffmpeg without ever waiting for it: while it is busy, pictures are left out.
    /// </summary>
    private sealed class Feed : IDisposable
    {
        private readonly Lock _gate = new();
        private readonly SemaphoreSlim _ready = new(0);
        private byte[] _waiting, _writing;
        private long _time;
        private bool _isFull, _isOver;

        public Feed(Process process, int size)
        {
            Process = process;
            (_waiting, _writing) = (new byte[size], new byte[size]);
            new Thread(Write) { IsBackground = true, Name = "EcoLink camera feed" }.Start();
        }

        public Process Process { get; }

        /// <summary>When the pictures were taken that are in the encoder now, in microseconds.</summary>
        public ConcurrentQueue<long> Taken { get; } = new();

        public void Offer(byte[] picture, long time)
        {
            lock (_gate)
            {
                if (_isFull || _isOver) return;
                picture.CopyTo(_waiting, 0);
                (_isFull, _time) = (true, time);
            }
            _ready.Release();
        }

        private void Write()
        {
            try
            {
                var input = Process.StandardInput.BaseStream;
                while (true)
                {
                    _ready.Wait();
                    lock (_gate)
                    {
                        if (!_isFull) break;
                        (_waiting, _writing, _isFull) = (_writing, _waiting, false);
                        Taken.Enqueue(_time);
                    }
                    input.Write(_writing);
                    input.Flush();
                }
                Process.StandardInput.Close();
            }
            catch (Exception e) when (e is IOException or ObjectDisposedException or InvalidOperationException)
            {
                // The encoder ended.
            }
        }

        /// <summary>No more pictures. The encoder then completes what it makes.</summary>
        public void Finish()
        {
            lock (_gate)
            {
                if (_isOver) return;
                _isOver = true;
            }
            _ready.Release();
        }

        public void Dispose()
        {
            Finish();
            Tools.Stop(Process);
        }
    }
}

/// <summary>Reads H.264 out of an FLV stream, the simplest format that says where a picture ends.</summary>
internal static class FlvVideo
{
    private const int HeaderBytes = 13, TagBytes = 11, Video = 9, MaxTag = 16 << 20;
    private static readonly byte[] Start = [0, 0, 0, 1];

    /// <param name="received">Gets each picture with start codes, key frames with the configuration in front of them.</param>
    public static void Read(Stream stream, Action<byte[], bool> received)
    {
        var header = new byte[HeaderBytes];
        stream.ReadExactly(header);
        var tag = new byte[TagBytes];
        byte[] configuration = [];
        while (true)
        {
            stream.ReadExactly(tag);
            var size = tag[1] << 16 | tag[2] << 8 | tag[3];
            if (size > MaxTag) throw new IOException("Not a video.");
            // Its size comes again after it.
            var data = new byte[size + 4];
            stream.ReadExactly(data);
            if ((tag[0] & 31) != Video || size < 5) continue;
            var body = data.AsSpan(5, size - 5);
            if (data[1] == 0) configuration = ConfigurationOf(body);
            else if (data[1] == 1) received(WithStartCodes(body, data[0] >> 4 == 1 ? configuration : []), data[0] >> 4 == 1);
        }
    }

    internal static byte[] ConfigurationOf(ReadOnlySpan<byte> body)
    {
        using var result = new MemoryStream();
        var at = 5;
        // First the sequence, then the picture parameters.
        for (var part = 0; part < 2 && at < body.Length; part++)
        {
            var count = body[at++] & (part == 0 ? 31 : 255);
            for (; count > 0 && at + 2 <= body.Length; count--)
            {
                var length = body[at] << 8 | body[at + 1];
                result.Write(Start);
                result.Write(body.Slice(at + 2, Math.Min(length, body.Length - at - 2)));
                at += 2 + length;
            }
        }
        return result.ToArray();
    }

    /// <summary>In FLV, the length stands in front of each part. It is as long as a start code.</summary>
    internal static byte[] WithStartCodes(ReadOnlySpan<byte> body, byte[] configuration)
    {
        var result = new byte[configuration.Length + body.Length];
        configuration.CopyTo(result, 0);
        body.CopyTo(result.AsSpan(configuration.Length));
        for (var at = configuration.Length; at + 4 <= result.Length;)
        {
            var length = System.Buffers.Binary.BinaryPrimitives.ReadInt32BigEndian(result.AsSpan(at));
            Start.CopyTo(result, at);
            if (length < 0 || length > result.Length) break;
            at += 4 + length;
        }
        return result;
    }
}
