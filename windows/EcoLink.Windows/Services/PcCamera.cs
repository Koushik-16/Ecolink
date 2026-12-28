using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using EcoLink.Core;
using Windows.Foundation;
using Windows.Graphics.Imaging;
using Windows.Media.Capture;
using Windows.Media.Capture.Frames;
using Windows.Media.Devices;
using Windows.Media.MediaProperties;
using Windows.Storage.Streams;

namespace EcoLink.App.Services;

/// <summary>The cameras of this PC, for other devices.</summary>
internal sealed class PcCameras : ICameraSource
{
    /// <summary>Refreshed by <see cref="LookAsync"/>, because Windows needs time to answer.</summary>
    public static bool HasAny { get; private set; }

    /// <summary>Returns whether that has changed.</summary>
    public static async Task<bool> LookAsync()
    {
        var had = HasAny;
        try
        {
            HasAny = (await SourcesAsync()).Count > 0;
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException)
        {
            HasAny = false;
        }
        return had != HasAny;
    }

    private static async Task<List<(MediaFrameSourceGroup Group, MediaFrameSourceInfo Source)>> SourcesAsync()
    {
        List<(MediaFrameSourceGroup Group, MediaFrameSourceInfo Source)> found = [];
        foreach (var group in await MediaFrameSourceGroup.FindAllAsync())
        {
            var source = group.SourceInfos.Where(s => s.SourceKind == MediaFrameSourceKind.Color && s.MediaStreamType is MediaStreamType.VideoRecord or MediaStreamType.VideoPreview)
                .MinBy(s => s.MediaStreamType == MediaStreamType.VideoRecord ? 0 : 1);
            if (source is not null) found.Add((group, source));
        }
        return [.. found.DistinctBy(f => f.Source.DeviceInformation?.Id ?? f.Group.Id)];
    }

    public async Task<CameraLens[]> FindAsync() => [.. (await SourcesAsync()).Select(s => new CameraLens(s.Group.Id, s.Group.DisplayName,
        s.Source.DeviceInformation?.EnclosureLocation?.Panel switch
        {
            Windows.Devices.Enumeration.Panel.Front => "front",
            Windows.Devices.Enumeration.Panel.Back => "back",
            _ => "external",
        }, 1, 1, false))];

    public async Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed)
    {
        var found = (await SourcesAsync()).FirstOrDefault(s => s.Group.Id == lens.Id);
        if (found.Group is null) throw new IOException("The camera of this PC was removed.");
        var camera = new PcCamera(received, failed);
        try
        {
            await camera.StartAsync(found.Group, found.Source, wanted);
            return camera;
        }
        catch (Exception e) when (e is UnauthorizedAccessException or COMException or InvalidOperationException or ArgumentException or IOException)
        {
            await camera.DisposeAsync();
            throw new IOException(e switch
            {
                UnauthorizedAccessException => "Windows does not let EcoLink use the camera. Allow it on that PC in the Windows settings under Privacy & security, Camera.",
                IOException => e.Message,
                _ => $"The camera of that PC cannot be used. {e.Message}",
            });
        }
    }
}

/// <summary>One camera that is on. Its pictures go through the encoder of Windows to the devices, and into files.</summary>
internal sealed class PcCamera(Action<MediaFrame> received, Action<string> failed) : ICamera
{
    private const int UsualSide = 1920, MostFps = 30;
    private static readonly TimeSpan PhotoTime = TimeSpan.FromSeconds(5);
    private readonly MediaCapture _capture = new();
    private readonly Lock _gate = new();
    private MediaFrameReader? _reader;
    private VideoWriter? _live;
    private VideoWriter? _file;
    private IDisposable? _microphone;
    private long _fileStart = -1, _soundTime, _firstTime = -1, _lastTime = -1;
    private int _kbps;
    private (int Width, int Height) _size;
    private byte[] _picture = [];
    private TaskCompletionSource<SoftwareBitmap>? _photo;
    private bool _closed;

    public StreamInfo Info { get; private set; } = null!;
    public CameraState Abilities { get; private set; } = null!;

