using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>
/// The ongoing calls in a small window on top of everything else. The user can drag it to any place, and it appears
/// there again with the next call. It does not take the keyboard away from another program.
/// </summary>
public sealed class CallWindow : Window
{
    private const string Setting = "call_window", PlaceSetting = "call_window_place";
    private const int Edge = 16;
    private static CallWindow? _current;
    /// <summary>The user closed it. It stays away until the next call.</summary>
    private static bool _isUnwanted;

    private bool _isEnding, _isPlaced;
    private PixelPoint? _moved;

    private CallWindow()
    {
        (Title, Width, SizeToContent) = ("Ongoing call", 400, SizeToContent.Height);
        (Topmost, ShowActivated, ShowInTaskbar, CanResize) = (true, false, false, false);
        WindowDecorations = WindowDecorations.None;
        Icon = App.Window.Icon;
        var close = new Button { Classes = { "quiet" }, Content = Ui.Icon("Close", 14) };
        Avalonia.Automation.AutomationProperties.SetName(close, "Hide until the next call");
        ToolTip.SetTip(close, "Hide until the next call");
        close.Click += (_, _) => Close();
        Grid.SetColumn(close, 2);
        var title = Ui.Text("Ongoing call", "secondary");
        title.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(title, 1);
        var handle = new Grid
        {
            ColumnDefinitions = new ColumnDefinitions("Auto,*,Auto"), ColumnSpacing = 8, Background = Brushes.Transparent, Cursor = new Cursor(StandardCursorType.SizeAll),
            Children = { Ui.Icon("Call", 14), title, close },
        };
        ToolTip.SetTip(handle, "Drag to move");
        handle.PointerPressed += (_, e) =>
        {
            if (e.GetCurrentPoint(handle).Properties.IsLeftButtonPressed) BeginMoveDrag(e);
        };
        Content = new Border
        {
            [!Border.BackgroundProperty] = this.GetResourceObservable("PageBrush").ToBinding(), [!Border.BorderBrushProperty] = this.GetResourceObservable("CardBorderBrush").ToBinding(),
            BorderThickness = new(1), Padding = new(12, 4, 12, 12),
            Child = new StackPanel { Spacing = 4, Children = { handle, new CallCards { OnlyAnswered = true } } },
        };
        Opened += (_, _) =>
        {
            Place();
            _isPlaced = true;
        };
        PositionChanged += (_, e) =>
        {
            if (_isPlaced) _moved = e.Point;
        };
        Closed += (_, _) =>
        {
            if (_moved is { } place) App.Hub.SetSetting(PlaceSetting, $"{place.X} {place.Y}");
            if (!_isEnding) _isUnwanted = true;
            if (_current == this) _current = null;
        };
    }

    internal static CallWindow? Current => _current;

    public static bool IsWanted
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
        var hasCalls = App.Hub.Devices.Any(d => d.IsInCall);
        if (!hasCalls) _isUnwanted = false;
        if (!hasCalls || !IsWanted || _isUnwanted) CloseNow();
        else if (_current is null)
        {
            _current = new CallWindow();
            _current.Show();
        }
    }

    public static void CloseNow()
    {
        if (_current is not { } window) return;
        window._isEnding = true;
        window.Close();
    }

    /// <summary>Where the user left it. At first in the upper right corner, where it covers little.</summary>
    private void Place()
    {
        if (App.Hub.GetSetting(PlaceSetting)?.Split(' ') is [var left, var top] && int.TryParse(left, out var x) && int.TryParse(top, out var y)
            // The screen it was on may be gone.
            && Screens.All.Any(s => s.WorkingArea.Contains(new PixelPoint(x + 40, y + 10))))
        {
            Position = new PixelPoint(x, y);
        }
        else if (Screens.Primary is { } screen)
        {
            Position = new PixelPoint(screen.WorkingArea.Right - (int)((Width + Edge) * screen.Scaling), screen.WorkingArea.Y + (int)(Edge * screen.Scaling));
        }
    }
}
