using System.Diagnostics;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.Documents;
using Avalonia.Input;
using Avalonia.Media;
using Avalonia.Media.Immutable;
using Avalonia.Threading;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>
/// Shows how the devices are connected: solid lines for the network, dotted ones for Bluetooth, through which other
/// device, and moving dots in the direction of files. It only draws again when something changes or files move.
/// </summary>
public sealed class MapView : Control
{
    private const double Radius = ConnectionMap.Radius, IconSize = 22, LabelHeight = ConnectionMap.LabelHeight, MaxLabel = ConnectionMap.MaxLabelWidth, PairDistance = 200;
    private readonly DispatcherTimer _frames = new();
    private readonly Stopwatch _time = Stopwatch.StartNew();
    private IReadOnlyList<MapDevice> _devices = [];

    public MapView()
    {
        Height = 260;
        Cursor = new Cursor(StandardCursorType.Hand);
        _frames.Tick += (_, _) =>
        {
            // Nobody sees a hidden or minimized window.
            if (TopLevel.GetTopLevel(this) is Window { IsVisible: true, WindowState: not WindowState.Minimized }) InvalidateVisual();
        };
    }

    public void Show(IReadOnlyList<MapDevice> devices)
    {
        var isSame = devices.Select(ShapeOf).SequenceEqual(_devices.Select(ShapeOf));
        _devices = devices;
        if (isSame) return;
        IsVisible = devices.Count > 0;
        Height = devices.Count switch { 1 => 100, > 10 => 420, > 8 => 340, _ => 260 };
        // The slow dots of an idle map need few pictures.
        _frames.Interval = TimeSpan.FromMilliseconds(devices.Any(d => d.Sends || d.Receives) ? 33 : 100);
        _frames.IsEnabled = Moves;
        Avalonia.Automation.AutomationProperties.SetName(this, string.Join("; ", devices.Select(d => d.Text)));
        InvalidateVisual();
    }

    /// <summary>Everything that is drawn.</summary>
    private static object ShapeOf(MapDevice device) => (device.Device.Id, device.Device.Label, device.Link, device.Sends, device.Receives, device.Through?.Device.Id, device.X, device.Y, device.Text);

    private bool Moves => IsEffectivelyVisible && _devices.Any(d => d.Link != LinkKind.None) && Animates;

