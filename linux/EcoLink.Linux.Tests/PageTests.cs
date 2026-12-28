using Avalonia;
using Avalonia.Controls;
using Avalonia.Headless;
using Avalonia.Threading;
using Avalonia.VisualTree;
using EcoLink.Core;
using EcoLink.Linux.Services;
using EcoLink.Linux.Views;

namespace EcoLink.Linux.Tests;

/// <summary>
/// The real window without a screen, with a simulated phone that is connected through the real core. With
/// ECOLINK_PICTURES, a picture of every page is saved there.
/// </summary>
public sealed class PageTests : IDisposable
{
    private static readonly Lazy<HeadlessUnitTestSession> Session = new(() => HeadlessUnitTestSession.StartNew(typeof(TestApp)));

    public static class TestApp
    {
        public static AppBuilder BuildAvaloniaApp() => AppBuilder.Configure<App>().UseSkia().WithInterFont().UseHeadless(new AvaloniaHeadlessPlatformOptions { UseHeadlessDrawing = false });
    }

    private readonly string _root = Directory.CreateTempSubdirectory("ecolink-test-").FullName;

    public void Dispose() => Directory.Delete(_root, recursive: true);

    internal static Task Run(Func<Task> work) => Session.Value.Dispatch(async () =>
    {
        await work();
        return true;
    }, CancellationToken.None);

    private DeviceHub Open(string name, DeviceKind kind, params string[] features) => Open(_root, name, kind, features);

    internal static DeviceHub Open(string root, string name, DeviceKind kind, params string[] features)
    {
        var hub = new DeviceHub(new DeviceHub.Options(Path.Combine(root, name), FreePort(), "127.0.0.1", Discovery: false, kind,
            Features: () => features, Model: kind == DeviceKind.Pc ? "Linux PC" : "Test phone"), action => Dispatcher.UIThread.Post(action));
        hub.SetSetting("device_name", name);
        hub.Start();
        return hub;
    }

    private static ushort FreePort()
    {
        using var free = new System.Net.Sockets.UdpClient(0);
        return (ushort)((System.Net.IPEndPoint)free.Client.LocalEndPoint!).Port;
    }

    internal static async Task Until(Func<bool> condition, string what)
    {
        var deadline = DateTime.UtcNow.AddSeconds(15);
        while (!condition())
        {
            Assert.True(DateTime.UtcNow < deadline, $"Timed out: {what}");
            await Task.Delay(30);
        }
    }

    internal static async Task Picture(Window window, string name)
    {
        await Task.Delay(150);
        Dispatcher.UIThread.RunJobs();
        AvaloniaHeadlessPlatform.ForceRenderTimerTick();
        using var frame = window.CaptureRenderedFrame();
        Assert.NotNull(frame);
        if (Environment.GetEnvironmentVariable("ECOLINK_PICTURES") is { Length: > 0 } folder) frame.Save(Path.Combine(folder, name + ".png"), Avalonia.Media.Imaging.PngBitmapEncoderOptions.Default);
    }

    /// <summary>The headless platform has no list of windows.</summary>
    private static IEnumerable<Window> Opened() => CallWindow.Current is { } calls ? [calls] : [];

    private static IEnumerable<string> Texts(Window window) => window.GetVisualDescendants().OfType<TextBlock>().Where(t => t.IsEffectivelyVisible).Select(t => t.Text ?? "");

    internal static void Press(Window window, string title)
    {
        var button = window.GetVisualDescendants().OfType<Button>().First(b => b.IsEffectivelyVisible
            && (b.Content as string == title || Avalonia.Automation.AutomationProperties.GetName(b) == title || b.GetVisualDescendants().OfType<TextBlock>().Any(t => t.Text == title)));
        button.RaiseEvent(new Avalonia.Interactivity.RoutedEventArgs(Button.ClickEvent));
    }

    private static byte[] Png()
    {
        using var picture = new SkiaSharp.SKBitmap(48, 48);
        picture.Erase(new SkiaSharp.SKColor(0x0B, 0x7A, 0x5B));
        return picture.Encode(SkiaSharp.SKEncodedImageFormat.Png, 100).ToArray();
    }

