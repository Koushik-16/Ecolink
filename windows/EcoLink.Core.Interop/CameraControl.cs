namespace EcoLink.Core;

/// <summary>The camera of a device as it is controlled from here. Used on the UI thread.</summary>
public sealed class CameraControl
{
    /// <summary>For devices with an older EcoLink, which do not say what their cameras can do.</summary>
    private const float UsualZoom = 8;
    private readonly DeviceHub _hub;
    private DateTime _recordingSince;
    private DateTime _changed;
    private bool _isWaiting;
    /// <summary>A slider that is dragged sends a change only this often.</summary>
    private static readonly TimeSpan Pause = TimeSpan.FromMilliseconds(80);
    /// <summary>Until then, an answer of the device can still be about an older change.</summary>
    private static readonly TimeSpan AnswerTime = TimeSpan.FromSeconds(1);

    public CameraControl(DeviceHub hub, Device device)
    {
        (_hub, Device) = (hub, device);
        hub.StreamControlled += OnControlled;
    }

    public Device Device { get; }
    public CameraOptions Options { get; private set; } = new(false, 1, false, "", 0, null, "off", "auto");
    /// <summary>Null until the camera runs, and always for an older EcoLink.</summary>
    public CameraState? State { get; private set; }
    public event Action? Changed;

    public bool CanCapture => State is not null && Device.Features.Contains("camera_control");
    public CameraLens? Lens => State?.Cameras.FirstOrDefault(c => c.Id == State.CameraId);
    public float MinZoom => Lens is { MinZoom: > 0 } lens ? lens.MinZoom : 1;
    public float MaxZoom => State is null ? UsualZoom : Lens is { } lens && lens.MaxZoom > MinZoom ? lens.MaxZoom : MinZoom;
    public bool HasLight => State is null || Lens is { Torch: true };
    public bool HasExposure => State is { ExposureStep: > 0 } state && state.MaxExposure > state.MinExposure;
    public bool IsRecording => State?.RecordingMs is not null;
    public TimeSpan RecordingTime => IsRecording ? DateTime.UtcNow - _recordingSince : TimeSpan.Zero;

    /// <summary>The other side of the device, or simply the next camera of a PC.</summary>
    public void Switch()
    {
        if (State is not { Cameras.Length: > 0 } state)
        {
            Set(Options with { Front = !Options.Front, Torch = false });
            return;
        }
        var now = Lens?.Facing;
        var next = state.Cameras.FirstOrDefault(c => c.Facing != now)
            ?? state.Cameras.SkipWhile(c => c.Id != state.CameraId).Skip(1).FirstOrDefault() ?? state.Cameras[0];
        Use(next);
    }

    /// <summary>Every lens has its own zoom, light and focus.</summary>
    public void Use(CameraLens lens) =>
        Set(Options with { CameraId = lens.Id, Front = lens.Facing == "front", Zoom = 1, Torch = false, Focus = null, Exposure = 0 });

    public void Set(CameraOptions options)
    {
        if (options == Options) return;
        Options = options;
        _changed = DateTime.UtcNow;
        if (!_isWaiting) Send();
        Changed?.Invoke();
    }

    private async void Send()
    {
        _isWaiting = true;
        CameraOptions sent;
        do
        {
            sent = Options;
            _hub.ControlStream(Device, StreamKind.Camera, new StreamAction.Camera(sent));
            await Task.Delay(Pause);
        }
        while (sent != Options);
        _isWaiting = false;
    }

    /// <summary>Focuses there and measures the light there. Null: as the camera likes.</summary>
    public void Focus(CameraPoint? point) => Set(Options with { Focus = point });

    /// <summary>The picture arrives like any other file, in the full quality of the camera.</summary>
    public void TakePhoto() => Capture("photo", false);

    public void RecordVideo(bool record, bool withSound = true) => Capture(record ? "start_video" : "stop_video", withSound);

    private void Capture(string action, bool sound) =>
        _hub.ControlStream(Device, StreamKind.Camera, new StreamAction.Capture(new CameraCapture(action, sound)));

    /// <summary>The camera was closed there.</summary>
    public void Ended()
    {
        State = null;
        Options = Options with { Torch = false };
        Changed?.Invoke();
    }

    private void OnControlled(Device device, StreamKind kind, StreamAction action)
    {
        if (device != Device || kind != StreamKind.Camera || action is not StreamAction.CameraState(var state)) return;
        State = state;
        if (state.RecordingMs is { } ms) _recordingSince = DateTime.UtcNow - TimeSpan.FromMilliseconds(Math.Min(ms, 86_400_000));
        // What the camera really uses: a lens may be missing, or the zoom smaller than wanted.
        if (state.Options is { } options && DateTime.UtcNow - _changed > AnswerTime) Options = options;
        Changed?.Invoke();
    }

    public void Close() => _hub.StreamControlled -= OnControlled;
}
