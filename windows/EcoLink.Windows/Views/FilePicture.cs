using System.ComponentModel;
using System.Runtime.InteropServices;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Storage;
using Windows.Storage.FileProperties;

namespace EcoLink.App.Views;

/// <summary>What Explorer shows for a transferred file: a preview of pictures and videos, or the symbol of its type.</summary>
public sealed partial class FilePicture : UserControl
{
    private const int Side = 40;

    public static readonly DependencyProperty ItemProperty = DependencyProperty.Register(
        nameof(Item), typeof(TransferItem), typeof(FilePicture), new PropertyMetadata(null, (o, e) => ((FilePicture)o).OnItemChanged((TransferItem?)e.OldValue)));

    private readonly FontIcon _symbol = new() { FontSize = 20 };
    private readonly Image _picture = new() { Stretch = Stretch.UniformToFill };
    private string? _shown;

    public FilePicture()
    {
        (Width, Height, IsTabStop) = (Side, Side, false);
        Content = new Grid { CornerRadius = new CornerRadius(4), Children = { _symbol, _picture } };
        Loaded += (_, _) =>
        {
            // Never twice, although a list can load it again.
            if (Item is not { } item) return;
            item.PropertyChanged -= OnStateChanged;
            item.PropertyChanged += OnStateChanged;
            Load();
        };
        Unloaded += (_, _) =>
        {
            if (Item is { } item) item.PropertyChanged -= OnStateChanged;
        };
    }

    public TransferItem? Item
    {
        get => (TransferItem?)GetValue(ItemProperty);
        set => SetValue(ItemProperty, value);
    }

    /// <summary>Lists use the same control again for other files.</summary>
    private void OnItemChanged(TransferItem? old)
    {
        if (old is not null) old.PropertyChanged -= OnStateChanged;
        (_picture.Source, _shown, _symbol.Visibility) = (null, null, Visibility.Visible);
        if (Item is not { } item) return;
        _symbol.Glyph = TransfersPage.Glyph(item.Outgoing);
        if (!IsLoaded) return;
        item.PropertyChanged += OnStateChanged;
        Load();
    }

    private void OnStateChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(TransferItem.State)) Load();
    }

    private async void Load()
    {
        // A file that is still being received has no preview yet.
        if (Item is not { Path: { } path } item || !(item.Outgoing || item.CanOpen) || _shown == path) return;
        _shown = path;
        try
        {
            var file = await StorageFile.GetFileFromPathAsync(path);
            using var preview = await file.GetThumbnailAsync(ThumbnailMode.SingleItem, Side * 2, ThumbnailOptions.UseCurrentScale);
            if (preview is null || Item != item) return;
            var picture = new BitmapImage { DecodePixelHeight = Side * 2 };
            await picture.SetSourceAsync(preview);
            if (Item != item) return;
            // Symbols of file types are shown whole.
            _picture.Stretch = preview.Type == ThumbnailType.Image ? Stretch.UniformToFill : Stretch.Uniform;
            _picture.Source = picture;
            _symbol.Visibility = Visibility.Collapsed;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or COMException or ArgumentException)
        {
            // Deleted or moved: the arrow stays.
        }
    }
}
