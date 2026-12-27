using System.Collections.ObjectModel;
using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using CommunityToolkit.Mvvm.ComponentModel;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

public sealed partial class RemoteItem(FileEntry entry) : ObservableObject
{
    public FileEntry Entry => entry;
    public string Name => entry.Name;
    public bool IsFolder => entry.IsFolder;
    public string Detail => entry.IsFolder ? "" : Format.Size(entry.Size);
    public bool HasPicture => entry.MimeType.StartsWith("image/") || entry.MimeType.StartsWith("video/");
    public Geometry? Icon => Ui.Shape(entry.IsFolder ? "Folder"
        : entry.MimeType.Split('/')[0] switch { "image" => "Picture", "video" => "Video", "audio" => "Music", _ => "File" });

    [ObservableProperty]
    public partial Bitmap? Picture { get; set; }
}

/// <summary>Photos, videos and files that the devices share.</summary>
public sealed partial class FilesPage : PageView
{
    private const uint PageSize = 60, PictureSize = 240;
    private const int PicturesAtOnce = 4;

    private readonly ObservableCollection<RemoteItem> _items = [];
    private readonly List<(string Id, string Name)> _path = [];
    private readonly SemaphoreSlim _pictures = new(PicturesAtOnce);
    private List<Device> _devices = [];
    private Device? _device;
    private bool _updating, _hasMore, _loading;
    /// <summary>What was asked before for another folder is ignored.</summary>
    private int _version;

    public FilesPage()
    {
        InitializeComponent();
        List.ItemsSource = _items;
        Synced.ItemsSource = Hub.Sync.Folders;
        Synced.ItemTemplate = new Avalonia.Controls.Templates.FuncDataTemplate<SyncedFolder>((folder, _) => folder is null ? null : CardOf(folder));
        Ui.AcceptFiles(this, () => _device);
    }

    public override void Open(object? target)
    {
        if (target is not Device device) return;
        _device = device;
        _path.Clear();
        UpdateSoon();
        Load();
    }

    protected override bool Follows(Device device, string? property) => property is nameof(Device.CanBrowse);

    protected override void Update()
    {
        _updating = true;
        _devices = Hub.Devices.Where(d => d.CanBrowse).ToList();
        var before = _device;
        if (_device is null || !_devices.Contains(_device)) _device = _devices.FirstOrDefault();
        Devices.ItemsSource = _devices.Select(d => d.Label).ToList();
        Devices.SelectedIndex = _device is null ? -1 : _devices.IndexOf(_device);
        _updating = false;
        if (_device == before && _items.Count > 0) return;
        if (_device != before) _path.Clear();
        Load();
    }

    private void OnDevice(object? sender, SelectionChangedEventArgs e)
    {
        if (_updating || Devices.SelectedIndex < 0) return;
        _device = _devices[Devices.SelectedIndex];
        _path.Clear();
        Load();
    }

    private void Load()
    {
        _version++;
        _items.Clear();
        (_loading, _hasMore) = (false, true);
        Place.Text = _path.Count == 0 ? _device?.Label ?? "" : string.Join("  ›  ", _path.Select(p => p.Name));
        UpButton.IsEnabled = SyncButton.IsEnabled = _path.Count > 0;
        LoadMore();
    }

    private async void LoadMore()
    {
        if (_loading || !_hasMore) return;
        if (_device is not { CanBrowse: true } device)
        {
            Note.Text = "No connected device shares its files. Choose the folders in EcoLink on the device.";
            return;
        }
        var version = _version;
        _loading = true;
        if (_items.Count == 0) Note.Text = "Loading…";
        try
        {
            var page = await Hub.BrowseAsync(device, _path is [.., var last] ? last.Id : "", (uint)_items.Count, PageSize);
            if (version != _version) return;
            foreach (var entry in page.Entries)
            {
                var item = new RemoteItem(entry);
                _items.Add(item);
                if (item.HasPicture) LoadPicture(device, item, version);
            }
            _hasMore = page.HasMore;
            Note.Text = _items.Count == 0 ? "This folder is empty." : "Click a file to save it on this PC. Right-click for more.";
        }
        catch (CoreException e)
        {
            if (version == _version) Note.Text = $"{device.Name} did not answer. {e.Message}";
        }
        finally
        {
            if (version == _version) _loading = false;
        }
    }

