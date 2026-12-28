using CommunityToolkit.Mvvm.ComponentModel;

namespace EcoLink.Core;

/// <summary>A paired device as shown in the app. Changes only on the UI thread.</summary>
public sealed partial class Device(PeerRecord record) : ObservableObject
{
    public string Id { get; } = record.DeviceId;
    public DeviceKind Kind { get; private set; } = record.Kind;

    /// <summary>Its screen, camera or sound arrives here now.</summary>
    [ObservableProperty]
    public partial bool SendsStream { get; internal set; }

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(Title))]
    public partial string Name { get; private set; } = record.Name;

    /// <summary>The name for lists to choose from. It differs from every other one, also if two devices have the same name.</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(Title))]
    public partial string Label { get; private set; } = record.Name;

    /// <summary>Two devices of the same model often have the same name.</summary>
    internal static void SetLabels(IEnumerable<Device> devices)
    {
        foreach (var named in devices.GroupBy(d => d.Name))
        {
            var isAlone = !named.Skip(1).Any();
            foreach (var same in named.GroupBy(d => isAlone ? d.Name : d.Description))
            {
                var number = 0;
                foreach (var device in same) device.Label = ++number == 1 ? same.Key : $"{same.Key} {number}";
            }
        }
    }

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(Title))]
    public partial string Model { get; private set; } = record.Model;

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText), nameof(BatteryText), nameof(DetailText), nameof(StateText), nameof(CanReceiveFiles),
        nameof(CanBrowse), nameof(CanMirror), nameof(CanShareCamera), nameof(CanShareAudio), nameof(CanShareSound),
        nameof(CanShareMicrophone), nameof(CanCallPeople), nameof(CanText), nameof(CanShowApps), nameof(HasNoControls))]
    public partial bool IsConnected { get; private set; }

    [ObservableProperty]
    public partial uint? LatencyMs { get; internal set; }

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(BatteryText), nameof(DetailText), nameof(StateText), nameof(NetworkText))]
    public partial DeviceStatus? Status { get; private set; }

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText))]
    public partial DateTimeOffset? LastSeen { get; internal set; }

    /// <summary>
    /// Nothing arrived for a while: it has probably left the network. The connection ends some time later.
    /// </summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText))]
    public partial bool IsUnsure { get; private set; }

    private DateTime _heard;

    /// <summary>The connection has ended just now. Often it comes back at once, for example with another network.</summary>
    public bool IsLost { get; private set; }

    /// <summary>How often that has happened: the connection can be back before anybody looks.</summary>
    internal int Losses { get; private set; }

    private long _lost;
    internal TimeSpan LostFor => TimeSpan.FromMilliseconds(Environment.TickCount64 - _lost + 20);

    internal void Lose()
    {
        IsLost = true;
        Losses++;
        _lost = Environment.TickCount64;
        IsUnsure = true;
        LatencyMs = null;
    }

    internal void Heard(DateTime now)
    {
        _heard = now;
        IsUnsure = false;
    }

    /// <summary>The times in it are relative to today.</summary>
    internal void Refresh(DateTime now, bool isNewDay)
    {
        IsUnsure = IsConnected && (IsLost || now - _heard > Silence);
        if (isNewDay) OnPropertyChanged(nameof(StatusText));
    }

    /// <summary>Both devices send something every few seconds, even if the user does nothing.</summary>
    internal static readonly TimeSpan Silence = TimeSpan.FromSeconds(12);

    /// <summary>A wake-up call to this device is under way.</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText), nameof(CanCall))]
    public partial bool IsCalling { get; internal set; }

    public bool CanCall => !IsCalling;

    /// <summary>What the device can do for this PC, for example "browse" or "screen".</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(CanReceiveFiles), nameof(CanBrowse), nameof(CanMirror), nameof(CanShareCamera),
        nameof(CanShareAudio), nameof(CanShareSound), nameof(CanShareMicrophone), nameof(CanCallPeople), nameof(CanText), nameof(CanShowApps), nameof(HasNoControls))]
    public partial IReadOnlySet<string> Features { get; private set; } = new HashSet<string>();

    public bool CanReceiveFiles => IsConnected && Features.Contains("files");
    public bool CanBrowse => IsConnected && Features.Contains("browse");
    public bool CanMirror => IsConnected && Features.Contains("screen");
    public bool CanShareCamera => IsConnected && Features.Contains("camera");
    public bool CanShareSound => IsConnected && Features.Contains("system_audio");
    public bool CanShareMicrophone => IsConnected && Features.Contains("microphone");
    public bool CanShareAudio => CanShareSound || CanShareMicrophone;
    public bool CanText => IsConnected && Features.Contains("sms");
    public bool CanCallPeople => IsConnected && Features.Contains("calls");
    public bool CanShowApps => IsConnected && Features.Contains("apps");

    /// <summary>The apps its user can start. Null until they were asked for.</summary>
    [ObservableProperty]
    public partial IReadOnlyList<AppInfo>? Apps { get; internal set; }

    public DateTime AppsAt { get; private set; }

    partial void OnAppsChanged(IReadOnlyList<AppInfo>? value) => AppsAt = DateTime.UtcNow;

    /// <summary>For example an old version, or one without any permissions.</summary>
    public bool HasNoControls => IsConnected
        && !(CanReceiveFiles || CanBrowse || CanMirror || CanShareCamera || CanShareAudio || CanCallPeople || CanText || CanShowApps);

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(PlayingText), nameof(IsPlaying), nameof(HasPlayer))]
    public partial NowPlayingInfo? NowPlaying { get; internal set; }

    private long _playingSince;

    partial void OnNowPlayingChanged(NowPlayingInfo? value) => _playingSince = Environment.TickCount64;

    /// <summary>Where the player is now. The device reports it only when something changes.</summary>
    public long PlayerPositionMs => NowPlaying is not { } player ? 0
        : Math.Clamp(player.PositionMs + (player.Playing ? Environment.TickCount64 - _playingSince : 0),
            0, player.DurationMs > 0 ? player.DurationMs : long.MaxValue);

    public bool HasPlayer => NowPlaying is { AppName.Length: > 0 };
    public bool IsPlaying => NowPlaying is { Playing: true };
    public string PlayingText => NowPlaying switch
    {
        { Artist.Length: > 0, Title.Length: > 0 } p => $"{p.Title} · {p.Artist}",
        { Title.Length: > 0 } p => p.Title,
        { } p => p.AppName,
        _ => "",
    };

    /// <summary>The SIM cards that can send texts, if there are several.</summary>
    [ObservableProperty]
    public partial IReadOnlyList<SimInfo> TextSims { get; internal set; } = [];

    [ObservableProperty]
    public partial CallsInfo? Calls { get; internal set; }

    [ObservableProperty]
    public partial PhoneBookInfo? PhoneBook { get; internal set; }

    /// <summary>With the model, and different from every other device.</summary>
    public string Title => Label == Name ? Description : Label;

    private string Description => Model.Length == 0 || Model == Name ? Name : $"{Name} ({Model})";

    public string StatusText => IsCalling ? "Calling…" : IsPaused ? "Disconnected by you" : (IsConnected, LastSeen) switch
    {
        (true, _) when IsUnsure => "Checking the connection…",
        (true, _) => $"Connected{(Through.Length > 0 ? $" through {Through}" : "")}{(IsOnBluetooth ? " over Bluetooth" : "")}",
        (_, { } seen) => $"Offline · last seen {FormatTime(seen.LocalDateTime)}",
        _ => "Offline",
    };

    public string BatteryText => IsConnected && Status?.BatteryPercent is { } percent
        ? $"{percent}%{(Status.Charging ? " · charging" : "")}"
        : "";

    public bool CanSetSound => IsConnected && Features.Contains("sound_settings");
    public bool CanSetDoNotDisturb => IsConnected && Features.Contains("do_not_disturb");
    public bool CanOpenLinks => IsConnected && Features.Contains("links");
    public bool CanTakePhotos => IsConnected && Features.Contains("capture");
    public bool CanBePinged => IsConnected && Features.Contains("ping");
    /// <summary>A phone whose user has not allowed calls yet, but can be asked.</summary>
    public bool CanBeAskedForCalls => IsConnected && Features.Contains("calls_off");

    /// <summary>
    /// Whether EcoLink on the phone knows the newer actions, such as declining with a message. Older versions do not
    /// give their entries an id.
    /// </summary>
    public bool HasDialerActions => PhoneBook is { } book && (book.RecentCalls.Any(c => c.Id.Length > 0) || book.Contacts.Any(c => c.Id.Length > 0));

    /// <summary>In a call, and not only ringing.</summary>
    public bool IsInCall => Calls?.Calls.Any(c => c.State != "ringing") == true;

    /// <summary>Files on their way from and to the device, with their speed. Empty if there are none.</summary>
    [ObservableProperty]
    public partial string TransferText { get; internal set; } = "";

    /// <summary>The user disconnected it. It stays paired, but does not connect until the user wants it again.</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText), nameof(ConnectionAction))]
    public partial bool IsPaused { get; internal set; }

    public string ConnectionAction => IsPaused ? "Connect" : "Disconnect";

    /// <summary>
    /// Bluetooth is at least a part of the way to the device. Live pictures, sound and large files need Wi-Fi.
    /// </summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText))]
    public partial bool IsOnBluetooth { get; internal set; }

    /// <summary>
    /// The name of the device that passes everything on, if there is no direct way, for example from the Wi-Fi
    /// to a hotspot. It cannot read what it passes on. Otherwise empty.
    /// </summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StatusText))]
    public partial string Through { get; internal set; } = "";

    /// <summary>The id of that device, or empty.</summary>
    internal string ThroughId { get; set; } = "";

    public string NetworkText => (IsConnected, Status?.Network) switch
    {
        (true, "wifi") => $"Wi-Fi{Signal(Status.WifiSignal)}",
        (true, "mobile") => $"Mobile data{Signal(Status.MobileSignal)}",
        _ => "",
    };

    private static string Signal(uint? bars) => bars switch
    {
        null => "",
        0 => " (no signal)",
        1 => " (weak)",
        2 => " (fair)",
        _ => " (good)",
    };

    /// <summary>Everything about its state in one line, so that a card keeps its height.</summary>
    public string StateText => string.Join(" · ", new[] { BatteryText, DetailText }.Where(t => t.Length > 0));

    /// <summary>Free storage and headphones.</summary>
    public string DetailText
    {
        get
        {
            if (!IsConnected || Status is not { } status) return "";
            var parts = new List<string>();
            if (status.StorageTotal > 0) parts.Add($"{Format.Size(status.StorageFree)} free of {Format.Size(status.StorageTotal)}");
            if (status.Headphones.Length > 0) parts.Add(status.Headphones);
            return string.Join(" · ", parts);
        }
    }

    internal void Update(PeerRecord peer)
    {
        Kind = peer.Kind;
        Name = peer.Name;
        Model = peer.Model;
    }

    /// <summary>Everything the device offers, also what is turned off here.</summary>
    private string[] _offered = [];

    internal bool Offers(IEnumerable<string> features) => IsConnected && features.Any(_offered.Contains);

    /// <summary>Leaves out what the user turned off on this PC.</summary>
    internal void FilterFeatures(IReadOnlySet<string> off)
    {
        var features = FeatureGroups.Filter(_offered, off).ToHashSet();
        if (!Features.SetEquals(features)) Features = features;
    }

    internal void SetConnected(string[] features, IReadOnlySet<string> off)
    {
        _offered = features;
        FilterFeatures(off);
        IsLost = false;
        IsConnected = true;
    }

    internal void SetStatus(DeviceStatus status, IReadOnlySet<string> off)
    {
        Status = status;
        // Changes while connected, when the user allows or turns off something on the device.
        if (status.Features.Length == 0) return;
        _offered = status.Features;
        FilterFeatures(off);
    }

    internal void SetOffline()
    {
        LatencyMs = null;
        Status = null;
        NowPlaying = null;
        Calls = null;
        IsConnected = false;
        IsLost = false;
        IsUnsure = false;
    }

    private static string FormatTime(DateTime time) =>
        time.Date == DateTime.Today ? $"today at {time:t}" : $"{time:d MMM} at {time:t}";
}
