using System.Collections.ObjectModel;
using System.Text.Json;
using CommunityToolkit.Mvvm.ComponentModel;

namespace EcoLink.Core;

/// <summary>A file on its way from or to a device, or a finished one.</summary>
public sealed partial class TransferItem : ObservableObject
{
    private readonly SpeedMeter _meter = new();

    internal TransferItem(string id, string deviceId, string deviceName, string name, bool outgoing, ulong size)
    {
        Id = id;
        DeviceId = deviceId;
        DeviceName = deviceName;
        Name = name;
        Outgoing = outgoing;
        Size = size;
    }

    /// <summary>Changes when an unfinished file is sent again after a restart.</summary>
    public string Id { get; internal set; }
    public string DeviceId { get; }
    public string DeviceName { get; }
    public string Name { get; }
    public bool Outgoing { get; }
    public ulong Size { get; }

    /// <summary>On this PC: the file being sent, or where a received file was saved.</summary>
    public string? Path { get; internal set; }

    /// <summary>With the folders, separated by '/', when it is part of a sent folder.</summary>
    internal string SentName { get; init; } = "";

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText), nameof(IsRunning), nameof(IsFinished), nameof(IsUnfinished),
        nameof(CanPause), nameof(CanResume), nameof(CanRetry), nameof(CanOpen))]
    public partial TransferState State { get; internal set; } = TransferState.Waiting;

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText), nameof(Percent))]
    public partial ulong Transferred { get; internal set; }

    /// <summary>The device is connected, but only over Bluetooth.</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText))]
    public partial bool NeedsWiFi { get; internal set; }

    public string? Error { get; internal set; }

    public double Percent => Size == 0 ? 0 : 100.0 * Transferred / Size;
    public bool IsRunning => State == TransferState.Running;
    public bool IsFinished => State is TransferState.Done or TransferState.Failed or TransferState.Cancelled;
    public bool IsUnfinished => !IsFinished;
    public bool CanPause => Outgoing && State is TransferState.Running or TransferState.Waiting;
    public bool CanResume => Outgoing && State == TransferState.Paused;
    public bool CanRetry => Outgoing && State is TransferState.Failed or TransferState.Cancelled;
    public bool CanOpen => State == TransferState.Done && Path is not null;

    public string Direction => Outgoing ? $"To {DeviceName}" : $"From {DeviceName}";

    public string StatusText => State switch
    {
        TransferState.Waiting => NeedsWiFi ? "Waiting for Wi-Fi: too large for Bluetooth" : $"Waiting for {DeviceName}",
        TransferState.Running => $"{Format.Size(Transferred)} of {Format.Size(Size)}{(SpeedText.Length > 0 ? $" · {SpeedText}" : "")}",
        TransferState.Paused => $"Paused at {Percent:0} %",
        TransferState.Done => Format.Size(Size),
        TransferState.Cancelled => "Cancelled",
        _ => Error is { Length: > 0 } ? $"Failed: {Error}" : "Failed",
    };

    /// <summary>Speed and time left. Changes once a second, because faster it could not be read.</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText))]
    public partial string SpeedText { get; private set; } = "";

    internal double BytesPerSecond { get; private set; }
    internal bool IsSteady { get; private set; }
    internal ulong Left => Size > Transferred ? Size - Transferred : 0;

    internal void AddSample(long nowMs)
    {
        if (IsRunning) _meter.Add(nowMs, Transferred);
        else Measure(nowMs);
    }

    internal void Measure(long nowMs)
    {
        if (!IsRunning) _meter.Clear();
        (BytesPerSecond, IsSteady) = (_meter.At(nowMs), _meter.IsSteady(nowMs));
        SpeedText = TransferList.TextOf(BytesPerSecond, IsSteady, Left);
    }
}

/// <summary>All file transfers, newest first. Unfinished sending continues after a restart.</summary>
public sealed class TransferList
{
    private const string Setting = "transfers";
    private const int MaxFinished = 100;
    /// <summary>The core sends larger files only over a network.</summary>
    internal const ulong MaxOverBluetooth = 20 * 1024 * 1024;

    private readonly DeviceHub _hub;

    internal TransferList(DeviceHub hub)
    {
        _hub = hub;
        foreach (var saved in Load())
        {
            Items.Add(new TransferItem(saved.Id, saved.DeviceId, saved.DeviceName, saved.Name, saved.Outgoing, saved.Size)
            {
                SentName = saved.SentName,
                Path = saved.Path,
                State = saved.State,
                Error = saved.Error,
                Transferred = saved.State == TransferState.Done ? saved.Size : 0,
            });
        }
        hub.TransferChanged += OnChanged;
        _clock = new Timer(_ => hub.Dispatch(Measure));
        hub.Removed += device =>
        {
            foreach (var item in Items.Where(i => i.DeviceId == device.Id && i.IsUnfinished).ToList()) Cancel(item);
        };
    }

