namespace EcoLink.Core;

/// <summary>What a PC can record: what it plays, and its microphone.</summary>
public interface ISoundSource
{
    /// <summary>More than its sound card gives would only cost data.</summary>
    int BestRate(StreamKind kind);
    int Channels(StreamKind kind);

    /// <summary>Starts recording. Disposing the result ends it, also from the thread of <paramref name="received"/>.</summary>
    /// <param name="received">Gets samples between -1 and 1. Returns false when nobody needs them any more.</param>
    /// <param name="ended">Always comes once, on any thread, also after disposing.</param>
    /// <exception cref="IOException">The text is for the user.</exception>
    Task<IDisposable> RecordAsync(StreamKind kind, int rate, int channels, SoundReceived received, Action ended);
}

public delegate bool SoundReceived(ReadOnlySpan<float> samples);

/// <summary>
/// Sends the sound of this PC to other devices, to several at the same time if wanted, in the best quality that the way
/// to each of them allows. Changes the format by itself when a device moves between the network and Bluetooth.
/// Used on the UI thread.
/// </summary>
public sealed class SoundShare
{
    private const float Audible = 0.0001f;
    private static readonly TimeSpan RetryTime = TimeSpan.FromMilliseconds(700);
    private const int MaxTries = 8;
    /// <summary>The news about the connection can come a little after the end of the stream.</summary>
    private static readonly TimeSpan LostTime = TimeSpan.FromMilliseconds(300);

    private sealed class Running(StreamOptions? wanted)
    {
        public StreamOptions? Wanted => wanted;
        public SoundFormat? Format;
        public IDisposable? Recording;
        public int Losses;
        /// <summary>Stopped, or replaced by a newer one.</summary>
        public volatile bool IsOver;

        public void End()
        {
            IsOver = true;
            Recording?.Dispose();
        }
    }

    private readonly DeviceHub _hub;
    private readonly ISoundSource _source;
    private readonly Dictionary<(Device Device, StreamKind Kind), Running> _running = [];
    private long _lastSound = Environment.TickCount64;

    public SoundShare(DeviceHub hub, ISoundSource source)
    {
        (_hub, _source) = (hub, source);
        hub.DeviceDisconnected += device =>
        {
            Stop(device, StreamKind.SystemAudio);
            Stop(device, StreamKind.Microphone);
        };
    }

    public event Action? Changed;

    public bool IsRunning(Device device, StreamKind kind) => _running.ContainsKey((device, kind));
    public IEnumerable<Device> Listeners(StreamKind kind) => _running.Keys.Where(k => k.Kind == kind).Select(k => k.Device).ToList();
    /// <summary>Null until the device receives it.</summary>
    public SoundFormat? FormatOf(Device device, StreamKind kind) => _running.GetValueOrDefault((device, kind))?.Format;

    /// <summary>How long this PC has played nothing that is sent to a device.</summary>
    public TimeSpan SilentFor => TimeSpan.FromMilliseconds(Environment.TickCount64 - Interlocked.Read(ref _lastSound));

    /// <param name="wanted">What the device asked for. Null: the sound starts here, and the device plays it.</param>
    public async void Start(Device device, StreamKind kind, StreamOptions? wanted)
    {
        var key = (device, kind);
        if (_running.Remove(key, out var old)) old.End();
        // Two devices that play each other's sound would howl.
        if (kind == StreamKind.SystemAudio && _hub.Receives(device, kind)) _hub.ControlStream(device, kind, new StreamAction.Stop(""));
        var running = _running[key] = new Running(wanted);
        Interlocked.Exchange(ref _lastSound, Environment.TickCount64);
        Changed?.Invoke();
        try
        {
            for (var tries = 1; !running.IsOver; tries++)
            {
                try
                {
                    await OpenAsync(device, kind, running);
                    break;
                }
                // The way to the device changes just now.
                catch (CoreException) when (tries < MaxTries && device.IsConnected)
                {
                    await Task.Delay(RetryTime);
                }
            }
        }
        catch (Exception e) when (e is CoreException or IOException)
        {
            if (running.IsOver) return;
            Remove(key, running);
            _hub.ControlStream(device, kind, new StreamAction.Stop(e is IOException ? e.Message : ""));
        }
        Changed?.Invoke();
    }

    private async Task OpenAsync(Device device, StreamKind kind, Running running)
    {
        running.Losses = device.Losses;
        var format = SoundFormat.For(device, running.Wanted, _source.Channels(kind), _source.BestRate(kind));
        var sender = await _hub.OpenStreamAsync(device, kind, format.ToInfo());
        var encoder = new SoundEncoder(format);
        var outcome = SendOutcome.Sent;
        bool Send(MediaFrame frame)
        {
            outcome = sender.Send(frame);
            return outcome is not (SendOutcome.Closed or SendOutcome.WayChanged);
        }
        try
        {
            var recording = await _source.RecordAsync(kind, format.Rate, format.Channels, samples =>
            {
                if (running.IsOver) return false;
                if (kind == StreamKind.SystemAudio && samples.ContainsAnyExceptInRange(-Audible, Audible)) Interlocked.Exchange(ref _lastSound, Environment.TickCount64);
                return _hub.IsSilenced(device, kind) || encoder.Add(samples, Send);
            }, () =>
            {
                sender.Stop();
                sender.Dispose();
                encoder.Dispose();
                _hub.Dispatch(() => OnEnded(device, kind, running, outcome));
            });
            running.Recording = recording;
            running.Format = format;
            // Stopped while it started.
            if (running.IsOver) recording.Dispose();
        }
        catch (IOException)
        {
            sender.Stop();
            sender.Dispose();
            encoder.Dispose();
            throw;
        }
    }

    private async void OnEnded(Device device, StreamKind kind, Running running, SendOutcome outcome)
    {
        var startsAgain = outcome == SendOutcome.WayChanged;
        if (outcome == SendOutcome.Closed)
        {
            // Stopped there, or the connection broke off. Then the music goes on when the device is back at once.
            await Task.Delay(LostTime);
            while (device.IsLost && !running.IsOver) await Task.Delay(LostTime);
            startsAgain = device.Losses != running.Losses;
        }
        if (running.IsOver) return;
        Remove((device, kind), running);
        if (startsAgain && device.IsConnected) Start(device, kind, running.Wanted);
        else Changed?.Invoke();
    }

    private void Remove((Device, StreamKind) key, Running running)
    {
        running.IsOver = true;
        if (_running.GetValueOrDefault(key) == running) _running.Remove(key);
    }

    public void Stop(Device device, StreamKind kind)
    {
        if (!_running.Remove((device, kind), out var running)) return;
        running.End();
        Changed?.Invoke();
    }

    public void StopAll()
    {
        foreach (var running in _running.Values) running.End();
        _running.Clear();
        Changed?.Invoke();
    }
}
