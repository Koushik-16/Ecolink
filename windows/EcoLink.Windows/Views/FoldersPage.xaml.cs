using System.Collections.ObjectModel;
using System.Collections.Specialized;
using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

public sealed record FolderCard(Device Device, FolderStep Step)
{
    public string Glyph => Step.Id switch { "images" => "\uE8B9", "videos" => "\uE714", "audio" => "\uE8D6", _ => "\uE8B7" };
}

/// <summary>The folders one device lets this PC look through.</summary>
public sealed partial class DeviceFolders(Device device) : ObservableObject
{
    private const uint MaxFolders = 100;
    private int _version;

    public Device Device { get; } = device;
    public ObservableCollection<FolderCard> Folders { get; } = [];

    [ObservableProperty]
    public partial string Message { get; private set; } = "";

    public async void Load()
    {
        var version = ++_version;
        if (!Device.CanBrowse)
        {
            Folders.Clear();
            Message = Device.IsConnected ? "This device does not share its folders." : "Not connected";
            return;
        }
        Message = "Loading…";
        try
        {
            var page = await App.Hub.BrowseAsync(Device, "", 0, MaxFolders);
            if (version != _version) return;
            Folders.Clear();
            foreach (var entry in page.Entries.Where(e => e.IsFolder)) Folders.Add(new FolderCard(Device, new FolderStep(entry.Id, entry.Name)));
            Message = Folders.Count == 0
                ? $"No folders are shared. Choose them in EcoLink on {Device.Name}."
                : $"Allow or add more folders in EcoLink on {Device.Name}.";
        }
        catch (CoreException)
        {
            if (version != _version) return;
            Folders.Clear();
            Message = $"{Device.Name} did not answer.";
        }
    }
}

public sealed partial class FoldersPage : Page
{
    private readonly ObservableCollection<DeviceFolders> _groups = [];

    public FoldersPage()
    {
        InitializeComponent();
        Groups.ItemsSource = _groups;
        Loaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged += OnDevicesChanged;
            Add(App.Hub.Devices);
        };
        Unloaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged -= OnDevicesChanged;
            Clear();
        };
    }

    private void OnDevicesChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        if (e.Action is not (NotifyCollectionChangedAction.Add or NotifyCollectionChangedAction.Remove))
        {
            Clear();
            Add(App.Hub.Devices);
            return;
        }
        // The other devices keep their folders and are not asked again.
        foreach (var group in _groups.Where(g => e.OldItems?.Contains(g.Device) == true).ToList())
        {
            group.Device.PropertyChanged -= OnDeviceChanged;
            _groups.Remove(group);
        }
        Add(e.NewItems?.Cast<Device>() ?? []);
    }

    private void Clear()
    {
        foreach (var group in _groups) group.Device.PropertyChanged -= OnDeviceChanged;
        _groups.Clear();
    }

    private void Add(IEnumerable<Device> devices)
    {
        foreach (var device in devices)
        {
            var group = new DeviceFolders(device);
            device.PropertyChanged += OnDeviceChanged;
            _groups.Add(group);
            group.Load();
        }
        Empty.Visibility = _groups.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(Device.CanBrowse)) _groups.FirstOrDefault(g => g.Device == sender)?.Load();
    }

    private void OnRefresh(object sender, RoutedEventArgs e)
    {
        foreach (var group in _groups) group.Load();
    }

    private void OnFolder(object sender, RoutedEventArgs e)
    {
        var card = (FolderCard)((FrameworkElement)sender).Tag;
        App.Window.BrowseFiles(card.Device, card.Step);
    }

    private void OnOpenDownloads(object sender, RoutedEventArgs e) => FileActions.OpenFolder(App.Hub.DownloadFolder);
}
