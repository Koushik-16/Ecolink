using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.Foundation;
using Windows.Graphics;
using Windows.Media.MediaProperties;
using Windows.Media.Playback;
using Windows.System;

namespace EcoLink.App;

/// <summary>Shows the screen or a camera of one device, and controls it if the device allows that.</summary>
public sealed partial class StreamWindow : Window
{
    private static readonly Dictionary<(Device, StreamKind), StreamWindow> Windows = [];
    /// <summary>The device opens a new stream when it is turned.</summary>
    private static readonly TimeSpan RestartTime = TimeSpan.FromSeconds(3);
    private static readonly TimeSpan LongPress = TimeSpan.FromMilliseconds(500);

    private readonly Device _device;
    private readonly StreamKind _kind;
    private readonly bool _canControl;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _ended;
    private CameraOptions _camera = new(false, 1, false);
    private MediaPlayer? _player;
    private VideoFeed? _feed;
    private ulong? _stream;
    private Size _picture;
    private bool _sized;
    private bool _closed;
    private (Point Start, Point Last, DateTime Time)? _press;

    private StreamWindow(Device device, StreamKind kind)
    {
        InitializeComponent();
        _device = device;
        _kind = kind;
        _canControl = kind == StreamKind.Screen && device.Features.Contains("input");
        Title = UsualTitle;
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.ico"));
        var remote = _canControl ? Visibility.Visible : Visibility.Collapsed;
        KeysButton.Visibility = BackButton.Visibility = HomeButton.Visibility = RecentsButton.Visibility = remote;
        var camera = kind == StreamKind.Camera ? Visibility.Visible : Visibility.Collapsed;
        SwitchButton.Visibility = LightButton.Visibility = ZoomBox.Visibility = camera;
        SoundButton.Visibility = device.CanShareAudio ? Visibility.Visible : Visibility.Collapsed;
        BuildQualityMenu();
        _ended = DispatcherQueue.CreateTimer();
        _ended.Interval = RestartTime;
        _ended.IsRepeating = false;
        _ended.Tick += (_, _) => Close();
        App.Hub.StreamEnded += OnStreamEnded;
        App.Hub.StreamControlled += OnControlled;
        Closed += (_, _) => OnClosed();
    }

    private string UsualTitle => _kind == StreamKind.Screen ? $"{_device.Name} – screen" : $"{_device.Name} – camera";

    /// <summary>Asks the device for its screen or camera and shows it as soon as it comes.</summary>
    /// <param name="app">The app that was opened on the device, for the title.</param>
    public static void Request(Device device, StreamKind kind, string? app = null)
    {
        var window = For(device, kind);
        window.Title = app is null ? window.UsualTitle : $"{app} – {device.Name}";
        if (window._stream is null) window.Ask();
        window.Activate();
    }

    /// <summary>A stream started, asked for or not.</summary>
    public static void Show(Device device, StreamKind kind, StreamInfo info, ulong id)
    {
        if (App.Hub.TakeStream(id) is not { } stream) return;
        var window = For(device, kind);
        window.Start(stream, info, id);
        window.Activate();
    }

    public static void CloseAll()
    {
        foreach (var window in Windows.Values.ToList()) window.Close();
    }

    private static StreamWindow For(Device device, StreamKind kind)
    {
        if (!Windows.TryGetValue((device, kind), out var window))
        {
            Windows[(device, kind)] = window = new StreamWindow(device, kind);
        }
        return window;
    }

    private void Ask()
    {
        ShowWaiting(_kind == StreamKind.Screen
            ? $"Allow screen sharing on {_device.Name}."
            : $"Allow the camera on {_device.Name}.");
        Request();
    }

    private void Request()
    {
        var camera = _kind == StreamKind.Camera ? _camera : null;
        var options = new StreamOptions(VideoFormats.InOrder(App.Hub.GetSetting(QualitySetting("codec"))), Quality("size"), Quality("fps"), Quality("kbps"), camera);
        App.Hub.ControlStream(_device, _kind, new StreamAction.Request(options));
    }

    // ---- Quality -----------------------------------------------------------

    private static readonly (string Name, string Title, uint Default, (uint Value, string Text)[] Choices)[] Qualities =
    [
        ("size", "Resolution", 1920, [(1280, "1280 – fastest"), (1920, "1920"), (2560, "2560"), (0, "Full resolution")]),
        ("fps", "Frames per second", 60, [(30, "30"), (60, "60"), (120, "120")]),
        ("kbps", "Data rate", 0, [(0, "Automatic"), (2000, "2 Mbit/s"), (4000, "4 Mbit/s"), (8000, "8 Mbit/s"), (16000, "16 Mbit/s"), (25000, "25 Mbit/s")]),
    ];

