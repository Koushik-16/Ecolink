using System.Security.Cryptography;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Markup.Xaml;
using Avalonia.Platform;
using Avalonia.Threading;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux;

public sealed partial class App : Application
{
    private PcSound? _sound;
    private PcInput? _input;
    private Popups? _popups;
    private ClipboardService? _clipboard;
    private TrayIcon? _tray;

    public static bool StartsHidden { get; set; }
    public static string[] FilesToSend { get; set; } = [];

    /// <summary>ECOLINK_TEST_PORT keeps a test copy off the network: only this PC can reach it.</summary>
    private static ushort? TestPort =>
        ushort.TryParse(Environment.GetEnvironmentVariable("ECOLINK_TEST_PORT"), out var port) ? port : null;

    private static string? TestFolder => Environment.GetEnvironmentVariable("ECOLINK_DATA_DIR") is { Length: > 0 } folder ? Path.GetFullPath(folder) : null;

    /// <summary>ECOLINK_DATA_DIR selects another folder, for testing.</summary>
    public static string DataDirectory { get; } =
        TestFolder ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ecolink");

    /// <summary>
    /// Paired devices can look through it, so its name must not be one that something else is likely to use.
    /// </summary>
    private static string DefaultDownloadFolder => Path.Combine(TestFolder is null ? Desktop.Downloads : Path.Combine(DataDirectory, "Downloads"), "EcoLink Files");

    public static DeviceHub Hub { get; internal set; } = null!;
    public static ProblemList Problems { get; internal set; } = null!;
    public static MainWindow Window { get; internal set; } = null!;
    internal static ClipboardService? Clipboard => ((App)Current!)._clipboard;

    public override void Initialize() => AvaloniaXamlLoader.Load(this);

