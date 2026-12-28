using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Globalization;
using System.Net.NetworkInformation;

namespace EcoLink.Core;

public enum DevicePermission
{
    Notifications, Clipboard, Ring,
    /// <summary>Music and volume of this PC.</summary>
    Media,
    /// <summary>Mouse and keyboard of this PC. Off until the user allows it.</summary>
    Control,
    /// <summary>Off until the user allows it.</summary>
    Commands,
    /// <summary>The camera of this PC. Without it, the user is asked every time.</summary>
    Camera,
    /// <summary>The microphone of this PC. Without it, the user is asked every time.</summary>
    Microphone,
}

public enum PermissionAnswer
{
    No, Once, Always,
}

/// <summary>
/// The PC's side of EcoLink: keeps the paired devices, their live state and the event log.
/// Use it from the UI thread only; <paramref name="dispatch"/> must run actions there in order.
/// </summary>
public sealed class DeviceHub : IDisposable
{
    public const ushort DefaultPort = 47800;
    /// <summary>How long a device is called. The core still delivers the call a little later.</summary>
    public static readonly TimeSpan CallTime = TimeSpan.FromSeconds(30);
    private const string NameSetting = "device_name";
    private const string FolderSetting = "download_folder";
    private const string IntroductionSetting = "connect_devices";

    private readonly StoreQueue _store;
    private readonly Options _options;
    private readonly Action<Action> _dispatch;
    /// <summary>What every PC can do; <see cref="Options.Features"/> adds what depends on its hardware.</summary>
    public static readonly string[] BasicFeatures = ["files", "browse", "clipboard", "ping"];
    private DeviceStatus _status = new(null, false, 0, 0, "", [], "", null, null, "", null, false, false, []);
    private Node? _node;
    private Listener? _listener;

    /// <param name="Port">Another free port is used when this one is taken.</param>
    /// <param name="Advertise">Sends the data over Bluetooth LE until the result is disposed.</param>
    /// <param name="DownloadFolder">Used until the user chooses another one.</param>
    /// <param name="Features">What this device can do. Others show only controls that work with it.</param>
    public sealed record Options(
        string DataDirectory,
        ushort Port = DefaultPort,
        string BindAddress = "0.0.0.0",
        bool Discovery = true,
        DeviceKind Kind = DeviceKind.Pc,
        Func<byte[], IDisposable?>? Advertise = null,
        string? DownloadFolder = null,
        Func<IEnumerable<string>>? Features = null,
        string Model = "Windows PC",
        TimeSpan? Patience = null);

    /// <summary>
    /// A phone that changes the network or wakes up is often back within a moment. Until then its page and its buttons
    /// stay, instead of disappearing and coming back.
    /// </summary>
    private static readonly TimeSpan UsualPatience = TimeSpan.FromSeconds(4);

    /// <summary>Opens the database. Can take a few seconds the first time, while the TPM makes a key.</summary>
    public DeviceHub(Options options, Action<Action> dispatch)
    {
        _options = options;
        _dispatch = dispatch;
        Directory.CreateDirectory(options.DataDirectory);
        var key = DatabaseKey.LoadOrCreate(Path.Combine(options.DataDirectory, "db.key"));
        var store = Store.Open(Path.Combine(options.DataDirectory, "ecolink.db"), key);
        _store = new StoreQueue(store);
        _store.Failed += e => SaveFailed?.Invoke(e);
        foreach (var peer in store.Peers())
        {
            Devices.Add(new Device(peer) { LastSeen = LoadLastSeen(peer.DeviceId), IsPaused = GetSetting(PausedSetting(peer.DeviceId)) == "on" });
        }
        Device.SetLabels(Devices);
        _off = FeatureGroups.All.Where(g => GetSetting(GroupSetting(g.Id)) == "off").Select(g => g.Id).ToHashSet();
        _sharesFolder = Uses("files") && Uses("browse");
        Transfers = new TransferList(this);
        Notifications = new NotificationList(this);
        Clipboard = new ClipboardSync(this);
        Messages = new MessageList(this);
        CallBook = new CallBook(this);
        Sync = new FolderSync(this, dispatch);
        Commands = new CommandBook(this);
        Connected += SendPlayer;
    }

    public TransferList Transfers { get; }
    public MessageList Messages { get; }
    public CallBook CallBook { get; }
    public FolderSync Sync { get; }
    public CommandBook Commands { get; }
    public NotificationList Notifications { get; }
    public ClipboardSync Clipboard { get; }

    /// <summary>A device sent a live stream; get its frames with <see cref="TakeStream"/>.</summary>
    public event Action<Device, StreamInfo, StreamKind, ulong>? StreamStarted;
    public event Action<ulong>? StreamEnded;
    private readonly Dictionary<ulong, (Device Device, StreamKind Kind)> _incoming = [];

    /// <summary>Whether a live stream of this kind comes from the device now.</summary>
    public bool Receives(Device device, StreamKind kind) => _incoming.ContainsValue((device, kind));