    private async void LoadPicture(Device device, RemoteItem item, int version)
    {
        await _pictures.WaitAsync();
        try
        {
            if (version != _version) return;
            var bytes = await Hub.ThumbnailAsync(device, item.Entry.Id, PictureSize);
            var picture = await Task.Run(() => Ui.PictureOf(bytes, (int)PictureSize));
            if (version == _version) item.Picture = picture;
        }
        catch (CoreException)
        {
            // Then its symbol stays.
        }
        finally
        {
            _pictures.Release();
        }
    }

    private void OnScrolled(object? sender, ScrollChangedEventArgs e)
    {
        if (Scroll.Offset.Y + Scroll.Viewport.Height > Scroll.Extent.Height - 400 && _items.Count > 0) LoadMore();
    }

    private static RemoteItem ItemOf(object? sender) => (RemoteItem)((Control)sender!).DataContext!;

    private void OnItem(object? sender, RoutedEventArgs e)
    {
        var item = ItemOf(sender);
        if (item.IsFolder)
        {
            _path.Add((item.Entry.Id, item.Name));
            Load();
        }
        else Save(item);
    }

    private void OnSave(object? sender, RoutedEventArgs e) => Save(ItemOf(sender));

    /// <summary>The file arrives like any other; the notification can open it.</summary>
    private async void Save(RemoteItem item)
    {
        if (_device is not { } device) return;
        try
        {
            await Hub.FetchAsync(device, item.Entry.Id);
            Note.Text = $"{item.Name} is on its way. You find it under Transfers.";
        }
        catch (CoreException e)
        {
            Note.Text = $"{item.Name} could not be fetched. {e.Message}";
        }
    }

    private void OnDelete(object? sender, RoutedEventArgs e)
    {
        var item = ItemOf(sender);
        if (_device is { } device) App.Window.Ask($"Delete {item.Name}?", $"It is deleted on {device.Name}, which may ask there first.", "Delete", async () =>
        {
            try
            {
                await Hub.DeleteAsync(device, item.Entry.Id);
                _items.Remove(item);
            }
            catch (CoreException problem)
            {
                Note.Text = $"{item.Name} was not deleted. {problem.Message}";
            }
        });
    }

    private void OnUp(object? sender, RoutedEventArgs e)
    {
        if (_path.Count == 0) return;
        _path.RemoveAt(_path.Count - 1);
        Load();
    }

    private void OnReload(object? sender, RoutedEventArgs e) => Load();
    private void OnDownloads(object? sender, RoutedEventArgs e) => Desktop.OpenFolder(Hub.DownloadFolder);

    // ---- Synced folders ----------------------------------------------------

    private async void OnSync(object? sender, RoutedEventArgs e)
    {
        if (_device is not { } device || _path is not [.., var remote]) return;
        if (await Ui.PickFolderAsync($"Folder on this PC for {remote.Name}") is not { } local) return;
        if (Hub.Sync.FindProblem(device, false, remote.Id, local) is { } problem) App.Window.ShowDialog("This folder cannot be used", Ui.Text(problem), null, ("Close", null));
        else Hub.Sync.AddFromDevice(device, remote.Id, remote.Name, local);
    }

    private static Border CardOf(SyncedFolder folder)
    {
        var status = Ui.Text(folder.Status, "secondary");
        folder.PropertyChanged += (_, _) => status.Text = folder.Status;
        var actions = new WrapPanel
        {
            Children =
            {
                Ui.Button("Open", () => Desktop.OpenFolder(folder.LocalPath)), Ui.Button("Check now", () => Hub.Sync.CheckNow(folder)),
                Ui.Button("Stop", () => App.Window.Ask($"Stop syncing {folder.Name}?", "The files stay on both devices.", "Stop", () => Hub.Sync.Remove(folder))),
            },
            ItemSpacing = 8,
        };
        var card = Ui.Card(folder.Name, folder.Direction, actions);
        ((StackPanel)((Grid)card.Child!).Children[0]).Children.Add(status);
        card.Margin = new(0, 0, 0, 8);
        return card;
    }
}