    public override void OnFrameworkInitializationCompleted()
    {
        if (ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
        {
            Dispatcher.UIThread.UnhandledException += (_, e) =>
            {
                Report(e.Exception);
                e.Handled = true;
            };
            TaskScheduler.UnobservedTaskException += (_, e) => Report(e.Exception);
            Window = new MainWindow();
            if (!StartsHidden) Window.Show();
            desktop.ShutdownRequested += (_, _) => Clean();
            _ = StartAsync();
        }
        base.OnFrameworkInitializationCompleted();
    }

    private async Task StartAsync()
    {
        try
        {
            await PcInput.FindAsync();
            Hub = await Task.Run(() => new DeviceHub(
                new DeviceHub.Options(DataDirectory, TestPort ?? DeviceHub.DefaultPort, TestPort is null ? "0.0.0.0" : "127.0.0.1",
                    Discovery: TestPort is null, DownloadFolder: DefaultDownloadFolder, Features: Features, Model: "Linux PC"),
                action => Dispatcher.UIThread.Post(action)));
            Hub.SaveFailed += Report;
            Hub.EventFailed += Report;
            Hub.StreamStarted += OnStreamStarted;
            Hub.StreamControlled += OnStreamControlled;
            Hub.Received += OnReceived;
            Hub.Transfers.Changed += KeepAwake;
            Hub.Sync.Changed += KeepAwake;
            _popups = new Popups(Hub);
            Hub.Commands.Started += async (_, command) =>
            {
                if (await PcCommands.RunAsync(command) is { } problem) _popups.ShowProblem($"{command.Name} did not work", problem);
            };
            _input = new PcInput(Hub);
            Hub.Pointed += _input.Handle;
            if (Window.Clipboard is { } clipboard) _clipboard = new ClipboardService(clipboard, Hub.Clipboard);
            if (PcSound.IsPossible)
            {
                _sound = new PcSound(Hub);
                Hub.SettingWanted += _sound.Change;
            }
            Hub.PlayerControlled += new PcPlayer(Hub).Control;
            Hub.Start();
            Problems = new ProblemList(Hub, new LinuxHelp());
        }
        catch (Exception e)
        {
            Report(e);
            Hub?.Dispose();
            Window.ShowStartupError(e.Message, canStartFresh: e is CoreException.WrongDatabaseKey or CoreException.Database or CryptographicException);
            return;
        }
        Battery.Watch(Hub.SetStatus);
        Every(TimeSpan.FromSeconds(2), () => Hub.Refresh(DateTime.Now));
        Every(TimeSpan.FromSeconds(15), () => Hub.CallBook.Check(DateTimeOffset.Now));
        Every(TimeSpan.FromMinutes(1), () => _ = Problems.CheckAsync());
        _ = Problems.CheckAsync();
        // The user may have repaired something in another window.
        Window.Activated += (_, _) => _ = Problems.CheckAsync();
        ShowTray();
        Window.ShowApp();
        Program.Copy.Listen(files => Dispatcher.UIThread.Post(() => OnStartedAgain(files)));
        if (FilesToSend.Length > 0) Window.SendFiles(FilesToSend);
    }

    private static void Every(TimeSpan time, Action run) => DispatcherTimer.Run(() =>
    {
        run();
        return true;
    }, time);

    private static void OnStartedAgain(string[] files)
    {
        Window.ShowAndActivate();
        if (files.Length > 0) Window.SendFiles(files);
    }

    /// <summary>What the programs on this PC make possible. Others show only controls that work with it.</summary>
    private static IEnumerable<string> Features() =>
    [
        .. DeviceHub.BasicFeatures, "links", "player", "commands",
        .. PcInput.IsPossible ? ["touchpad"] : Array.Empty<string>(),
        .. AudioLink.IsPossible ? ["system_audio", "speaker"] : Array.Empty<string>(),
        .. PcSound.IsPossible ? ["sound_settings"] : Array.Empty<string>(),
    ];

    private static void KeepAwake() => StayAwake.Set(Hub.Transfers.IsBusy || Hub.Sync.IsBusy);

    /// <summary>The user of another device opens a web page here.</summary>
    private static void OnReceived(Device device, FeatureMessage message)
    {
        if (message is FeatureMessage.OpenLink(var link) && Uri.TryCreate(link, UriKind.Absolute, out var uri) && uri.Scheme is "http" or "https") Desktop.Open(uri.AbsoluteUri);
    }

    private static void OnStreamStarted(Device device, StreamInfo info, StreamKind kind, ulong id)
    {
        if (kind is StreamKind.Screen or StreamKind.Camera) Views.StreamWindow.Show(device, kind, info, id);
        else if (Hub.TakeStream(id) is { } stream) AudioLink.Play(device, kind, stream, info);
    }

    /// <summary>A device wants to play the sound of this PC.</summary>
    private static void OnStreamControlled(Device device, StreamKind kind, StreamAction action)
    {
        if (kind != StreamKind.SystemAudio) return;
        if (action is StreamAction.Request) AudioLink.StartSpeaker(device);
        else if (action is StreamAction.Stop) AudioLink.StopSpeaker(device);
    }

    /// <summary>Some desktops do not show such icons. There, a second start brings the window back.</summary>
    private void ShowTray()
    {
        var open = new NativeMenuItem("Open EcoLink");
        open.Click += (_, _) => Window.ShowAndActivate();
        var quit = new NativeMenuItem("Quit");
        quit.Click += (_, _) => Quit();
        using var icon = AssetLoader.Open(new Uri("avares://ecolink/Assets/EcoLink.png"));
        _tray = new TrayIcon { Icon = new WindowIcon(icon), ToolTipText = "EcoLink", Menu = new NativeMenu { Items = { open, new NativeMenuItemSeparator(), quit } } };
        _tray.Clicked += (_, _) => Window.ShowAndActivate();
        TrayIcon.SetIcons(this, [_tray]);
    }

    public static void Quit()
    {
        if (Current?.ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop) desktop.Shutdown();
    }

    private bool _cleaned;

    private void Clean()
    {
        if (_cleaned) return;
        _cleaned = true;
        Views.StreamWindow.CloseAll();
        AudioLink.StopAll();
        _sound?.Dispose();
        _tray?.Dispose();
        StayAwake.Set(false);
        Hub?.Dispose();
    }

    internal static void Report(Exception e) => DataFiles.LogError(DataDirectory, e);
}
