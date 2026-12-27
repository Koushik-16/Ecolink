using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;

namespace EcoLink.App;

public partial class App : Application
{
    private readonly WaitHandle _showRequest;
    private readonly bool _startHidden;
    private readonly string _name;
    private readonly string[]? _files;
    private MainWindow? _window;
    private BatteryMonitor? _battery;
    private BluetoothLink? _bluetooth;
    private Headphones? _headphones;
    private SoundFollow? _follow;
    private PcSound? _sound;
    private AwayLock? _awayLock;
    private PcNotifications? _notifications;
    private Microsoft.UI.Dispatching.DispatcherQueueTimer? _reminders, _status, _checks;
    private Toasts? _toasts;
    private readonly Dictionary<Device, IDisposable> _speakers = [];

    /// <param name="showRequest">Set by another copy that was started: show the window instead.</param>
    /// <param name="name">Unique for the data folder of this copy.</param>
    /// <param name="files">From "Send to" in Windows Explorer.</param>
    public App(WaitHandle showRequest, bool startHidden, string name, string[]? files)
    {
        (_name, _files) = (name, files);
        _showRequest = showRequest;
        _startHidden = startHidden;
        InitializeComponent();
        UnhandledException += (_, e) =>
        {
            Report(e.Exception);
            // One page that fails must not end the connections, transfers and calls of all devices.
            e.Handled = _window is not null;
        };
    }

    /// <summary>ECOLINK_TEST_PORT keeps a test copy off the network: only this PC can reach it.</summary>
    private static ushort? TestPort =>
        ushort.TryParse(Environment.GetEnvironmentVariable("ECOLINK_TEST_PORT"), out var port) ? port : null;

