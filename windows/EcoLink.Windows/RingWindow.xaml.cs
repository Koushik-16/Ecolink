using System.Runtime.InteropServices;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Windows.Graphics;

namespace EcoLink.App;

/// <summary>Rings on top of everything else, until it is stopped or half a minute has passed.</summary>
public sealed partial class RingWindow : Window
{
    private static readonly TimeSpan RingTime = TimeSpan.FromSeconds(30);
    private static RingWindow? _current;

    private readonly DispatcherQueueTimer _timer;

    private RingWindow()
    {
        InitializeComponent();
        var window = WinRT.Interop.WindowNative.GetWindowHandle(this);
        var scale = GetDpiForWindow(window) / 96.0;
        var size = new SizeInt32((int)(380 * scale), (int)(260 * scale));
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary).WorkArea;
        AppWindow.MoveAndResize(new RectInt32(
            area.X + (area.Width - size.Width) / 2, area.Y + (area.Height - size.Height) / 2, size.Width, size.Height));
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.ico"));
        var presenter = OverlappedPresenter.CreateForDialog();
        presenter.IsAlwaysOnTop = true;
        AppWindow.SetPresenter(presenter);

        _timer = DispatcherQueue.CreateTimer();
        _timer.Interval = RingTime;
        _timer.IsRepeating = false;
        _timer.Tick += (_, _) => Close();
        Closed += (_, _) =>
        {
            _current = null;
            _timer.Stop();
            PlaySound(null, 0, 0);
        };
    }

    /// <summary>A second call while it rings only starts the time again.</summary>
    public static void Ring(string caller)
    {
        var isNew = _current is null;
        var window = _current ??= new RingWindow();
        window.Caller.Text = $"{caller} is calling this PC";
        window._timer.Start();
        SetThreadExecutionState(DisplayRequired); // turns the screen on
        if (!isNew) return;
        PlaySound("Notification.Looping.Call", 0, SoundAlias | SoundAsync | SoundLoop);
        window.Activate();
        window.StopButton.Focus(FocusState.Programmatic);
    }

    public static void StopRinging() => _current?.Close();

    private void OnStop(object sender, RoutedEventArgs e) => Close();

    private const uint DisplayRequired = 0x2;
    private const uint SoundAsync = 0x1;
    private const uint SoundLoop = 0x8;
    private const uint SoundAlias = 0x10000;

    [LibraryImport("winmm.dll", EntryPoint = "PlaySoundW", StringMarshalling = StringMarshalling.Utf16)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool PlaySound(string? sound, nint module, uint flags);

    [LibraryImport("kernel32.dll")]
    private static partial uint SetThreadExecutionState(uint flags);

    [LibraryImport("user32.dll")]
    private static partial uint GetDpiForWindow(nint window);
}