    /// <summary>Remembered for each device, for its screen and camera separately.</summary>
    private string QualitySetting(string name) => $"quality.{_kind}.{name}.{_device.Id}".ToLowerInvariant();

    private uint Quality(string name) =>
        uint.TryParse(App.Hub.GetSetting(QualitySetting(name)), out var value) ? value : Qualities.First(q => q.Name == name).Default;

    private void BuildQualityMenu()
    {
        foreach (var (name, title, _, choices) in Qualities)
        {
            var menu = new MenuFlyoutSubItem { Text = title };
            foreach (var (value, text) in choices)
            {
                var item = new RadioMenuFlyoutItem { Text = text, GroupName = name, IsChecked = Quality(name) == value };
                item.Click += (_, _) =>
                {
                    App.Hub.SetSetting(QualitySetting(name), value.ToString());
                    if (_stream is not null) Request();
                };
                menu.Items.Add(item);
            }
            QualityMenu.Items.Add(menu);
        }
        var formats = new MenuFlyoutSubItem { Text = "Video format" };
        foreach (var (mime, text) in VideoFormats.Available.Prepend(("", "Automatic")))
        {
            var item = new RadioMenuFlyoutItem { Text = text, GroupName = "codec", IsChecked = (App.Hub.GetSetting(QualitySetting("codec")) ?? "") == mime };
            item.Click += (_, _) =>
            {
                App.Hub.SetSetting(QualitySetting("codec"), mime);
                if (_stream is not null) Request();
            };
            formats.Items.Add(item);
        }
        QualityMenu.Items.Add(formats);
        if (_kind != StreamKind.Screen || !_device.CanShareSound) return;
        var sound = new ToggleMenuFlyoutItem { Text = "Play its sound too", IsChecked = PlaysSound };
        sound.Click += (_, _) =>
        {
            App.Hub.SetSetting(QualitySetting("sound"), sound.IsChecked ? "on" : "off");
            if (sound.IsChecked) StartSound();
            else StopSound();
        };
        QualityMenu.Items.Add(new MenuFlyoutSeparator());
        QualityMenu.Items.Add(sound);
    }

    // ---- Sound -------------------------------------------------------------

    private bool _soundStarted;

    private bool PlaysSound => App.Hub.GetSetting(QualitySetting("sound")) != "off";

