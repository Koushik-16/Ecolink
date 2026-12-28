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
    /// <summary>The last picture stays until the new video starts, otherwise the window would flash.</summary>
    private WriteableBitmap? _before;
    private bool _posted;

    public PixelSize Picture { get; private set; }
    internal bool IsShowing => _shown >= 0;

    public void Start(int width, int height)
    {
        lock (_lock)
        {
            if (_shown >= 0)
            {
                _before?.Dispose();
                (_before, _pictures[_shown]) = (_pictures[_shown], null);
            }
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
                _before?.Dispose();
                _before = null;
                _shown = _next;
                _next = (_next + 1) % _pictures.Length;
            }
            InvalidateVisual();
        }, DispatcherPriority.Render);
    }

    /// <summary>Where the picture is, without the black border.</summary>
    public Rect Place => PlaceOf(Picture);

    private Rect PlaceOf(PixelSize picture)
    {
        if (picture.Width == 0) return default;
        var scale = Math.Min(Bounds.Width / picture.Width, Bounds.Height / picture.Height);
        var size = new Size(picture.Width * scale, picture.Height * scale);
        return new Rect(new Point((Bounds.Width - size.Width) / 2, (Bounds.Height - size.Height) / 2), size);
    }

    public override void Render(DrawingContext context)
    {
        context.FillRectangle(Brushes.Black, new Rect(Bounds.Size));
        if (_shown >= 0 && _pictures[_shown] is { } picture) context.DrawImage(picture, new Rect(picture.Size), Place);
        else if (_before is { } before) context.DrawImage(before, new Rect(before.Size), PlaceOf(before.PixelSize));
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
    private static readonly TimeSpan RestartTime = TimeSpan.FromSeconds(5), NoteTime = TimeSpan.FromSeconds(5), MarkTime = TimeSpan.FromSeconds(1.5);
    /// <summary>After a loss of the connection. The device is usually back much earlier.</summary>
    private static readonly TimeSpan MaxWait = TimeSpan.FromMinutes(2);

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
    private readonly DispatcherTimer _clock = new() { Interval = TimeSpan.FromMilliseconds(500) };
    private readonly RemotePointer _pointer;
    private readonly CameraControl? _camera;
    private readonly CameraBar? _cameraBar;
    private readonly Button _retry;
    private readonly TextBlock _noteText = new() { Foreground = Brushes.White, TextWrapping = TextWrapping.Wrap };
    private readonly Border _note;
    private readonly Border _mark = new()
    {
        Width = 64, Height = 64, BorderBrush = Brushes.Gold, BorderThickness = new(2), CornerRadius = new(32), IsVisible = false, IsHitTestVisible = false,
        HorizontalAlignment = HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Top,
    };
    private VideoLink? _video;
    private ulong? _stream;
    private bool _closed, _soundStarted;
    private double _shape;
    private DateTime _lost, _noteEnd, _markEnd;
    private CameraState? _told;

    internal static IReadOnlyCollection<StreamWindow> All => Windows.Values;
    internal bool HasPicture => _view.IsShowing;

    private bool CanControl => _kind == StreamKind.Screen && _device.Features.Contains("input");

    private StreamWindow(Device device, StreamKind kind)
    {
        (_device, _kind) = (device, kind);
        (Width, Height, MinWidth, MinHeight) = (420, 800, 240, 240);
        Icon = App.Window.Icon;
        Background = Brushes.Black;
        _pointer = new RemotePointer(App.Hub, device);
        _retry = Ui.Button("Try again", Ask);
        (_retry.HorizontalAlignment, _retry.IsVisible) = (HorizontalAlignment.Center, false);
        _waiting = new StackPanel { MaxWidth = 320, Margin = new(24), Spacing = 16, VerticalAlignment = VerticalAlignment.Center, Children = { _busy, _text, _retry } };
        _note = new Border
        {
            Background = new SolidColorBrush(Color.FromArgb(200, 0, 0, 0)), CornerRadius = new(8), Padding = new(12, 8), Margin = new(12), IsVisible = false, IsHitTestVisible = false,
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Top, Child = _noteText,
        };
        if (kind == StreamKind.Camera)
        {
            _camera = new CameraControl(App.Hub, device);
            _cameraBar = new CameraBar(_camera, ShowNote);
            _camera.Changed += ShowCamera;
        }
        _clock.Tick += (_, _) => OnClock();
        BuildBar();
        var bar = new Border { Child = _bar, [!Border.BackgroundProperty] = this.GetResourceObservable("PageBrush").ToBinding(), Padding = new(4) };
        DockPanel.SetDock(bar, Dock.Bottom);
        Content = new DockPanel { Children = { bar, new Panel { Children = { _view, _mark, _waiting, _note } } } };
        _view.PointerPressed += OnPressed;
        _view.PointerMoved += (_, e) =>
        {
            if (!_pointer.IsDown) return;
            // Every position since the last event, so that a fast movement keeps its curve.
            foreach (var point in e.GetIntermediatePoints(_view))
            {
                if (ToPicture(point.Position, inside: true) is { } at) _pointer.Move(at.X, at.Y);
            }
        };
        _view.PointerCaptureLost += (_, _) => _pointer.Up();
        _view.PointerReleased += OnReleased;
        _view.PointerWheelChanged += OnWheel;
        _view.TextInput += (_, e) =>
        {
            if (e.Text is { Length: > 0 } text) Control("text", text: text);
        };
        KeyDown += OnKey;
        _ended.Tick += (_, _) => OnNothingCame();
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
        if (window._stream is null) window.Ask();
        window.Show();
        window.Activate();
    }

    /// <summary>A stream started, asked for or not.</summary>
    public static void Show(Device device, StreamKind kind, StreamInfo info, ulong id)
    {
        if (App.Hub.TakeStream(id) is not { } stream) return;
        var window = For(device, kind);
        window.Start(stream, info, id);
        // A picture that only starts again, for example after turning the device, must not take the keyboard away.
        if (!window.IsVisible) window.Show();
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
        ShowWaiting(_kind == StreamKind.Screen ? $"Allow screen sharing on {_device.Name}." : $"Allow the camera on {_device.Name}.");
        Request();
    }

    private void ShowWaiting(string text)
    {
        _text.Text = text;
        _retry.IsVisible = false;
        _busy.IsVisible = _waiting.IsVisible = true;
    }

    private void Request() => App.Hub.ControlStream(_device, _kind, new StreamAction.Request(new StreamOptions(
        VideoLink.InOrder(App.Hub.GetSetting(QualitySetting("codec"))), Quality("size"), Quality("fps"), Quality("kbps"), _camera?.Options, 0)));

    private void Start(MediaReceiver stream, StreamInfo info, ulong id)
    {
        _ended.Stop();
        _lost = default;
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
        FitWindow(Math.Max(width, 2), Math.Max(height, 2));
        _waiting.IsVisible = false;
        if (IsActive) _view.Focus();
        if (_kind == StreamKind.Screen && PlaysSound) StartSound();
    }

    private void StopPlaying()
    {
        _pointer.Up();
        _video?.Dispose();
        (_video, _stream) = (null, null);
    }

    private void ShowMessage(string text)
    {
        if (_closed) return;
        _text.Text = text;
        _busy.IsVisible = false;
        _retry.IsVisible = _waiting.IsVisible = true;
    }

    private void OnStreamEnded(ulong id)
    {
        if (id != _stream) return;
        _stream = null;
        _ended.Start();
    }

    /// <summary>The picture ended without a word. After a loss of the connection it is asked for again.</summary>
    private void OnNothingCame()
    {
        _ended.Stop();
        if (_lost == default) _lost = DateTime.UtcNow;
        if (_device is { IsConnected: true, IsLost: false })
        {
            ShowWaiting($"The picture was interrupted. Allow it on {_device.Name} again if it asks.");
            Request();
            return;
        }
        if (DateTime.UtcNow - _lost > MaxWait)
        {
            StopPlaying();
            ShowMessage($"The connection to {_device.Name} was lost.");
            return;
        }
        ShowWaiting($"The connection to {_device.Name} was lost. The picture goes on when it is back.");
        _ended.Start();
    }

    private void OnControlled(Device device, StreamKind kind, StreamAction action)
    {
        if (device != _device || kind != _kind || action is not StreamAction.Stop(var reason)) return;
        _ended.Stop();
        StopPlaying();
        _camera?.Ended();
        ShowMessage(reason switch { "declined" => $"Sharing was declined on {_device.Name}.", "" => $"{_device.Name} stopped sharing.", _ => reason });
    }

    private void OnDeviceChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(Device.Features)) BuildBar();
    }

    private void OnClosed()
    {
        _closed = true;
        _pointer.Up();
        _ended.Stop();
        _clock.Stop();
        _camera?.Close();
        Windows.Remove((_device, _kind));
        App.Hub.StreamEnded -= OnStreamEnded;
        App.Hub.StreamControlled -= OnControlled;
        _device.PropertyChanged -= OnDeviceChanged;
        StopSound();
        App.Hub.ControlStream(_device, _kind, new StreamAction.Stop(""));
        StopPlaying();
    }

    /// <summary>
    /// Gives the window the shape of the picture, at first as large as fits well on the screen. Later only when the
    /// shape changes, and with about the same size: the user may have chosen another one.
    /// </summary>
    private void FitWindow(int width, int height)
    {
        if (WindowState != WindowState.Normal || Screens.ScreenFromWindow(this) is not { } screen) return;
        var isFirst = _shape == 0;
        var shape = (double)width / height;
        if (!isFirst && Math.Abs(Math.Log(shape / _shape)) < 0.05) return;
        _shape = shape;
        var (roomX, roomY) = (screen.WorkingArea.Width / screen.Scaling, screen.WorkingArea.Height / screen.Scaling);
        var scale = isFirst ? Math.Min(roomX * 0.7 / width, (roomY * 0.85 - 48) / height)
            : Math.Min(Math.Sqrt(Width * Math.Max(Height - 48, 1) / ((double)width * height)), Math.Min(roomX * 0.95 / width, (roomY * 0.95 - 48) / height));
        (Width, Height) = (width * scale, height * scale + 48);
        if (!isFirst) return;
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
            // It may still belong to the bar before a change of the device.
            (_cameraBar!.Parent as Panel)?.Children.Remove(_cameraBar);
            _bar.Children.Add(_cameraBar);
        }
        if (_device.CanShareAudio) Add("Sound", "Speaker", at => new Flyout { Content = new SoundPanel(_device) }.ShowAt(at));
        Add("Save a picture", "Picture", _ => SavePicture());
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
        App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Request(SoundFormat.Wanted));
    }

    /// <summary>Sound that the user started somewhere else goes on.</summary>
    private void StopSound()
    {
        if (!_soundStarted) return;
        _soundStarted = false;
        App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Stop(""));
    }

    // ---- Camera and notes --------------------------------------------------

    private void ShowCamera()
    {
        if (_camera is not { } camera || _closed) return;
        _cameraBar!.Update();
        if (camera.State is { Problem.Length: > 0 } state && !ReferenceEquals(state, _told)) ShowNote(state.Problem);
        _told = camera.State;
        if (camera.IsRecording) _clock.Start();
    }

    private void ShowNote(string text)
    {
        (_noteText.Text, _note.IsVisible, _noteEnd) = (text, true, DateTime.UtcNow + NoteTime);
        _clock.Start();
    }

    private void OnClock()
    {
        var now = DateTime.UtcNow;
        _cameraBar?.Tick();
        if (now >= _noteEnd) _note.IsVisible = false;
        if (now >= _markEnd) _mark.IsVisible = false;
        if (_camera is not { IsRecording: true } && now >= _noteEnd && now >= _markEnd) _clock.Stop();
    }

    private void SavePicture()
    {
        if (_stream is null) return;
        var name = string.Join("_", $"{_device.Name} {DateTime.Now:yyyy-MM-dd HH-mm-ss}.png".Split(Path.GetInvalidFileNameChars()));
        try
        {
            var folder = Directory.CreateDirectory(Path.Combine(Desktop.Pictures, "EcoLink")).FullName;
            _view.Save(Path.Combine(folder, name));
            ShowNote($"Saved in {folder}");
            Desktop.ShowInFolder(Path.Combine(folder, name));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            ShowNote($"The picture was not saved. {e.Message}");
        }
    }

    private void ToggleFullScreen()
    {
        WindowState = WindowState == WindowState.FullScreen ? WindowState.Normal : WindowState.FullScreen;
        ((Control)_bar.Parent!).IsVisible = WindowState != WindowState.FullScreen;
    }

    // ---- Remote control ----------------------------------------------------

    /// <summary>Position in the picture, 0 to 1. Null in the black border.</summary>
    /// <param name="inside">The nearest place in the picture instead, for a movement that leaves it.</param>
    private Point? ToPicture(Point point, bool inside = false)
    {
        var place = _view.Place;
        if (place.Width <= 0) return null;
        var (x, y) = ((point.X - place.X) / place.Width, (point.Y - place.Y) / place.Height);
        if (inside) return new Point(Math.Clamp(x, 0, 1), Math.Clamp(y, 0, 1));
        return x is >= 0 and <= 1 && y is >= 0 and <= 1 ? new Point(x, y) : null;
    }

    private void OnPressed(object? sender, PointerPressedEventArgs e)
    {
        _view.Focus();
        var point = e.GetCurrentPoint(_view);
        if (point.Properties.IsRightButtonPressed) Control("back");
        else if (_camera is { CanCapture: true } camera && ToPicture(point.Position) is { } spot)
        {
            camera.Focus(new CameraPoint((float)spot.X, (float)spot.Y));
            _mark.Margin = new(point.Position.X - _mark.Width / 2, point.Position.Y - _mark.Height / 2, 0, 0);
            _mark.IsVisible = true;
            _markEnd = DateTime.UtcNow + MarkTime;
            _clock.Start();
        }
        else if (CanControl && _stream is not null && ToPicture(point.Position) is { } start)
        {
            _pointer.Down(start.X, start.Y);
            e.Pointer.Capture(_view);
        }
    }

    private void OnReleased(object? sender, PointerReleasedEventArgs e)
    {
        _pointer.Up();
        e.Pointer.Capture(null);
    }

    private void OnWheel(object? sender, PointerWheelEventArgs e)
    {
        if (!CanControl || _stream is null || ToPicture(e.GetPosition(_view)) is not { } at) return;
        _pointer.Wheel(at.X, at.Y, e.Delta.Y);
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

    private void Control(string action, string text = "")
    {
        if (CanControl && _stream is not null) _pointer.Send(action, text: text);
    }
}