    public ObservableCollection<TransferItem> Items { get; } = [];

    // ---- Speed -------------------------------------------------------------

    /// <summary>Runs only while files are on their way.</summary>
    private readonly Timer _clock;
    private bool _isMeasuring;

    /// <summary>All running files together, for example "2 files · 24.1 MB/s · 1:20 left". Empty if there are none.</summary>
    public string Summary { get; private set; } = "";
    /// <summary><see cref="Summary"/> is new. Comes once a second while files are on their way.</summary>
    public event Action? Measured;

    internal static string TextOf(double bytesPerSecond, bool isSteady, double bytesLeft)
    {
        var speed = Format.Speed(bytesPerSecond);
        return speed.Length > 0 && isSteady && bytesLeft > 0 ? $"{speed} · {Format.TimeLeft(bytesLeft / bytesPerSecond)}" : speed;
    }

    private void Measure()
    {
        var now = Environment.TickCount64;
        var running = Items.Where(i => i.IsRunning).ToList();
        foreach (var item in Items.Where(i => i.IsRunning || i.SpeedText.Length > 0).ToList()) item.Measure(now);
        Summary = TextOf(running);
        foreach (var device in _hub.Devices)
        {
            var (sent, received) = (running.Where(i => i.DeviceId == device.Id && i.Outgoing).ToList(), running.Where(i => i.DeviceId == device.Id && !i.Outgoing).ToList());
            device.TransferText = string.Join('\n', new[]
            {
                sent.Count > 0 ? $"Sending {TextOf(sent)}" : "", received.Count > 0 ? $"Receiving {TextOf(received)}" : "",
            }.Where(t => t.Length > 0));
        }
        Run(running.Count > 0);
        Measured?.Invoke();
    }

    private static string TextOf(List<TransferItem> running)
    {
        if (running.Count == 0) return "";
        var speed = TextOf(running.Sum(i => i.BytesPerSecond), running.All(i => i.IsSteady), running.Sum(i => (double)i.Left));
        return $"{(running.Count == 1 ? "1 file" : $"{running.Count} files")}{(speed.Length > 0 ? $" · {speed}" : "")}";
    }

    private void Run(bool measures)
    {
        if (_isMeasuring == measures) return;
        _isMeasuring = measures;
        _clock.Change(measures ? 1000 : Timeout.Infinite, measures ? 1000 : Timeout.Infinite);
    }
    public bool IsBusy => Items.Any(i => i.IsRunning);
    /// <summary>A file was received completely.</summary>
    public event Action<TransferItem>? Received;
    public event Action? Changed;

    public void PauseAll()
    {
        foreach (var item in Items.Where(i => i.CanPause).ToList()) Pause(item);
    }

    public void ResumeAll()
    {
        foreach (var item in Items.Where(i => i.CanResume).ToList()) Resume(item);
    }

    /// <summary>Sends files and whole folders. Returns how many files that are; throws nothing for unreadable ones.</summary>
    public async Task<int> SendAsync(Device device, IEnumerable<string> paths)
    {
        var files = await Task.Run(() => paths.SelectMany(Expand).ToList());
        foreach (var (path, name) in files)
        {
            var item = new TransferItem("", device.Id, device.Name, Path.GetFileName(path), outgoing: true, SizeOf(path))
            {
                SentName = name,
                Path = path,
            };
            Items.Insert(0, item);
            Start(item);
        }
        Save();
        return files.Count;
    }

    public void Pause(TransferItem item) => _hub.PauseTransfer(item.Id);
    public void Resume(TransferItem item) => _hub.ResumeTransfer(item.Id);

    public void Cancel(TransferItem item)
    {
        _hub.CancelTransfer(item.Id);
        // The core only reports transfers that it still knows.
        if (item.State == TransferState.Waiting || item.Id.Length == 0) SetState(item, TransferState.Cancelled);
    }

    /// <summary>Continues where it stopped, if the other device still has the first part.</summary>
    public void Retry(TransferItem item)
    {
        item.Error = null;
        SetState(item, TransferState.Waiting);
        Start(item);
        Save();
    }

    public void ClearFinished()
    {
        foreach (var item in Items.Where(i => i.IsFinished).ToList()) Items.Remove(item);
        Save();
    }

