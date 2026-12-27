using System.Collections.Specialized;
using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;
using Windows.ApplicationModel.DataTransfer;

namespace EcoLink.App.Views;

public sealed partial class DevicesPage : Page
{
    public DevicesPage()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            Hub.Devices.CollectionChanged += OnDevicesChanged;
            Hub.NetworkChanged += CheckFirewall;
            App.Window.Activated += OnWindowActivated;
            OnDevicesChanged(null, null);
            CheckFirewall();
        };
        Unloaded += (_, _) =>
        {
            Hub.Devices.CollectionChanged -= OnDevicesChanged;
            Hub.NetworkChanged -= CheckFirewall;
            App.Window.Activated -= OnWindowActivated;
        };
    }

    public DeviceHub Hub { get; } = App.Hub;

    public static string Glyph(DeviceKind kind) => kind switch
    {
        DeviceKind.Pc => "\uE977",
        DeviceKind.Tablet => "\uE70A",
        _ => "\uE8EA",
    };

    public static string BatteryLabel(string battery) => battery.Length == 0 ? "" : $"Battery {battery}";

    private void OnDevicesChanged(object? sender, NotifyCollectionChangedEventArgs? e) =>
        Empty.Visibility = Hub.Devices.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

    /// <summary>The user may have just answered the question from Windows Firewall.</summary>
    private void OnWindowActivated(object sender, WindowActivatedEventArgs e)
    {
        if (e.WindowActivationState != WindowActivationState.Deactivated) CheckFirewall();
    }

    private async void CheckFirewall()
    {
        // The package has its own firewall rule.
        var allowed = WindowsSettings.IsPackaged || await Task.Run(() => Firewall.Allows(Environment.ProcessPath!));
        // Not IsOpen: InfoBar can ignore a change that is made while the page is loading.
        FirewallBar.Visibility = allowed ? Visibility.Collapsed : Visibility.Visible;
    }

    private async void OnAllow(object sender, RoutedEventArgs e)
    {
        AllowButton.IsEnabled = false;
        await Firewall.AllowAsync(Environment.ProcessPath!);
        AllowButton.IsEnabled = true;
        CheckFirewall();
    }

    private async void OnPair(object sender, RoutedEventArgs e) =>
        await new PairDialog { XamlRoot = XamlRoot }.ShowAsync();

    private async void OnWake(object sender, RoutedEventArgs e)
    {
        var device = (Device)((FrameworkElement)sender).Tag;
        CallBar.IsOpen = false;
        if (await WakeAsync(device) is not { } problem) return;
        (CallBar.Title, CallBar.Message, CallBar.IsOpen) = ($"{device.Name} did not answer", problem, true);
    }

    /// <summary>Returns what may be wrong when the device does not answer.</summary>
    internal static async Task<string?> WakeAsync(Device device)
    {
        if (await App.Hub.WakeAsync(device)) return null;
        return await WakeBeacon.IsBluetoothOnAsync()
            ? "It may be switched off or too far away."
            : "Bluetooth is off on this PC. It is needed to call a device that is asleep.";
    }

    private static Device DeviceOf(object sender) => (Device)((FrameworkElement)sender).Tag;

    public static Visibility If(bool condition) => condition ? Visibility.Visible : Visibility.Collapsed;
    public static Visibility IfText(string text) => If(text.Length > 0);

    private async void OnSend(object sender, RoutedEventArgs e)
    {
        var device = DeviceOf(sender);
        var picker = new FileOpenPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        var files = await picker.PickMultipleFilesAsync();
        if (files.Count > 0) await SendAsync(device, files.Select(f => f.Path));
    }

    private void OnDragOver(object sender, DragEventArgs e) => AcceptFiles(DeviceOf(sender), e);
    private async void OnDrop(object sender, DragEventArgs e) => await SendDroppedAsync(DeviceOf(sender), e);

    public static void AcceptFiles(Device device, DragEventArgs e)
    {
        // Works for a device that is offline too: the files wait for it.
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        e.AcceptedOperation = DataPackageOperation.Copy;
        e.DragUIOverride.Caption = $"Send to {device.Name}";
    }

    public static async Task SendDroppedAsync(Device device, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        var items = await e.DataView.GetStorageItemsAsync();
        await SendAsync(device, items.Select(i => i.Path).Where(p => p.Length > 0));
    }

    private static async Task SendAsync(Device device, IEnumerable<string> paths)
    {
        if (await App.Hub.Transfers.SendAsync(device, paths) > 0) App.Window.Open("transfers");
    }

    private void OnMessages(object sender, RoutedEventArgs e) => App.Window.Open("messages");
    private void OnCalls(object sender, RoutedEventArgs e) => App.Window.Open("calls", DeviceOf(sender));
    private void OnBrowse(object sender, RoutedEventArgs e) => App.Window.BrowseFiles(DeviceOf(sender));
    private void OnScreen(object sender, RoutedEventArgs e) => StreamWindow.Request(DeviceOf(sender), StreamKind.Screen);
    private void OnCamera(object sender, RoutedEventArgs e) => StreamWindow.Request(DeviceOf(sender), StreamKind.Camera);
    private void OnSound(object sender, RoutedEventArgs e) =>
        new Flyout { Content = new SoundPanel(DeviceOf(sender)) }.ShowAt((FrameworkElement)sender);

    private void OnOpenDevice(object sender, RoutedEventArgs e) => App.Window.OpenDevice(DeviceOf(sender));

    private void OnConnection(object sender, RoutedEventArgs e) => App.Hub.SetPaused(DeviceOf(sender), !DeviceOf(sender).IsPaused);

    private async void OnRemove(object sender, RoutedEventArgs e) => await RemoveAsync(DeviceOf(sender), XamlRoot);

    /// <summary>Asks first.</summary>
    internal static async Task RemoveAsync(Device device, XamlRoot root)
    {
        var dialog = new ContentDialog
        {
            XamlRoot = root,
            Title = $"Remove {device.Name}?",
            Content = "It will no longer connect to this PC. To use it again, pair it with a new QR code.",
            PrimaryButtonText = "Remove",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close,
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary) App.Hub.Remove(device);
    }
}
