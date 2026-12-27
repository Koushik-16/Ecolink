using System.Runtime.InteropServices;
using Avalonia.Input;
using Avalonia.Input.Platform;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Connects the clipboard of the desktop with the other devices.</summary>
internal sealed partial class ClipboardService
{
    private static readonly DataFormat<string> Html = DataFormat.CreateStringPlatformFormat("text/html");
    /// <summary>Password managers mark what they copy with it. All of them use the name that KDE gave it.</summary>
    private static readonly DataFormat<byte[]> Secret = DataFormat.CreateBytesPlatformFormat("x-kde-passwordManagerHint");

    private readonly IClipboard _clipboard;
    private readonly ClipboardSync _sync;
    private readonly DispatcherTimer _soon = new() { Interval = TimeSpan.FromMilliseconds(150) };
    private bool _reading;

    public ClipboardService(IClipboard clipboard, ClipboardSync sync)
    {
        (_clipboard, _sync) = (clipboard, sync);
        sync.Received += item => _ = SetAsync(item);
        // Programs often set the clipboard several times in a row.
        _soon.Tick += async (_, _) =>
        {
            _soon.Stop();
            await ReadAsync();
        };
        new Thread(Watch) { IsBackground = true, Name = "EcoLink clipboard" }.Start();
    }

    private async Task ReadAsync()
    {
        if (_reading || !_sync.Sends) return;
        _reading = true;
        try
        {
            using var data = await _clipboard.TryGetDataAsync();
            if (data is null) return;
            var isSecret = data.Contains(Secret);
            var text = await data.TryGetTextAsync() ?? "";
            byte[] picture = [];
            if (text.Length == 0 && await data.TryGetBitmapAsync() is { } bitmap)
            {
                using (bitmap)
                {
                    using var png = new MemoryStream();
                    bitmap.Save(png, PngBitmapEncoderOptions.Default);
                    if (png.Length <= ClipboardSync.MaxImageBytes) picture = png.ToArray();
                }
            }
            var html = text.Length > 0 && data.Contains(Html) ? await data.TryGetValueAsync(Html) ?? "" : "";
            _sync.OnCopied(new ClipboardItem(text, html, picture, isSecret));
        }
        catch (Exception e) when (e is InvalidOperationException or IOException or TimeoutException)
        {
            // The program that copied it does not answer.
        }
        finally
        {
            _reading = false;
        }
    }

    public async Task SetAsync(ClipboardItem item)
    {
        var entry = new DataTransferItem();
        if (item.ImagePng.Length > 0)
        {
            try
            {
                entry.Set(DataFormat.Bitmap, new Bitmap(new MemoryStream(item.ImagePng)));
            }
            catch (Exception e) when (e is ArgumentException or InvalidOperationException)
            {
                return; // not a picture
            }
        }
        else
        {
            entry.Set(DataFormat.Text, item.Text);
            if (item.Html.Length > 0) entry.Set(Html, item.Html);
        }
        if (item.Sensitive) entry.Set(Secret, "secret"u8.ToArray());
        var data = new DataTransfer();
        data.Add(entry);
        await _clipboard.SetDataAsync(data);
    }

    // ---- Changes -----------------------------------------------------------

    private const int OwnerChanged = 1, EventBytes = 192;

    /// <summary>
    /// X11 tells when the clipboard has a new owner. On Wayland, the desktop passes that on to X11 programs, so it
    /// works there too, and without a window that has to be in front.
    /// </summary>
    private void Watch()
    {
        try
        {
            var display = XOpenDisplay(0);
            if (display == 0 || !XFixesQueryExtension(display, out var firstEvent, out _)) return;
            XFixesSelectSelectionInput(display, XDefaultRootWindow(display), XInternAtom(display, "CLIPBOARD", false), OwnerChanged);
            var buffer = Marshal.AllocHGlobal(EventBytes);
            while (true)
            {
                XNextEvent(display, buffer);
                if (Marshal.ReadInt32(buffer) == firstEvent) Dispatcher.UIThread.Post(_soon.Start);
            }
        }
        catch (DllNotFoundException)
        {
            // Then the clipboard only receives.
        }
    }

    [LibraryImport("libX11.so.6")]
    private static partial nint XOpenDisplay(nint name);

    [LibraryImport("libX11.so.6")]
    private static partial nint XDefaultRootWindow(nint display);

    [LibraryImport("libX11.so.6", StringMarshalling = StringMarshalling.Utf8)]
    private static partial nint XInternAtom(nint display, string name, [MarshalAs(UnmanagedType.Bool)] bool onlyIfExists);

    [LibraryImport("libX11.so.6")]
    private static partial int XNextEvent(nint display, nint result);

    [LibraryImport("libXfixes.so.3")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool XFixesQueryExtension(nint display, out int firstEvent, out int firstError);

    [LibraryImport("libXfixes.so.3")]
    private static partial void XFixesSelectSelectionInput(nint display, nint window, nint selection, nuint mask);
}
