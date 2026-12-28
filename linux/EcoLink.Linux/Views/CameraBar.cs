using Avalonia.Controls;
using Avalonia.Layout;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>The controls of the camera of a device. It shows only what this camera can do.</summary>
internal sealed class CameraBar : StackPanel
{
    private static readonly (string Id, string Name)[] Balances =
        [("auto", "Automatic"), ("daylight", "Daylight"), ("cloudy", "Cloudy"), ("incandescent", "Light bulb"), ("fluorescent", "Fluorescent lamp")];
    private static readonly (string Id, string Name)[] Flashes = [("off", "Off"), ("auto", "Automatic"), ("on", "On")];

    private readonly CameraControl _camera;
    private readonly Action<string> _tell;
    private readonly Button _photo, _video, _switch, _light, _more, _focus;
    private readonly TextBlock _time = new() { VerticalAlignment = VerticalAlignment.Center, IsVisible = false };
    private readonly Slider _zoom = new() { Width = 100, Focusable = false, VerticalAlignment = VerticalAlignment.Center };
    private readonly Slider _exposure = new() { Width = 220 };
    private readonly ComboBox _lens = new() { Width = 220 }, _balance = new() { Width = 220 }, _flash = new() { Width = 220 };
    private readonly CheckBox _sound = new() { Content = "Record sound with videos", IsChecked = true };
    private readonly StackPanel _lensPart, _exposurePart, _balancePart, _flashPart;
    private bool _updating;

    /// <param name="tell">Shows a short note to the user.</param>
    public CameraBar(CameraControl camera, Action<string> tell)
    {
        (_camera, _tell, Orientation, Spacing) = (camera, tell, Orientation.Horizontal, 4);
        _photo = Add("Take a photo", "Camera", () =>
        {
            camera.TakePhoto();
            tell("The photo arrives here in a moment.");
        });
        _video = Add("Record a video", "Video", Record);
        Children.Add(_time);
        _switch = Add("Switch the camera", "Sync", camera.Switch);
        _light = Add("Light", "Flash", () => camera.Set(camera.Options with { Torch = !camera.Options.Torch }));
        ToolTip.SetTip(_zoom, "Zoom");
        Avalonia.Automation.AutomationProperties.SetName(_zoom, "Zoom");
        Children.Add(_zoom);
        static StackPanel Part(string title, Control control)
        {
            Avalonia.Automation.AutomationProperties.SetName(control, title);
            return new StackPanel { Spacing = 4, Children = { Ui.Text(title), control } };
        }
        (_lensPart, _exposurePart, _balancePart, _flashPart) = (Part("Camera", _lens), Part("Brightness", _exposure), Part("White balance", _balance), Part("Flash for photos", _flash));
        _focus = Ui.Button("Focus automatically", () => camera.Focus(null));
        _more = Add("Camera settings", "Sliders", () => { });
        _more.Flyout = new Flyout { Content = new StackPanel { Spacing = 12, Children = { _lensPart, _exposurePart, _balancePart, _flashPart, _focus, _sound } } };
        _zoom.ValueChanged += (_, e) => Adjust(o => o with { Zoom = (float)e.NewValue });
        _exposure.ValueChanged += (_, e) => Adjust(o => o with { Exposure = (float)e.NewValue });
        _lens.SelectionChanged += (_, _) =>
        {
            if (!_updating && camera.State is { } state && _lens.SelectedIndex >= 0) camera.Use(state.Cameras[_lens.SelectedIndex]);
        };
        _balance.SelectionChanged += (_, _) => Adjust(o => _balance.SelectedItem is string name ? o with { WhiteBalance = Balances.First(b => b.Name == name).Id } : o);
        _flash.ItemsSource = Flashes.Select(f => f.Name).ToList();
        _flash.SelectionChanged += (_, _) => Adjust(o => _flash.SelectedIndex >= 0 ? o with { Flash = Flashes[_flash.SelectedIndex].Id } : o);
        Update();
    }

    private Button Add(string title, string icon, Action run)
    {
        var button = new Button { Classes = { "quiet" }, Content = Ui.Icon(icon), Focusable = false };
        SetTitle(button, title);
        button.Click += (_, _) => run();
        Children.Add(button);
        return button;
    }

    private static void SetTitle(Button button, string title)
    {
        ToolTip.SetTip(button, title);
        Avalonia.Automation.AutomationProperties.SetName(button, title);
    }

    private void Record()
    {
        var record = !_camera.IsRecording;
        _camera.RecordVideo(record, _sound.IsChecked == true);
        if (!record) _tell("The video arrives here in a moment.");
    }

    /// <summary>Not when the controls only show what the camera reported.</summary>
    private void Adjust(Func<CameraOptions, CameraOptions> change)
    {
        if (!_updating) _camera.Set(change(_camera.Options));
    }

    public void Tick()
    {
        _time.IsVisible = _camera.IsRecording;
        if (_camera.IsRecording) _time.Text = $"● {_camera.RecordingTime:h\\:mm\\:ss}";
    }

    public void Update()
    {
        _updating = true;
        var (state, options) = (_camera.State, _camera.Options);
        _photo.IsVisible = _more.IsVisible = _camera.CanCapture;
        _video.IsVisible = _camera.CanCapture && state!.CanRecord;
        _video.Content = Ui.Icon(_camera.IsRecording ? "Square" : "Video");
        SetTitle(_video, _camera.IsRecording ? "Stop recording" : "Record a video");
        _switch.IsVisible = state is not { Cameras.Length: 1 };
        _light.IsVisible = _camera.HasLight;
        _zoom.IsVisible = _camera.MaxZoom > _camera.MinZoom;
        (_zoom.Minimum, _zoom.Maximum, _zoom.Value) = (_camera.MinZoom, _camera.MaxZoom, Math.Max(options.Zoom, _camera.MinZoom));
        if (state is not null)
        {
            var lenses = state.Cameras.Select(c => c.Name).ToList();
            if (_lens.ItemsSource is not List<string> old || !old.SequenceEqual(lenses)) _lens.ItemsSource = lenses;
            _lens.SelectedIndex = Array.FindIndex(state.Cameras, c => c.Id == state.CameraId);
            _lensPart.IsVisible = lenses.Count > 1;
            _exposurePart.IsVisible = _camera.HasExposure;
            if (_camera.HasExposure) (_exposure.Minimum, _exposure.Maximum, _exposure.SmallChange, _exposure.Value) = (state.MinExposure, state.MaxExposure, state.ExposureStep, options.Exposure);
            var balances = Balances.Where(b => state.WhiteBalances.Contains(b.Id)).Select(b => b.Name).ToList();
            if (_balance.ItemsSource is not List<string> names || !names.SequenceEqual(balances)) _balance.ItemsSource = balances;
            _balance.SelectedItem = Balances.FirstOrDefault(b => b.Id == (options.WhiteBalance.Length > 0 ? options.WhiteBalance : "auto")).Name;
            _balancePart.IsVisible = balances.Count > 1;
            _flashPart.IsVisible = _camera.HasLight;
            _flash.SelectedIndex = Math.Max(0, Array.FindIndex(Flashes, f => f.Id == options.Flash));
            _focus.IsEnabled = options.Focus is not null;
        }
        _updating = false;
        Tick();
    }
}
