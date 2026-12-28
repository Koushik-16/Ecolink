using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace EcoLink.Core;

/// <summary>A button that repairs something, or opens the place where the user can do it.</summary>
public sealed record Fix(string Title, Func<Task> Run)
{
    public Fix(string title, Action run) : this(title, () =>
    {
        run();
        return Task.CompletedTask;
    })
    {
    }
}

/// <summary>Something that does not work as the user may expect, why that can be, and what helps.</summary>
/// <param name="Id">The same as long as the problem lasts.</param>
public sealed record Problem(string Id, string Title, string Text, string[] Causes, Fix[] Fixes)
{
    public string Details => string.Join('\n', new[] { Text, Causes.Length switch { 0 => "", 1 => $"Possible cause: {Causes[0]}", _ => $"Possible causes:\n{string.Join('\n', Causes.Select(c => $"•  {c}"))}" } }.Where(t => t.Length > 0));

    public bool IsSame(Problem other) => (Id, Title, Details) == (other.Id, other.Title, other.Details)
        && Fixes.Select(f => f.Title).SequenceEqual(other.Fixes.Select(f => f.Title));
}

/// <summary>What only the program for one system can check and repair.</summary>
public abstract class SystemHelp
{
    /// <summary>Problems of this computer. Called on another thread, because some checks are slow.</summary>
    public virtual IEnumerable<Problem> Find() => [];
    /// <summary>Set by <see cref="Find"/> while a firewall keeps other devices away.</summary>
    public Fix? AllowInFirewall { get; protected set; }
    /// <summary>Set by <see cref="Find"/> while Bluetooth is off.</summary>
    public Fix? TurnOnBluetooth { get; protected set; }
    public virtual Fix? OpenNetworkSettings => null;
    public virtual Fix? ChooseFolder => null;
}

/// <summary>Finds what is wrong. Use it from the UI thread, as everything of the hub.</summary>
public sealed class ProblemList
{
    private const int ManyDrops = 3;
    private static readonly TimeSpan DropTime = TimeSpan.FromMinutes(10);
    private const double SlowMs = 250;
    private const long LittleSpace = 500_000_000;

    private readonly DeviceHub _hub;
    private readonly SystemHelp _help;
    private readonly HashSet<string> _hidden = [];
    private readonly Dictionary<Device, List<DateTime>> _drops = [];
    private readonly Dictionary<Device, double> _latency = [];
    private string? _saveError;
    private string _vpn = "";
    private bool _isOnline = true;
    private bool _checking, _again;

    public ProblemList(DeviceHub hub, SystemHelp help)
    {
        (_hub, _help) = (hub, help);
        hub.SaveFailed += e =>
        {
            _saveError = e.Message;
            _ = CheckAsync();
        };
        hub.NetworkChanged += () => _ = CheckAsync();
        hub.UsesChanged += _ => Changed?.Invoke();
        hub.DeviceConnected += Follow;
        hub.DeviceDisconnected += device =>
        {
            _latency.Remove(device);
            device.PropertyChanged -= OnDeviceChanged;
            if (!device.IsPaused) AddDrop(device, DateTime.UtcNow);
            _ = CheckAsync();
        };
        hub.Removed += device =>
        {
            _drops.Remove(device);
            Changed?.Invoke();
        };
    }

    /// <summary>Of this computer. What concerns one device is in <see cref="For"/>.</summary>
    public ObservableCollection<Problem> Items { get; } = [];
    /// <summary><see cref="Items"/> or the result of <see cref="For"/> may be different now.</summary>
    public event Action? Changed;

    /// <summary>The user knows it. It comes back when it was solved and happens again.</summary>
    public void Hide(Problem problem)
    {
        _hidden.Add(problem.Id);
        if (problem.Id == "save") _saveError = null;
        Items.Remove(problem);
        Changed?.Invoke();
    }

    public async Task RunAsync(Fix fix)
    {
        await fix.Run();
        await CheckAsync();
    }

    // ---- This computer -----------------------------------------------------