    /// <summary>A device asks for a stream from this PC, or explains why it does not send one.</summary>
    public event Action<Device, StreamKind, StreamAction>? StreamControlled;
    /// <summary>The calls of a phone changed.</summary>
    public event Action<Device>? CallsChanged;

    /// <summary>Also after a change of the way, for example from Bluetooth to Wi-Fi: what was just sent may be lost.</summary>
    internal event Action<Device>? Connected;
    /// <summary>Only if the device was offline before.</summary>
    internal event Action<Device>? Joined;
    public event Action<Device>? DeviceConnected;
    public event Action<Device>? DeviceDisconnected;
    internal event Action<Device>? Removed;
    internal event Action<Transfer>? TransferChanged;
    internal event Action<Device, FeatureMessage>? MessageReceived;
    /// <summary>Messages no part of the hub handles.</summary>
    public event Action<Device, FeatureMessage>? Received;

    public ObservableCollection<Device> Devices { get; } = [];
    public event Action<Device>? Paired;
    /// <summary>Another device calls this PC: ring.</summary>
    public event Action<Device>? Called;
    /// <summary>The shown code was closed after too many wrong attempts.</summary>
    public event Action? CodeClosed;
    /// <summary>This PC's addresses changed, so a shown code is out of date.</summary>
    public event Action? NetworkChanged;
    public event Action? LogChanged;
    /// <summary>Texts such as "today" and "Yesterday" are out of date.</summary>
    public event Action? DayChanged;

    public string DeviceId => _node?.DeviceId() ?? "";
    public ushort Port => _node?.ListenPort() ?? 0;
    public string DeviceName => GetSetting(NameSetting) is { Length: > 0 } name ? name : Environment.MachineName;

    public void Start()
    {
        if (_node is not null) return;
        IsDownloadFolderMissing = false;
        try
        {
            Directory.CreateDirectory(DownloadFolder);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // For example on a USB drive that is not connected.
            IsDownloadFolderMissing = true;
            Directory.CreateDirectory(DownloadFolder);
        }
        var info = new DeviceInfo(DeviceName, _options.Kind, _options.Model, AppVersion);
        var config = new NodeConfig(info, _options.Port, _options.BindAddress, _options.Discovery, NetworkAdapters.WakeAddresses(),
            OwnFeatures, DownloadFolder);
        _listener = new Listener(this);
        _node = Node.Start(config, _store.Read(s => s.Identity()), _store.Read(s => s.Peers()), _listener);
        foreach (var device in Devices.Where(d => d.IsPaused)) _node.SetPaused(device.Id, true);
        _node.SetIntroductions(ConnectsDevices);
        _node.SetStatus(_status);
        _node.SetFileProvider(new SharedFolder(DownloadFolder, () => _sharesFolder));
        Transfers.Resume();
        Sync.Start();
        NetworkChange.NetworkAddressChanged += OnNetworkAddressChanged;
    }

    public void Stop()
    {
        if (_node is not { } node) return;
        NetworkChange.NetworkAddressChanged -= OnNetworkAddressChanged;
        Sync.Stop();
        (_node, _listener) = (null, null);
        node.Stop();
        node.Dispose();
        foreach (var device in Devices.Where(d => d.IsConnected)) MarkOffline(device);
    }

    public void Dispose()
    {
        Stop();
        _store.Dispose();
    }

    /// <exception cref="CoreException">For example <see cref="CoreException.NoNetwork"/>.</exception>
    public PairingCode ShowCode(TimeSpan validFor) => Running.ShowCode((ulong)validFor.TotalMilliseconds);

    public void HideCode() => _node?.HideCode();

    /// <summary>Pairs with a device whose code was read here. Takes up to 15 seconds.</summary>
    public Task PairAsync(string code)
    {
        var node = Running;
        return Task.Run(() => node.Pair(code));
    }

    public void Remove(Device device) => Running.Unpair(device.Id);

    /// <summary>Disconnects a device that stays paired, or connects it again. Remembered over restarts.</summary>
    public void SetPaused(Device device, bool paused)
    {
        SetSetting(PausedSetting(device.Id), paused ? "on" : "off");
        device.IsPaused = paused;
        _node?.SetPaused(device.Id, paused);
    }

    private static string PausedSetting(string id) => $"paused.{id}";

    /// <summary>
    /// Makes a device ring, directly over the local network or Bluetooth. Ends when a sleeping
    /// device connects, or after <see cref="CallTime"/>. Returns whether the device was reached.
    /// </summary>
    public async Task<bool> WakeAsync(Device device)
    {
        if (device.IsCalling) return true;
        if (device.IsPaused) SetPaused(device, false);
        var call = Running.Wake(device.Id);
        Log("called", device);
        var reached = new TaskCompletionSource();
        void OnChanged(object? sender, PropertyChangedEventArgs e)
        {
            if (e.PropertyName == nameof(Device.IsConnected) && device.IsConnected) reached.TrySetResult();
        }
        device.PropertyChanged += OnChanged;
        device.IsCalling = true;
        try
        {
            using var signal = _options.Advertise?.Invoke(call.Advertisement);
            await Task.WhenAny(reached.Task, Task.Delay(CallTime));
            return device.IsConnected;
        }
        finally
        {
            device.IsCalling = false;
            device.PropertyChanged -= OnChanged;
        }
    }

