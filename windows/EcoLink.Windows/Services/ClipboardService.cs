using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using EcoLink.Core;
using Microsoft.UI.Dispatching;
using Windows.ApplicationModel.DataTransfer;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace EcoLink.App.Services;

/// <summary>Connects the Windows clipboard with <see cref="ClipboardSync"/>.</summary>
public sealed class ClipboardService
{
    /// <summary>Set by password managers for content that others must not record.</summary>
    private static readonly string[] PrivateFormats =
        ["ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore"];
    private const string HistoryFormat = "CanIncludeInClipboardHistory";
    private const uint MaxImageSide = 8000;

    private readonly ClipboardSync _sync;
    private readonly DispatcherQueue _dispatcher;
    private int _version;

    public ClipboardService(ClipboardSync sync, DispatcherQueue dispatcher)
    {
        _sync = sync;
        _dispatcher = dispatcher;
        sync.Received += Write;
        Clipboard.ContentChanged += (_, _) => _dispatcher.TryEnqueue(Read);
    }

    public async void Write(ClipboardItem item)
    {
        var data = new DataPackage();
        if (item.Text.Length > 0) data.SetText(item.Text);
        if (item.Html.Length > 0) data.SetHtmlFormat(HtmlFormatHelper.CreateHtmlFormat(item.Html));
        if (item.ImagePng.Length > 0)
        {
            var stream = new InMemoryRandomAccessStream();
            await stream.WriteAsync(item.ImagePng.AsBuffer());
            data.SetBitmap(RandomAccessStreamReference.CreateFromStream(stream));
        }
        var options = new ClipboardContentOptions { IsAllowedInHistory = !item.Sensitive, IsRoamable = false };
        await Retry(() =>
        {
            Clipboard.SetContentWithOptions(data, options);
            Clipboard.Flush(); // keeps it after EcoLink is closed
            return Task.CompletedTask;
        });
    }

    private async void Read()
    {
        if (!_sync.Sends) return;
        var version = ++_version;
        // Programs often set the clipboard several times in a row.
        await Task.Delay(150);
        if (version != _version) return;
        await Retry(async () =>
        {
            var content = Clipboard.GetContent();
            if (PrivateFormats.Any(content.Contains) || await IsKeptOutOfHistory(content)) return;
            var text = content.Contains(StandardDataFormats.Text) ? await content.GetTextAsync() : "";
            var html = text.Length > 0 && content.Contains(StandardDataFormats.Html)
                ? HtmlFormatHelper.GetStaticFragment(await content.GetHtmlFormatAsync())
                : "";
            byte[] image = [];
            if (text.Length == 0 && content.Contains(StandardDataFormats.Bitmap))
            {
                image = await ToPng(await content.GetBitmapAsync());
                if (image.Length > ClipboardSync.MaxImageBytes) return;
            }
            if (version == _version) _sync.OnCopied(new ClipboardItem(text, html, image, false));
        });
    }

    private static async Task<bool> IsKeptOutOfHistory(DataPackageView content)
    {
        if (!content.Contains(HistoryFormat)) return false;
        if (await content.GetDataAsync(HistoryFormat) is not IRandomAccessStream stream || stream.Size < 4) return false;
        var bytes = new byte[4];
        stream.Seek(0);
        await stream.ReadAsync(bytes.AsBuffer(), 4, InputStreamOptions.None);
        return BitConverter.ToInt32(bytes) == 0;
    }

    private static async Task<byte[]> ToPng(RandomAccessStreamReference reference)
    {
        using var source = await reference.OpenReadAsync();
        var decoder = await BitmapDecoder.CreateAsync(source);
        if (decoder.PixelWidth > MaxImageSide || decoder.PixelHeight > MaxImageSide) return [];
        using var bitmap = await decoder.GetSoftwareBitmapAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied);
        using var target = new InMemoryRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, target);
        encoder.SetSoftwareBitmap(bitmap);
        await encoder.FlushAsync();
        var png = new byte[target.Size];
        target.Seek(0);
        await target.ReadAsync(png.AsBuffer(), (uint)png.Length, InputStreamOptions.None);
        return png;
    }

    /// <summary>Only one program can use the clipboard at a time, so it is often busy for a moment.</summary>
    private static async Task Retry(Func<Task> work)
    {
        for (var attempt = 0; attempt < 6; attempt++)
        {
            try
            {
                await work();
                return;
            }
            catch (Exception e) when (e is COMException or UnauthorizedAccessException)
            {
                await Task.Delay(80);
            }
        }
    }
}
