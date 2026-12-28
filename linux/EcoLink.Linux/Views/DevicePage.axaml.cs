using Avalonia.Controls;
using Avalonia.Controls.Primitives;
using Avalonia.Interactivity;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

public sealed class AppCard(AppInfo app)
{
    private Bitmap? _icon;

    public AppInfo App => app;
    public string Name => app.Name;
    /// <summary>Decoded only when it is shown.</summary>
    public Bitmap? Icon => _icon ??= Ui.PictureOf(app.IconPng, 88);
}

/// <summary>Everything one device can do, in one place.</summary>
public sealed partial class DevicePage : PageView
{
    private const uint IconSize = 96;
    private const int FewApps = 24;

    private static readonly (DevicePermission Permission, string Text)[] AllPermissions =
    [
        (DevicePermission.Notifications, "Show its notifications"), (DevicePermission.Clipboard, "Share the clipboard"),
        (DevicePermission.Ring, "Ring with a wake-up call"), (DevicePermission.Media, "See and control music, volume and sound output"),
        (DevicePermission.Control, "Control mouse and keyboard"), (DevicePermission.Commands, "Run the commands from the settings, such as Lock"),
        (DevicePermission.Camera, "Use the camera without asking"), (DevicePermission.Microphone, "Use the microphone without asking"),
    ];

    /// <summary>Dragging the slider sends one change, when it rests.</summary>
    private readonly DispatcherTimer _volume = new() { Interval = TimeSpan.FromMilliseconds(200) };
    private readonly ShownList<AppCard> _shownApps = [];
    private Device _device = null!;
    private List<AppCard> _apps = [];
    private IReadOnlyList<AppInfo>? _loaded;
    private bool _allApps, _updating;
    private string _controls = "";

    public DevicePage()
    {
        InitializeComponent();
        Apps.ItemsSource = _shownApps;
        _volume.Tick += (_, _) =>
        {
            _volume.Stop();
            Hub.Change(_device, "volume", $"{Volume.Value:0}");
        };
        Ui.AcceptFiles(this, () => _device);
    }

    public override void Open(object? target)
    {
        if (target is not Device device || device == _device) return;
        DataContext = Problems.Device = _device = device;
        (_loaded, _apps, _allApps, _controls) = (null, [], false, "");
        Search.Text = "";
        UpdateSoon();
    }

    protected override void Start() => Hub.PermissionChanged += OnPermissionChanged;
    protected override void Stop() => Hub.PermissionChanged -= OnPermissionChanged;

    protected override bool Follows(Device device, string? property) => device == _device;

    protected override void Update()
    {
        if (!Hub.Devices.Contains(_device))
        {
            App.Window.Open("devices");
            return;
        }
        Summary.Text = string.Join(" · ", new[] { _device.BatteryText, _device.NetworkText, _device.DetailText }.Where(t => t.Length > 0));
        Details.Text = string.Join('\n', new[]
        {
            _device.Model.Length > 0 ? $"Model: {_device.Model}" : "",
            _device.LatencyMs is { } ms ? $"Response time: {Math.Max(ms, 1)} ms" : "",
            $"Device ID: {_device.Id}",
        }.Where(t => t.Length > 0));
        ShowControls();
        ShowSound();
        ShowApps();
        ShowPermissions();
    }

    // ---- Controls ----------------------------------------------------------

    private void ShowControls()
    {
        (bool Possible, string Title, string Icon, Action<Control> Run)[] all =
        [
            (_device.CanShareCamera, "Camera", "Video", _ => StreamWindow.Request(_device, StreamKind.Camera)),
            (_device.CanShareAudio || _device.Features.Contains("speaker"), "Sound", "Speaker", at => new Flyout { Content = new SoundPanel(_device) }.ShowAt(at)),
            (_device.CanCallPeople, "Phone calls", "Call", _ => App.Window.Open("calls", _device)),
            (_device.CanText, "Messages", "Chat", _ => App.Window.Open("messages", _device)),
            (_device.CanBrowse, "Files", "Folder", _ => App.Window.Open("files", _device)),
            (_device.CanReceiveFiles, "Send files", "Upload", async _ => await Ui.PickAndSendAsync(_device)),
            (_device.Features.Contains("notifications"), "Notifications", "Bell", _ => App.Window.Open("notifications")),
            (_device.Features.Contains("clipboard"), "Clipboard", "Clipboard", _ => App.Window.Open("clipboard")),
            (_device.CanTakePhotos, "Take a photo", "Camera", _ => TakePhoto()),
            (_device.CanOpenLinks, "Open a link", "Open", _ => AskForLink()),
            (_device.CanBePinged, "Ping", "Bell", _ => Hub.Ping(_device)),
        ];
        var possible = _device.IsConnected ? all.Where(c => c.Possible).ToList() : [];
        var titles = string.Join('|', possible.Select(c => c.Title));
        if (titles == _controls) return;
        _controls = titles;
        Controls.Children.Clear();
        foreach (var (_, title, icon, run) in possible)
        {
            var button = new Button
            {
                Classes = { "tile" },
                Content = new StackPanel { Spacing = 8, VerticalAlignment = Avalonia.Layout.VerticalAlignment.Center, Children = { Ui.Icon(icon, 22), new TextBlock { Text = title, FontSize = 12 } } },
            };
            Avalonia.Automation.AutomationProperties.SetName(button, title);
            button.Click += (_, _) => run(button);
            Controls.Children.Add(button);
        }
    }

