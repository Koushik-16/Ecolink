using Avalonia.Threading;
using Avalonia.VisualTree;
using EcoLink.Core;
using EcoLink.Linux.Services;
using EcoLink.Linux.Views;

namespace EcoLink.Linux.Tests;

/// <summary>The whole way of a camera picture. ffmpeg makes the pictures itself, so that no camera is turned on.</summary>
public sealed class CameraTests : IDisposable
{
    private const int Width = 640, Height = 480;
    private static readonly string[] TestPicture = ["-re", "-f", "lavfi", "-i", $"testsrc2=size={Width}x{Height}:rate=30"];
    private static readonly CameraOptions Usual = new(false, 1, false, "", 0, null, "off", "auto");
    private readonly string _root = Directory.CreateTempSubdirectory("ecolink-test-").FullName;

    public void Dispose() => Directory.Delete(_root, recursive: true);

    [Fact]
    public void ZoomAndBrightnessChangeThePicture()
    {
        var picture = new CameraPicture(4, 4);
        // The left half is dark and the right half is bright.
        byte[] raw = [.. Enumerable.Range(0, 16).Select(i => (byte)(i % 4 < 2 ? 50 : 200)), .. Enumerable.Repeat((byte)128, 8)];
        Assert.Same(raw, picture.Apply(raw));
        picture.Set(1, 1, "auto");
        Assert.InRange(picture.Apply(raw)[0], 55, 75);
        Assert.Equal(235, picture.Apply(raw)[3]);
        Assert.Equal(128, picture.Apply(raw)[16]);
        picture.Set(1, 0, "cloudy");
        Assert.Equal((50, 118, 138), (picture.Apply(raw)[0], picture.Apply(raw)[16], picture.Apply(raw)[20]));
        picture.Set(4, 0, "auto");
        var near = picture.Apply(raw);
        // Only the edge in the middle is left, drawn softly.
        Assert.True(near[0] < near[1] && near[1] < near[2] && near[2] < near[3], string.Join(' ', near.Take(4)));
        foreach (var zoom in new[] { 1.01f, 1.7f, 3.99f })
        {
            picture.Set(zoom, 0, "auto");
            Assert.InRange(picture.Apply(raw)[15], 50, 200);
        }
    }

    [Fact]
    public async Task TheCameraGivesVideoPhotosAndRecordings()
    {
        if (await PcCameras.FindEncoderAsync() is not { } encoder) return;
        var frames = new List<(MediaFrame Frame, DateTime At)>();
        var failed = "";
        await using (var camera = await PcCamera.OpenAsync(TestPicture, Width, Height, new StreamOptions([VideoLink.H264], 0, 30, 0, null, 0), encoder,
            frame => { lock (frames) frames.Add((frame, DateTime.UtcNow)); }, problem => failed = problem))
        {
            var used = await camera.ApplyAsync(Usual with { Zoom = 9, Exposure = float.NaN, WhiteBalance = "strange", Torch = true });
            Assert.Equal((PcCamera.MaxZoom, 0f, "auto", false), (used.Zoom, used.Exposure, used.WhiteBalance, used.Torch));
            await camera.ApplyAsync(Usual with { Zoom = 2 });
            await Task.Delay(1500);
            int before;
            lock (frames) before = frames.Count;
            // The network is slow: another encoder takes over, beginning with a key frame.
            camera.SetRate(0.4f);
            await Task.Delay(1500);
            lock (frames) Assert.True(frames.Count > before + 15, $"{before} {frames.Count}");
            var photo = Path.Combine(_root, "a photo.jpg");
            await camera.TakePhotoAsync(photo, used);
            Assert.Equal([0xFF, 0xD8], File.ReadAllBytes(photo)[..2]);
            var video = Path.Combine(_root, "a video.mp4");
            await camera.StartVideoAsync(video, withSound: false);
            await Task.Delay(2000);
            await camera.StopVideoAsync();
            Assert.Equal("ftyp"u8.ToArray(), File.ReadAllBytes(video)[4..8]);
            Assert.True(new FileInfo(video).Length > 20_000);
            await Assert.ThrowsAsync<IOException>(camera.StopVideoAsync);
        }
        Assert.Equal("", failed);
        Assert.InRange(frames.Count, 60, 400);
        Assert.True(frames[0].Frame.Key);
        foreach (var (frame, _) in frames.Where(f => f.Frame.Key)) Assert.Equal([0, 0, 0, 1, 0x67], frame.Data[..5]);
        // A new viewer waits a second at most.
        Assert.True(frames.Count(f => f.Frame.Key) >= frames.Count / 31);
        Assert.Equal(frames.Select(f => f.Frame.TimeUs).Order(), frames.Select(f => f.Frame.TimeUs));
    }