    public async Task StartAsync(MediaFrameSourceGroup group, MediaFrameSourceInfo info, StreamOptions wanted)
    {
        await _capture.InitializeAsync(new MediaCaptureInitializationSettings
        {
            SourceGroup = group, SharingMode = MediaCaptureSharingMode.ExclusiveControl,
            MemoryPreference = MediaCaptureMemoryPreference.Cpu, StreamingCaptureMode = StreamingCaptureMode.Video,
        });
        _capture.Failed += (_, e) => Fail($"The camera of that PC has stopped. {e.Message}");
        var source = _capture.FrameSources[info.Id];
        var (side, fps) = (wanted.MaxSize is 0 ? UsualSide : Math.Min((int)wanted.MaxSize, UsualSide), wanted.MaxFps is 0 ? MostFps : Math.Min((int)wanted.MaxFps, MostFps));
        var format = source.SupportedFormats.OrderBy(f => Rank(f, side, fps)).FirstOrDefault() ?? throw new IOException("The camera of that PC gives no picture that can be used.");
        await source.SetFormatAsync(format);
        // The encoder needs even sizes.
        _size = ((int)format.VideoFormat.Width & ~1, (int)format.VideoFormat.Height & ~1);
        _picture = new byte[_size.Width * _size.Height * 3 / 2];
        _kbps = wanted.BitrateKbps is > 0 and var chosen ? (int)Math.Clamp(chosen, 300u, 25_000u) : Math.Max(_size.Width * _size.Height * 4 / 1000, 1500);
        Info = new StreamInfo("video/avc", (uint)_size.Width, (uint)_size.Height, 0, 0, 0);
        Abilities = Describe(_capture.VideoDeviceController);
        _live = VideoWriter.ToStream(new(_size.Width, _size.Height, MostFps, _kbps), (data, time, key) => received(new MediaFrame(data, time / 10, key)));
        _reader = await _capture.CreateFrameReaderAsync(source, MediaEncodingSubtypes.Nv12);
        _reader.AcquisitionMode = MediaFrameReaderAcquisitionMode.Realtime;
        _reader.FrameArrived += OnFrame;
        if (await _reader.StartAsync() != MediaFrameReaderStartStatus.Success) throw new IOException("Another program on that PC uses the camera.");
    }

    /// <summary>The largest picture that fits comes first, if it is smooth.</summary>
    private static (int, int, double) Rank(MediaFrameFormat format, int side, int fps)
    {
        var (width, height) = ((int)format.VideoFormat.Width, (int)format.VideoFormat.Height);
        var rate = format.FrameRate.Denominator == 0 ? 0 : (double)format.FrameRate.Numerator / format.FrameRate.Denominator;
        var isSmooth = rate >= Math.Min(fps, 24) - 1;
        var fits = Math.Max(width, height) <= side;
        return ((fits ? 0 : 2) + (isSmooth ? 0 : 1), fits ? -width * height : width * height, Math.Abs(rate - fps));
    }

    private void OnFrame(MediaFrameReader reader, MediaFrameArrivedEventArgs args)
    {
        try
        {
            using var frame = reader.TryAcquireLatestFrame();
            if (frame?.VideoMediaFrame?.SoftwareBitmap is not { } bitmap) return;
            using (bitmap)
            {
                lock (_gate)
                {
                    if (_closed) return;
                    if (_photo is { } photo)
                    {
                        _photo = null;
                        photo.TrySetResult(SoftwareBitmap.Convert(bitmap, BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore));
                    }
                    if (bitmap.BitmapPixelFormat != BitmapPixelFormat.Nv12 || bitmap.PixelWidth != _size.Width || bitmap.PixelHeight != _size.Height) return;
                    bitmap.CopyToBuffer(_picture.AsBuffer());
                    var now = Environment.TickCount64 * TimeSpan.TicksPerMillisecond;
                    var time = (frame.SystemRelativeTime ?? TimeSpan.FromTicks(now)).Ticks;
                    if (_firstTime < 0) _firstTime = time;
                    // Some cameras give two pictures the same time, which the encoder refuses.
                    if (time <= _lastTime) return;
                    _lastTime = time;
                    _live?.WriteVideo(_picture, time - _firstTime);
                    if (_file is null) return;
                    if (_fileStart < 0) _fileStart = time;
                    _file.WriteVideo(_picture, time - _fileStart);
                }
            }
        }
        catch (Exception e) when (e is COMException or ObjectDisposedException)
        {
            Fail($"The camera of that PC has stopped. {e.Message}");
        }
    }

    private void Fail(string problem)
    {
        lock (_gate)
        {
            if (_closed) return;
            _closed = true;
        }
        failed(problem);
    }

    public void WantKeyFrame()
    {
        lock (_gate)
        {
            if (!_closed) _live?.WantKeyFrame();
        }
    }

    public void SetRate(float share)
    {
        lock (_gate)
        {
            if (!_closed) _live?.SetRate((int)(_kbps * share));
        }
    }

    // ---- Settings ----------------------------------------------------------

    private static readonly (string Name, ColorTemperaturePreset Preset)[] Balances =
    [
        ("auto", ColorTemperaturePreset.Auto), ("daylight", ColorTemperaturePreset.Daylight), ("cloudy", ColorTemperaturePreset.Cloudy),
        ("incandescent", ColorTemperaturePreset.Tungsten), ("fluorescent", ColorTemperaturePreset.Fluorescent),
    ];

    private static CameraState Describe(VideoDeviceController device)
    {
        var exposure = device.ExposureCompensationControl;
        return new CameraState([], "", exposure.Supported ? exposure.Min : 0, exposure.Supported ? exposure.Max : 0, exposure.Supported ? exposure.Step : 0,
            device.WhiteBalanceControl.Supported ? [.. Balances.Select(b => b.Name)] : [], true, null, null, "");
    }