    /// <summary>Looks at everything again. The app also calls it from time to time.</summary>
    public async Task CheckAsync()
    {
        _again = true;
        if (_checking) return;
        _checking = true;
        List<Problem> found = [];
        try
        {
            while (_again)
            {
                _again = false;
                var folder = _hub.DownloadFolder;
                (found, _isOnline, _vpn) = await Task.Run(() => (FindHere(folder), IsOnline(), VpnName()));
            }
        }
        finally
        {
            _checking = false;
        }
        if (!_isOnline)
        {
            found.Insert(0, new("offline", "This PC is not connected to a network",
                "Your devices cannot reach it. A Wi-Fi without internet or the hotspot of any device is enough.",
                ["Wi-Fi is off, or airplane mode is on.", "The network cable is unplugged."], Some(_help.OpenNetworkSettings)));
        }
        if (_hub.IsDownloadFolderMissing)
        {
            found.Add(new("folder", "The folder for received files is not there", $"Files are saved in {_hub.DownloadFolder} until it is back.",
                ["It is on a drive that is not connected.", "It was moved, renamed or deleted."], [.. Some(_help.ChooseFolder), new("Look again", _hub.Restart)]));
        }
        if (_saveError is { } error)
        {
            found.Add(new("save", "Something could not be saved", error, ["The disk is full.", "Another program uses the data folder of EcoLink."], []));
        }
        foreach (var device in _hub.Devices.Where(IsUnsteady)) found.Add(Unsteady(device));
        Show(found);
    }

    private static Fix[] Some(params Fix?[] fixes) => [.. fixes.OfType<Fix>()];

    private void Show(List<Problem> found)
    {
        _hidden.IntersectWith(found.Select(p => p.Id));
        found.RemoveAll(p => _hidden.Contains(p.Id));
        foreach (var gone in Items.Where(i => !found.Any(f => f.IsSame(i))).ToList()) Items.Remove(gone);
        for (var i = 0; i < found.Count; i++)
        {
            if (i >= Items.Count || !Items[i].IsSame(found[i])) Items.Insert(i, found[i]);
        }
        Changed?.Invoke();
    }

    private List<Problem> FindHere(string folder)
    {
        var found = _help.Find().ToList();
        try
        {
            if (new DriveInfo(Path.GetFullPath(folder)) is { IsReady: true, AvailableFreeSpace: < LittleSpace and var free })
            {
                found.Add(new("space", "There is almost no space for received files", $"Only {Format.Size((ulong)free)} are free on the drive with {folder}.",
                    [], [.. Some(_help.ChooseFolder)]));
            }
        }
        catch (Exception e) when (e is IOException or ArgumentException or UnauthorizedAccessException)
        {
            // A folder in the network has no drive that could be asked.
        }
        return found;
    }

    private static IEnumerable<NetworkInterface> Connected =>
        NetworkInterface.GetAllNetworkInterfaces().Where(a => a.OperationalStatus == OperationalStatus.Up && a.NetworkInterfaceType != NetworkInterfaceType.Loopback);

    private static bool IsOnline()
    {
        try
        {
            // An address that the PC gave itself, because nobody answered, connects to nothing.
            return Connected.Any(a => a.GetIPProperties().UnicastAddresses.Any(u => u.Address.AddressFamily == AddressFamily.InterNetwork
                && u.Address.GetAddressBytes() is not [169, 254, ..] && !IPAddress.IsLoopback(u.Address)));
        }
        catch (NetworkInformationException)
        {
            return true;
        }
    }

    private static readonly string[] VpnNames = ["vpn", "wireguard", "tailscale", "zerotier", "tun", "tap-", "wg", "warp"];

    private static string VpnName()
    {
        try
        {
            return Connected.FirstOrDefault(IsVpn)?.Name ?? "";
        }
        catch (NetworkInformationException)
        {
            return "";
        }
    }

    private static bool IsVpn(NetworkInterface adapter) => adapter.NetworkInterfaceType == NetworkInterfaceType.Ppp
        || VpnNames.Any(name => IsWordIn($"{adapter.Name} {adapter.Description}", name));

    /// <summary>"tun" is in "tun0", but not in "Fortune".</summary>
    internal static bool IsWordIn(string text, string word)
    {
        for (var at = text.IndexOf(word, StringComparison.OrdinalIgnoreCase); at >= 0; at = text.IndexOf(word, at + 1, StringComparison.OrdinalIgnoreCase))
        {
            var end = at + word.Length;
            if ((at == 0 || !char.IsLetter(text[at - 1])) && (end == text.Length || !char.IsLetter(text[end]))) return true;
        }
        return false;
    }

