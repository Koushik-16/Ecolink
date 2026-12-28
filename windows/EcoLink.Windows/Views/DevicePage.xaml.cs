using System.Collections.Specialized;
using System.ComponentModel;
using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using Microsoft.Windows.Storage.Pickers;

namespace EcoLink.App.Views;

public sealed record DeviceControl(string Title, string Glyph, Action<FrameworkElement> Run);

public sealed class AppCard(AppInfo app, bool pinned)
{
    private ImageSource? _icon;

    public string Id => app.Id;
    public string Name => app.Name;
    public bool IsPinned => pinned;
    public string PinText => pinned ? "Unpin" : "Pin to the start";
    public bool IsSame(AppInfo other, bool isPinned) => app.Id == other.Id && app.Name == other.Name && pinned == isPinned && app.IconPng.AsSpan().SequenceEqual(other.IconPng);
    public bool HasIcon => app.IconPng.Length > 0;
    /// <summary>Decoded only for the apps that scroll into view.</summary>
    public ImageSource? Icon => _icon ??= HasIcon ? Pictures.FromBytes(app.IconPng, 88) : null;
}

/// <summary>Everything one device can do, in one place.</summary>
public sealed partial class DevicePage : Page
{
    private const uint IconSize = 96;
    private const int FewApps = 14;
    private const uint FewPhotos = 12;
    private List<AppCard> _apps = [];
    private bool _allApps;
    private readonly ShownList<AppCard> _shownApps = [];
    private readonly ShownList<DeviceControl> _controls = [];
    private bool _hasPhotos;
    /// <summary>Dragging the slider sends one change, when it rests.</summary>
    private readonly DispatcherTimer _volume = new() { Interval = TimeSpan.FromMilliseconds(200) };
    private bool _updating;

    public DevicePage()
    {
        InitializeComponent();
        WrapRow.MoveBelow(Header, MainActions, 690);
        AppList.ItemsSource = _shownApps;
        Controls.ItemsSource = _controls;
        _volume.Tick += (_, _) =>
        {
            _volume.Stop();
            App.Hub.Change(Device, "volume", $"{Volume.Value:0}");
        };
    }

