using System.Globalization;

namespace EcoLink.Core;

/// <summary>The cameras of a PC.</summary>
public interface ICameraSource
{
    /// <summary>Without turning one on. Empty if there is none.</summary>
    Task<CameraLens[]> FindAsync();

    /// <summary>Turns a camera on.</summary>
    /// <param name="received">H.264 with the codec configuration in front of each key frame. Comes on any thread.</param>
    /// <param name="failed">For example because the camera was unplugged. Comes on any thread, at most once.</param>
    /// <exception cref="IOException">The text is for the user.</exception>
    Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed);
}

/// <summary>A camera that is on. Everything here throws an <see cref="IOException"/> with a text for the user.</summary>
public interface ICamera : IAsyncDisposable
{
    StreamInfo Info { get; }
    /// <summary>What it can do, without the parts that <see cref="CameraShare"/> knows.</summary>
    CameraState Abilities { get; }
    void WantKeyFrame();
    /// <param name="share">1 for the usual data rate, less while the network cannot carry it. Comes on any thread.</param>
    void SetRate(float share);
    /// <summary>Returns what is really used now.</summary>
    Task<CameraOptions> ApplyAsync(CameraOptions options);
    /// <summary>In the best quality of the camera.</summary>
    Task TakePhotoAsync(string file, CameraOptions options);
    Task StartVideoAsync(string file, bool withSound);
    /// <summary>The file is complete afterwards.</summary>
    Task StopVideoAsync();
}

/// <summary>
/// Lets other devices use the camera of this PC: look through it, control it, and take photos and videos. Several
/// devices see the same picture. The user of this PC is asked before, and can end it. Used on the UI thread.
/// </summary>
public sealed class CameraShare
{
    private const long MaxVideoMs = 3_600_000;
    private readonly DeviceHub _hub;
    private readonly ICameraSource _source;
    /// <summary>One change after the other: a camera cannot do two things at once.</summary>
    private readonly SemaphoreSlim _order = new(1);
    private readonly Lock _gate = new();
    private readonly Dictionary<Device, MediaSender> _viewers = [];
    private RateControl _rate = NewRate();
    private static readonly CameraOptions Usual = new(false, 1, false, "", 0, null, "off", "auto");
    private CameraLens[] _lenses = [];
    private CameraLens? _lens;
    private ICamera? _camera;
    /// <summary>Counts the cameras, so that a late message of an old one does not end the new one.</summary>
    private int _opened;
    private CameraOptions _options = Usual;
    private StreamOptions? _wanted;
    private (string File, Device For, long Since)? _video;

    public CameraShare(DeviceHub hub, ICameraSource source)
    {
        (_hub, _source) = (hub, source);
        hub.DeviceDisconnected += Stop;
    }

    public event Action? Changed;
    /// <summary>Who sees the camera of this PC now.</summary>
    public IReadOnlyList<Device> Viewers
    {
        get { lock (_gate) return [.. _viewers.Keys]; }
    }
    public bool IsRecording => _video is not null;

    /// <summary>What was taken stays on this PC too, so that its user can see it.</summary>
    public string Folder => Path.Combine(_hub.DownloadFolder, "Camera");

    /// <summary>Everything a device can want from the camera. Asking the user is done before.</summary>
    public void Handle(Device device, StreamAction action)
    {
        switch (action)
        {
            case StreamAction.Request(var wanted):
                Run(device, () => ShowAsync(device, wanted));
                break;
            case StreamAction.Stop:
                Stop(device);
                break;
            case StreamAction.KeyFrame:
                if (Sees(device)) _camera?.WantKeyFrame();
                break;
            case StreamAction.Camera(var options):
                Run(device, () => Sees(device) ? ChangeAsync(options) : Task.CompletedTask);
                break;
            case StreamAction.Capture(var capture):
                Run(device, () => Sees(device) ? CaptureAsync(device, capture) : Task.CompletedTask);
                break;
        }
    }

