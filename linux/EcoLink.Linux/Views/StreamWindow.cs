using System.Runtime.InteropServices;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Input.Platform;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform;
using Avalonia.Threading;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

/// <summary>Draws the newest picture of a video, as large as fits.</summary>
internal sealed class PictureView : Control
{
    /// <summary>One is shown, one may still be drawn, one is written.</summary>
    private readonly WriteableBitmap?[] _pictures = new WriteableBitmap?[3];
    private readonly Lock _lock = new();
    private int _shown = -1, _next;
    private bool _posted;

    public PixelSize Picture { get; private set; }

    public void Start(int width, int height)
    {
        lock (_lock)
        {
            foreach (var picture in _pictures) picture?.Dispose();
            for (var i = 0; i < _pictures.Length; i++) _pictures[i] = new WriteableBitmap(new PixelSize(width, height), new Vector(96, 96), PixelFormat.Bgra8888, AlphaFormat.Opaque);
            (_shown, _next, Picture) = (-1, 0, new PixelSize(width, height));
        }
    }

    /// <summary>Comes on the thread of the decoder. Pictures nobody could see in time are replaced by the next one.</summary>
    public void Show(byte[] bgra)
    {
        lock (_lock)
        {
            if (_pictures[_next] is not { } picture || bgra.Length != Picture.Width * Picture.Height * 4) return;
            using (var buffer = picture.Lock())
            {
                for (var y = 0; y < Picture.Height; y++) Marshal.Copy(bgra, y * Picture.Width * 4, buffer.Address + y * buffer.RowBytes, Picture.Width * 4);
            }
            if (_posted) return;
            _posted = true;
        }
        Dispatcher.UIThread.Post(() =>
        {
            lock (_lock)
            {
                _posted = false;
                _shown = _next;
                _next = (_next + 1) % _pictures.Length;
            }
            InvalidateVisual();
        }, DispatcherPriority.Render);
    }

    /// <summary>Where the picture is, without the black border.</summary>
    public Rect Place
    {
        get
        {
            if (Picture.Width == 0) return default;
            var scale = Math.Min(Bounds.Width / Picture.Width, Bounds.Height / Picture.Height);
            var size = new Size(Picture.Width * scale, Picture.Height * scale);
            return new Rect(new Point((Bounds.Width - size.Width) / 2, (Bounds.Height - size.Height) / 2), size);
        }
    }

    public override void Render(DrawingContext context)
    {
        context.FillRectangle(Brushes.Black, new Rect(Bounds.Size));
        if (_shown >= 0 && _pictures[_shown] is { } picture) context.DrawImage(picture, new Rect(picture.Size), Place);
    }

    public void Save(string file)
    {
        if (_shown >= 0) _pictures[_shown]?.Save(file, PngBitmapEncoderOptions.Default);
    }
}

/// <summary>Shows the screen or a camera of one device, and controls it if the device allows that.</summary>
public sealed class StreamWindow : Window
{
    private static readonly Dictionary<(Device, StreamKind), StreamWindow> Windows = [];
    /// <summary>The device opens a new stream when it is turned.</summary>
    private static readonly TimeSpan RestartTime = TimeSpan.FromSeconds(3), LongPress = TimeSpan.FromMilliseconds(500);

    private static readonly (string Name, string Title, uint Default, (uint Value, string Text)[] Choices)[] Qualities =
    [
        ("size", "Resolution", 1920, [(1280, "1280 – fastest"), (1920, "1920"), (2560, "2560"), (0, "Full resolution")]),
        ("fps", "Frames per second", 60, [(30, "30"), (60, "60"), (120, "120")]),
        ("kbps", "Data rate", 0, [(0, "Automatic"), (2000, "2 Mbit/s"), (4000, "4 Mbit/s"), (8000, "8 Mbit/s"), (16000, "16 Mbit/s"), (25000, "25 Mbit/s")]),
    ];

    private readonly Device _device;
    private readonly StreamKind _kind;
    private readonly PictureView _view = new() { Focusable = true };
    private readonly TextBlock _text = new() { Foreground = Brushes.White, TextWrapping = TextWrapping.Wrap, TextAlignment = TextAlignment.Center };
    private readonly StackPanel _waiting;
    private readonly ProgressBar _busy = new() { IsIndeterminate = true };
    private readonly WrapPanel _bar = new() { HorizontalAlignment = HorizontalAlignment.Center, ItemSpacing = 4 };
    private readonly DispatcherTimer _ended = new() { Interval = RestartTime };
    private CameraOptions _camera = new(false, 1, false);
    private VideoLink? _video;
    private ulong? _stream;
    private bool _closed, _sized, _soundStarted;
    private (Point Start, Point Last, DateTime Time)? _press;

    private bool CanControl => _kind == StreamKind.Screen && _device.Features.Contains("input");