    /// <summary>ECOLINK_DATA_DIR selects another folder, for testing.</summary>
    public static string DataDirectory { get; } =
        Environment.GetEnvironmentVariable("ECOLINK_DATA_DIR") is { Length: > 0 } folder
            ? Path.GetFullPath(folder)
            : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "EcoLink");

    public static DeviceHub Hub { get; private set; } = null!;
    /// <summary>Null until EcoLink has started.</summary>
    public static ProblemList? Problems { get; private set; }
    public static ClipboardService ClipboardService { get; private set; } = null!;
    public static MainWindow Window => ((App)Current)._window!;

    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        var dispatcher = DispatcherQueue.GetForCurrentThread();
        _window = new MainWindow();
        if (!_startHidden) _window.Activate();
        ThreadPool.RegisterWaitForSingleObject(
            _showRequest, (_, _) => dispatcher.TryEnqueue(() => _window.ShowAndActivate()), null, Timeout.Infinite, executeOnlyOnce: false);
        try
        {
            // Off the UI thread: the TPM can take seconds to create the first key.
            Hub = await Task.Run(() => new DeviceHub(
                new DeviceHub.Options(DataDirectory, TestPort ?? DeviceHub.DefaultPort, TestPort is null ? "0.0.0.0" : "127.0.0.1",
                Discovery: TestPort is null, Advertise: WakeBeacon.Start, DownloadFolder: WindowsSettings.DefaultDownloadFolder,
                Features: AudioLink.WithSound), action => dispatcher.TryEnqueue(() => action())));
            Hub.SaveFailed += Report;
            Hub.EventFailed += Report;
            Hub.Called += device => RingWindow.Ring(device.Name);
            Hub.StreamStarted += OnStreamStarted;
            Hub.StreamControlled += OnStreamControlled;
            Hub.Transfers.Changed += StayAwake;
            Hub.Sync.Changed += StayAwake;
            Windows.System.Power.PowerManager.PowerSupplyStatusChanged += (_, _) => dispatcher.TryEnqueue(StayAwake);
            AudioLink.Changed += () => dispatcher.TryEnqueue(GuardAgainstEcho);
            Hub.CallsChanged += _ => MusicPause.Update(Hub.Devices.Any(d => d.Calls is { Calls.Length: > 0 }));
            Hub.HeadphonesWanted += async (_, connect) =>
            {
                if (Headphones.Last is { } headphones) await Headphones.SwitchAsync(headphones, connect);
            };
            // In case EcoLink ended without giving the speaker back.
            GuardAgainstEcho();
            ClipboardService = new ClipboardService(Hub.Clipboard, dispatcher);
            _toasts = new Toasts(Hub, dispatcher);
            Hub.Received += OnReceived;
            Hub.Pointed += PcInput.Handle;
            Hub.Commands.Started += (device, command) =>
            {
                if (PcCommands.Run(command) is { } problem) _toasts.ShowProblem($"{command.Name} did not work", problem);
            };
            _ = new FreezeWatch(dispatcher, Report);
            await VideoFormats.FindAsync();
            await Headphones.RefreshAsync();
            _sound = new PcSound(dispatcher);
            Hub.SettingWanted += _sound.Change;
            Hub.PlayerControlled += new PcPlayer(dispatcher).Control;
            _awayLock = new AwayLock(dispatcher);
            _notifications = new PcNotifications(dispatcher);
            Hub.Start();
            Problems = new ProblemList(Hub, new WindowsHelp());
            StayAwake();
            Hub.Devices.CollectionChanged += (_, e) =>
            {
                foreach (Device gone in e.OldItems ?? Array.Empty<Device>()) PhoneDrive.Forget(gone);
            };
            PhoneDrive.ShowAll();
            // Tests must not use the radio of the PC.
            if (TestPort is null) _bluetooth = new BluetoothLink(Hub.OpenRadio);
        }
        catch (Exception e)
        {
            Report(e);
            // The database must be free before its files can be moved.
            Hub?.Dispose();
            _window.ShowStartupError(e.Message,
                canStartFresh: e is CoreException.WrongDatabaseKey or CoreException.Database or System.Security.Cryptography.CryptographicException);
            return;
        }
        _battery = new BatteryMonitor(dispatcher, Hub.SetStatus);
        // Windows reports one change several times.
        var soundChanged = dispatcher.CreateTimer();
        soundChanged.Interval = TimeSpan.FromMilliseconds(500);
        soundChanged.IsRepeating = false;
        soundChanged.Tick += async (_, _) =>
        {
            await Headphones.RefreshAsync();
            _sound?.Refresh();
            GuardAgainstEcho();
        };
        _headphones = new Headphones(() => dispatcher.TryEnqueue(() => soundChanged.Start()));
        _follow = new SoundFollow(dispatcher, StartSpeaker, StopSpeaker);
        _reminders = dispatcher.CreateTimer();
        _reminders.Interval = TimeSpan.FromSeconds(15);
        _reminders.Tick += (_, _) => Hub.CallBook.Check(DateTimeOffset.Now);
        _reminders.Start();
        _status = dispatcher.CreateTimer();
        _status.Interval = TimeSpan.FromSeconds(2);
        _status.Tick += (_, _) => Hub.Refresh(DateTime.Now);
        _status.Start();
        _checks = dispatcher.CreateTimer();
        _checks.Interval = TimeSpan.FromMinutes(1);
        _checks.Tick += (_, _) => _ = Problems.CheckAsync();
        _checks.Start();
        // The user may have repaired something in another window, or answered the question of the firewall.
        _window.Activated += (_, e) =>
        {
            if (e.WindowActivationState != WindowActivationState.Deactivated) _ = Problems.CheckAsync();
        };
        _ = Problems.CheckAsync();
        _window.ShowApp();
        SendTo.Listen(_name + "-send", dispatcher, files => _window.SendFiles(files));
        if (_files is not null) _window.SendFiles(_files);
    }

    /// <summary>
    /// In standby, Windows cuts every connection. On battery, only a running transfer keeps the PC awake.
    /// </summary>
    public static void StayAwake() => WindowsSettings.StayAwake(Hub.Transfers.IsBusy || Hub.Sync.IsBusy
        || WindowsSettings.StaysConnected && Windows.System.Power.PowerManager.PowerSupplyStatus != Windows.System.Power.PowerSupplyStatus.NotPresent);

    /// <summary>The user of another device opens a web page here.</summary>
    private void OnReceived(Device device, FeatureMessage message)
    {
        if (message is FeatureMessage.NotificationInput(var input)) _notifications?.Handle(input);
        if (message is not FeatureMessage.OpenLink(var link) || !Uri.TryCreate(link, UriKind.Absolute, out var uri) || uri.Scheme is not ("http" or "https")) return;
        FileActions.OpenLink(uri);
    }

    private static void OnStreamStarted(Device device, StreamInfo info, StreamKind kind, ulong id)
    {
        if (kind is StreamKind.Screen or StreamKind.Camera) StreamWindow.Show(device, kind, info, id);
        else if (Hub.TakeStream(id) is { } stream) AudioLink.Play(device, kind, stream, info);
    }

    /// <summary>A device wants to play the sound of this PC.</summary>
    private void OnStreamControlled(Device device, StreamKind kind, StreamAction action)
    {
        if (kind != StreamKind.SystemAudio) return;
        if (action is StreamAction.Request) StartSpeaker(device);
        if (action is not StreamAction.Stop) return;
        _follow?.StoppedBy(device);
        StopSpeaker(device);
    }

    public static void UpdateFollow() => ((App)Current)._follow?.Update();

    private void StopSpeaker(Device device)
    {
        if (_speakers.Remove(device, out var running)) running.Dispose();
        GuardAgainstEcho();
    }

    private async void StartSpeaker(Device device)
    {
        const StreamKind kind = StreamKind.SystemAudio;
        if (_speakers.Remove(device, out var old)) old.Dispose();
        // Two PCs that play each other's sound would howl.
        if (AudioLink.IsPlaying(device, kind)) Hub.ControlStream(device, kind, new StreamAction.Stop(""));
        try
        {
            var format = new NAudio.Wave.WaveFormat(48000, 16, 2);
            var info = new StreamInfo("audio/raw", 0, 0, (uint)format.SampleRate, (uint)format.Channels, 0);
            var sender = await Hub.OpenStreamAsync(device, kind, info);
            IDisposable? speaker = null;
            speaker = await AudioLink.CaptureAsync(sender, format,
                isPaused: () => device.IsInCall,
                ended: () => _window!.DispatcherQueue.TryEnqueue(() =>
                {
                    if (_speakers.TryGetValue(device, out var current) && current == speaker) _speakers.Remove(device);
                    GuardAgainstEcho();
                }));
            // The device may have asked twice.
            if (_speakers.Remove(device, out var other)) other.Dispose();
            _speakers[device] = speaker;
            GuardAgainstEcho();
        }
        catch (Exception e) when (e is CoreException or System.Runtime.InteropServices.COMException)
        {
            Hub.ControlStream(device, kind, new StreamAction.Stop("This PC has no sound output."));
        }
    }

    public static void GuardAgainstEcho() => EchoGuard.UpdateSoon(((App)Current)._speakers.Count > 0, AudioLink.IsPlayingAnything);

    public static bool PlaysOn(Device device) => ((App)Current)._speakers.ContainsKey(device);

    public static void Quit()
    {
        var app = (App)Current;
        app._battery?.Dispose();
        app._reminders?.Stop();
        app._checks?.Stop();
        app._bluetooth?.Dispose();
        app._headphones?.Dispose();
        app._sound?.Dispose();
        PhoneDrive.CloseAll();
        RingWindow.StopRinging();
        StreamWindow.CloseAll();
        foreach (var speaker in app._speakers.Values) speaker.Dispose();
        if (Hub is not null) EchoGuard.Update(playsElsewhere: false, playsHere: false);
        app._toasts?.Dispose();
        app._window?.CloseForGood();
        Hub?.Dispose();
        app.Exit();
    }

    internal static void Report(Exception e) => DataFiles.LogError(DataDirectory, e);
}