    /// <summary>Restarts the connections, because devices learn the name when they connect.</summary>
    public void Rename(string name)
    {
        name = name.Trim();
        if (name == DeviceName) return;
        SetSetting(NameSetting, name);
        Restart();
    }

    /// <summary>Received files are saved here, and other devices can look through it.</summary>
    public string DownloadFolder => !IsDownloadFolderMissing && GetSetting(FolderSetting) is { Length: > 0 } folder
        ? folder
        : _options.DownloadFolder ?? Path.Combine(_options.DataDirectory, "Downloads");

    /// <summary>The folder the user chose is not there, so files are saved in the usual one until the next start.</summary>
    public bool IsDownloadFolderMissing { get; private set; }

    /// <summary>Whether files can be saved in a folder.</summary>
    public static bool CanSaveIn(string folder)
    {
        try
        {
            Directory.CreateDirectory(folder);
            using var _ = new FileStream(Path.Combine(folder, $".ecolink-{Guid.NewGuid():N}"), FileMode.CreateNew, FileAccess.Write, FileShare.None, 1, FileOptions.DeleteOnClose);
            return true;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    /// <summary>Restarts the connections. Unfinished downloads start over in the new folder.</summary>
    public void ChangeDownloadFolder(string folder)
    {
        if (folder == DownloadFolder && !IsDownloadFolderMissing) return;
        SetSetting(FolderSetting, folder);
        Restart();
    }

    /// <summary>
    /// Whether this PC tells its devices about each other, so that they connect directly. Devices that
    /// already know each other stay connected when it is turned off.
    /// </summary>
    public bool ConnectsDevices
    {
        get => GetSetting(IntroductionSetting) != "off";
        set
        {
            SetSetting(IntroductionSetting, value ? "on" : "off");
            _node?.SetIntroductions(value);
        }
    }

    public void Restart()
    {
        if (_node is null) return;
        Stop();
        Start();
    }

    // ---- Features ----------------------------------------------------------

    private readonly HashSet<string> _off;
    /// <summary>Read by other threads.</summary>
    private volatile bool _sharesFolder;

    private static string GroupSetting(string group) => $"feature.{group}";

    /// <summary>Whether the user wants to use a group of <see cref="FeatureGroups"/> on this PC.</summary>
    public bool Uses(string group) => !_off.Contains(group);

    public void SetUses(string group, bool uses)
    {
        if (uses ? !_off.Remove(group) : !_off.Add(group)) return;
        SetSetting(GroupSetting(group), uses ? "on" : "off");
        foreach (var device in Devices)
        {
            device.FilterFeatures(_off);
            if (!uses) Forget(device, group);
        }
        _sharesFolder = Uses("files") && Uses("browse");
        RefreshFeatures();
        UsesChanged?.Invoke(group);
        if (!uses) return;
        // What the devices missed meanwhile.
        foreach (var device in Devices.Where(d => d.IsConnected)) Connected?.Invoke(device);
    }

    public event Action<string>? UsesChanged;

    /// <summary>Nothing of a feature that was turned off stays on the screen.</summary>
    private void Forget(Device device, string group)
    {
        switch (group)
        {
            case "player":
                device.NowPlaying = null;
                break;
            case "calls":
                (device.Calls, device.PhoneBook) = (null, null);
                OnCallsChanged(device);
                break;
            case "apps":
                device.Apps = null;
                break;
            case "screen":
                ControlStream(device, StreamKind.Screen, new StreamAction.Stop(""), always: true);
                break;
            case "camera":
                ControlStream(device, StreamKind.Camera, new StreamAction.Stop(""), always: true);
                break;
            case "sound":
                ControlStream(device, StreamKind.SystemAudio, new StreamAction.Stop(""), always: true);
                break;
            case "microphone":
                ControlStream(device, StreamKind.Microphone, new StreamAction.Stop(""), always: true);
                break;
        }
    }

    private bool IsUsed(FeatureMessage message) => FeatureGroups.Of(message) is not { } group || Uses(group);

    /// <summary>Returns false if the device is not connected or the feature is turned off.</summary>
    public bool Send(Device device, FeatureMessage message)
    {
        if (!IsUsed(message)) return false;
        try
        {
            Running.Send(device.Id, message);
            return true;
        }
        catch (CoreException)
        {
            return false;
        }
    }

    public Task<FolderPage> BrowseAsync(Device device, string folder, uint offset, uint limit) =>
        Ask(node => node.BrowseFolder(device.Id, folder, offset, limit));

    /// <summary>A JPEG or PNG picture.</summary>
    public Task<byte[]> ThumbnailAsync(Device device, string fileId, uint size) =>
        Ask(node => node.Thumbnail(device.Id, fileId, size));

    /// <summary>The file arrives as a normal transfer.</summary>
    public Task FetchAsync(Device device, string fileId) => Ask(node =>
    {
        node.FetchFile(device.Id, fileId);
        return true;
    });

    public Task DeleteAsync(Device device, string fileId) => Ask(node =>
    {
        node.DeleteFile(device.Id, fileId);
        return true;
    });

    /// <summary>Like <see cref="BrowseAsync"/>, but blocks, and works on any thread.</summary>
    public FolderPage Browse(Device device, string folder, uint offset, uint limit) => Running.BrowseFolder(device.Id, folder, offset, limit);

    /// <summary>A part of a file, at most 1 MB; shorter only at its end. Blocks, and works on any thread.</summary>
    public byte[] ReadFile(Device device, string fileId, ulong offset, uint length) => Running.ReadFile(device.Id, fileId, offset, length);

    /// <summary>Asks a device to start, stop or change a stream.</summary>
    public void ControlStream(Device device, StreamKind kind, StreamAction action) => ControlStream(device, kind, action, always: false);

    private void ControlStream(Device device, StreamKind kind, StreamAction action, bool always)
    {
        if (!always && !Uses(FeatureGroups.Of(kind))) return;
        try
        {
            Running.ControlStream(device.Id, kind, action);
        }
        catch (CoreException)
        {
            // Without a connection there is no stream either.
        }
    }

    /// <summary>Works once per stream. Read it on its own thread.</summary>
    public MediaReceiver? TakeStream(ulong id) => _node?.TakeStream(id);

    public Task<MediaSender> OpenStreamAsync(Device device, StreamKind kind, StreamInfo info) =>
        Ask(node => node.OpenStream(device.Id, kind, info));

    /// <summary>Also for calls that were missed while the phone was not connected.</summary>
    public event Action<Device, RecentCallInfo>? CallMissed;

    private void FindMissedCalls(Device phone, PhoneBookInfo book)
    {
        if (book.RecentCalls.Length == 0) return;
        var setting = $"newest_call.{phone.Id}";
        var newest = book.RecentCalls.Max(c => c.AtMs);
        // Nothing is news when the history arrives for the first time.
        var known = long.TryParse(GetSetting(setting), CultureInfo.InvariantCulture, out var ms) ? ms : newest;
        if (newest != known || GetSetting(setting) is null) SetSetting(setting, newest.ToString(CultureInfo.InvariantCulture));
        foreach (var call in book.RecentCalls.Where(c => c.Kind == "missed" && c.AtMs > known).DistinctBy(c => c.Number)) CallMissed?.Invoke(phone, call);
    }

    private CallNames NamesFor(Device phone) =>
        new([phone.PhoneBook, .. Devices.Where(d => d != phone).Select(d => d.PhoneBook)], CallBook.People);

    private volatile bool _isSomebodyInCall;

    private void OnCallsChanged(Device phone)
    {
        _isSomebodyInCall = Devices.Any(d => d.IsInCall);
        CallsChanged?.Invoke(phone);
    }

    /// <summary>
    /// Whether live sound must be silent now, in both directions. During a call, a microphone would play the voices of
    /// everybody in the room on the other devices, and the sound of the phone in the call would come out twice.
    /// Can be called on any thread.
    /// </summary>
    public bool IsSilenced(Device device, StreamKind kind) => kind == StreamKind.Microphone ? _isSomebodyInCall : device.IsInCall;

    /// <summary>
    /// Who can take over a call of the phone with its own speaker and microphone. Neither Android nor Windows lets a
    /// program do that; Linux does.
    /// </summary>
    public IEnumerable<Device> CallTakers(Device phone) => Devices.Where(d => d != phone && d.IsConnected && d.Features.Contains("call_audio"));

    /// <summary>Whether this computer itself can be speaker and microphone of a call.</summary>
    public bool CanTakeCalls => Offers("call_audio");

    /// <summary>What to know about the sound of a call. Empty if there is nothing to say.</summary>
    public string CallSoundNote(Device phone)
    {
        if (phone.Calls is not { Calls.Length: > 0 } calls || !phone.IsInCall) return "";
        var isHere = calls.TakenBy.Length > 0 && calls.TakenBy.Equals(DeviceId, StringComparison.OrdinalIgnoreCase);
        if (calls.TakenBy.Length > 0 && !isHere && !calls.TakenBy.Equals(phone.Id, StringComparison.OrdinalIgnoreCase))
        {
            return $"The call was taken on {Find(calls.TakenBy)?.Name ?? "another device"}.";
        }
        if (isHere && !CanTakeCalls)
        {
            return $"You speak and hear through the loudspeaker of {phone.Name}: phones and Windows do not let other programs carry the sound of a call. With \"Transfer call\" it goes to a headset.";
        }
        return "";
    }

    /// <summary>A phone puts its own other call on hold. For calls on several phones, this does it.</summary>
    public void Call(Device phone, string action, string callId = "", string value = "")
    {
        if (action is "answer" or "resume" or "dial")
        {
            foreach (var other in Devices.Where(d => d != phone && d.Calls is { FullControl: true }))
            {
                foreach (var call in other.Calls!.Calls.Where(c => c is { State: "active", CanHold: true }))
                {
                    Send(other, new FeatureMessage.CallInput(new CallInput("hold", call.Id, "", "")));
                }
            }
        }
        Send(phone, new FeatureMessage.CallInput(new CallInput(action, callId, value, "")));
    }

    /// <summary>Uses a Bluetooth stream to a paired device. Null if EcoLink is not ready. Can be called on any thread.</summary>
    public RadioLink? OpenRadio(RadioChannel channel)
    {
        try
        {
            return _node?.OpenRadio(channel);
        }
        catch (Exception e) when (e is CoreException or ObjectDisposedException)
        {
            return null;
        }
    }

    /// <summary>The answer arrives in <see cref="Device.Apps"/>.</summary>
    public void RequestApps(Device device, uint iconSize) => Send(device, new FeatureMessage.AppsRequest(new AppsRequest(iconSize)));

    public void OpenApp(Device device, string id) => Send(device, new FeatureMessage.OpenApp(new OpenApp(id)));

    /// <param name="setting">"ringer", "volume" or "do_not_disturb". The device answers with a new status.</param>
    public void Change(Device device, string setting, string value) => Send(device, new FeatureMessage.SettingInput(new SettingInput(setting, value)));

    /// <summary>Returns false if it is not a web address or the device is not connected.</summary>
    public bool OpenLink(Device device, string link)
    {
        link = link.Trim();
        if (!link.Contains("://")) link = $"https://{link}";
        return Uri.TryCreate(link, UriKind.Absolute, out var uri) && uri.Scheme is "http" or "https" && uri.Host.Contains('.')
            && Send(device, new FeatureMessage.OpenLink(uri.AbsoluteUri));
    }

    /// <param name="positionMs">Only for "seek".</param>
    public void Play(Device device, string action, long positionMs = 0) =>
        Send(device, new FeatureMessage.PlayerCommand(new PlayerCommand(action, positionMs, "")));

    /// <summary>The core waits for the other device, so this must not run on the UI thread.</summary>
    private Task<T> Ask<T>(Func<Node, T> question)
    {
        var node = Running;
        return Task.Run(() => question(node));
    }

    internal string SendFile(string deviceId, FileSource source) => Running.SendFile(deviceId, source);
    internal void PauseTransfer(string id) => _node?.PauseTransfer(id);
    internal void ResumeTransfer(string id) => _node?.ResumeTransfer(id);
    internal void CancelTransfer(string id) => _node?.CancelTransfer(id);

    public void SetStatus(int? batteryPercent, bool charging)
    {
        _status = _status with { BatteryPercent = (uint?)batteryPercent, Charging = charging, Features = OwnFeatures };
        _node?.SetStatus(_status);
    }

    /// <summary>Tells the devices about a feature that the user turned on or off.</summary>
    public void RefreshFeatures()
    {
        _status = _status with { Features = OwnFeatures };
        _node?.SetStatus(_status);
    }

    /// <summary>The volume of this PC, and where its sound can be played. Devices with the feature can change it.</summary>
    public void SetSound(uint? volumePercent, bool muted, SoundOutput[] outputs)
    {
        if (_status.VolumePercent == volumePercent && _status.Muted == muted && _status.Outputs.SequenceEqual(outputs)) return;
        _status = _status with { VolumePercent = volumePercent, Muted = muted, Outputs = outputs, Features = OwnFeatures };
        _node?.SetStatus(_status);
    }

    private NowPlayingInfo? _playing;

    /// <summary>Tells the other devices what this PC plays. An empty app name: nothing any more.</summary>
    public void SetPlaying(NowPlayingInfo playing)
    {
        _playing = playing;
        foreach (var device in Devices.Where(d => d.IsConnected)) SendPlayer(device);
    }

    private void SendPlayer(Device device)
    {
        if (_playing is not null && IsAllowed(device, DevicePermission.Media)) Send(device, new FeatureMessage.NowPlaying(_playing));
    }

    /// <summary>A device controls the player of this PC.</summary>
    public event Action<PlayerCommand>? PlayerControlled;

    /// <summary>A device wants to change something of this PC, such as "volume", "mute" or "output".</summary>
    public event Action<SettingInput>? SettingWanted;

    /// <summary>Mouse, keyboard and pen from a device that may control this PC.</summary>
    public event Action<PointerInput>? Pointed;

    public event Action<Device, string>? Pinged;

    public bool Ping(Device device, string text = "") => Send(device, new FeatureMessage.Ping(text));

    /// <summary>The user of the device takes a photo, which arrives as a normal transfer.</summary>
    public bool TakePhoto(Device device) => Send(device, new FeatureMessage.Capture(new CaptureRequest("photo")));

    /// <summary>The battery of a device is nearly empty and it is not charging. Comes once.</summary>
    public event Action<Device, uint>? BatteryLow;
    private const uint LowBattery = 15, GoodBattery = 25;
    private readonly HashSet<string> _low = [];

    private void CheckBattery(Device device, DeviceStatus status)
    {
        if (status.BatteryPercent is not { } percent) return;
        if (status.Charging || percent >= GoodBattery) _low.Remove(device.Id);
        else if (percent <= LowBattery && _low.Add(device.Id)) BatteryLow?.Invoke(device, percent);
    }

    /// <summary>The Bluetooth headphones connected to this PC, or an empty text. Other devices show it.</summary>
    public void SetHeadphones(string name)
    {
        var status = _status with { Headphones = name, Features = OwnFeatures };
        if (status.Headphones == _status.Headphones && status.Features.SequenceEqual(_status.Features)) return;
        _status = status;
        _node?.SetStatus(_status);
    }

    /// <summary>A device wants this PC to take the headphones (true) or to let go of them.</summary>
    public event Action<Device, bool>? HeadphonesWanted;

    /// <summary>What the user lets one device do on this PC. At first everything but controlling the PC itself.</summary>
    public bool IsAllowed(Device device, DevicePermission permission) => GetSetting(PermissionSetting(device, permission)) switch
    {
        "on" => true,
        "off" => false,
        _ => permission is not (DevicePermission.Control or DevicePermission.Commands or DevicePermission.Camera or DevicePermission.Microphone),
    };

    /// <summary>
    /// A device tried something the user has not decided about yet. It comes once per connection, so that a device
    /// cannot bother the user again and again.
    /// </summary>
    public event Action<Device, DevicePermission>? PermissionWanted;
    private readonly HashSet<string> _asked = [];

    internal bool IsAllowedOrAsk(Device device, DevicePermission permission)
    {
        if (IsAllowed(device, permission)) return true;
        var setting = PermissionSetting(device, permission);
        if (GetSetting(setting) is null && _asked.Add(setting)) PermissionWanted?.Invoke(device, permission);
        return false;
    }

    private static readonly TimeSpan AnswerTime = TimeSpan.FromMinutes(1);
    private readonly Dictionary<(Device, DevicePermission), TaskCompletionSource<bool>> _questions = [];

    /// <summary>The question is answered or too old: hide it.</summary>
    public event Action<Device, DevicePermission>? PermissionAnswered;

    /// <summary>
    /// For what the user has to know each time, because somebody could see or hear them. No answer means no.
    /// </summary>
    public async Task<bool> AskAsync(Device device, DevicePermission permission)
    {
        if (IsAllowed(device, permission)) return true;
        var key = (device, permission);
        // The device asked again while the question is still open.
        if (!_questions.TryGetValue(key, out var question))
        {
            _questions[key] = question = new(TaskCreationOptions.RunContinuationsAsynchronously);
            PermissionWanted?.Invoke(device, permission);
        }
        await Task.WhenAny(question.Task, Task.Delay(AnswerTime));
        if (_questions.GetValueOrDefault(key) == question) Answer(device, permission, PermissionAnswer.No);
        return question.Task is { IsCompletedSuccessfully: true, Result: true };
    }

    public static (string Title, string Text) QuestionOf(Device device, DevicePermission permission) => permission switch
    {
        DevicePermission.Control => ($"Let {device.Name} control mouse and keyboard?", "Then it can do everything you can do here."),
        DevicePermission.Camera => ($"Let {device.Name} use the camera of this PC?", "It sees the picture, and can take photos and videos with sound."),
        DevicePermission.Microphone => ($"Let {device.Name} use the microphone of this PC?", "It hears what is said in this room."),
        _ => ($"Let {device.Name} run commands on this PC?", "Only those listed in the settings of EcoLink."),
    };

    internal bool IsAsking(Device device, DevicePermission permission) => _questions.ContainsKey((device, permission));

    /// <summary>The device does not want it any more.</summary>
    internal void Withdraw(Device device, DevicePermission permission)
    {
        if (IsAsking(device, permission)) Answer(device, permission, PermissionAnswer.No);
    }

    /// <summary>What the user of this PC said to <see cref="PermissionWanted"/>.</summary>
    public void Answer(Device device, DevicePermission permission, PermissionAnswer answer)
    {
        var isAskedEachTime = permission is DevicePermission.Camera or DevicePermission.Microphone;
        if (!isAskedEachTime || answer == PermissionAnswer.Always) SetAllowed(device, permission, answer != PermissionAnswer.No);
        if (_questions.Remove((device, permission), out var question)) question.TrySetResult(answer != PermissionAnswer.No);
        PermissionAnswered?.Invoke(device, permission);
    }

    internal bool Offers(string feature) => OwnFeatures.Contains(feature);

    public void SetAllowed(Device device, DevicePermission permission, bool allowed)
    {
        SetSetting(PermissionSetting(device, permission), allowed ? "on" : "off");
        PermissionChanged?.Invoke(device, permission);
    }

    public event Action<Device, DevicePermission>? PermissionChanged;

    private static string PermissionSetting(Device device, DevicePermission permission) =>
        $"allow.{permission}.{device.Id}".ToLowerInvariant();

    public string? GetSetting(string key) => _store.Get(key);
    public void SetSetting(string key, string value) => _store.Set(key, value);

    /// <summary>
    /// Something from a device could not be handled. It is left out, so that no device can end EcoLink with it.
    /// Without a listener, as in the tests, the error is thrown.
    /// </summary>
    public event Action<Exception>? EventFailed;

    /// <summary>The disk may be full. Comes on any thread.</summary>
    public event Action<Exception>? SaveFailed;

    /// <summary>Waits for the disk, so not for the UI thread.</summary>
    public IReadOnlyList<LogEntry> GetLog(uint limit = 1000) => _store.Read(s => s.LogEntries(limit));

    public void ClearLog()
    {
        _store.Add(s => s.ClearLog());
        LogChanged?.Invoke();
    }

    public static string AppVersion { get; } = typeof(DeviceHub).Assembly.GetName().Version?.ToString(3) ?? "";

    private string[] OwnFeatures => [.. FeatureGroups.Filter(_options.Features?.Invoke() ?? BasicFeatures, _off)];

    private Node Running => _node ?? throw new CoreException.Stopped();

    private void OnNetworkAddressChanged(object? sender, EventArgs e) => _dispatch(() =>
    {
        _node?.NetworkChanged();
        NetworkChanged?.Invoke();
    });

    internal void Handle(NodeEvent nodeEvent)
    {
        switch (nodeEvent)
        {
            case NodeEvent.Paired(var peer):
                _store.Add(s => s.SavePeer(peer));
                var paired = Find(peer.DeviceId);
                if (paired is null) Devices.Add(paired = new Device(peer));
                else paired.Update(peer);
                Device.SetLabels(Devices);
                // Pairing again means that the user wants it.
                SetSetting(PausedSetting(peer.DeviceId), "off");
                paired.IsPaused = false;
                Log("paired", paired);
                Paired?.Invoke(paired);
                break;
            case NodeEvent.PeerUpdated(var peer) when Find(peer.DeviceId) is { } device:
                _store.Add(s => s.SavePeer(peer));
                device.Update(peer);
                Device.SetLabels(Devices);
                break;
            case NodeEvent.PeerRemoved(var id):
                _store.Add(s => s.DeletePeer(id));
                if (Find(id) is { } removed)
                {
                    Devices.Remove(removed);
                    Device.SetLabels(Devices);
                    Removed?.Invoke(removed);
                    Log("removed", removed);
                }
                break;
            case NodeEvent.SessionUp(var id, var address, var features) when Find(id) is { } device:
                // A device can replace its connection without going offline in between.
                var isNew = !device.IsConnected;
                var way = address.Split(':');
                device.IsOnBluetooth = way[0] == "bluetooth";
                device.ThroughId = way is ["bluetooth" or "relay", var other] ? other : "";
                device.Through = device.ThroughId.Length > 0 ? Find(device.ThroughId)?.Name ?? "another device" : "";
                device.Heard(DateTime.Now);
                device.SetConnected(features, _off);
                Transfers.Check(device);
                if (isNew)
                {
                    Log("connected", device);
                    Joined?.Invoke(device);
                }
                Connected?.Invoke(device);
                DeviceConnected?.Invoke(device);
                break;
            case NodeEvent.SessionDown(var id, _) when Find(id) is { } device:
                Lose(device);
                break;
            case NodeEvent.Latency(var id, var ms) when Find(id) is { IsConnected: true } device:
                device.Heard(DateTime.Now);
                device.LatencyMs = ms;
                break;
            case NodeEvent.Status(var id, var status) when Find(id) is { IsConnected: true } device:
                device.Heard(DateTime.Now);
                var known = device.Features;
                device.SetStatus(status, _off);
                // It was turned on there: the device missed what was sent before.
                if (!device.Features.IsSubsetOf(known)) Connected?.Invoke(device);
                CheckBattery(device, status);
                break;
            case NodeEvent.WakeUp(var id) when Find(id) is { } device:
                Log("called_us", device);
                if (IsAllowed(device, DevicePermission.Ring)) Called?.Invoke(device);
                break;
            case NodeEvent.Message(var id, var message) when Find(id) is { } device:
                Handle(device, message);
                break;
            case NodeEvent.Transfer(var transfer):
                if (!Sync.Handle(transfer)) TransferChanged?.Invoke(transfer);
                break;
            case NodeEvent.StreamStarted(var id, var stream, var kind, var info):
                if (Find(id) is { } source && Uses(FeatureGroups.Of(kind)) && StreamStarted is { } started)
                {
                    _incoming[stream] = (source, kind);
                    source.SendsStream = true;
                    started(source, info, kind, stream);
                }
                else TakeStream(stream)?.Stop();
                break;
            case NodeEvent.StreamEnded(_, var stream, _):
                if (_incoming.Remove(stream, out var sender)) sender.Device.SendsStream = _incoming.Values.Any(s => s.Device == sender.Device);
                StreamEnded?.Invoke(stream);
                break;
            case NodeEvent.StreamControl(var id, var kind, var action) when Find(id) is { } device && (Uses(FeatureGroups.Of(kind)) || action is StreamAction.Stop):
                StreamControlled?.Invoke(device, kind, action);
                break;
            case NodeEvent.CodeClosed:
                CodeClosed?.Invoke();
                break;
        }
    }

    private void Handle(Device device, FeatureMessage message)
    {
        // A device can still send it for a moment after it was turned off.
        if (!IsUsed(message)) return;
        switch (message)
        {
            case FeatureMessage.NowPlaying(var playing):
                device.NowPlaying = playing;
                break;
            case FeatureMessage.Calls(var calls):
                device.Calls = NamesFor(device).In(calls);
                OnCallsChanged(device);
                break;
            case FeatureMessage.SettingInput(SettingInput { Setting: "headphones", Value: "connect" or "release" } input):
                HeadphonesWanted?.Invoke(device, input.Value == "connect");
                break;
            case FeatureMessage.AppList(var list):
                device.Apps = list.Apps;
                break;
            case FeatureMessage.PhoneBook(var book):
                device.PhoneBook = book;
                device.PhoneBook = book = NamesFor(device).In(book);
                // It can arrive while the phone rings.
                foreach (var phone in Devices.Where(d => d.Calls is { Calls.Length: > 0 }))
                {
                    phone.Calls = NamesFor(phone).In(phone.Calls!);
                    CallsChanged?.Invoke(phone);
                }
                FindMissedCalls(device, book);
                break;
            case FeatureMessage.PointerInput(var input):
                if (Offers("touchpad") && IsAllowedOrAsk(device, DevicePermission.Control)) Pointed?.Invoke(input);
                break;
            case FeatureMessage.PlayerCommand(var command):
                if (IsAllowed(device, DevicePermission.Media)) PlayerControlled?.Invoke(command);
                break;
            case FeatureMessage.SettingInput(var setting):
                if (IsAllowed(device, DevicePermission.Media)) SettingWanted?.Invoke(setting);
                break;
            case FeatureMessage.Ping(var text):
                Pinged?.Invoke(device, text.Length > 200 ? text[..200] : text);
                break;
            default:
                MessageReceived?.Invoke(device, message);
                Received?.Invoke(device, message);
                break;
        }
    }

    internal Device? Find(string id) => Devices.FirstOrDefault(d => d.Id == id);

    private DateTime _day = DateTime.Today;

    /// <summary>Call this every few seconds, for what changes without a message from a device.</summary>
    public void Refresh(DateTime now)
    {
        var isNewDay = now.Date != _day;
        _day = now.Date;
        foreach (var device in Devices) device.Refresh(now, isNewDay);
        if (isNewDay) DayChanged?.Invoke();
    }

    internal void Dispatch(Action action) => _dispatch(action);

    private async void Lose(Device device)
    {
        var patience = _options.Patience ?? UsualPatience;
        if (device.IsPaused || patience <= TimeSpan.Zero)
        {
            MarkOffline(device);
            return;
        }
        var node = _node;
        device.Lose();
        await Task.Delay(patience).ConfigureAwait(false);
        _dispatch(() =>
        {
            // It can have come back and gone again: then the last loss counts.
            if (device.IsLost && _node == node && Devices.Contains(device) && device.LostFor >= patience) MarkOffline(device);
        });
    }

    private void MarkOffline(Device device)
    {
        device.LastSeen = DateTimeOffset.UtcNow;
        var hadCalls = device.Calls is { Calls.Length: > 0 };
        device.SetOffline();
        foreach (var (stream, _) in _incoming.Where(s => s.Value.Device == device).ToList()) _incoming.Remove(stream);
        device.SendsStream = false;
        Transfers.Check(device);
        _asked.RemoveWhere(s => s.EndsWith(device.Id.ToLowerInvariant()));
        Sync.OnOffline(device);
        if (hadCalls) OnCallsChanged(device);
        SetSetting(LastSeenSetting(device.Id),
            device.LastSeen.Value.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture));
        Log("disconnected", device);
        DeviceDisconnected?.Invoke(device);
    }

    internal void Log(string kind, Device device, string detail = "")
    {
        var (id, name) = (device.Id, device.Name);
        _store.Add(s => s.Log(kind, id, name, detail));
        LogChanged?.Invoke();
    }

    private static string LastSeenSetting(string id) => $"last_seen.{id}";

    private DateTimeOffset? LoadLastSeen(string id) =>
        long.TryParse(GetSetting(LastSeenSetting(id)), CultureInfo.InvariantCulture, out var ms)
            ? Format.Date(ms)
            : null;

    /// <summary>Called by the core on its own thread. The next event waits until this returns.</summary>
    private sealed class Listener(DeviceHub hub) : NodeListener
    {
        public void OnEvent(NodeEvent nodeEvent) => hub._dispatch(() =>
        {
            // Events still queued when the hub stops belong to connections that are gone, also if it runs again.
            if (hub._node is null || hub._listener != this) return;
            try
            {
                hub.Handle(nodeEvent);
            }
            catch (Exception e) when (hub.EventFailed is not null)
            {
                hub.EventFailed(e);
            }
        });
    }
}