    private StreamWindow(Device device, StreamKind kind)
    {
        (_device, _kind) = (device, kind);
        (Width, Height, MinWidth, MinHeight) = (420, 800, 240, 240);
        Icon = App.Window.Icon;
        Background = Brushes.Black;
        _waiting = new StackPanel { MaxWidth = 320, Margin = new(24), Spacing = 16, VerticalAlignment = VerticalAlignment.Center, Children = { _busy, _text } };
        BuildBar();
        var bar = new Border { Child = _bar, [!Border.BackgroundProperty] = this.GetResourceObservable("PageBrush").ToBinding(), Padding = new(4) };
        DockPanel.SetDock(bar, Dock.Bottom);
        Content = new DockPanel { Children = { bar, new Panel { Children = { _view, _waiting } } } };
        _view.PointerPressed += OnPressed;
        _view.PointerMoved += (_, e) =>
        {
            if (_press is { } press && ToPicture(e.GetPosition(_view)) is { } point) _press = press with { Last = point };
        };
        _view.PointerReleased += OnReleased;
        _view.PointerWheelChanged += OnWheel;
        _view.TextInput += (_, e) =>
        {
            if (e.Text is { Length: > 0 } text) Control("text", text: text);
        };
        KeyDown += OnKey;
        _ended.Tick += (_, _) => Close();
        App.Hub.StreamEnded += OnStreamEnded;
        App.Hub.StreamControlled += OnControlled;
        device.PropertyChanged += OnDeviceChanged;
        Closed += (_, _) => OnClosed();
    }

    /// <summary>Asks the device for its screen or camera and shows it as soon as it comes.</summary>
    /// <param name="app">The app that was opened on the device, for the title.</param>
    public static void Request(Device device, StreamKind kind, string? app = null)
    {
        var window = For(device, kind);
        window.Title = app is null ? $"{device.Name} – {(kind == StreamKind.Screen ? "screen" : "camera")}" : $"{app} – {device.Name}";
        window.Show();
        window.Activate();
        if (window._stream is null) window.Ask();
    }

    /// <summary>A stream started, asked for or not.</summary>
    public static void Show(Device device, StreamKind kind, StreamInfo info, ulong id)
    {
        if (App.Hub.TakeStream(id) is not { } stream) return;
        var window = For(device, kind);
        window.Title ??= device.Name;
        window.Show();
        window.Start(stream, info, id);
    }

    public static void CloseAll()
    {
        foreach (var window in Windows.Values.ToList()) window.Close();
    }

    private static StreamWindow For(Device device, StreamKind kind)
    {
        if (!Windows.TryGetValue((device, kind), out var window)) Windows[(device, kind)] = window = new StreamWindow(device, kind) { Title = device.Name };
        return window;
    }

    private void Ask()
    {
        if (!VideoLink.IsPossible)
        {
            ShowMessage("To show videos, EcoLink needs the program ffmpeg. The Devices page helps you to install it.");
            return;
        }
        _text.Text = _kind == StreamKind.Screen ? $"Allow screen sharing on {_device.Name}." : $"Allow the camera on {_device.Name}.";
        _busy.IsVisible = _waiting.IsVisible = true;
        Request();
    }

    private void Request() => App.Hub.ControlStream(_device, _kind, new StreamAction.Request(new StreamOptions(
        VideoLink.InOrder(App.Hub.GetSetting(QualitySetting("codec"))), Quality("size"), Quality("fps"), Quality("kbps"), _kind == StreamKind.Camera ? _camera : null)));

    private void Start(MediaReceiver stream, StreamInfo info, ulong id)
    {
        _ended.Stop();
        StopPlaying();
        var (width, height) = VideoLink.SizeOf(info);
        _view.Start(Math.Max(width, 2), Math.Max(height, 2));
        _video = VideoLink.Start(stream, info, () => App.Hub.ControlStream(_device, _kind, new StreamAction.KeyFrame(true)), _view.Show);
        if (_video is null)
        {
            stream.Stop();
            stream.Dispose();
            ShowMessage($"The video of {_device.Name} cannot be shown. Is ffmpeg installed?");
            return;
        }
        _stream = id;
        FitWindow(width, height);
        _waiting.IsVisible = false;
        _view.Focus();
        if (_kind == StreamKind.Screen && PlaysSound) StartSound();
    }

    private void StopPlaying()
    {
        _video?.Dispose();
        (_video, _stream) = (null, null);
    }

    private void ShowMessage(string text)
    {
        if (_closed) return;
        _text.Text = text;
        _busy.IsVisible = false;
        _waiting.IsVisible = true;
    }

    private void OnStreamEnded(ulong id)
    {
        if (id != _stream) return;
        _stream = null;
        _ended.Start();
    }

