using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;

namespace EcoLink.App.Views;

public sealed partial class SyncDialog : ContentDialog
{
    private const uint MaxFolders = 100;
    private readonly bool _ready;
    private string _local = "";
    private bool _chosen;
    private int _version;

    public SyncDialog(Device? device)
    {
        InitializeComponent();
        var devices = App.Hub.Devices.Where(d => d.CanBrowse || d.CanReceiveFiles).ToList();
        Devices.ItemsSource = devices;
        _ready = true;
        Devices.SelectedItem = device is not null && devices.Contains(device) ? device : devices.FirstOrDefault();
        if (devices.Count == 0) Update();
    }

    private Device? Selected => (Device?)Devices.SelectedItem;
    private bool GoesToDevice => ToDevice.IsChecked == true;

    private async void OnDevice(object sender, SelectionChangedEventArgs e)
    {
        var version = ++_version;
        Remote.ItemsSource = null;
        if (Selected is { CanBrowse: true } device)
        {
            try
            {
                var page = await App.Hub.BrowseAsync(device, "", 0, MaxFolders);
                if (version != _version) return;
                Remote.ItemsSource = page.Entries.Where(f => f.IsFolder).Select(f => new FolderStep(f.Id, f.Name)).ToList();
                Remote.SelectedIndex = 0;
            }
            catch (CoreException)
            {
                // The list stays empty and the note explains it.
            }
        }
        if (version == _version) Update();
    }

    private void OnDirection(object sender, SelectionChangedEventArgs e)
    {
        (_local, _chosen) = ("", false);
        Update();
    }

    private void OnRemote(object sender, SelectionChangedEventArgs e) => Update();

    private async void OnChoose(object sender, RoutedEventArgs e)
    {
        var picker = new FolderPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        if (await picker.PickSingleFolderAsync() is not { } folder) return;
        (_local, _chosen) = (folder.Path, true);
        Update();
    }

    private void Update()
    {
        if (!_ready) return;
        Remote.Visibility = GoesToDevice ? Visibility.Collapsed : Visibility.Visible;
        var remote = (FolderStep?)Remote.SelectedItem;
        if (!GoesToDevice && !_chosen) _local = Selected is { } from && remote is not null ? WindowsSettings.DefaultSyncFolder(from.Name, remote.Name) : "";
        Local.Text = _local.Length > 0 ? _local : "Not chosen yet";
        var problem = Selected switch
        {
            null => "Connect a phone or tablet first.",
            { CanBrowse: false } d when !GoesToDevice => $"{d.Name} does not share its folders.",
            { CanReceiveFiles: false } d when GoesToDevice => $"{d.Name} does not accept files.",
            { } d when !GoesToDevice && remote is null => $"{d.Name} shares no folders. Choose them in EcoLink on the device.",
            { } d when _local.Length > 0 => App.Hub.Sync.FindProblem(d, GoesToDevice, remote?.Id ?? "", _local),
            _ => null,
        };
        Note.Text = problem ?? (GoesToDevice
            ? $"The files arrive in the EcoLink folder in Downloads on {Selected!.Name}. A changed file arrives as another copy."
            : "Files you change on this PC are never overwritten, and deleted files stay on the other side.");
        IsPrimaryButtonEnabled = problem is null && _local.Length > 0;
    }

    private void OnSync(ContentDialog sender, ContentDialogButtonClickEventArgs args)
    {
        if (Selected is not { } device) return;
        if (GoesToDevice) App.Hub.Sync.AddToDevice(device, _local);
        else if (Remote.SelectedItem is FolderStep remote) App.Hub.Sync.AddFromDevice(device, remote.Id, remote.Name, _local);
    }
}