    [Fact]
    public Task EveryPageShowsAConnectedPhone() => Session.Value.Dispatch(async () =>
    {
        var pc = Open("Desk", DeviceKind.Pc, "files", "browse", "clipboard", "ping");
        var phone = Open("Pocket", DeviceKind.Phone, "files", "browse", "clipboard", "ping", "notifications", "calls", "sms", "screen", "input", "camera", "apps", "player", "sound_settings", "do_not_disturb", "links");
        try
        {
            Directory.CreateDirectory(Path.Combine(phone.DownloadFolder, "Trip"));
            File.WriteAllBytes(Path.Combine(phone.DownloadFolder, "a picture.png"), Png());
            App.Hub = pc;
            App.Problems = new ProblemList(pc, new LinuxHelp());
            App.Live = new LiveShare(pc, new PcRecorder(), new PcCameras());
            var window = App.Window = new MainWindow { Width = 1000, Height = 760 };
            window.Show();
            window.ShowApp();
            await Picture(window, "01-no-device");
            Assert.Contains("No device yet", Texts(window));

            Press(window, "Pair a device");
            await Picture(window, "02-pairing");
            window.CloseDialog();
            var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
            await pairing;
            await Until(() => pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
            var (here, there) = (pc.Devices[0], phone.Devices[0]);
            Fill(phone, there);
            await Until(() => here.PhoneBook is not null && pc.Messages.Conversations.Count == 2, "content");
            await Picture(window, "03-devices");
            Assert.Contains("Pocket", Texts(window));

            foreach (var page in new[] { "device", "calls", "messages", "files", "transfers", "notifications", "clipboard", "history", "settings" })
            {
                window.Open(page, page is "device" or "files" or "messages" ? here : null);
                await Task.Delay(400);
                await Picture(window, $"04-{page}");
            }
            // The call stays in sight, also when the window is closed. Every second must not build a new card.
            CallWindow.Update();
            var small = Assert.IsType<CallWindow>(Opened().OfType<CallWindow>().SingleOrDefault());
            await Picture(small, "08-call-window");
            Assert.Contains("Sam", Texts(small));
            var end = small.GetVisualDescendants().OfType<Button>().First(b => b.Content as string == "End call");
            phone.Send(there, new FeatureMessage.Clipboard(new ClipboardItem("Something else", "", [], false)));
            await Task.Delay(1200);
            CallWindow.Update();
            Assert.Same(end, small.GetVisualDescendants().OfType<Button>().First(b => b.Content as string == "End call"));
            phone.Send(there, new FeatureMessage.Calls(new CallsInfo([], false, [], true, "")));
            await Until(() => here.Calls is { Calls.Length: 0 }, "call ended");
            CallWindow.Update();
            Assert.Empty(Opened().OfType<CallWindow>());

            window.Open("notifications");
            await Task.Delay(50);
            Assert.Contains("Lunch?", Texts(window));

            // What is turned off disappears, and the page of the device offers to turn it on.
            pc.SetUses("sms", false);
            await Task.Delay(100);
            Assert.DoesNotContain("Messages", Texts(window));
            window.OpenDevice(here);
            await Picture(window, "05-turned-off");
            Press(window, "Turn on text messages");
            await Until(() => pc.Uses("sms"), "on again");

            pc.SetPaused(here, true);
            await Until(() => !here.IsConnected, "disconnected");
            await Picture(window, "06-disconnected");
            Press(window, "Connect");
            await Until(() => here.IsConnected, "connected again");

            (window.Width, window.Height) = (400, 760);
            foreach (var page in new[] { "devices", "device", "calls", "messages", "files", "settings" })
            {
                window.Open(page, page == "device" ? here : null);
                await Task.Delay(200);
                await Picture(window, $"07-small-{page}");
                // Nothing may be wider than the window.
                var wide = window.GetVisualDescendants().OfType<Button>().Where(b => b.IsEffectivelyVisible && b.TranslatePoint(new Point(b.Bounds.Width, 0), window) is { X: > 401 }).Select(b => $"{b.Content}").ToList();
                Assert.True(wide.Count == 0, $"{page}: {string.Join(", ", wide)}");
            }
        }
        finally
        {
            pc.Dispose();
            phone.Dispose();
        }
        return true;
    }, CancellationToken.None);

    /// <summary>What a phone sends after it connected.</summary>
    private static void Fill(DeviceHub phone, Device pc)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        phone.Received += (device, message) =>
        {
            if (message is FeatureMessage.AppsRequest) phone.Send(device, new FeatureMessage.AppList(new AppList([.. new[] { "Calendar", "Chat", "Maps", "Music" }.Select(n => new AppInfo(n, n, Png()))])));
            if (message is FeatureMessage.SmsRequest(var asked)) phone.Send(device, new FeatureMessage.SmsPage(new SmsPage(asked.ThreadId,
                [new SmsMessage("1", "Are you coming?", now - 600_000, false, "received", "", []), new SmsMessage("2", "Yes, in ten minutes.", now - 300_000, true, "sent", "", [])], false, 0)));
        };
        phone.Send(pc, new FeatureMessage.PhoneBook(new PhoneBookInfo(
            [new ContactInfo("Sam", ["+1 555 0100"], "1", true, ["Mobile"]), new ContactInfo("Kim", ["+1 555 0101"], "2", false, ["Home"])],
            [new RecentCallInfo("Sam", "+1 555 0100", now - 3_600_000, "missed", 0, "a", ""), new RecentCallInfo("Kim", "+1 555 0101", now - 90_000_000, "outgoing", 95, "b", "")], [], [], true, true)));
        phone.Send(pc, new FeatureMessage.SmsThreads(new SmsThreads(
            [new SmsThread("a", "Sam", ["+1 555 0100"], "Yes, in ten minutes.", now - 300_000, 1), new SmsThread("b", "", ["+1 555 0199"], "Your parcel is here", now - 86_400_000, 0)], [])));
        phone.Send(pc, new FeatureMessage.NotificationPosted(new NotificationInfo("n", "chat", "Chat", "Sam", "Lunch?", now, Png(), [new NotificationButton("Reply", true), new NotificationButton("Mark as read", false)], true)));
        phone.Send(pc, new FeatureMessage.NowPlaying(new NowPlayingInfo("Music", "A song", "A band", true, 1000, 200_000, [], [], "")));
        phone.Send(pc, new FeatureMessage.Clipboard(new ClipboardItem("Copied on the phone", "", [], false)));
        phone.Send(pc, new FeatureMessage.Calls(new CallsInfo([new CallInfo("c", "+1 555 0100", "Sam", "active", now - 65_000, true, false, [])], false, [], true, "")));
        phone.SetStatus(76, true);
    }
}