    private bool Sees(Device device)
    {
        lock (_gate) return _viewers.ContainsKey(device);
    }

    private async void Run(Device device, Func<Task> work)
    {
        await _order.WaitAsync();
        try
        {
            await work();
        }
        catch (IOException e)
        {
            if (Sees(device) && _camera is not null) Tell(e.Message);
            else
            {
                _hub.ControlStream(device, StreamKind.Camera, new StreamAction.Stop(e.Message));
                // Another lens did not open: the others wait for a picture too.
                if (_camera is null) End(e.Message);
            }
        }
        catch (CoreException)
        {
            // The device has left meanwhile.
            Remove(device);
        }
        finally
        {
            _order.Release();
        }
        await CloseUnusedAsync();
        Changed?.Invoke();
    }

    private async Task ShowAsync(Device device, StreamOptions wanted)
    {
        _wanted = wanted;
        if (_camera is null) await OpenAsync(wanted.Camera ?? Usual);
        else if (wanted.Camera is { } options) await ChangeAsync(options);
        await AddAsync(device);
        Tell();
    }

    private async Task AddAsync(Device device)
    {
        Remove(device);
        var sender = await _hub.OpenStreamAsync(device, StreamKind.Camera, _camera!.Info);
        lock (_gate) _viewers[device] = sender;
        _camera.WantKeyFrame();
    }

    private void Remove(Device device)
    {
        MediaSender? sender;
        lock (_gate)
        {
            if (!_viewers.Remove(device, out sender)) return;
        }
        sender.Stop();
        sender.Dispose();
    }

    private static RateControl NewRate() => new(() => Environment.TickCount64);

    private async Task OpenAsync(CameraOptions options)
    {
        lock (_gate) _rate = NewRate();
        _lenses = await _source.FindAsync();
        var lens = _lenses.FirstOrDefault(l => l.Id == options.CameraId)
            ?? _lenses.FirstOrDefault(l => l.Facing == (options.Front ? "front" : "back")) ?? _lenses.FirstOrDefault()
            ?? throw new IOException("This PC has no camera.");
        var number = ++_opened;
        _camera = await _source.OpenAsync(lens, _wanted!, OnFrame, problem => _hub.Dispatch(() => OnFailed(number, problem)));
        _lens = lens;
        _options = await _camera.ApplyAsync(options with { CameraId = lens.Id });
    }

    private void OnFrame(MediaFrame frame)
    {
        var wantsKey = false;
        List<Device>? gone = null;
        float? share = null;
        lock (_gate)
        {
            foreach (var (device, sender) in _viewers)
            {
                var outcome = sender.Send(frame);
                if (outcome == SendOutcome.Dropped) wantsKey = true;
                else if (outcome is SendOutcome.Closed or SendOutcome.WayChanged) (gone ??= []).Add(device);
            }
            if (_viewers.Count > 0 && _rate.Add(wantsKey)) share = _rate.Share;
        }
        if (share is { } rate) _camera?.SetRate(rate);
        if (wantsKey) _camera?.WantKeyFrame();
        // The picture does not fit through Bluetooth: it ends there, as every live picture.
        if (gone is not null) _hub.Dispatch(() => gone.ForEach(Stop));
    }

    /// <summary>Another lens gives another picture, so every viewer gets a new stream.</summary>
    private async Task ChangeAsync(CameraOptions options)
    {
        var lens = _lenses.FirstOrDefault(l => l.Id == options.CameraId) ?? (options.CameraId.Length > 0 || options.Front == _options.Front ? _lens
            // A device with an older EcoLink only knows "the other side".
            : _lenses.SkipWhile(l => l.Id != _lens!.Id).Skip(1).FirstOrDefault() ?? _lenses[0]);
        if (lens!.Id == _lens!.Id)
        {
            _options = await _camera!.ApplyAsync(options with { CameraId = lens.Id });
            Tell();
            return;
        }
        await FinishVideoAsync();
        await _camera!.DisposeAsync();
        _camera = null;
        await OpenAsync(options with { CameraId = lens.Id });
        foreach (var viewer in Viewers) await AddAsync(viewer);
        Tell();
    }