    public async Task<CameraOptions> ApplyAsync(CameraOptions options)
    {
        var device = _capture.VideoDeviceController;
        var (exposure, balance, focus) = (0f, "auto", (CameraPoint?)null);
        try
        {
            if (device.ExposureCompensationControl is { Supported: true } brightness)
            {
                exposure = Math.Clamp(float.IsFinite(options.Exposure) ? options.Exposure : 0, brightness.Min, brightness.Max);
                await brightness.SetValueAsync(exposure);
            }
            if (device.WhiteBalanceControl is { Supported: true } white && Balances.FirstOrDefault(b => b.Name == options.WhiteBalance) is { Name: { } name, Preset: var preset })
            {
                await white.SetPresetAsync(preset);
                balance = name;
            }
            if (device.RegionsOfInterestControl is { AutoFocusSupported: true } regions)
            {
                if (options.Focus is { X: >= 0 and <= 1, Y: >= 0 and <= 1 } point)
                {
                    var area = new Rect(Math.Clamp(point.X - 0.05, 0, 0.9), Math.Clamp(point.Y - 0.05, 0, 0.9), 0.1, 0.1);
                    await regions.SetRegionsAsync([new RegionOfInterest { AutoFocusEnabled = true, Bounds = area, BoundsNormalized = true, Type = RegionOfInterestType.Unknown, Weight = 100 }]);
                    focus = point;
                }
                else
                {
                    await regions.ClearRegionsAsync();
                }
            }
        }
        catch (Exception e) when (e is COMException or ArgumentException or InvalidOperationException)
        {
            // Many cameras say that they can do more than they do. The picture goes on.
        }
        return options with { Zoom = 1, Torch = false, Exposure = exposure, WhiteBalance = balance, Focus = focus, Flash = "off" };
    }

    // ---- Photos and videos -------------------------------------------------

    public async Task TakePhotoAsync(string file, CameraOptions options)
    {
        var next = new TaskCompletionSource<SoftwareBitmap>(TaskCreationOptions.RunContinuationsAsynchronously);
        lock (_gate) _photo = next;
        try
        {
            using var picture = await next.Task.WaitAsync(PhotoTime);
            using var memory = new InMemoryRandomAccessStream();
            var quality = new BitmapPropertySet { ["ImageQuality"] = new BitmapTypedValue(0.95, PropertyType.Single) };
            var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId, memory, quality);
            encoder.SetSoftwareBitmap(picture);
            await encoder.FlushAsync();
            memory.Seek(0);
            await using var target = File.Create(file);
            await memory.AsStreamForRead().CopyToAsync(target);
        }
        catch (Exception e) when (e is TimeoutException or OperationCanceledException or COMException or UnauthorizedAccessException)
        {
            throw new IOException(e is TimeoutException or OperationCanceledException ? "The camera gave no picture. Try it again." : $"The photo was not saved. {e.Message}");
        }
    }

    public async Task StartVideoAsync(string file, bool withSound)
    {
        const int rate = 48000;
        var hasSound = withSound && PcRecorder.HasMicrophone;
        try
        {
            var writer = await Task.Run(() => VideoWriter.ToFile(file, new(_size.Width, _size.Height, MostFps, Math.Max(_kbps, _size.Width * _size.Height * 6 / 1000)), hasSound ? (rate, 1) : default));
            lock (_gate) (_file, _fileStart, _soundTime) = (writer, -1, 0);
        }
        catch (COMException e)
        {
            throw new IOException($"The video cannot be recorded. {e.Message}");
        }
        if (!hasSound) return;
        try
        {
            var samples = Array.Empty<short>();
            _microphone = await new PcRecorder().RecordAsync(StreamKind.Microphone, rate, 1, sound =>
            {
                if (samples.Length < sound.Length) samples = new short[sound.Length];
                for (var i = 0; i < sound.Length; i++) samples[i] = (short)(Math.Clamp(sound[i], -1, 1) * short.MaxValue);
                lock (_gate)
                {
                    if (_file is null) return false;
                    // Both start with the first picture.
                    if (_fileStart < 0) return true;
                    try
                    {
                        _file.WriteSound(samples.AsSpan(0, sound.Length), _soundTime * TimeSpan.TicksPerSecond / rate);
                    }
                    catch (COMException)
                    {
                        return false;
                    }
                    _soundTime += sound.Length;
                }
                return true;
            }, () => { });
        }
        catch (IOException)
        {
            // Then the video has no sound. That is better than no video.
        }
    }

    public async Task StopVideoAsync()
    {
        VideoWriter? file;
        lock (_gate) (file, _file) = (_file, null);
        _microphone?.Dispose();
        _microphone = null;
        if (file is null) return;
        try
        {
            await Task.Run(() =>
            {
                using (file) file.Finish();
            });
        }
        catch (COMException e)
        {
            throw new IOException($"The video was not saved. {e.Message}");
        }
    }

    public async ValueTask DisposeAsync()
    {
        VideoWriter? live, file;
        lock (_gate)
        {
            _closed = true;
            ((live, _live), (file, _file)) = ((_live, null), (_file, null));
            _photo?.TrySetCanceled();
        }
        _microphone?.Dispose();
        if (_reader is { } reader)
        {
            reader.FrameArrived -= OnFrame;
            await reader.StopAsync();
            reader.Dispose();
        }
        await Task.Run(() =>
        {
            live?.Dispose();
            file?.Dispose();
        });
        _capture.Dispose();
    }
}