    public Device Device { get; private set; } = null!;

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        Problems.Device = Device = (Device)e.Parameter;
        Bindings.Update();
        Device.PropertyChanged += OnDeviceChanged;
        App.Hub.Devices.CollectionChanged += OnDevicesChanged;
        AddPermission(DevicePermission.Notifications, "Show its notifications");
        AddPermission(DevicePermission.Clipboard, "Share the clipboard");
        AddPermission(DevicePermission.Ring, "Ring with a wake-up call");
        AddPermission(DevicePermission.Media, "See and control music, volume and sound output");
        AddPermission(DevicePermission.Control, "Control mouse and keyboard");
        AddPermission(DevicePermission.Commands, "Run the commands from the settings, such as Lock");
        AddPermission(DevicePermission.Camera, "Use the camera of this PC without asking");
        AddPermission(DevicePermission.Microphone, "Use the microphone of this PC without asking");
        App.Hub.PermissionChanged += OnPermissionChanged;
        ExplorerSwitch.IsOn = PhoneDrive.IsShown(Device);
        Update();
        ShowApps();
        LoadApps();
        LoadPhotos();
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        Device.PropertyChanged -= OnDeviceChanged;
        App.Hub.PermissionChanged -= OnPermissionChanged;
        App.Hub.Devices.CollectionChanged -= OnDevicesChanged;
    }

    private void OnDevicesChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        if (!App.Hub.Devices.Contains(Device)) App.Window.Open("devices");
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(Device.Apps):
                ShowApps();
                break;
            case nameof(Device.CanShowApps):
                ShowApps();
                LoadApps();
                break;
            case nameof(Device.CanBrowse):
                LoadPhotos();
                break;
            case nameof(Device.LatencyMs):
                ShowDetails();
                break;
            case nameof(Device.Features) or nameof(Device.IsConnected) or nameof(Device.HasPlayer):
                Update();
                break;
            case nameof(Device.Status):
                ShowSound();
                ShowSummary();
                break;
            case nameof(Device.IsPaused) or nameof(Device.IsOnBluetooth):
                ShowApps();
                break;
            case nameof(Device.StatusText) or nameof(Device.BatteryText) or nameof(Device.DetailText) or nameof(Device.TransferText):
                ShowSummary();
                break;
        }
    }

    private void Update()
    {
        ShowSummary();
        ShowSound();
        ShowExplorer();
        Player.Visibility = DevicesPage.If(Device.HasPlayer);
        List<(bool Possible, DeviceControl Control)> controls =
        [
            (Device.CanShareCamera, new("Camera", "\uE714", _ => StreamWindow.Request(Device, StreamKind.Camera))),
            (Device.CanShareAudio, new("Sound", "\uE767", at => new Flyout { Content = new SoundPanel(Device) }.ShowAt(at))),
            (Device.CanCallPeople, new("Call", "\uE717", _ => App.Window.Open("calls", Device))),
            (Device.CanText, new("Messages", "\uE8BD", _ => App.Window.Open("messages", Device))),
            (Device.CanBeAskedForCalls, new("Allow calls", "\uE717", _ => AskForCalls())),
            (Device.CanBrowse, new("Photos", "\uE8B9", _ => App.Window.Open("photos", Device))),
            (Device.CanBrowse, new("Files", "\uE8B7", _ => App.Window.BrowseFiles(Device))),
            (Device.CanReceiveFiles, new("Send files", "\uE898", _ => SendFiles())),
            (Device.Features.Contains("notifications"), new("Notifications", "\uE7E7", _ => App.Window.Open("notifications"))),
            (Device.Features.Contains("clipboard"), new("Clipboard", "\uE77F", _ => App.Window.Open("clipboard"))),
            (Device.CanTakePhotos, new("Take a photo", "\uE722", _ => TakePhoto())),
            (Device.CanOpenLinks, new("Open a link", "\uE71B", AskForLink)),
            (Device.CanBePinged, new("Ping", "\uE701", _ => App.Hub.Ping(Device))),
        ];
        // Only what differs changes, so nothing moves away under the mouse.
        _controls.Show(Device.IsConnected ? controls.Where(c => c.Possible).Select(c => c.Control).ToList() : []);
        ShowDetails();
    }

    private async void OnExplorer(object sender, RoutedEventArgs e)
    {
        if (ExplorerSwitch.IsOn == PhoneDrive.IsShown(Device)) return;
        ExplorerSwitch.IsEnabled = false;
        var problem = await PhoneDrive.ShowAsync(Device, ExplorerSwitch.IsOn);
        ExplorerSwitch.IsEnabled = true;
        if (problem is not null) Show(ExplorerSwitch.IsOn ? "Windows Explorer does not show the files" : "Some files are still there", problem);
        ShowExplorer();
    }

    private void OnOpenExplorer(object sender, RoutedEventArgs e) => FileActions.OpenFolder(PhoneDrive.FolderOf(Device));

    private void ShowExplorer()
    {
        // Still there to turn it off while the device is away.
        ExplorerCard.Visibility = DevicesPage.If(Device.CanBrowse || PhoneDrive.IsShown(Device));
        OpenExplorer.Visibility = DevicesPage.If(PhoneDrive.IsShown(Device));
    }

    private void ShowDetails()
    {
        Details.Text = string.Join('\n', new[]
        {
            Device.Model.Length > 0 ? $"Model: {Device.Model}" : "",
            Device.LatencyMs is { } ms ? $"Response time: {Math.Max(ms, 1)} ms" : "",
            $"Device ID: {Device.Id}",
        }.Where(t => t.Length > 0));
    }

    private void ShowSummary()
    {
        Summary.Text = string.Join(" · ", new[] { Device.StatusText, Device.BatteryText, Device.NetworkText, Device.DetailText }.Where(t => t.Length > 0));
        Moving.Text = Device.TransferText;
        Moving.Visibility = DevicesPage.IfText(Device.TransferText);
    }

    private void OnControl(object sender, RoutedEventArgs e) => ((DeviceControl)((FrameworkElement)sender).Tag).Run((FrameworkElement)sender);

    private void OnMirror(object sender, RoutedEventArgs e) => StreamWindow.Request(Device, StreamKind.Screen);

    private void AskForCalls()
    {
        App.Hub.Call(Device, "ask");
        Show($"Look at {Device.Name}", "Allow calls there. This page changes by itself.");
    }

    private void TakePhoto()
    {
        App.Hub.TakePhoto(Device);
        Show($"Look at {Device.Name}", "Take the photo there. It arrives here like any other file.");
    }

    private async void SendFiles()
    {
        var picker = new FileOpenPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        var files = await picker.PickMultipleFilesAsync();
        if (await App.Hub.Transfers.SendAsync(Device, files.Select(f => f.Path)) > 0) App.Window.Open("transfers");
    }

    /// <summary>A link that was just copied is the most likely one.</summary>
    private async void AskForLink(FrameworkElement at)
    {
        var box = new TextBox { Width = 320, PlaceholderText = "https://", Header = $"Open on {Device.Name}" };
        var button = new Button { Content = "Open", Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
        var note = new TextBlock { Style = (Style)Application.Current.Resources["SecondaryText"] };
        var flyout = new Flyout { Content = new StackPanel { Spacing = 8, Children = { box, button, note } } };
        button.Click += (_, _) =>
        {
            if (App.Hub.OpenLink(Device, box.Text)) flyout.Hide();
            else note.Text = "This is not a web address.";
        };
        flyout.ShowAt(at);
        try
        {
            var copied = Windows.ApplicationModel.DataTransfer.Clipboard.GetContent();
            if (!copied.Contains(Windows.ApplicationModel.DataTransfer.StandardDataFormats.Text)) return;
            var text = (await copied.GetTextAsync()).Trim();
            if (box.Text.Length == 0 && text.Length < 2000 && text.StartsWith("http", StringComparison.OrdinalIgnoreCase)) box.Text = text;
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // Another program is using the clipboard.
        }
    }

    // ---- Sound -------------------------------------------------------------

    private void ShowSound()
    {
        SoundSettings.Visibility = DevicesPage.If(Device.CanSetSound);
        if (Device.Status is not { } status) return;
        _updating = true;
        Ringer.SelectedItem = Ringer.Items.Cast<ComboBoxItem>().FirstOrDefault(i => (string)i.Tag == status.Ringer);
        if (status.VolumePercent is { } volume && !_volume.IsEnabled) Volume.Value = volume;
        DoNotDisturb.IsOn = status.DoNotDisturb;
        DoNotDisturb.Visibility = DevicesPage.If(Device.CanSetDoNotDisturb);
        _updating = false;
    }

    private void OnRinger(object sender, SelectionChangedEventArgs e)
    {
        if (!_updating && Ringer.SelectedItem is ComboBoxItem item) App.Hub.Change(Device, "ringer", (string)item.Tag);
    }

    private void OnVolume(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_updating) return;
        _volume.Stop();
        _volume.Start();
    }

    private void OnDoNotDisturb(object sender, RoutedEventArgs e)
    {
        if (!_updating) App.Hub.Change(Device, "do_not_disturb", DoNotDisturb.IsOn ? "on" : "off");
    }

    // ---- Apps --------------------------------------------------------------

    private void LoadApps()
    {
        // More than a hundred pictures: not every time this page opens.
        if (Device.CanShowApps && (Device.Apps is null || DateTime.UtcNow - Device.AppsAt > TimeSpan.FromMinutes(10))) App.Hub.RequestApps(Device, IconSize);
    }

    private void ShowApps()
    {
        var pinned = Pinned;
        _apps = Device.CanShowApps
            ? (Device.Apps ?? []).Select(a => CardOf(a, pinned.Contains(a.Id))).OrderByDescending(a => a.IsPinned).ToList()
            : [];
        Search.Visibility = Reload.Visibility = DevicesPage.If(Device.CanShowApps);
        AppsNote.Text = Device switch
        {
            { IsPaused: true } => $"You disconnected {Device.Name}. Press Connect to use it again.",
            { IsConnected: false } => $"{Device.Name} is not connected. Open EcoLink on it. Both devices must be on the same network or hotspot and have EcoLink 0.2 or newer.",
            { IsOnBluetooth: true } => $"{Device.Name} is only connected over Bluetooth. Its apps need Wi-Fi.",
            { CanShowApps: false } => $"To see the apps, open the settings of EcoLink on {Device.Name} and allow opening apps (Android calls it \"Display over other apps\").",
            { Apps: null } => "Loading the apps…",
            _ => $"Click an app to open it on {Device.Name} and mirror it here. Right-click one to pin it.",
        };
        Filter();
    }

    /// <summary>The same card again if nothing changed, so that its picture stays.</summary>
    private AppCard CardOf(AppInfo app, bool pinned) => _apps.FirstOrDefault(c => c.IsSame(app, pinned)) ?? new AppCard(app, pinned);

    private void Filter()
    {
        var text = Search.Text.Trim();
        var found = _apps.Where(a => a.Name.Contains(text, StringComparison.CurrentCultureIgnoreCase)).ToList();
        // A phone has often more than 100 apps, which would hide everything below them.
        var few = !_allApps && text.Length == 0 && found.Count > FewApps;
        _shownApps.Show(few ? found.Take(Math.Max(FewApps, found.Count(a => a.IsPinned))).ToList() : found);
        AllApps.Content = few ? $"Show all {found.Count} apps" : "Show fewer apps";
        AllApps.Visibility = DevicesPage.If(few || (_allApps && text.Length == 0 && found.Count > FewApps));
    }

    private void OnAllApps(object sender, RoutedEventArgs e)
    {
        _allApps = !_allApps;
        Filter();
    }

    private string PinSetting => $"pinned_apps.{Device.Id}";
    private HashSet<string> Pinned => [.. (App.Hub.GetSetting(PinSetting) ?? "").Split('\n', StringSplitOptions.RemoveEmptyEntries)];

    private void OnPin(object sender, RoutedEventArgs e)
    {
        var app = (AppCard)((FrameworkElement)sender).Tag;
        var pinned = Pinned;
        if (!pinned.Remove(app.Id)) pinned.Add(app.Id);
        App.Hub.SetSetting(PinSetting, string.Join('\n', pinned));
        ShowApps();
    }

    private void OnSearch(object sender, TextChangedEventArgs e) => Filter();
    private void OnReload(object sender, RoutedEventArgs e) => App.Hub.RequestApps(Device, IconSize);

    private void OnApp(object sender, RoutedEventArgs e)
    {
        var app = (AppCard)((FrameworkElement)sender).Tag;
        App.Hub.OpenApp(Device, app.Id);
        if (Device.CanMirror) StreamWindow.Request(Device, StreamKind.Screen, app.Name);
        else Show($"{app.Name} was opened on {Device.Name}", "Allow screen sharing there to see it on this PC.");
    }

    // ---- Photos and files --------------------------------------------------

    private async void LoadPhotos()
    {
        if (!Device.CanBrowse)
        {
            PhotosSection.Visibility = Visibility.Collapsed;
            _hasPhotos = false;
            return;
        }
        if (_hasPhotos) return;
        _hasPhotos = true;
        var photos = await RemoteFolder.LoadFirstAsync(Device, PhotosPage.Folder, FewPhotos);
        Photos.ItemsSource = photos;
        PhotosSection.Visibility = DevicesPage.If(photos.Count > 0);
    }

    private void OnPhoto(object sender, RoutedEventArgs e) =>
        App.Window.Open("photos", new PhotoTarget(Device, ((RemoteFile)((FrameworkElement)sender).Tag).Entry.Id));

    private void OnAllPhotos(object sender, RoutedEventArgs e) => App.Window.Open("photos", Device);

    private void OnDragOver(object sender, DragEventArgs e) => DevicesPage.AcceptFiles(Device, e);
    private async void OnDrop(object sender, DragEventArgs e) => await DevicesPage.SendDroppedAsync(Device, e);

    // ---- Everything else ---------------------------------------------------

    private void AddPermission(DevicePermission permission, string text)
    {
        var box = new CheckBox { Content = text, IsChecked = App.Hub.IsAllowed(Device, permission) };
        box.Click += (_, _) => App.Hub.SetAllowed(Device, permission, box.IsChecked == true);
        box.Tag = permission;
        Permissions.Children.Add(box);
    }

    /// <summary>It can also be answered in a notification.</summary>
    private void OnPermissionChanged(Device device, DevicePermission permission)
    {
        if (device == Device && Permissions.Children.OfType<CheckBox>().FirstOrDefault(b => (DevicePermission)b.Tag == permission) is { } box) box.IsChecked = App.Hub.IsAllowed(device, permission);
    }

    private void Show(string title, string text) => (Info.Title, Info.Message, Info.IsOpen) = (title, text, true);

    private void OnConnection(object sender, RoutedEventArgs e) => App.Hub.SetPaused(Device, !Device.IsPaused);

    private async void OnWake(object sender, RoutedEventArgs e)
    {
        Info.IsOpen = false;
        if (await DevicesPage.WakeAsync(Device) is { } problem) Show($"{Device.Name} did not answer", problem);
    }

    private async void OnRemove(object sender, RoutedEventArgs e) => await DevicesPage.RemoveAsync(Device, XamlRoot);
}