    /// <summary>GTK keeps the wish for less motion in this setting; other desktops follow it.</summary>
    private static bool Animates { get; } = Environment.GetEnvironmentVariable("GTK_ENABLE_ANIMATIONS") != "0";

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        _frames.Stop();
        base.OnDetachedFromVisualTree(e);
    }

    private Point Center => new(IsPair ? Bounds.Width / 2 - PairDistance / 2 : Bounds.Width / 2, (Bounds.Height - LabelHeight) / 2);

    /// <summary>One device and this PC stand next to each other in the middle.</summary>
    private bool IsPair => _devices.Count == 1;

    private Point PlaceOf(MapDevice device)
    {
        if (IsPair) return new Point(Center.X + PairDistance, Center.Y);
        var (roomX, roomY) = (Bounds.Width / 2 - MaxLabel / 2, (Bounds.Height - LabelHeight) / 2 - Radius - 2);
        return new Point(Center.X + (device.X - 0.5) * 2 * roomX, Center.Y + (device.Y - 0.5) * 2 * roomY);
    }

    private IBrush Brush(string key) => this.TryFindResource(key, ActualThemeVariant, out var brush) && brush is IBrush found ? found : Brushes.Gray;

    public override void Render(DrawingContext context)
    {
        // Without a background, clicks between the lines would go through.
        context.FillRectangle(Brushes.Transparent, new Rect(Bounds.Size));
        var accent = Brush("SystemControlHighlightAccentBrush");
        foreach (var device in _devices.Where(d => d.Link != LinkKind.None))
        {
            var (from, to) = (device.Through is { } middle ? PlaceOf(middle) : Center, PlaceOf(device));
            context.DrawLine(new Pen(accent, 2, device.Link == LinkKind.Bluetooth ? new DashStyle([1, 3], 0) : null, PenLineCap.Round), from, to);
            if (device.Sends) DrawDots(context, accent, from, to, device.Receives ? 5 : 0);
            if (device.Receives) DrawDots(context, accent, to, from, device.Sends ? 5 : 0);
            if (Animates && device is { Sends: false, Receives: false })
            {
                using var _ = context.PushOpacity(ConnectionMap.IdleOpacity);
                DrawIdleDot(context, accent, from, to);
                DrawIdleDot(context, accent, to, from);
            }
        }
        var places = _devices.Select(PlaceOf).Append(Center).Select(p => (p.X, p.Y)).ToList();
        DrawNode(context, places, Center, "Pc", "This PC", accent, 1);
        foreach (var device in _devices)
        {
            var isOn = device.Link != LinkKind.None;
            DrawNode(context, places, PlaceOf(device), device.Device.Kind switch { DeviceKind.Pc => "Pc", DeviceKind.Tablet => "Tablet", _ => "Phone" }, device.Device.Label,
                isOn ? accent : Brush("SecondaryBrush"), isOn ? 1 : 0.55);
        }
    }

    private void DrawIdleDot(DrawingContext context, IBrush brush, Point from, Point to)
    {
        var way = to - from;
        var length = Math.Sqrt(way.X * way.X + way.Y * way.Y);
        if (length <= 2 * Radius) return;
        var (x, y) = (way.X / length, way.Y / length);
        var at = Radius + _time.Elapsed.TotalSeconds * ConnectionMap.IdleSpeed % (length - 2 * Radius);
        context.DrawEllipse(brush, null, new Point(from.X + x * at - y * 5, from.Y + y * at + x * 5), 2.5, 2.5);
    }

    /// <param name="beside">Both directions run next to each other.</param>
    private void DrawDots(DrawingContext context, IBrush brush, Point from, Point to, double beside)
    {
        var way = to - from;
        var length = Math.Sqrt(way.X * way.X + way.Y * way.Y);
        if (length < 1) return;
        var (x, y) = (way.X / length, way.Y / length);
        var start = Animates ? _time.Elapsed.TotalSeconds * ConnectionMap.Speed % ConnectionMap.DotDistance : ConnectionMap.DotDistance / 2;
        for (var at = Radius + start; at < length - Radius; at += ConnectionMap.DotDistance)
        {
            context.DrawEllipse(brush, null, new Point(from.X + x * at - y * beside, from.Y + y * at + x * beside), 3.5, 3.5);
        }
    }

    private void DrawNode(DrawingContext context, List<(double X, double Y)> places, Point at, string icon, string name, IBrush brush, double opacity)
    {
        context.DrawEllipse(Brush("CardBrush"), new Pen(brush, 2), at, Radius, Radius);
        using (context.PushOpacity(opacity))
        {
            if (Ui.Shape(icon) is { } shape)
            {
                // The icons are drawn on a field of 24.
                using var _ = context.PushTransform(Matrix.CreateScale(IconSize / 24, IconSize / 24) * Matrix.CreateTranslation(at.X - IconSize / 2, at.Y - IconSize / 2));
                context.DrawGeometry(Brush("TextControlForeground"), null, shape);
            }
            var width = ConnectionMap.LabelWidth((at.X, at.Y), places);
            var text = new FormattedText(name, System.Globalization.CultureInfo.CurrentCulture, FlowDirection.LeftToRight, new Typeface(TextElement.GetFontFamily(this)), 12, Brush("TextControlForeground"))
            {
                MaxTextWidth = width, MaxLineCount = 1, Trimming = TextTrimming.CharacterEllipsis, TextAlignment = TextAlignment.Center,
            };
            context.DrawText(text, new Point(at.X - width / 2, at.Y + Radius + 2));
        }
    }

    private MapDevice? DeviceAt(Point point) => _devices.FirstOrDefault(d => PlaceOf(d) is var place && Math.Abs(place.X - point.X) < MaxLabel / 2 && point.Y > place.Y - Radius && point.Y < place.Y + Radius + LabelHeight);

    protected override void OnPointerMoved(PointerEventArgs e)
    {
        base.OnPointerMoved(e);
        ToolTip.SetTip(this, DeviceAt(e.GetPosition(this))?.Text);
    }

    protected override void OnPointerPressed(PointerPressedEventArgs e)
    {
        base.OnPointerPressed(e);
        if (DeviceAt(e.GetPosition(this)) is { } device) App.Window.OpenDevice(device.Device);
    }
}
