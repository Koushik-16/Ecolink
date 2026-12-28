using System.Runtime.InteropServices;
using EcoLink.App.Views;
using EcoLink.Core;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Graphics;

namespace EcoLink.App;

/// <summary>
/// The ongoing calls in a small window on top of everything else. The user can drag it to any place, and it appears
/// there again with the next call. It never takes the keyboard away from another program.
/// </summary>
public sealed partial class CallWindow : Window
{
    private const string Setting = "call_window", PlaceSetting = "call_window_place";
    private const int CardWidth = 400, Border = 16;
    private static CallWindow? _current;
    /// <summary>The user closed it. It stays away until the next call.</summary>
    private static bool _isUnwanted;

    private readonly List<Device> _phones = [];
    private bool _isEnding;

    private CallWindow()
    {
        InitializeComponent();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(Handle);
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.ico"));
        AppWindow.IsShownInSwitchers = false;
        var presenter = OverlappedPresenter.Create();
        (presenter.IsAlwaysOnTop, presenter.IsResizable, presenter.IsMaximizable, presenter.IsMinimizable) = (true, false, false, false);
        AppWindow.SetPresenter(presenter);
        AppWindow.Move(Place());
        Calls.SizeChanged += (_, _) => Fit();
        AppWindow.Changed += (_, e) =>
        {
            if (e.DidPositionChange && AppWindow.IsVisible) _moved = true;
        };
        Closed += (_, _) =>
        {
            if (_moved) App.Hub.SetSetting(PlaceSetting, $"{AppWindow.Position.X} {AppWindow.Position.Y}");
            if (!_isEnding) _isUnwanted = true;
            if (_current == this) _current = null;
        };
    }

    private bool _moved;

    public static bool IsEnabled
    {
        get => App.Hub.GetSetting(Setting) != "off";
        set
        {
            App.Hub.SetSetting(Setting, value ? "on" : "off");
            Update();
        }
    }

    /// <summary>Call it when the calls of a phone changed.</summary>
    public static void Update()
    {
        var phones = App.Hub.Devices.Where(d => d.IsInCall).ToList();
        if (phones.Count == 0) _isUnwanted = false;
        if (phones.Count == 0 || !IsEnabled || _isUnwanted)
        {
            CloseNow();
            return;
        }
        var isNew = _current is null;
        var window = _current ??= new CallWindow();
        if (!window._phones.SequenceEqual(phones))
        {
            foreach (var gone in window._phones.Except(phones).ToList())
            {
                window.Calls.Children.RemoveAt(window._phones.IndexOf(gone));
                window._phones.Remove(gone);
            }
            foreach (var phone in phones.Except(window._phones).ToList())
            {
                window.Calls.Children.Add(new PhoneCalls(phone, named: true));
                window._phones.Add(phone);
            }
        }
        if (!isNew) return;
        window.Fit();
        window.AppWindow.Show(activateWindow: false);
    }

    public static void CloseNow()
    {
        if (_current is not { } window) return;
        window._isEnding = true;
        window.Close();
    }

    /// <summary>As high as its content, without leaving the screen.</summary>
    private void Fit()
    {
        var scale = GetDpiForWindow(WinRT.Interop.WindowNative.GetWindowHandle(this)) / 96.0;
        Calls.Measure(new Windows.Foundation.Size(CardWidth, double.PositiveInfinity));
        var size = new SizeInt32((int)(CardWidth * scale), (int)Math.Ceiling((Math.Max(Calls.DesiredSize.Height, 80) + Handle.Height) * scale));
        if (AppWindow.ClientSize.Height == size.Height && AppWindow.ClientSize.Width == size.Width) return;
        AppWindow.ResizeClient(size);
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        var (x, y) = (Inside(AppWindow.Position.X, area.X, area.Width, AppWindow.Size.Width), Inside(AppWindow.Position.Y, area.Y, area.Height, AppWindow.Size.Height));
        if ((x, y) == (AppWindow.Position.X, AppWindow.Position.Y)) return;
        var moved = _moved;
        AppWindow.Move(new PointInt32(x, y));
        _moved = moved;
    }

    private static int Inside(int at, int start, int length, int size) => Math.Clamp(at, start, Math.Max(start, start + length - size));

    /// <summary>Where the user left it. At first in the upper right corner, where it covers little.</summary>
    private PointInt32 Place()
    {
        if (App.Hub.GetSetting(PlaceSetting)?.Split(' ') is [var left, var top] && int.TryParse(left, out var x) && int.TryParse(top, out var y))
        {
            // The screen it was on may be gone.
            var known = DisplayArea.GetFromPoint(new PointInt32(x, y), DisplayAreaFallback.Nearest).WorkArea;
            return new PointInt32(Inside(x, known.X, known.Width, 200), Inside(y, known.Y, known.Height, 100));
        }
        var area = DisplayArea.Primary.WorkArea;
        var scale = GetDpiForWindow(WinRT.Interop.WindowNative.GetWindowHandle(this)) / 96.0;
        return new PointInt32(area.X + area.Width - (int)((CardWidth + Border * 2) * scale), area.Y + (int)(Border * scale));
    }

    [LibraryImport("user32.dll")]
    private static partial uint GetDpiForWindow(nint window);
}