    private async Task CaptureAsync(Device device, CameraCapture capture)
    {
        Directory.CreateDirectory(Folder);
        switch (capture.Action)
        {
            case "photo":
                var photo = NewFile("Photo", "jpg");
                await _camera!.TakePhotoAsync(photo, _options);
                await _hub.Transfers.SendAsync(device, [photo]);
                Tell();
                break;
            case "start_video" when _video is null:
                var video = NewFile("Video", "mp4");
                await _camera!.StartVideoAsync(video, capture.Sound);
                _video = (video, device, Environment.TickCount64);
                Tell();
                break;
            case "stop_video":
                await FinishVideoAsync();
                Tell();
                break;
        }
    }

    private string NewFile(string kind, string type)
    {
        var name = $"{kind} {DateTime.Now.ToString("yyyy-MM-dd HH-mm-ss", CultureInfo.InvariantCulture)}";
        return Enumerable.Range(1, 1000).Select(i => Path.Combine(Folder, $"{name}{(i > 1 ? $" ({i})" : "")}.{type}")).First(f => !File.Exists(f));
    }

    private async Task FinishVideoAsync()
    {
        if (_video is not { } video) return;
        _video = null;
        await _camera!.StopVideoAsync();
        await _hub.Transfers.SendAsync(video.For, [video.File]);
    }

    private void Tell(string problem = "")
    {
        if (_camera is null) return;
        var state = _camera.Abilities with
        {
            Cameras = _lenses, CameraId = _lens!.Id, Options = _options, Problem = problem,
            RecordingMs = _video is { } video ? (ulong)(Environment.TickCount64 - video.Since) : null,
        };
        foreach (var viewer in Viewers) _hub.ControlStream(viewer, StreamKind.Camera, new StreamAction.CameraState(state));
    }

    /// <summary>Waits until the camera is completely on: a failure during the start would reach nobody.</summary>
    private async void OnFailed(int number, string problem)
    {
        await _order.WaitAsync();
        try
        {
            if (number == _opened) End(problem);
        }
        finally
        {
            _order.Release();
        }
        await CloseUnusedAsync();
        Changed?.Invoke();
    }

    private void End(string problem)
    {
        foreach (var viewer in Viewers)
        {
            _hub.ControlStream(viewer, StreamKind.Camera, new StreamAction.Stop(problem));
            Remove(viewer);
        }
    }

    /// <summary>Call it every few seconds: a video that nobody ends must not fill the disk.</summary>
    public void Refresh()
    {
        if (_video is { } video && Environment.TickCount64 - video.Since > MaxVideoMs) Run(video.For, async () =>
        {
            await FinishVideoAsync();
            Tell();
        });
    }

    public void Stop(Device device)
    {
        if (!Sees(device)) return;
        Remove(device);
        // Turns the camera off when nobody is left.
        Run(device, () => Task.CompletedTask);
    }

    /// <summary>The user of this PC does not want it any more.</summary>
    public void StopAll()
    {
        foreach (var viewer in Viewers)
        {
            _hub.ControlStream(viewer, StreamKind.Camera, new StreamAction.Stop(""));
            Stop(viewer);
        }
    }

    private async Task CloseUnusedAsync()
    {
        await _order.WaitAsync();
        try
        {
            if (_camera is not { } camera || Viewers.Count > 0) return;
            try
            {
                // What was recorded until now is still sent.
                await FinishVideoAsync();
            }
            catch (IOException)
            {
                // The camera is gone, and nobody is left who could be told.
            }
            (_camera, _lens, _options) = (null, null, Usual);
            await camera.DisposeAsync();
        }
        finally
        {
            _order.Release();
        }
    }
}