    /// <summary>The whole device: its picture and what it plays.</summary>
    private void StartSound()
    {
        if (_soundStarted || !_device.CanShareSound || AudioLink.IsPlaying(_device, StreamKind.SystemAudio)) return;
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

    private void OnSound(object sender, RoutedEventArgs e) =>
        new Flyout { Content = new Views.SoundPanel(_device) }.ShowAt(SoundButton);

    private void OnRemoteKey(object sender, RoutedEventArgs e) => Control((string)((FrameworkElement)sender).Tag);

    private async void OnPaste(object sender, RoutedEventArgs e)
    {
        try
        {
            var content = global::Windows.ApplicationModel.DataTransfer.Clipboard.GetContent();
            if (!content.Contains(global::Windows.ApplicationModel.DataTransfer.StandardDataFormats.Text)) return;
            var text = await content.GetTextAsync();
            if (text.Length > 0) Control("text", text: text.Length > 5000 ? text[..5000] : text);
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // Another program is using the clipboard.
        }
    }

    private void Start(MediaReceiver stream, StreamInfo info, ulong id)
    {
        _ended.Stop();
        StopPlaying();
        if (!VideoFormats.CanDecode(info.Codec) || info.Width == 0 || info.Height == 0)
        {
            stream.Stop();
            ShowMessage($"{_device.Name} sent a video format this PC does not support.");
            return;
        }
        _stream = id;
        var turned = info.Rotation is 90 or 270;
        _picture = turned ? new Size(info.Height, info.Width) : new Size(info.Width, info.Height);
        FitWindow();
        _feed = new VideoFeed(stream, info, () =>
            App.Hub.ControlStream(_device, _kind, new StreamAction.KeyFrame(true)));
        _player = new MediaPlayer { RealTimePlayback = true, AutoPlay = true, IsMuted = true };
        var session = _player.PlaybackSession;
        _feed.Position = () => session.Position;
        _player.Source = _feed.Source;
        _player.CommandManager.IsEnabled = false;
        _player.PlaybackSession.PlaybackRotation = info.Rotation switch
        {
            90 => MediaRotation.Clockwise90Degrees,
            180 => MediaRotation.Clockwise180Degrees,
            270 => MediaRotation.Clockwise270Degrees,
            _ => MediaRotation.None,
        };
        var player = _player;
        _player.MediaFailed += (_, e) => DispatcherQueue.TryEnqueue(() =>
        {
            if (_player != player) return;
            if (info.Codec == VideoFormats.H264)
            {
                ShowMessage($"The video cannot be shown: {e.ErrorMessage}");
                return;
            }
            // Another format may work, in the end H.264.
            VideoFormats.Exclude(info.Codec);
            Request();
        });
        Picture.SetMediaPlayer(_player);
        Waiting.Visibility = Visibility.Collapsed;
        Touch.Focus(FocusState.Programmatic);
        if (_kind == StreamKind.Screen && PlaysSound) StartSound();
    }

    private void StopPlaying()
    {
        Picture.SetMediaPlayer(null);
        // First the feed, because it asks the player for its position.
        _feed?.Dispose();
        _feed = null;
        _player?.Dispose();
        _player = null;
        _stream = null;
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
        ShowMessage(reason switch
        {
            "declined" => $"Sharing was declined on {_device.Name}.",
            "" => $"{_device.Name} stopped sharing.",
            _ => reason,
        });
    }

    private void OnClosed()
    {
        _closed = true;
        _ended.Stop();
        Windows.Remove((_device, _kind));
        App.Hub.StreamEnded -= OnStreamEnded;
        App.Hub.StreamControlled -= OnControlled;
        StopSound();
        App.Hub.ControlStream(_device, _kind, new StreamAction.Stop(""));
        StopPlaying();
    }

    private void ShowWaiting(string text)
    {
        Ring.IsActive = true;
        Ring.Visibility = Visibility.Visible;
        WaitingText.Text = text;
        Waiting.Visibility = Visibility.Visible;
    }

    private void ShowMessage(string text)
    {
        if (_closed) return;
        ShowWaiting(text);
        Ring.IsActive = false;
        Ring.Visibility = Visibility.Collapsed;
    }

    /// <summary>Gives the window the shape of the picture, as large as fits well on the screen.</summary>
    private void FitWindow()
    {
        if (AppWindow.Presenter is not OverlappedPresenter { State: OverlappedPresenterState.Restored }) return;
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        var bar = (int)(48 * Scale);
        var most = Math.Min(area.Width * 0.7 / _picture.Width, (area.Height * 0.85 - bar) / _picture.Height);
        var size = new SizeInt32((int)(_picture.Width * most), (int)(_picture.Height * most) + bar);
        AppWindow.ResizeClient(size);
        if (_sized) return;
        _sized = true;
        AppWindow.Move(new PointInt32(
            area.X + (area.Width - AppWindow.Size.Width) / 2, area.Y + (area.Height - AppWindow.Size.Height) / 2));
    }

    private double Scale => Root.XamlRoot?.RasterizationScale ?? 1;

    // ---- Remote control ----------------------------------------------------

    /// <summary>Position in the picture, 0 to 1. Null in the black border.</summary>
    private Point? ToPicture(Point point)
    {
        if (_picture.Width == 0) return null;
        var scale = Math.Min(Picture.ActualWidth / _picture.Width, Picture.ActualHeight / _picture.Height);
        var (width, height) = (_picture.Width * scale, _picture.Height * scale);
        var x = (point.X - (Picture.ActualWidth - width) / 2) / width;
        var y = (point.Y - (Picture.ActualHeight - height) / 2) / height;
        return x is >= 0 and <= 1 && y is >= 0 and <= 1 ? new Point(x, y) : null;
    }

    private void OnPressed(object sender, PointerRoutedEventArgs e)
    {
        Touch.Focus(FocusState.Pointer);
        var point = e.GetCurrentPoint(Picture);
        if (point.Properties.IsRightButtonPressed) Control("back");
        else if (_canControl && ToPicture(point.Position) is { } start)
        {
            _press = (start, start, DateTime.UtcNow);
            ((UIElement)sender).CapturePointer(e.Pointer);
        }
    }

    private void OnMoved(object sender, PointerRoutedEventArgs e)
    {
        if (_press is { } press && ToPicture(e.GetCurrentPoint(Picture).Position) is { } point) _press = press with { Last = point };
    }

    private void OnReleased(object sender, PointerRoutedEventArgs e)
    {
        if (_press is not { } press) return;
        _press = null;
        ((UIElement)sender).ReleasePointerCapture(e.Pointer);
        var time = DateTime.UtcNow - press.Time;
        var moved = Math.Max(Math.Abs(press.Last.X - press.Start.X), Math.Abs(press.Last.Y - press.Start.Y)) > 0.015;
        if (moved) Control("swipe", press.Start, press.Last, time);
        else Control(time >= LongPress ? "long_press" : "tap", press.Start);
    }

    private void OnWheel(object sender, PointerRoutedEventArgs e)
    {
        var point = e.GetCurrentPoint(Picture);
        if (ToPicture(point.Position) is not { } at) return;
        var distance = point.Properties.MouseWheelDelta / 120.0 * 0.2;
        Control("scroll", at, new Point(at.X, Math.Clamp(at.Y + distance, 0, 1)), TimeSpan.FromMilliseconds(120));
        e.Handled = true;
    }

    private void OnCharacter(UIElement sender, CharacterReceivedRoutedEventArgs e)
    {
        if (!char.IsControl(e.Character) || e.Character is '\b' or '\r') Control("text", text: e.Character == '\r' ? "\n" : e.Character.ToString());
    }

    private void OnKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != VirtualKey.Escape) return;
        if (AppWindow.Presenter.Kind == AppWindowPresenterKind.FullScreen) SetFullScreen(false);
        else Control("back");
        e.Handled = true;
    }

    private void Control(string action, Point at = default, Point to = default, TimeSpan time = default, string text = "")
    {
        if (!_canControl || _stream is null) return;
        App.Hub.Send(_device, new FeatureMessage.PointerInput(new PointerInput(
            action, (float)at.X, (float)at.Y, (float)to.X, (float)to.Y, (uint)Math.Clamp(time.TotalMilliseconds, 0, 5000), text, 0)));
    }

    private void OnBack(object sender, RoutedEventArgs e) => Control("back");
    private void OnHome(object sender, RoutedEventArgs e) => Control("home");
    private void OnRecents(object sender, RoutedEventArgs e) => Control("recents");

    // ---- Camera and window --------------------------------------------------

    private void OnSwitchCamera(object sender, RoutedEventArgs e) => Adjust(_camera with { Front = !_camera.Front, Torch = false });
    private void OnLight(object sender, RoutedEventArgs e) => Adjust(_camera with { Torch = LightButton.IsChecked == true });

    private void OnZoom(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_device is not null) Adjust(_camera with { Zoom = (float)e.NewValue });
    }

    private void Adjust(CameraOptions camera)
    {
        _camera = camera;
        LightButton.IsChecked = camera.Torch;
        if (_stream is not null) App.Hub.ControlStream(_device, _kind, new StreamAction.Camera(camera));
    }

    private void OnTop(object sender, RoutedEventArgs e)
    {
        if (AppWindow.Presenter is OverlappedPresenter presenter) presenter.IsAlwaysOnTop = TopButton.IsChecked == true;
    }

    private void OnFullScreen(object sender, RoutedEventArgs e) => ToggleFullScreen();

    private void OnFullScreenKey(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs e)
    {
        ToggleFullScreen();
        e.Handled = true;
    }

    private void ToggleFullScreen() => SetFullScreen(AppWindow.Presenter.Kind != AppWindowPresenterKind.FullScreen);

    private void SetFullScreen(bool full)
    {
        AppWindow.SetPresenter(full ? AppWindowPresenterKind.FullScreen : AppWindowPresenterKind.Overlapped);
        Bar.Visibility = full ? Visibility.Collapsed : Visibility.Visible;
    }

    private void OnScreenshot(object sender, RoutedEventArgs e)
    {
        if (_player is null || _picture.Width == 0) return;
        var scale = Math.Min(Picture.ActualWidth / _picture.Width, Picture.ActualHeight / _picture.Height);
        var size = new Size(_picture.Width * scale, _picture.Height * scale);
        var corner = Picture.TransformToVisual(null).TransformPoint(new Point(
            (Picture.ActualWidth - size.Width) / 2, (Picture.ActualHeight - size.Height) / 2));
        var area = new System.Drawing.Rectangle(
            (int)Math.Ceiling(corner.X * Scale), (int)Math.Ceiling(corner.Y * Scale),
            (int)(size.Width * Scale), (int)(size.Height * Scale));
        var name = string.Join("_", $"{_device.Name} {DateTime.Now:yyyy-MM-dd HH-mm-ss}.png".Split(Path.GetInvalidFileNameChars()));
        var folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "EcoLink");
        Directory.CreateDirectory(folder);
        var file = Path.Combine(folder, name);
        if (WindowPicture.Save(WinRT.Interop.WindowNative.GetWindowHandle(this), area, file)) FileActions.ShowInFolder(file);
    }
}