    /// <summary>The core forgets transfers when it stops, so unfinished ones start again here.</summary>
    internal void Resume()
    {
        foreach (var item in Items.Where(i => i.IsUnfinished).ToList())
        {
            if (!item.Outgoing) SetState(item, TransferState.Waiting);
            else if (item.State != TransferState.Paused) Start(item);
            else
            {
                Start(item);
                Pause(item);
            }
        }
    }

    /// <summary>The way to the device has changed.</summary>
    internal void Check(Device device)
    {
        foreach (var item in Items.Where(i => i.IsUnfinished && i.DeviceId == device.Id)) Check(item, device);
    }

    private static void Check(TransferItem item, Device? device) =>
        item.NeedsWiFi = item.Size > MaxOverBluetooth && device is { IsConnected: true, IsOnBluetooth: true };

    private void Start(TransferItem item)
    {
        Check(item, _hub.Find(item.DeviceId));
        try
        {
            var modified = new DateTimeOffset(File.GetLastWriteTimeUtc(item.Path!)).ToUnixTimeMilliseconds();
            item.Id = _hub.SendFile(item.DeviceId, new FileSource(new FileHandle.Path(item.Path!), item.SentName, modified));
        }
        catch (Exception e) when (e is CoreException or IOException or UnauthorizedAccessException)
        {
            item.Error = e is CoreException.File { reason: var reason } ? reason : e.Message;
            SetState(item, TransferState.Failed);
        }
    }

    private void OnChanged(Transfer change)
    {
        var item = Items.FirstOrDefault(i => i.Id == change.Id);
        if (item is null)
        {
            // Files being sent are added before the core reports them.
            if (change.Outgoing || _hub.Find(change.DeviceId) is not { } device) return;
            // The same file sent again replaces the attempt that broke off.
            var old = Items.FirstOrDefault(i =>
                !i.Outgoing && i.IsUnfinished && i.DeviceId == change.DeviceId && i.Name == change.Name && i.Size == change.Size);
            if (old is not null) Items.Remove(old);
            item = new TransferItem(change.Id, change.DeviceId, device.Name, change.Name, outgoing: false, change.Size);
            Items.Insert(0, item);
            Check(item, device);
        }
        item.Transferred = change.Transferred;
        item.Error = change.Error;
        if (!item.Outgoing) item.Path = change.Path;
        var finished = item.State != change.State && change.State == TransferState.Done;
        SetState(item, change.State);
        item.AddSample(Environment.TickCount64);
        if (!finished) return;
        if (_hub.Find(item.DeviceId) is { } other) _hub.Log(item.Outgoing ? "sent" : "received", other, Format.Size(item.Size));
        if (item.Outgoing) return;
        if (item.Path is { } path) ReceivedFile.Mark(path);
        Received?.Invoke(item);
    }

    private void SetState(TransferItem item, TransferState state)
    {
        if (item.State == state) return;
        item.State = state;
        Save();
        // Also hides the speed as soon as nothing runs.
        Measure();
        Changed?.Invoke();
    }

    private static IEnumerable<(string Path, string Name)> Expand(string path)
    {
        if (!Directory.Exists(path)) return [(path, Path.GetFileName(path))];
        var parent = Path.GetDirectoryName(Path.TrimEndingDirectorySeparator(path)) ?? path;
        var options = new EnumerationOptions { RecurseSubdirectories = true, IgnoreInaccessible = true };
        return Directory.EnumerateFiles(path, "*", options)
            .Select(file => (file, Path.GetRelativePath(parent, file).Replace('\\', '/')));
    }

    private static ulong SizeOf(string path)
    {
        try
        {
            return (ulong)new FileInfo(path).Length;
        }
        catch (IOException)
        {
            return 0; // starting it reports the error
        }
    }

    private sealed record Saved(
        string Id, string DeviceId, string DeviceName, string Name, string SentName, bool Outgoing, ulong Size,
        TransferState State, string? Path, string? Error);

    private void Save()
    {
        foreach (var old in Items.Where(i => i.IsFinished).Skip(MaxFinished).ToList()) Items.Remove(old);
        var saved = Items.Select(i => new Saved(
            i.Id, i.DeviceId, i.DeviceName, i.Name, i.SentName, i.Outgoing, i.Size, i.State, i.Path, i.Error));
        _hub.SetSetting(Setting, JsonSerializer.Serialize(saved));
    }

    private IEnumerable<Saved> Load()
    {
        try
        {
            return JsonSerializer.Deserialize<Saved[]>(_hub.GetSetting(Setting) ?? "[]") ?? [];
        }
        catch (JsonException)
        {
            return []; // written by another version
        }
    }
}
