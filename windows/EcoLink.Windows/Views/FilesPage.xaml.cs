using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Data;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using Microsoft.Windows.Storage.Pickers;
using Windows.ApplicationModel.DataTransfer;
using Windows.Foundation;
using Windows.System;

namespace EcoLink.App.Views;

public sealed record FolderStep(string Id, string Name);

/// <summary>Where to start. Without a folder: at the top.</summary>
public sealed record FolderTarget(Device Device, FolderStep? Folder);

public sealed partial class RemoteFile(FileEntry entry) : ObservableObject
{
    public FileEntry Entry { get; } = entry;

    /// <summary>What a screen reader says.</summary>
    public override string ToString() => Entry.Name;

    [ObservableProperty]
    public partial ImageSource? Thumbnail { get; set; }

    /// <summary>For music, it is the cover.</summary>
    public bool HasThumbnail => Entry.MimeType.Split('/')[0] is "image" or "video" or "audio";

    public string Glyph => Entry switch
    {
        { IsFolder: true } => "\uE8B7",
        { MimeType: var m } when m.StartsWith("image/") => "\uE8B9",
        { MimeType: var m } when m.StartsWith("video/") => "\uE714",
        { MimeType: var m } when m.StartsWith("audio/") => "\uE8D6",
        _ => "\uE8A5",
    };

    public string Detail => Entry.IsFolder ? "" : Format.Size(Entry.Size);
}

/// <summary>Loads more files when the user scrolls down.</summary>
public sealed partial class RemoteFolder(Device device, string id, Action<Exception?> loaded)
    : ObservableCollection<RemoteFile>, ISupportIncrementalLoading
{
    private const uint PageSize = 100;
    /// <summary>The device creates thumbnails itself, so do not ask for all at once.</summary>
    private static readonly SemaphoreSlim Thumbnails = new(4);

    public bool HasMoreItems { get; private set; } = true;
    public bool IsClosed { get; set; }

    public IAsyncOperation<LoadMoreItemsResult> LoadMoreItemsAsync(uint count) => LoadAsync().AsAsyncOperation();

    /// <summary>Only the first files, or none if the device does not show them.</summary>
    public static async Task<IReadOnlyList<RemoteFile>> LoadFirstAsync(Device device, string id, uint count)
    {
        try
        {
            var page = await App.Hub.BrowseAsync(device, id, 0, count);
            var files = page.Entries.Where(e => !e.IsFolder).Select(e => new RemoteFile(e)).ToList();
            foreach (var file in files.Where(f => f.HasThumbnail)) LoadThumbnail(device, file, () => false);
            return files;
        }
        catch (CoreException)
        {
            return [];
        }
    }

    private async Task<LoadMoreItemsResult> LoadAsync()
    {
        try
        {
            var page = await App.Hub.BrowseAsync(device, id, (uint)Count, PageSize);
            if (IsClosed) return default;
            HasMoreItems = page.HasMore && page.Entries.Length > 0;
            foreach (var entry in page.Entries)
            {
                var file = new RemoteFile(entry);
                Add(file);
                if (file.HasThumbnail) LoadThumbnail(device, file, () => IsClosed);
            }
            loaded(null);
            return new LoadMoreItemsResult { Count = (uint)page.Entries.Length };
        }
        catch (CoreException e)
        {
            HasMoreItems = false;
            if (!IsClosed) loaded(e);
            return default;
        }
    }

    private static async void LoadThumbnail(Device device, RemoteFile file, Func<bool> isClosed)
    {
        await Thumbnails.WaitAsync();
        try
        {
            if (!isClosed()) file.Thumbnail = Pictures.FromBytes(await App.Hub.ThumbnailAsync(device, file.Entry.Id, 256), 240);
        }
        catch (CoreException)
        {
            // The symbol stays.
        }
        finally
        {
            Thumbnails.Release();
        }
    }
}

public sealed partial class FilesPage : Page
{
    private readonly ObservableCollection<FolderStep> _path = [];
    private Device _device = null!;
    private RemoteFolder? _folder;

    public FilesPage()
    {
        InitializeComponent();
        Steps.ItemsSource = _path;
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        (_device, var folder) = (FolderTarget)e.Parameter;
        _path.Add(new FolderStep("", _device.Name));
        if (folder is not null) _path.Add(folder);
        Open();
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        if (_folder is not null) _folder.IsClosed = true;
    }

    /// <summary>Returns false in the topmost folder.</summary>
    public bool GoUp()
    {
        if (_path.Count < 2 || _path[^2].Id.Length == 0) return false;
        _path.RemoveAt(_path.Count - 1);
        Open();
        return true;
    }