    [Fact]
    public async Task ACameraThatDoesNotWorkIsExplained()
    {
        if (await PcCameras.FindEncoderAsync() is not { } encoder) return;
        var problem = await Assert.ThrowsAsync<IOException>(() => PcCamera.OpenAsync(["-f", "v4l2", "-i", "/dev/video99"], Width, Height,
            new StreamOptions([VideoLink.H264], 0, 30, 0, null, 0), encoder, _ => { }, _ => { }));
        Assert.Contains("cannot be used now", problem.Message);
    }

    private sealed class TestCameras : ICameraSource
    {
        public Task<CameraLens[]> FindAsync() => Task.FromResult<CameraLens[]>([new("1", "Back camera", "back", 1, 4, true), new("2", "Front camera", "front", 1, 4, false)]);

        public async Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed) =>
            await PcCamera.OpenAsync(TestPicture, Width, Height, wanted, (await PcCameras.FindEncoderAsync())!, received, failed);
    }

    [Fact]
    public Task TheCameraOfAPhoneIsShownAndControlled() => PageTests.Run(async () =>
    {
        if (await PcCameras.FindEncoderAsync() is null) return;
        var pc = PageTests.Open(_root, "Desk", DeviceKind.Pc, "files", "ping");
        var phone = PageTests.Open(_root, "Pocket", DeviceKind.Phone, "files", "ping", "camera", "camera_control");
        StreamWindow? window = null;
        try
        {
            App.Hub = pc;
            App.Problems = new ProblemList(pc, new LinuxHelp());
            App.Live = new LiveShare(pc, new PcRecorder(), new PcCameras());
            App.Window = new MainWindow { Width = 800, Height = 600 };
            pc.StreamStarted += (device, info, kind, id) => StreamWindow.Show(device, kind, info, id);
            _ = new LiveShare(phone, new PcRecorder(), new TestCameras());
            await phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
            await PageTests.Until(() => pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
            phone.SetAllowed(phone.Devices[0], DevicePermission.Camera, true);
            await PageTests.Until(() => pc.Devices[0].Features.Contains("camera_control"), "features");

            StreamWindow.Request(pc.Devices[0], StreamKind.Camera);
            window = StreamWindow.All.Single();
            var bar = window.GetVisualDescendants().OfType<CameraBar>().Single();
            await PageTests.Until(() => window.HasPicture, "picture");
            await PageTests.Until(() => bar.Children[0].IsVisible, "photo button");
            await Task.Delay(500);
            await PageTests.Picture(window, "09-camera");
            var (width, height) = (window.Width, window.Height);

            PageTests.Press(window, "Take a photo");
            await PageTests.Until(() => pc.Transfers.Items.Any(i => i.State == TransferState.Done), "photo");
            // Another lens: a new stream in the same window.
            PageTests.Press(window, "Switch the camera");
            await Task.Delay(1500);
            await PageTests.Until(() => window.HasPicture, "picture of the other camera");
            Assert.Equal((width, height), (window.Width, window.Height));
            await PageTests.Picture(window, "10-front-camera");
        }
        finally
        {
            window?.Close();
            await Task.Delay(300);
            pc.Dispose();
            phone.Dispose();
        }
    });
}
