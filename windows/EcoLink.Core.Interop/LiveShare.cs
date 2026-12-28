namespace EcoLink.Core;

/// <summary>
/// What other devices hear and see of this PC: its sound, its microphone and its camera. For the last two, the user of
/// this PC is asked each time. Used on the UI thread.
/// </summary>
public sealed class LiveShare
{
    private readonly DeviceHub _hub;

    public LiveShare(DeviceHub hub, ISoundSource sound, ICameraSource camera)
    {
        _hub = hub;
        Sound = new SoundShare(hub, sound);
        Camera = new CameraShare(hub, camera);
        Sound.Changed += () => Changed?.Invoke();
        Camera.Changed += () => Changed?.Invoke();
        hub.StreamControlled += OnControlled;
        hub.DeviceDisconnected += device => CloseQuestions(device);
        hub.UsesChanged += _ => StopUnused();
    }

    public SoundShare Sound { get; }
    public CameraShare Camera { get; }

    public event Action? Changed;
    /// <summary>A device does not want to play the sound of this PC any more.</summary>
    public event Action<Device>? SoundStopped;

    /// <summary>Who sees or hears the room of this PC now. The user must always be able to see that. Empty if nobody does.</summary>
    public string Watchers
    {
        get
        {
            var (see, hear) = (Camera.Viewers, Sound.Listeners(StreamKind.Microphone).ToList());
            return string.Join(' ', see.Union(hear).Select(device => (see.Contains(device), hear.Contains(device)) switch
            {
                (true, true) => $"{device.Name} uses the camera and the microphone of this PC.",
                (true, _) => $"{device.Name} uses the camera of this PC.",
                _ => $"{device.Name} uses the microphone of this PC.",
            }).Append(Camera.IsRecording ? "A video is being recorded." : "").Where(t => t.Length > 0));
        }
    }

    /// <summary>Ends the camera and the microphone. The sound goes on.</summary>
    public void StopWatchers()
    {
        Camera.StopAll();
        foreach (var device in Sound.Listeners(StreamKind.Microphone))
        {
            Sound.Stop(device, StreamKind.Microphone);
            _hub.ControlStream(device, StreamKind.Microphone, new StreamAction.Stop(""));
        }
    }

    public void StopAll()
    {
        StopWatchers();
        Sound.StopAll();
    }

    private void StopUnused()
    {
        if (!_hub.Uses("camera")) Camera.StopAll();
        foreach (var kind in new[] { StreamKind.SystemAudio, StreamKind.Microphone })
        {
            if (_hub.Uses(FeatureGroups.Of(kind))) continue;
            foreach (var device in Sound.Listeners(kind)) Sound.Stop(device, kind);
        }
    }

    private void CloseQuestions(Device device)
    {
        _hub.Withdraw(device, DevicePermission.Camera);
        _hub.Withdraw(device, DevicePermission.Microphone);
    }

    private async void OnControlled(Device device, StreamKind kind, StreamAction action)
    {
        // The rest is about what a device sends to this PC, and belongs to its windows.
        var isForHere = action is StreamAction.Request or StreamAction.KeyFrame or StreamAction.Camera or StreamAction.Capture
            || action is StreamAction.Stop && (kind == StreamKind.Camera ? Camera.Viewers.Contains(device) || _hub.IsAsking(device, DevicePermission.Camera)
                : Sound.IsRunning(device, kind) || _hub.IsAsking(device, DevicePermission.Microphone));
        if (!isForHere) return;
        switch (kind)
        {
            case StreamKind.SystemAudio when action is StreamAction.Request(var wanted):
                if (_hub.Offers("system_audio")) Sound.Start(device, kind, wanted);
                else _hub.ControlStream(device, kind, new StreamAction.Stop("This PC has no sound output."));
                break;
            case StreamKind.SystemAudio when action is StreamAction.Stop:
                Sound.Stop(device, kind);
                SoundStopped?.Invoke(device);
                break;
            case StreamKind.Microphone when action is StreamAction.Request(var wanted):
                if (Sound.IsRunning(device, kind) || await IsAllowedAsync(device, kind, "microphone", DevicePermission.Microphone)) Sound.Start(device, kind, wanted);
                break;
            case StreamKind.Microphone when action is StreamAction.Stop:
                _hub.Withdraw(device, DevicePermission.Microphone);
                Sound.Stop(device, kind);
                break;
            case StreamKind.Camera when action is StreamAction.Request:
                if (Camera.Viewers.Contains(device) || await IsAllowedAsync(device, kind, "camera", DevicePermission.Camera)) Camera.Handle(device, action);
                break;
            case StreamKind.Camera:
                if (action is StreamAction.Stop) _hub.Withdraw(device, DevicePermission.Camera);
                Camera.Handle(device, action);
                break;
        }
    }

    private async Task<bool> IsAllowedAsync(Device device, StreamKind kind, string feature, DevicePermission permission)
    {
        if (!_hub.Offers(feature))
        {
            _hub.ControlStream(device, kind, new StreamAction.Stop($"This PC has no {feature}."));
            return false;
        }
        if (await _hub.AskAsync(device, permission)) return device.IsConnected;
        _hub.ControlStream(device, kind, new StreamAction.Stop("declined"));
        return false;
    }
}