    private void Open()
    {
        if (_folder is not null) _folder.IsClosed = true;
        Message.IsOpen = false;
        Empty.Visibility = Visibility.Collapsed;
        Busy.IsActive = true;
        RemoteFolder? folder = null;
        folder = _folder = new RemoteFolder(_device, _path[^1].Id, error =>
        {
            Busy.IsActive = false;
            if (error is not null) Show(InfoBarSeverity.Error, "The folder cannot be shown", Explain(error));
            else if (folder!.Count == 0) Empty.Visibility = Visibility.Visible;
        });
        Files.ItemsSource = folder;
    }

    private string Explain(Exception error) => error switch
    {
        CoreException.File { reason: "not_allowed" } => $"{_device.Name} does not allow this. Check EcoLink's permissions on the device.",
        CoreException.File { reason: "not_found" } => "It does not exist any more.",
        CoreException.File { reason: "unsupported" } => $"{_device.Name} does not support this.",
        CoreException.File { reason: var reason } => reason,
        _ => $"{_device.Name} is not connected.",
    };

    private void Show(InfoBarSeverity severity, string title, string text)
    {
        (Message.Severity, Message.Title, Message.Message, Message.IsOpen) = (severity, title, text, true);
    }

    private List<RemoteFile> Selected => Files.SelectedItems.Cast<RemoteFile>().Where(f => !f.Entry.IsFolder).ToList();

    private void OnSelectionChanged(object sender, SelectionChangedEventArgs e) =>
        DownloadButton.IsEnabled = DeleteButton.IsEnabled = Selected.Count > 0;

    private void OnPathClicked(BreadcrumbBar sender, BreadcrumbBarItemClickedEventArgs e)
    {
        while (_path.Count > e.Index + 1) _path.RemoveAt(_path.Count - 1);
        Open();
    }

    private void OnDoubleTapped(object sender, DoubleTappedRoutedEventArgs e)
    {
        if ((e.OriginalSource as FrameworkElement)?.DataContext is RemoteFile file) Activate(file);
    }

    private void OnKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter && Files.SelectedItem is RemoteFile file) Activate(file);
        else if (e.Key == VirtualKey.Back && _path.Count > 1)
        {
            _path.RemoveAt(_path.Count - 1);
            Open();
        }
    }

    private async void Activate(RemoteFile file)
    {
        if (file.Entry.IsFolder)
        {
            _path.Add(new FolderStep(file.Entry.Id, file.Entry.Name));
            Open();
        }
        else await DownloadAsync([file]);
    }

    private async void OnDownload(object sender, RoutedEventArgs e) => await DownloadAsync(Selected);

    private async Task DownloadAsync(List<RemoteFile> files)
    {
        try
        {
            foreach (var file in files) await App.Hub.FetchAsync(_device, file.Entry.Id);
            Show(InfoBarSeverity.Success, files.Count == 1 ? $"{files[0].Entry.Name} is on its way" : $"{files.Count} files are on their way",
                "See the Transfers page.");
        }
        catch (CoreException error)
        {
            Show(InfoBarSeverity.Error, "The file cannot be copied", Explain(error));
        }
    }

    private async void OnDelete(object sender, RoutedEventArgs e)
    {
        var files = Selected;
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = files.Count == 1 ? $"Delete {files[0].Entry.Name}?" : $"Delete {files.Count} files?",
            Content = $"This deletes from {_device.Name} and cannot be undone here.",
            PrimaryButtonText = "Delete",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close,
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        try
        {
            foreach (var file in files)
            {
                await App.Hub.DeleteAsync(_device, file.Entry.Id);
                _folder?.Remove(file);
            }
        }
        catch (CoreException error)
        {
            Show(InfoBarSeverity.Error, "The file cannot be deleted", Explain(error));
        }
    }

    private void OnRefresh(object sender, RoutedEventArgs e) => Open();

    private async void OnSend(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        await SendAsync((await picker.PickMultipleFilesAsync()).Select(f => f.Path));
    }

    private void OnDragOver(object sender, DragEventArgs e)
    {
        if (e.DataView.Contains(StandardDataFormats.StorageItems)) e.AcceptedOperation = DataPackageOperation.Copy;
    }

    private async void OnDrop(object sender, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        await SendAsync((await e.DataView.GetStorageItemsAsync()).Select(i => i.Path).Where(p => p.Length > 0));
    }

    private async Task SendAsync(IEnumerable<string> paths)
    {
        var count = await App.Hub.Transfers.SendAsync(_device, paths);
        if (count > 0) Show(InfoBarSeverity.Success, count == 1 ? "The file is on its way" : $"{count} files are on their way",
            $"They arrive in the EcoLink folder in Downloads on {_device.Name}.");
    }
}
