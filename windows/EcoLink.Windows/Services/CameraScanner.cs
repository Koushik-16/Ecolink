using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using EcoLink.Core;
using Windows.Graphics.Imaging;
using Windows.Media.Capture;
using Windows.Media.Capture.Frames;
using Windows.Media.MediaProperties;

namespace EcoLink.App.Services;

/// <summary>Looks for a pairing code with the camera of this PC until it is disposed.</summary>
internal sealed partial class CameraScanner : IDisposable
{
    private const int BestWidth = 640;
    private readonly MediaCapture _capture = new();
    private MediaFrameReader? _reader;
    private int _busy;
    private volatile bool _ended;

    /// <summary>Each picture, for the screen. The receiver disposes it. Comes on another thread.</summary>
    public event Action<SoftwareBitmap>? Seen;
    /// <summary>The text of a code. Comes on another thread.</summary>
    public event Action<string>? Found;

    /// <summary>Returns what is wrong, or null.</summary>
    public async Task<string?> StartAsync()
    {
        try
        {
            var groups = await MediaFrameSourceGroup.FindAllAsync();
            var info = groups.SelectMany(g => g.SourceInfos.Select(s => (Group: g, Source: s)))
                .FirstOrDefault(s => s.Source.SourceKind == MediaFrameSourceKind.Color && s.Source.MediaStreamType is MediaStreamType.VideoPreview or MediaStreamType.VideoRecord);
            if (info.Group is null) return "This PC has no camera. Paste the code instead.";
            await _capture.InitializeAsync(new MediaCaptureInitializationSettings
            {
                SourceGroup = info.Group, SharingMode = MediaCaptureSharingMode.ExclusiveControl,
                MemoryPreference = MediaCaptureMemoryPreference.Cpu, StreamingCaptureMode = StreamingCaptureMode.Video,
            });
            var source = _capture.FrameSources[info.Source.Id];
            var format = source.SupportedFormats.Where(f => f.VideoFormat.Width >= BestWidth).OrderBy(f => f.VideoFormat.Width).FirstOrDefault();
            if (format is not null) await source.SetFormatAsync(format);
            _reader = await _capture.CreateFrameReaderAsync(source, MediaEncodingSubtypes.Bgra8);
            _reader.FrameArrived += OnFrame;
            // The user closed the dialog meanwhile.
            if (_ended) return null;
            return await _reader.StartAsync() == MediaFrameReaderStartStatus.Success ? null : "The camera is used by another program. Close it, or paste the code instead.";
        }
        catch (UnauthorizedAccessException)
        {
            return "Windows does not let EcoLink use the camera. Allow it in the Windows settings under Privacy & security, Camera, \"Let desktop apps access your camera\".";
        }
        catch (Exception e) when (e is COMException or InvalidOperationException or ArgumentException)
        {
            return $"The camera cannot be used. {e.Message}";
        }
    }

    private void OnFrame(MediaFrameReader reader, MediaFrameArrivedEventArgs args)
    {
        // One picture after the other: what came meanwhile is old.
        if (_ended || Interlocked.Exchange(ref _busy, 1) == 1) return;
        try
        {
            using var frame = reader.TryAcquireLatestFrame();
            if (frame?.VideoMediaFrame?.SoftwareBitmap is not { } picture) return;
            using (picture)
            {
                using var gray = SoftwareBitmap.Convert(picture, BitmapPixelFormat.Gray8);
                Seen?.Invoke(SoftwareBitmap.Convert(picture, BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied));
                if (QrReader.Read(BytesOf(gray), gray.PixelWidth, gray.PixelHeight) is { } text && !_ended) Found?.Invoke(text);
            }
        }
        catch (Exception e) when (e is COMException or ObjectDisposedException)
        {
            // The camera was unplugged, or the dialog closes.
        }
        finally
        {
            Volatile.Write(ref _busy, 0);
        }
    }

    /// <summary>Row by row without gaps.</summary>
    private static byte[] BytesOf(SoftwareBitmap gray)
    {
        var bytes = new byte[gray.PixelWidth * gray.PixelHeight];
        gray.CopyToBuffer(bytes.AsBuffer());
        return bytes;
    }

    public void Dispose()
    {
        if (_ended) return;
        _ended = true;
        if (_reader is { } reader) reader.FrameArrived -= OnFrame;
        _reader?.Dispose();
        _capture.Dispose();
    }
}
