using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Shapes;
using Windows.Foundation;

namespace EcoLink.App.Views;

/// <summary>
/// Shows how the devices are connected: solid lines for the network, dotted ones for Bluetooth, through which other
/// device, and moving dots in the direction of files.
/// </summary>
public sealed partial class MapView : UserControl
{
    private const double Radius = ConnectionMap.Radius, LabelWidth = ConnectionMap.MaxLabelWidth, LabelHeight = ConnectionMap.LabelHeight, DotSize = 7, BetweenDirections = 10, PairDistance = 200;
    private readonly Canvas _canvas = new();
    private readonly List<Storyboard> _moving = [];
    private IReadOnlyList<MapDevice> _devices = [];
    private bool _queued;

    public MapView()
    {
        Content = _canvas;
        IsTabStop = false;
        SizeChanged += (_, _) => Draw();
        ActualThemeChanged += (_, _) => Draw();
        Loaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged += OnDevices;
            foreach (var device in App.Hub.Devices) device.PropertyChanged += OnDevice;
            App.Hub.Transfers.Changed += UpdateSoon;
            App.Hub.Sync.Changed += UpdateSoon;
            Update();
        };
        Unloaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged -= OnDevices;
            foreach (var device in App.Hub.Devices) device.PropertyChanged -= OnDevice;
            App.Hub.Transfers.Changed -= UpdateSoon;
            App.Hub.Sync.Changed -= UpdateSoon;
            Stop();
            // Drawn again when the page comes back.
            _devices = [];
        };
    }

    private void OnDevices(object? sender, System.Collections.Specialized.NotifyCollectionChangedEventArgs e)
    {
        foreach (Device device in e.OldItems ?? Array.Empty<Device>()) device.PropertyChanged -= OnDevice;
        foreach (Device device in e.NewItems ?? Array.Empty<Device>()) device.PropertyChanged += OnDevice;
        UpdateSoon();
    }

    private void OnDevice(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(Device.IsConnected) or nameof(Device.IsOnBluetooth) or nameof(Device.Through) or nameof(Device.SendsStream) or nameof(Device.Label) or nameof(Device.StatusText)) UpdateSoon();
    }

    private void UpdateSoon()
    {
        if (_queued) return;
        _queued = DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            _queued = false;
            if (IsLoaded) Update();
        });
    }

    private void Update()
    {
        var devices = ConnectionMap.Build(App.Hub);
        // Progress of a file is no reason to draw again: the dots would jump.
        var isSame = devices.Select(ShapeOf).SequenceEqual(_devices.Select(ShapeOf));
        _devices = devices;
        if (isSame)
        {
            foreach (var device in devices)
            {
                if (_circles.TryGetValue(device.Device, out var circle)) Describe(circle, device.Text);
            }
            return;
        }
        Visibility = DevicesPage.If(devices.Count > 0);
        Height = devices.Count switch { 1 => 100, > 10 => 420, > 8 => 340, _ => 260 };
        Draw();
    }

    private static (Device, string, double, double, LinkKind, Device?, bool, bool) ShapeOf(MapDevice d) => (d.Device, d.Device.Label, d.X, d.Y, d.Link, d.Through?.Device, d.Sends, d.Receives);

    private readonly Dictionary<Device, Button> _circles = [];

    private static void Describe(Button circle, string text)
    {
        AutomationProperties.SetName(circle, text);
        ToolTipService.SetToolTip(circle, text);
    }

    private static bool Animates => new Windows.UI.ViewManagement.UISettings().AnimationsEnabled;

    /// <summary>One device and this PC stand next to each other in the middle.</summary>
    private bool IsPair => _devices.Count == 1;

    private Point Center => new(IsPair ? ActualWidth / 2 - PairDistance / 2 : ActualWidth / 2, (Height - LabelHeight) / 2);

    private Point PlaceOf(MapDevice device) => IsPair ? new(Center.X + PairDistance, Center.Y) : new(
        Center.X + (device.X - 0.5) * 2 * Math.Max(ActualWidth / 2 - LabelWidth / 2, 0),
        Center.Y + (device.Y - 0.5) * 2 * ((Height - LabelHeight) / 2 - Radius - 2));

    private void Stop()
    {
        foreach (var moving in _moving) moving.Stop();
        _moving.Clear();
    }

    private void Draw()
    {
        Stop();
        _canvas.Children.Clear();
        _circles.Clear();
        if (ActualWidth < 1 || _devices.Count == 0) return;
        var accent = (Brush)Application.Current.Resources["AccentFillColorDefaultBrush"];
        var quiet = (Brush)Application.Current.Resources["ControlStrongStrokeColorDefaultBrush"];
        foreach (var device in _devices.Where(d => d.Link != LinkKind.None))
        {
            var (from, to) = (device.Through is { } middle ? PlaceOf(middle) : Center, PlaceOf(device));
            var line = LineOf(from, to, 0, accent, 2);
            if (device.Link == LinkKind.Bluetooth) (line.StrokeDashArray, line.StrokeDashCap) = ([0, 3], PenLineCap.Round);
            if (device.Link == LinkKind.Bluetooth) line.StrokeThickness = 3;
            _canvas.Children.Add(line);
            var beside = device is { Sends: true, Receives: true } ? BetweenDirections / 2 : 0;
            if (device.Sends) AddDots(from, to, beside, accent);
            if (device.Receives) AddDots(to, from, beside, accent);
            if (device is { Sends: false, Receives: false })
            {
                AddIdleDot(from, to, accent);
                AddIdleDot(to, from, accent);
            }
        }
        var places = _devices.Select(PlaceOf).Append(Center).Select(p => (p.X, p.Y)).ToList();
        AddNode(places, Center, DevicesPage.Glyph(DeviceKind.Pc), "This PC", "This PC", accent, null);
        foreach (var device in _devices)
        {
            var isOn = device.Link != LinkKind.None;
            AddNode(places, PlaceOf(device), DevicesPage.Glyph(device.Device.Kind), device.Device.Label, device.Text, isOn ? accent : quiet, device.Device, isOn ? 1 : 0.55);
        }
    }

    /// <param name="beside">Moves the line to its right, so that both directions run next to each other.</param>
    private static Line LineOf(Point from, Point to, double beside, Brush brush, double thickness)
    {
        var length = Math.Max(Math.Sqrt(Math.Pow(to.X - from.X, 2) + Math.Pow(to.Y - from.Y, 2)), 1);
        var (x, y) = ((to.X - from.X) / length, (to.Y - from.Y) / length);
        return new Line
        {
            X1 = from.X + x * Radius - y * beside, Y1 = from.Y + y * Radius + x * beside,
            X2 = to.X - x * Radius - y * beside, Y2 = to.Y - y * Radius + x * beside,
            Stroke = brush, StrokeThickness = thickness,
        };
    }

    private void AddDots(Point from, Point to, double beside, Brush brush)
    {
        // Dashes without length and with round ends are dots.
        const double distance = ConnectionMap.DotDistance / DotSize;
        var dots = LineOf(from, to, beside, brush, DotSize);
        (dots.StrokeDashArray, dots.StrokeDashCap) = ([0, distance], PenLineCap.Round);
        _canvas.Children.Add(dots);
        if (!Animates) return;
        var move = new DoubleAnimation
        {
            From = 0, To = -distance, Duration = TimeSpan.FromSeconds(ConnectionMap.DotDistance / ConnectionMap.Speed),
            RepeatBehavior = RepeatBehavior.Forever, EnableDependentAnimation = true,
        };
        Storyboard.SetTarget(move, dots);
        Storyboard.SetTargetProperty(move, "StrokeDashOffset");
        var story = new Storyboard { Children = { move } };
        story.Begin();
        _moving.Add(story);
    }

    /// <summary>Moves a small dot along the line. The compositor does this alone, without work for the app.</summary>
    private void AddIdleDot(Point from, Point to, Brush brush)
    {
        if (!Animates) return;
        const double size = 5;
        var line = LineOf(from, to, BetweenDirections / 2, brush, 1);
        var place = new TranslateTransform();
        var dot = new Ellipse { Width = size, Height = size, Fill = brush, Opacity = ConnectionMap.IdleOpacity, RenderTransform = place, IsHitTestVisible = false };
        _canvas.Children.Add(dot);
        var story = new Storyboard();
        var time = TimeSpan.FromSeconds(Math.Max(Math.Sqrt(Math.Pow(line.X2 - line.X1, 2) + Math.Pow(line.Y2 - line.Y1, 2)) / ConnectionMap.IdleSpeed, 1));
        foreach (var (property, start, end) in new[] { ("X", line.X1, line.X2), ("Y", line.Y1, line.Y2) })
        {
            var move = new DoubleAnimation { From = start - size / 2, To = end - size / 2, Duration = time, RepeatBehavior = RepeatBehavior.Forever };
            Storyboard.SetTarget(move, place);
            Storyboard.SetTargetProperty(move, property);
            story.Children.Add(move);
        }
        story.Begin();
        _moving.Add(story);
    }

    private void AddNode(List<(double X, double Y)> places, Point at, string glyph, string name, string text, Brush brush, Device? device, double opacity = 1)
    {
        var circle = new Button
        {
            Width = Radius * 2, Height = Radius * 2, Padding = new(0), CornerRadius = new(Radius), BorderBrush = brush, BorderThickness = new(2),
            Background = (Brush)Application.Current.Resources["SolidBackgroundFillColorBaseBrush"],
            Content = new FontIcon { Glyph = glyph, FontSize = 20, Opacity = opacity }, IsHitTestVisible = device is not null, IsTabStop = device is not null,
        };
        Describe(circle, text);
        if (device is not null)
        {
            _circles[device] = circle;
            circle.Click += (_, _) => App.Window.OpenDevice(device);
        }
        var width = ConnectionMap.LabelWidth((at.X, at.Y), places);
        var label = new TextBlock
        {
            Width = width, Text = name, FontSize = 12, Opacity = opacity, TextAlignment = TextAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis,
        };
        AutomationProperties.SetAccessibilityView(label, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
        Canvas.SetLeft(circle, at.X - Radius);
        Canvas.SetTop(circle, at.Y - Radius);
        Canvas.SetLeft(label, at.X - width / 2);
        Canvas.SetTop(label, at.Y + Radius + 2);
        _canvas.Children.Add(circle);
        _canvas.Children.Add(label);
    }
}
