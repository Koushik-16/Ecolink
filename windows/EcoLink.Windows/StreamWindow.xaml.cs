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
    private static readonly TimeSpan RestartTime = TimeSpan.FromSeconds(5);
    /// <summary>After a loss of the connection. The device is usually back much earlier.</summary>
    private static readonly TimeSpan MaxWait = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan NoteTime = TimeSpan.FromSeconds(5);

    private readonly Device _device;
    private readonly StreamKind _kind;
    private readonly bool _canControl;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _ended;
    private readonly CameraControl? _camera;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _clock;
    private DateTime _noteEnd, _markEnd, _lost;
    private bool _updating;
    private MediaPlayer? _player;
    private VideoFeed? _feed;
    private ulong? _stream;
    private Size _picture;
    private bool _sized;
    private bool _closed;
    private readonly RemotePointer _pointer;
    private readonly List<ICommandBarElement>? _commands;

    private StreamWindow(Device device, StreamKind kind)
    {
        InitializeComponent();
        _device = device;
        _kind = kind;
        _pointer = new RemotePointer(App.Hub, device);
        _canControl = kind == StreamKind.Screen && device.Features.Contains("input");
        Title = UsualTitle;
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.ico"));
        var remote = _canControl ? Visibility.Visible : Visibility.Collapsed;
        KeysButton.Visibility = BackButton.Visibility = HomeButton.Visibility = RecentsButton.Visibility = remote;
        var camera = kind == StreamKind.Camera ? Visibility.Visible : Visibility.Collapsed;
        PhotoButton.Visibility = VideoButton.Visibility = CameraButton.Visibility = SwitchButton.Visibility = LightButton.Visibility = ZoomBox.Visibility = camera;
        _clock = DispatcherQueue.CreateTimer();
        _clock.Interval = TimeSpan.FromMilliseconds(500);
        _clock.Tick += (_, _) => OnClock();
        if (kind == StreamKind.Camera)
        {
            _camera = new CameraControl(App.Hub, device);
            _camera.Changed += ShowCamera;
            ShowCamera();
        }
        SoundButton.Visibility = device.CanShareAudio ? Visibility.Visible : Visibility.Collapsed;
        _commands = [.. Bar.PrimaryCommands];
        foreach (var command in _commands) SetTip((DependencyObject)command);
        Root.SizeChanged += (_, _) => FitBar();
        BuildQualityMenu();
        _ended = DispatcherQueue.CreateTimer();
        _ended.Interval = RestartTime;
        _ended.IsRepeating = false;
        _ended.Tick += (_, _) => OnNothingCame();
        App.Hub.StreamEnded += OnStreamEnded;
        App.Hub.StreamControlled += OnControlled;
        Closed += (_, _) => OnClosed();
    }

    /// <summary>
    /// The first buttons are the most important ones: they stay in sight as long as there is room, the others move
    /// behind "More". The bar can do that itself, but it does not notice buttons that appear later.
    /// </summary>
    private void FitBar()
    {
        const double ButtonWidth = 68, NamedWidth = 160, MoreWidth = 56;
        if (_commands is null || Root.ActualWidth <= 0) return;
        var shown = _commands.Where(c => ((UIElement)c).Visibility == Visibility.Visible).ToList();
        var named = shown.Count * NamedWidth <= Root.ActualWidth;
        Bar.DefaultLabelPosition = named ? CommandBarDefaultLabelPosition.Right : CommandBarDefaultLabelPosition.Collapsed;
        double WidthOf(ICommandBarElement command) => ReferenceEquals(command, ZoomBox) ? NamedWidth : ButtonWidth;
        var room = Root.ActualWidth - MoreWidth;
        var isFull = !named && shown.Sum(WidthOf) > Root.ActualWidth;
        var first = isFull ? shown.TakeWhile(c => (room -= WidthOf(c)) >= 0).ToList() : shown;
        // Hidden ones wait behind "More", where they take no room.
        var rest = _commands.Except(first).ToList();
        if (first.SequenceEqual(Bar.PrimaryCommands) && rest.SequenceEqual(Bar.SecondaryCommands)) return;
        Bar.PrimaryCommands.Clear();
        Bar.SecondaryCommands.Clear();
        first.ForEach(Bar.PrimaryCommands.Add);
        rest.ForEach(Bar.SecondaryCommands.Add);
        Bar.OverflowButtonVisibility = isFull ? CommandBarOverflowButtonVisibility.Visible : CommandBarOverflowButtonVisibility.Collapsed;
    }

    private static void SetTip(DependencyObject button)
    {
        var label = button switch { AppBarButton b => b.Label, AppBarToggleButton b => b.Label, _ => null };
        if (label is not null) ToolTipService.SetToolTip(button, label);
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
        var isNew = window._stream is null && window._player is null;
        window.Start(stream, info, id);
        // A picture that only starts again, for example after turning the device, must not take the keyboard away.
        if (isNew && !window.Visible) window.Activate();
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
        var camera = _camera?.Options;
        var options = new StreamOptions(VideoFormats.InOrder(App.Hub.GetSetting(QualitySetting("codec"))), Quality("size"), Quality("fps"), Quality("kbps"), camera, 0);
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
        App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Request(SoundFormat.Wanted));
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
        _lost = default;
        if (!VideoFormats.CanDecode(info.Codec) || info.Width == 0 || info.Height == 0)
        {
            stream.Stop();
            stream.Dispose();
            StopPlaying();
            ShowMessage($"{_device.Name} sent a video format this PC does not support.");
            return;
        }
        _stream = id;
        var turned = info.Rotation is 90 or 270;
        var before = _picture;
        _picture = turned ? new Size(info.Height, info.Width) : new Size(info.Width, info.Height);
        FitWindow(before);
        // The last picture stays until the new one can be shown, otherwise the window would flash.
        var (oldFeed, oldPlayer) = (_feed, _player);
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
        // First the feed, because it asks the player for its position.
        oldFeed?.Dispose();
        void ShowPlayer()
        {
            if (_player == player) Picture.SetMediaPlayer(player);
            oldPlayer?.Dispose();
            oldPlayer = null;
        }
        if (oldPlayer is null) ShowPlayer();
        else player.MediaOpened += (_, _) => DispatcherQueue.TryEnqueue(ShowPlayer);
        Waiting.Visibility = Visibility.Collapsed;
        if (before.Width == 0) Touch.Focus(FocusState.Programmatic);
        if (_kind == StreamKind.Screen && PlaysSound) StartSound();
    }

    private void StopPlaying()
    {
        _pointer.Up();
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

    /// <summary>The picture ended without a word. After a loss of the connection it is asked for again.</summary>
    private void OnNothingCame()
    {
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

    private void OnRetry(object sender, RoutedEventArgs e) => Ask();

    private void OnControlled(Device device, StreamKind kind, StreamAction action)
    {
        if (device != _device || kind != _kind || action is not StreamAction.Stop(var reason)) return;
        _ended.Stop();
        StopPlaying();
        _camera?.Ended();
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
        _pointer.Up();
        _ended.Stop();
        _clock.Stop();
        _camera?.Close();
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
        RetryButton.Visibility = Visibility.Collapsed;
        WaitingText.Text = text;
        Waiting.Visibility = Visibility.Visible;
    }

    private void ShowMessage(string text)
    {
        if (_closed) return;
        ShowWaiting(text);
        Ring.IsActive = false;
        Ring.Visibility = Visibility.Collapsed;
        RetryButton.Visibility = Visibility.Visible;
    }

    /// <summary>
    /// Gives the window the shape of the picture, at first as large as fits well on the screen. Later only when the
    /// shape changes, around the same middle: the user may have chosen another size and place.
    /// </summary>
    private void FitWindow(Size before)
    {
        if (AppWindow.Presenter is not OverlappedPresenter { State: OverlappedPresenterState.Restored }) return;
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        var bar = (int)(48 * Scale);
        if (_sized && before.Width > 0)
        {
            if (Math.Abs(Math.Log(before.Width / before.Height * _picture.Height / _picture.Width)) < 0.05) return;
            var (now, corner) = (AppWindow.ClientSize, AppWindow.Position);
            var scale = Math.Min(Math.Sqrt((double)now.Width * Math.Max(now.Height - bar, 1) / (_picture.Width * _picture.Height)),
                Math.Min(area.Width * 0.95 / _picture.Width, (area.Height * 0.95 - bar) / _picture.Height));
            var old = AppWindow.Size;
            AppWindow.ResizeClient(new SizeInt32((int)(_picture.Width * scale), (int)(_picture.Height * scale) + bar));
            AppWindow.Move(new PointInt32(
                Math.Clamp(corner.X + (old.Width - AppWindow.Size.Width) / 2, area.X, Math.Max(area.X, area.X + area.Width - AppWindow.Size.Width)),
                Math.Clamp(corner.Y + (old.Height - AppWindow.Size.Height) / 2, area.Y, Math.Max(area.Y, area.Y + area.Height - AppWindow.Size.Height))));
            return;
        }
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
    /// <param name="inside">The nearest place in the picture instead, for a movement that leaves it.</param>
    private Point? ToPicture(Point point, bool inside = false)
    {
        if (_picture.Width == 0) return null;
        var scale = Math.Min(Picture.ActualWidth / _picture.Width, Picture.ActualHeight / _picture.Height);
        var (width, height) = (_picture.Width * scale, _picture.Height * scale);
        var x = (point.X - (Picture.ActualWidth - width) / 2) / width;
        var y = (point.Y - (Picture.ActualHeight - height) / 2) / height;
        if (inside) return new Point(Math.Clamp(x, 0, 1), Math.Clamp(y, 0, 1));
        return x is >= 0 and <= 1 && y is >= 0 and <= 1 ? new Point(x, y) : null;
    }

    private void OnPressed(object sender, PointerRoutedEventArgs e)
    {
        Touch.Focus(FocusState.Pointer);
        var point = e.GetCurrentPoint(Picture);
        if (point.Properties.IsRightButtonPressed) Control("back");
        else if (_camera is { CanCapture: true } camera && ToPicture(point.Position) is { } spot)
        {
            camera.Focus(new CameraPoint((float)spot.X, (float)spot.Y));
            Canvas.SetLeft(FocusMark, point.Position.X - FocusMark.Width / 2);
            Canvas.SetTop(FocusMark, point.Position.Y - FocusMark.Height / 2);
            FocusMark.Visibility = Visibility.Visible;
            _markEnd = DateTime.UtcNow.AddSeconds(1.5);
            _clock.Start();
        }
        else if (_canControl && ToPicture(point.Position) is { } start)
        {
            _pointer.Down(start.X, start.Y);
            ((UIElement)sender).CapturePointer(e.Pointer);
        }
    }

    private void OnMoved(object sender, PointerRoutedEventArgs e)
    {
        if (!_pointer.IsDown) return;
        // Every position since the last event, so that a fast movement keeps its curve.
        foreach (var point in e.GetIntermediatePoints(Picture).Reverse())
        {
            if (ToPicture(point.Position, inside: true) is { } at) _pointer.Move(at.X, at.Y);
        }
    }

    private void OnReleased(object sender, PointerRoutedEventArgs e)
    {
        _pointer.Up();
        ((UIElement)sender).ReleasePointerCapture(e.Pointer);
    }

    private void OnPointerLost(object sender, PointerRoutedEventArgs e) => _pointer.Up();

    private void OnWheel(object sender, PointerRoutedEventArgs e)
    {
        var point = e.GetCurrentPoint(Picture);
        if (!_canControl || _stream is null || ToPicture(point.Position) is not { } at) return;
        _pointer.Wheel(at.X, at.Y, point.Properties.MouseWheelDelta / 120.0);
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

    private void Control(string action, string text = "")
    {
        if (_canControl && _stream is not null) _pointer.Send(action, text: text);
    }

    private void OnBack(object sender, RoutedEventArgs e) => Control("back");
    private void OnHome(object sender, RoutedEventArgs e) => Control("home");
    private void OnRecents(object sender, RoutedEventArgs e) => Control("recents");

    // ---- Camera and window --------------------------------------------------

    private static readonly (string Id, string Name)[] Balances =
    [
        ("auto", "Automatic"), ("daylight", "Daylight"), ("cloudy", "Cloudy"), ("incandescent", "Light bulb"), ("fluorescent", "Fluorescent lamp"),
    ];

    /// <summary>Shows only what this camera can do.</summary>
    private void ShowCamera()
    {
        if (_camera is not { } camera || _closed) return;
        _updating = true;
        var (state, options) = (camera.State, camera.Options);
        Visibility If(bool shown) => shown ? Visibility.Visible : Visibility.Collapsed;
        PhotoButton.Visibility = CameraButton.Visibility = If(camera.CanCapture);
        VideoButton.Visibility = If(camera.CanCapture && state!.CanRecord);
        VideoButton.IsChecked = camera.IsRecording;
        VideoButton.Label = camera.IsRecording ? "Stop recording" : "Record a video";
        SetTip(VideoButton);
        SwitchButton.Visibility = If(state is not { Cameras.Length: 1 });
        LightButton.Visibility = If(camera.HasLight);
        LightButton.IsChecked = options.Torch;
        ZoomBox.Visibility = If(camera.MaxZoom > camera.MinZoom);
        (ZoomSlider.Minimum, ZoomSlider.Maximum) = (camera.MinZoom, Math.Max(camera.MaxZoom, camera.MinZoom + 0.1));
        ZoomSlider.Value = Math.Max(options.Zoom, camera.MinZoom);
        if (state is not null)
        {
            if (LensBox.ItemsSource is not CameraLens[] old || !old.SequenceEqual(state.Cameras)) LensBox.ItemsSource = state.Cameras;
            LensBox.SelectedItem = camera.Lens;
            LensBox.Visibility = If(state.Cameras.Length > 1);
            ExposureSlider.Visibility = If(camera.HasExposure);
            if (camera.HasExposure)
            {
                (ExposureSlider.Minimum, ExposureSlider.Maximum, ExposureSlider.StepFrequency) = (state.MinExposure, state.MaxExposure, state.ExposureStep);
                ExposureSlider.Value = options.Exposure;
            }
            var balances = Balances.Where(b => state.WhiteBalances.Contains(b.Id)).Select(b => b.Name).ToList();
            if (BalanceBox.ItemsSource is not List<string> names || !names.SequenceEqual(balances)) BalanceBox.ItemsSource = balances;
            BalanceBox.SelectedItem = Balances.FirstOrDefault(b => b.Id == (options.WhiteBalance.Length > 0 ? options.WhiteBalance : "auto")).Name;
            BalanceBox.Visibility = If(balances.Count > 1);
            FlashBox.Visibility = If(camera.HasLight);
            FlashBox.SelectedItem = FlashBox.Items.Cast<ComboBoxItem>().FirstOrDefault(i => (string)i.Tag == (options.Flash.Length > 0 ? options.Flash : "off"));
            FocusButton.IsEnabled = options.Focus is not null;
            if (state.Problem.Length > 0 && !ReferenceEquals(state, _toldState)) ShowNote(state.Problem);
            _toldState = state;
        }
        _updating = false;
        FitBar();
        Recording.Visibility = If(camera.IsRecording);
        if (camera.IsRecording) _clock.Start();
        OnClock();
    }

    private CameraState? _toldState;

    private void OnClock()
    {
        var now = DateTime.UtcNow;
        if (_camera is { IsRecording: true } camera) RecordingTime.Text = $"{camera.RecordingTime:h\\:mm\\:ss}";
        if (now >= _noteEnd) Note.Visibility = Visibility.Collapsed;
        if (now >= _markEnd) FocusMark.Visibility = Visibility.Collapsed;
        if (_camera is not { IsRecording: true } && now >= _noteEnd && now >= _markEnd) _clock.Stop();
    }

    private void ShowNote(string text)
    {
        NoteText.Text = text;
        Note.Visibility = Visibility.Visible;
        _noteEnd = DateTime.UtcNow + NoteTime;
        _clock.Start();
    }

    private void OnPhoto(object sender, RoutedEventArgs e)
    {
        _camera?.TakePhoto();
        ShowNote("The photo arrives here in a moment.");
    }

    private void OnVideo(object sender, RoutedEventArgs e)
    {
        if (_camera is not { } camera) return;
        var record = !camera.IsRecording;
        // The device says when it really records.
        VideoButton.IsChecked = camera.IsRecording;
        camera.RecordVideo(record, SoundBox.IsChecked == true);
        if (!record) ShowNote("The video arrives here in a moment.");
    }

    private void OnSwitchCamera(object sender, RoutedEventArgs e) => _camera?.Switch();
    private void OnLight(object sender, RoutedEventArgs e) => Adjust(o => o with { Torch = LightButton.IsChecked == true });
    private void OnZoom(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e) => Adjust(o => o with { Zoom = (float)e.NewValue });
    private void OnExposure(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e) => Adjust(o => o with { Exposure = (float)e.NewValue });
    private void OnAutomaticFocus(object sender, RoutedEventArgs e) => _camera?.Focus(null);

    private void OnLens(object sender, SelectionChangedEventArgs e)
    {
        if (!_updating && LensBox.SelectedItem is CameraLens lens) _camera?.Use(lens);
    }

    private void OnBalance(object sender, SelectionChangedEventArgs e)
    {
        if (BalanceBox.SelectedItem is string name) Adjust(o => o with { WhiteBalance = Balances.First(b => b.Name == name).Id });
    }

    private void OnFlash(object sender, SelectionChangedEventArgs e)
    {
        if (FlashBox.SelectedItem is ComboBoxItem item) Adjust(o => o with { Flash = (string)item.Tag });
    }

    /// <summary>Not when the controls only show what the camera reported.</summary>
    private void Adjust(Func<CameraOptions, CameraOptions> change)
    {
        if (!_updating && _camera is { } camera) camera.Set(change(camera.Options));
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
        // Windows can keep programs out of the Pictures folder, as a protection against ransomware.
        var pictures = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "EcoLink");
        var problem = "Windows did not give the picture.";
        foreach (var folder in new[] { pictures, App.Hub.DownloadFolder })
        {
            try
            {
                Directory.CreateDirectory(folder);
                var file = Path.Combine(folder, name);
                if (!WindowPicture.Save(WinRT.Interop.WindowNative.GetWindowHandle(this), area, file)) break;
                FileActions.ShowInFolder(file);
                ShowNote($"Saved in {folder}");
                return;
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.Runtime.InteropServices.ExternalException)
            {
                problem = error.Message;
            }
        }
        ShowNote($"The picture was not saved. {problem}");
    }
}
