using System.Collections.Specialized;
using System.ComponentModel;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Navigation;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage.Streams;
using Windows.System;

namespace EcoLink.App.Views;

/// <summary>Opens the page with one photo.</summary>
public sealed record PhotoTarget(Device Device, string PhotoId);

/// <summary>The newest photos of a phone or tablet.</summary>
public sealed partial class PhotosPage : Page
{
    public const string Folder = "images";
    private const uint PreviewSize = 1024;
    private Device? _device;
    private string? _wanted;
    private RemoteFolder? _photos;
    private RemoteFile? _shown;
    private byte[] _preview = [];

    public PhotosPage()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged += OnDevicesChanged;
            foreach (var device in App.Hub.Devices) device.PropertyChanged += OnDeviceChanged;
            FindDevices();
        };
        Unloaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged -= OnDevicesChanged;
            foreach (var device in App.Hub.Devices) device.PropertyChanged -= OnDeviceChanged;
            if (_photos is not null) _photos.IsClosed = true;
        };
    }

    protected override void OnNavigatedTo(NavigationEventArgs e) =>
        (_device, _wanted) = e.Parameter is PhotoTarget target ? (target.Device, target.PhotoId) : (e.Parameter as Device, null);

    private void OnDevicesChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        foreach (Device device in e.OldItems ?? Array.Empty<Device>()) device.PropertyChanged -= OnDeviceChanged;
        foreach (Device device in e.NewItems ?? Array.Empty<Device>()) device.PropertyChanged += OnDeviceChanged;
        FindDevices();
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(Device.CanBrowse)) FindDevices();
    }

    private void FindDevices()
    {
        var devices = App.Hub.Devices.Where(d => d.CanBrowse).ToList();
        var wanted = _device is not null && devices.Contains(_device) ? _device : devices.FirstOrDefault();
        // A list that is open would close, and the photos would load again.
        if (Devices.ItemsSource is not List<Device> old || !old.SequenceEqual(devices)) Devices.ItemsSource = devices;
        Devices.Visibility = DevicesPage.If(devices.Count > 1);
        Devices.SelectedItem = wanted;
        if (wanted is null) Load(null);
    }

    private void OnDevice(object sender, SelectionChangedEventArgs e)
    {
        if (Devices.SelectedItem is Device device && (device != _device || _photos is null)) Load(device);
    }

    private void OnRefresh(object sender, RoutedEventArgs e) => Load(_device is { CanBrowse: true } ? _device : null);

    private void Load(Device? device)
    {
        if (_photos is not null) _photos.IsClosed = true;
        _photos = null;
        Photos.ItemsSource = null;
        Message.IsOpen = false;
        CloseViewer();
        if (device is null)
        {
            Busy.IsActive = false;
            ShowNote(App.Hub.Devices.Count == 0 ? "Pair your phone on the Devices page to see its photos here." : "No device that shares its photos is connected.");
            return;
        }
        _device = device;
        Empty.Visibility = Visibility.Collapsed;
        Busy.IsActive = true;
        RemoteFolder? photos = null;
        photos = _photos = new RemoteFolder(device, Folder, error =>
        {
            Busy.IsActive = false;
            if (error is not null) ShowNote($"Open EcoLink on {device.Name} and allow photos there.");
            else if (photos!.Count == 0) ShowNote($"There are no photos on {device.Name}.");
            else if (_wanted is { } id)
            {
                _wanted = null;
                if (photos.FirstOrDefault(p => p.Entry.Id == id) is { } file) ShowPhoto(file);
            }
        });
        Photos.ItemsSource = photos;
    }

    private void ShowNote(string text) => (Empty.Text, Empty.Visibility) = (text, Visibility.Visible);

    // ---- One photo ---------------------------------------------------------

    private void OnPhoto(object sender, ItemClickEventArgs e) => ShowPhoto((RemoteFile)e.ClickedItem);

    private async void ShowPhoto(RemoteFile file)
    {
        _shown = file;
        _preview = [];
        Viewer.Visibility = Visibility.Visible;
        CloseButton.Focus(FocusState.Programmatic);
        PhotoName.Text = file.Entry.Name;
        var time = DateTimeOffset.FromUnixTimeMilliseconds(file.Entry.ModifiedMs).LocalDateTime;
        PhotoInfo.Text = file.Entry.Size > 0 ? $"{time:g} · {Format.Size(file.Entry.Size)}" : $"{time:g}";
        // The small picture fills the time until the large one arrives.
        Picture.Source = file.Thumbnail;
        PictureBusy.IsActive = true;
        try
        {
            var preview = await App.Hub.ThumbnailAsync(_device!, file.Entry.Id, PreviewSize);
            if (_shown != file) return;
            _preview = preview;
            Picture.Source = Pictures.FromBytes(preview, (int)PreviewSize);
        }
        catch (CoreException)
        {
            // The small picture stays.
        }
        if (_shown == file) PictureBusy.IsActive = false;
    }

    private async void Step(int by)
    {
        if (_photos is not { } photos || _shown is null) return;
        var next = photos.IndexOf(_shown) + by;
        if (next >= photos.Count && photos.HasMoreItems) await photos.LoadMoreItemsAsync(1);
        if (photos == _photos && next >= 0 && next < photos.Count) ShowPhoto(photos[next]);
    }

    private void OnPrevious(object sender, RoutedEventArgs e) => Step(-1);
    private void OnNext(object sender, RoutedEventArgs e) => Step(1);
    private void OnClose(object sender, RoutedEventArgs e) => CloseViewer();

    private void CloseViewer()
    {
        _shown = null;
        Picture.Source = null;
        PictureBusy.IsActive = false;
        Viewer.Visibility = Visibility.Collapsed;
    }

    private void OnViewerKey(object sender, KeyRoutedEventArgs e)
    {
        e.Handled = true;
        switch (e.Key)
        {
            case VirtualKey.Left: Step(-1); break;
            case VirtualKey.Right: Step(1); break;
            case VirtualKey.Escape: CloseViewer(); break;
            default: e.Handled = false; break;
        }
    }

    private async void OnSave(object sender, RoutedEventArgs e)
    {
        if (_shown is not { } file) return;
        try
        {
            await App.Hub.FetchAsync(_device!, file.Entry.Id);
            Show(InfoBarSeverity.Success, $"{file.Entry.Name} is on its way", $"It is saved in {App.Hub.DownloadFolder}.");
        }
        catch (CoreException)
        {
            Show(InfoBarSeverity.Error, "The photo cannot be copied", $"{_device!.Name} did not send it.");
        }
        CloseViewer();
    }

    private async void OnCopy(object sender, RoutedEventArgs e)
    {
        if (_preview.Length == 0) return;
        var stream = new InMemoryRandomAccessStream();
        await stream.WriteAsync(System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions.AsBuffer(_preview));
        stream.Seek(0);
        var data = new DataPackage();
        data.SetBitmap(RandomAccessStreamReference.CreateFromStream(stream));
        try
        {
            Clipboard.SetContent(data);
            Clipboard.Flush();
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // Another program is using the clipboard.
        }
    }

    private async void OnDelete(object sender, RoutedEventArgs e)
    {
        if (_shown is not { } file) return;
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = $"Delete {file.Entry.Name}?",
            Content = $"This deletes it from {_device!.Name} and cannot be undone here.",
            PrimaryButtonText = "Delete",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close,
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        try
        {
            await App.Hub.DeleteAsync(_device, file.Entry.Id);
            _photos?.Remove(file);
        }
        catch (CoreException)
        {
            Show(InfoBarSeverity.Error, "The photo cannot be deleted", $"Allow deleting in EcoLink's settings on {_device.Name}.");
        }
        CloseViewer();
    }

    private void Show(InfoBarSeverity severity, string title, string text) =>
        (Message.Severity, Message.Title, Message.Message, Message.IsOpen) = (severity, title, text, true);
}