    private void TakePhoto()
    {
        Hub.TakePhoto(_device);
        App.Window.ShowDialog($"Look at {_device.Name}", Ui.Text("Take the photo there. It arrives here like any other file."), null, ("OK", null));
    }

    private void AskForLink()
    {
        var box = new TextBox { PlaceholderText = "https://" };
        var note = Ui.Text("", "secondary");
        App.Window.ShowDialog($"Open on {_device.Name}", new StackPanel { Spacing = 8, Children = { box, note } }, null, ("Open", () =>
        {
            if (Hub.OpenLink(_device, box.Text ?? "")) return false;
            note.Text = "This is not a web address.";
            return true;
        }), ("Cancel", null));
        box.Focus();
    }

    private void OnBack(object? sender, RoutedEventArgs e) => App.Window.Open("devices");
    private void OnMirror(object? sender, RoutedEventArgs e) => StreamWindow.Request(_device, StreamKind.Screen);
    private void OnConnection(object? sender, RoutedEventArgs e) => Hub.SetPaused(_device, !_device.IsPaused);
    private async void OnRing(object? sender, RoutedEventArgs e) => await Hub.WakeAsync(_device);
    private void OnPlayer(object? sender, RoutedEventArgs e) => Hub.Play(_device, (string)((Control)sender!).Tag!);

    private void OnRemove(object? sender, RoutedEventArgs e) => App.Window.Ask($"Remove {_device.Name}?",
        "It will no longer connect to this PC. To use it again, pair it with a new QR code.", "Remove", () => Hub.Remove(_device));

    // ---- Sound -------------------------------------------------------------

    private void ShowSound()
    {
        SoundCard.IsVisible = _device.CanSetSound && _device.Status is { VolumePercent: not null };
        if (_device.Status is not { } status) return;
        _updating = true;
        Ringer.SelectedItem = Ringer.Items.OfType<ComboBoxItem>().FirstOrDefault(i => (string?)i.Tag == status.Ringer);
        if (status.VolumePercent is { } volume && !_volume.IsEnabled) Volume.Value = volume;
        Quiet.IsChecked = status.DoNotDisturb;
        _updating = false;
    }

    private void OnRinger(object? sender, SelectionChangedEventArgs e)
    {
        if (!_updating && Ringer.SelectedItem is ComboBoxItem { Tag: string value }) Hub.Change(_device, "ringer", value);
    }

    private void OnVolume(object? sender, RangeBaseValueChangedEventArgs e)
    {
        if (_updating) return;
        _volume.Stop();
        _volume.Start();
    }

    private void OnQuiet(object? sender, RoutedEventArgs e)
    {
        if (!_updating) Hub.Change(_device, "do_not_disturb", Quiet.IsChecked == true ? "on" : "off");
    }

    // ---- Apps --------------------------------------------------------------

    private void ShowApps()
    {
        AppsPart.IsVisible = _device.CanShowApps;
        if (!_device.CanShowApps) return;
        // More than a hundred pictures: not every time this page opens.
        if (_device.Apps is null) Hub.RequestApps(_device, IconSize);
        if (_device.Apps == _loaded) return;
        _loaded = _device.Apps;
        _apps = (_loaded ?? []).Select(a => new AppCard(a)).ToList();
        Filter();
    }

    private void Filter()
    {
        var text = (Search.Text ?? "").Trim();
        var found = _apps.Where(a => a.Name.Contains(text, StringComparison.CurrentCultureIgnoreCase)).ToList();
        var few = !_allApps && text.Length == 0 && found.Count > FewApps;
        _shownApps.Show(few ? found.Take(FewApps).ToList() : found);
        AllApps.Content = few ? $"Show all {found.Count} apps" : "Show fewer apps";
        AllApps.IsVisible = text.Length == 0 && found.Count > FewApps;
    }

    private void OnSearch(object? sender, TextChangedEventArgs e) => Filter();
    private void OnReload(object? sender, RoutedEventArgs e) => Hub.RequestApps(_device, IconSize);

    private void OnAllApps(object? sender, RoutedEventArgs e)
    {
        _allApps = !_allApps;
        Filter();
    }

    private void OnApp(object? sender, RoutedEventArgs e)
    {
        var app = ((AppCard)((Control)sender!).DataContext!).App;
        Hub.OpenApp(_device, app.Id);
        if (_device.CanMirror) StreamWindow.Request(_device, StreamKind.Screen, app.Name);
    }

    // ---- Permissions -------------------------------------------------------

    private void ShowPermissions()
    {
        if (Permissions.Tag == _device) return;
        Permissions.Tag = _device;
        Permissions.Children.Clear();
        foreach (var (permission, text) in AllPermissions)
        {
            var box = new CheckBox { Content = text, IsChecked = Hub.IsAllowed(_device, permission), Tag = permission };
            box.Click += (_, _) => Hub.SetAllowed(_device, permission, box.IsChecked == true);
            Permissions.Children.Add(box);
        }
    }

    /// <summary>It can also be answered in a notification.</summary>
    private void OnPermissionChanged(Device device, DevicePermission permission)
    {
        if (device != _device) return;
        foreach (var box in Permissions.Children.OfType<CheckBox>().Where(b => permission.Equals(b.Tag))) box.IsChecked = Hub.IsAllowed(device, permission);
    }
}