    private void OnControlled(Device device, StreamKind kind, StreamAction action)
    {
        if (device != _device || kind != _kind || action is not StreamAction.Stop(var reason)) return;
        StopPlaying();
        ShowMessage(reason switch { "declined" => $"Sharing was declined on {_device.Name}.", "" => $"{_device.Name} stopped sharing.", _ => reason });
    }

    private void OnDeviceChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(Device.Features)) BuildBar();
    }

    private void OnClosed()
    {
        _closed = true;
        _ended.Stop();
        Windows.Remove((_device, _kind));
        App.Hub.StreamEnded -= OnStreamEnded;
        App.Hub.StreamControlled -= OnControlled;
        _device.PropertyChanged -= OnDeviceChanged;
        StopSound();
        App.Hub.ControlStream(_device, _kind, new StreamAction.Stop(""));
        StopPlaying();
    }

    /// <summary>Gives the window the shape of the picture, as large as fits well on the screen.</summary>
    private void FitWindow(int width, int height)
    {
        if (WindowState != WindowState.Normal || Screens.ScreenFromWindow(this) is not { } screen) return;
        var (roomX, roomY) = (screen.WorkingArea.Width / screen.Scaling * 0.7, screen.WorkingArea.Height / screen.Scaling * 0.85 - 48);
        var scale = Math.Min(roomX / width, roomY / height);
        (Width, Height) = (width * scale, height * scale + 48);
        if (_sized) return;
        _sized = true;
        Position = new PixelPoint(screen.WorkingArea.X + (int)(screen.WorkingArea.Width - Width * screen.Scaling) / 2, screen.WorkingArea.Y + (int)(screen.WorkingArea.Height - Height * screen.Scaling) / 2);
    }

    // ---- Bar and quality ---------------------------------------------------

    private void BuildBar()
    {
        _bar.Children.Clear();
        void Add(string title, string icon, Action<Control> run)
        {
            var button = new Button { Classes = { "quiet" }, Content = Ui.Icon(icon), Focusable = false };
            ToolTip.SetTip(button, title);
            Avalonia.Automation.AutomationProperties.SetName(button, title);
            button.Click += (_, _) => run(button);
            _bar.Children.Add(button);
        }
        if (CanControl)
        {
            Add("Back", "Back", _ => Control("back"));
            Add("Home", "Home", _ => Control("home"));
            Add("Recent apps", "Square", _ => Control("recents"));
            Add("Type what is in the clipboard", "Clipboard", async _ =>
            {
                if (Clipboard is { } clipboard && await clipboard.TryGetTextAsync() is { Length: > 0 } text) Control("text", text: text.Length > 5000 ? text[..5000] : text);
            });
        }
        if (_kind == StreamKind.Camera)
        {
            Add("Switch the camera", "Sync", _ => Adjust(_camera with { Front = !_camera.Front, Torch = false }));
            Add("Light", "Star", _ => Adjust(_camera with { Torch = !_camera.Torch }));
            var zoom = new Slider { Minimum = 1, Maximum = 8, Value = _camera.Zoom, Width = 100, Focusable = false };
            ToolTip.SetTip(zoom, "Zoom");
            zoom.ValueChanged += (_, e) => Adjust(_camera with { Zoom = (float)e.NewValue });
            _bar.Children.Add(zoom);
        }
        if (_device.CanShareAudio) Add("Sound", "Speaker", at => new Flyout { Content = new SoundPanel(_device) }.ShowAt(at));
        Add("Save a picture", "Camera", _ => SavePicture());
        Add("Quality", "Settings", at => QualityMenu().ShowAt(at));
        Add("Always on top", "Open", _ => Topmost = !Topmost);
        Add("Full screen (F11)", "FullScreen", _ => ToggleFullScreen());
    }

    /// <summary>Remembered for each device, for its screen and camera separately.</summary>
    private string QualitySetting(string name) => $"quality.{_kind}.{name}.{_device.Id}".ToLowerInvariant();

    private uint Quality(string name) => uint.TryParse(App.Hub.GetSetting(QualitySetting(name)), out var value) ? value : Qualities.First(q => q.Name == name).Default;

    private MenuFlyout QualityMenu()
    {
        var menu = new MenuFlyout();
        void Add(string title, string setting, string now, IEnumerable<(string Value, string Text)> choices)
        {
            var part = new MenuItem { Header = title };
            foreach (var (value, text) in choices)
            {
                var item = new MenuItem { Header = text, ToggleType = MenuItemToggleType.Radio, IsChecked = now == value };
                item.Click += (_, _) =>
                {
                    App.Hub.SetSetting(QualitySetting(setting), value);
                    if (_stream is not null) Request();
                };
                part.Items.Add(item);
            }
            menu.Items.Add(part);
        }
        foreach (var (name, title, _, choices) in Qualities) Add(title, name, $"{Quality(name)}", choices.Select(c => ($"{c.Value}", c.Text)));
        Add("Video format", "codec", App.Hub.GetSetting(QualitySetting("codec")) ?? "", VideoLink.Formats.Prepend(("", "Automatic")));
        if (_kind == StreamKind.Screen && _device.CanShareSound)
        {
            var sound = new MenuItem { Header = "Play its sound too", ToggleType = MenuItemToggleType.CheckBox, IsChecked = PlaysSound };
            sound.Click += (_, _) =>
            {
                var on = !PlaysSound;
                App.Hub.SetSetting(QualitySetting("sound"), on ? "on" : "off");
                if (on) StartSound();
                else StopSound();
            };
            menu.Items.Add(sound);
        }
        return menu;
    }

    private bool PlaysSound => App.Hub.GetSetting(QualitySetting("sound")) != "off";

    private void StartSound()
    {
        if (_soundStarted || !_device.CanShareSound || !AudioLink.IsPossible || AudioLink.IsPlaying(_device, StreamKind.SystemAudio)) return;
        _soundStarted = true;
        App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Request(new StreamOptions(["audio/raw"], 0, 0, 0, null)));
    }

    /// <summary>Sound that the user started somewhere else goes on.</summary>
    private void StopSound()
    {
        if (!_soundStarted) return;
        _soundStarted = false;
        App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Stop(""));
    }

    private void Adjust(CameraOptions camera)
    {
        _camera = camera;
        if (_stream is not null) App.Hub.ControlStream(_device, _kind, new StreamAction.Camera(camera));
    }

    private void SavePicture()
    {
        if (_stream is null) return;
        var name = string.Join("_", $"{_device.Name} {DateTime.Now:yyyy-MM-dd HH-mm-ss}.png".Split(Path.GetInvalidFileNameChars()));
        var file = Path.Combine(Directory.CreateDirectory(Path.Combine(Desktop.Pictures, "EcoLink")).FullName, name);
        _view.Save(file);
        Desktop.ShowInFolder(file);
    }

    private void ToggleFullScreen()
    {
        WindowState = WindowState == WindowState.FullScreen ? WindowState.Normal : WindowState.FullScreen;
        ((Control)_bar.Parent!).IsVisible = WindowState != WindowState.FullScreen;
    }

    // ---- Remote control ----------------------------------------------------

    /// <summary>Position in the picture, 0 to 1. Null in the black border.</summary>
    private Point? ToPicture(Point point)
    {
        var place = _view.Place;
        if (place.Width <= 0) return null;
        var (x, y) = ((point.X - place.X) / place.Width, (point.Y - place.Y) / place.Height);
        return x is >= 0 and <= 1 && y is >= 0 and <= 1 ? new Point(x, y) : null;
    }

    private void OnPressed(object? sender, PointerPressedEventArgs e)
    {
        _view.Focus();
        var point = e.GetCurrentPoint(_view);
        if (point.Properties.IsRightButtonPressed) Control("back");
        else if (CanControl && ToPicture(point.Position) is { } start)
        {
            _press = (start, start, DateTime.UtcNow);
            e.Pointer.Capture(_view);
        }
    }

    private void OnReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (_press is not { } press) return;
        _press = null;
        e.Pointer.Capture(null);
        var time = DateTime.UtcNow - press.Time;
        var moved = Math.Max(Math.Abs(press.Last.X - press.Start.X), Math.Abs(press.Last.Y - press.Start.Y)) > 0.015;
        if (moved) Control("swipe", press.Start, press.Last, time);
        else Control(time >= LongPress ? "long_press" : "tap", press.Start);
    }

    private void OnWheel(object? sender, PointerWheelEventArgs e)
    {
        if (ToPicture(e.GetPosition(_view)) is not { } at) return;
        Control("scroll", at, new Point(at.X, Math.Clamp(at.Y + e.Delta.Y * 0.2, 0, 1)), TimeSpan.FromMilliseconds(120));
        e.Handled = true;
    }

    private void OnKey(object? sender, KeyEventArgs e)
    {
        switch (e.Key)
        {
            case Key.F11:
                ToggleFullScreen();
                break;
            case Key.Escape when WindowState == WindowState.FullScreen:
                ToggleFullScreen();
                break;
            case Key.Escape:
                Control("back");
                break;
            case Key.Back:
                Control("text", text: "\b");
                break;
            case Key.Enter:
                Control("text", text: "\n");
                break;
            default:
                return;
        }
        e.Handled = true;
    }

    private void Control(string action, Point at = default, Point to = default, TimeSpan time = default, string text = "")
    {
        if (!CanControl || _stream is null) return;
        App.Hub.Send(_device, new FeatureMessage.PointerInput(new PointerInput(action, (float)at.X, (float)at.Y, (float)to.X, (float)to.Y,
            (uint)Math.Clamp(time.TotalMilliseconds, 0, 5000), text, 0)));
    }
}