    // ---- One device --------------------------------------------------------

    private void Follow(Device device)
    {
        device.PropertyChanged -= OnDeviceChanged;
        device.PropertyChanged += OnDeviceChanged;
        _ = CheckAsync();
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        var device = (Device)sender!;
        if (e.PropertyName == nameof(Device.LatencyMs) && device.LatencyMs is { } ms)
        {
            var wasSlow = IsSlow(device);
            _latency[device] = _latency.TryGetValue(device, out var average) ? average * 0.8 + ms * 0.2 : ms;
            if (wasSlow != IsSlow(device)) Changed?.Invoke();
        }
        else if (e.PropertyName is nameof(Device.IsUnsure) or nameof(Device.IsPaused) or nameof(Device.IsOnBluetooth) or nameof(Device.Through)
            or nameof(Device.Features) or nameof(Device.PhoneBook)) Changed?.Invoke();
    }

    private bool IsSlow(Device device) => !device.IsOnBluetooth && _latency.GetValueOrDefault(device) > SlowMs;

    internal void AddDrop(Device device, DateTime now)
    {
        if (!_drops.TryGetValue(device, out var drops)) _drops[device] = drops = [];
        drops.Add(now);
        drops.RemoveAll(t => now - t > DropTime);
    }

    private bool IsUnsteady(Device device) => _drops.TryGetValue(device, out var drops) && drops.Count(t => DateTime.UtcNow - t <= DropTime) >= ManyDrops;

    private static bool IsMobile(Device device) => device.Kind != DeviceKind.Pc;

    private Problem Unsteady(Device device) => new($"drops {device.Id}", $"{device.Name} loses the connection again and again",
        $"At least {ManyDrops} times in the last {DropTime.TotalMinutes:0} minutes. It comes back by itself.",
        [
            "The Wi-Fi is weak, or one of the devices changes between two networks.",
            .. IsMobile(device) ? [$"Android stops EcoLink on {device.Name} to save battery. Allow it to run in the background there."] : new[] { $"{device.Name} goes to sleep." },
            .. VpnCause,
        ], [new("Forget it", () => _drops.Remove(device))]);

    private IEnumerable<string> VpnCause => _vpn.Length > 0 ? [$"A VPN is on ({_vpn}). It can hide this PC from your network. Turn it off, or allow the local network in its settings."] : [];

    /// <summary>What does not work with one device, the most important first.</summary>
    public IReadOnlyList<Problem> For(Device device)
    {
        List<Problem> found = [];
        if (device.IsPaused)
        {
            found.Add(new($"paused {device.Id}", $"You disconnected {device.Name}", "It stays disconnected until you connect it again.", [],
                [new("Connect", () => _hub.SetPaused(device, false))]));
        }
        else if (!device.IsConnected) found.Add(NotConnected(device));
        else
        {
            if (IsUnsteady(device)) found.Add(Unsteady(device));
            FindSlowWays(device, found);
            FindMissing(device, found);
        }
        AddTurnedOff(device, found);
        found.RemoveAll(p => _hidden.Contains(p.Id));
        return found;
    }

    private Problem NotConnected(Device device) => new($"away {device.Id}", $"{device.Name} is not connected",
        "It connects by itself as soon as both devices can reach each other.",
        [
            .. _isOnline ? Array.Empty<string>() : ["This PC is not connected to a network."],
            .. _help.AllowInFirewall is null ? Array.Empty<string>() : ["The firewall of this PC does not let EcoLink receive connections."],
            .. VpnCause,
            "The devices are in different networks. Use the same Wi-Fi, or the hotspot of one of them.",
            "It is a guest Wi-Fi, which keeps devices apart. Use another network or a hotspot.",
            IsMobile(device) ? "Android closed EcoLink to save battery. Open it there, and allow it to run in the background in its settings."
                : "It is switched off or asleep, or EcoLink does not run there.",
        ],
        [new($"Call {device.Name}", () => _hub.WakeAsync(device)), .. Some(_help.AllowInFirewall, _isOnline ? null : _help.OpenNetworkSettings, _help.TurnOnBluetooth)]);

