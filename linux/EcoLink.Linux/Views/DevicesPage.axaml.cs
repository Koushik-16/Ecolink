using Avalonia.Controls;
using Avalonia.Interactivity;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

public sealed partial class DevicesPage : PageView
{
    public DevicesPage()
    {
        InitializeComponent();
        List.ItemsSource = Hub.Devices;
    }

    protected override void Start()
    {
        Hub.Transfers.Changed += UpdateSoon;
        Hub.Sync.Changed += UpdateSoon;
    }

    protected override void Stop()
    {
        Hub.Transfers.Changed -= UpdateSoon;
        Hub.Sync.Changed -= UpdateSoon;
    }

    protected override bool Follows(Device device, string? property) =>
        property is nameof(Device.IsConnected) or nameof(Device.IsOnBluetooth) or nameof(Device.Through) or nameof(Device.SendsStream) or nameof(Device.Label) or nameof(Device.StatusText);

    protected override void Update()
    {
        Empty.IsVisible = Hub.Devices.Count == 0;
        Map.Show(ConnectionMap.Build(Hub));
    }

    private static Device DeviceOf(object? sender) => (Device)((Control)sender!).DataContext!;

    private void OnCardLoaded(object? sender, RoutedEventArgs e)
    {
        var card = (Control)sender!;
        Ui.AcceptFiles(card, () => card.DataContext as Device);
    }

    private void OnPair(object? sender, RoutedEventArgs e) => PairPanel.Show();
    private void OnOpen(object? sender, RoutedEventArgs e) => App.Window.OpenDevice(DeviceOf(sender));
    private void OnMirror(object? sender, RoutedEventArgs e) => StreamWindow.Request(DeviceOf(sender), StreamKind.Screen);
    private void OnBrowse(object? sender, RoutedEventArgs e) => App.Window.Open("files", DeviceOf(sender));
    private async void OnSend(object? sender, RoutedEventArgs e) => await Ui.PickAndSendAsync(DeviceOf(sender));
    private async void OnCall(object? sender, RoutedEventArgs e) => await CallAsync(DeviceOf(sender));

    private void OnConnection(object? sender, RoutedEventArgs e)
    {
        var device = DeviceOf(sender);
        Hub.SetPaused(device, !device.IsPaused);
    }

    /// <summary>Lets the device ring, and says why it may not.</summary>
    internal static async Task CallAsync(Device device)
    {
        if (await Hub.WakeAsync(device)) return;
        App.Window.OpenDevice(device);
    }
}