    private void FindSlowWays(Device device, List<Problem> found)
    {
        // A short break is no reason to push the page down.
        if (device is { IsUnsure: true, IsLost: false })
        {
            found.Add(new($"silent {device.Id}", $"{device.Name} does not answer at the moment", "The connection is still open.",
                ["The Wi-Fi is weak or changes.", "The device just went to sleep."], [new($"Call {device.Name}", () => _hub.WakeAsync(device))]));
        }
        if (device.IsOnBluetooth || device.Through.Length > 0)
        {
            found.Add(new($"way {device.Id}", device.IsOnBluetooth ? $"{device.Name} is only connected over Bluetooth" : $"{device.Name} is connected through {device.Through}",
                device.IsOnBluetooth ? "Messages, calls, the clipboard and compressed sound work. Live pictures and large files need Wi-Fi." : "Everything works, but more slowly. EcoLink changes to a direct way as soon as there is one.",
                [$"Wi-Fi is off on {device.Name} or on this PC.", "The devices are in different networks, or a guest Wi-Fi keeps them apart.", .. VpnCause],
                Some(_help.AllowInFirewall, _help.OpenNetworkSettings)));
        }
        else if (IsSlow(device))
        {
            found.Add(new($"slow {device.Id}", $"{device.Name} answers slowly", $"About {_latency[device]:0} ms. Mirroring and sound may stutter.",
                ["The Wi-Fi is weak or busy. Go nearer to the router, or use its 5 GHz network.", "The device saves battery.", .. VpnCause], []));
        }
    }

    private void FindMissing(Device device, List<Problem> found)
    {
        if (device.Kind != DeviceKind.Phone) return;
        const string turnedOff = "The feature is turned off in EcoLink there.";
        void Missing(string group, string feature, string title, string text, string[] causes, params Fix[] fixes)
        {
            if (_hub.Uses(group) && !device.Features.Contains(feature)) found.Add(new($"{feature} {device.Id}", title, text, [.. causes, turnedOff], fixes));
        }
        Missing("calls", "calls", $"Calls of {device.Name} are not available here", $"Open the settings of EcoLink on {device.Name} and allow calls.",
            ["The permission for calls or contacts was not given yet."],
            device.CanBeAskedForCalls ? [new($"Ask on {device.Name}", () => _hub.Call(device, "ask"))] : []);
        Missing("sms", "sms", $"Text messages of {device.Name} are not available here", $"Open the settings of EcoLink on {device.Name} and allow text messages.",
            ["The permission for SMS was not given yet.", "It is the edition from the Play Store, which may not read text messages."]);
        Missing("notifications", "notifications", $"Notifications of {device.Name} are not shown here", $"Open the settings of EcoLink on {device.Name} and allow notifications.",
            ["Android asks for this permission on a page of its own."]);
        if (device.Features.Contains("screen"))
        {
            Missing("screen", "input", $"{device.Name} can be seen, but not controlled", $"Open the settings of EcoLink on {device.Name} and allow remote control.",
                ["The accessibility service of EcoLink is off. Android turns it off after some updates."]);
        }
        if (_hub.Uses("calls") && device.CanCallPeople && device.PhoneBook is { RecentCalls.Length: 0 })
        {
            found.Add(new($"history {device.Id}", $"The call history of {device.Name} is empty", $"If there are calls on it, open Settings > Calls > Recent calls in EcoLink on {device.Name}.",
                ["The permission for call logs was not given yet."], []));
        }
    }

    /// <summary>What the device could do if the user had not turned it off on this PC.</summary>
    private void AddTurnedOff(Device device, List<Problem> found)
    {
        var groups = FeatureGroups.All.Where(g => !_hub.Uses(g.Id) && device.Offers(g.Features)).ToList();
        if (groups.Count == 0) return;
        found.Add(new($"off {device.Id}", "Some features are turned off on this PC", $"{device.Name} offers them, but they are not used here: {string.Join(", ", groups.Select(g => g.Title))}.",
            [], [.. groups.Select(g => new Fix($"Turn on {char.ToLowerInvariant(g.Title[0])}{g.Title[1..]}", () => _hub.SetUses(g.Id, true)))]));
    }
}
