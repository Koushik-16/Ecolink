using Avalonia;
using Avalonia.Controls;
using Avalonia.Threading;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

/// <summary>Sound between one device and this PC, in both directions.</summary>
public sealed class SoundPanel : StackPanel
{
    private readonly List<(ToggleSwitch Switch, Func<bool> IsOn, TextBlock Status, Func<string> Text)> _rows = [];
    private readonly Device _device;
    private readonly StackPanel _bluetooth = new() { Spacing = 4 };
    private string _bluetoothText = "";
    private bool _updating;

    public SoundPanel(Device device)
    {
        (_device, Spacing, Width) = (device, 8, 300);
        if (device.CanShareSound) AddIncoming(StreamKind.SystemAudio, $"Play the sound of {device.Name} here");
        Children.Add(_bluetooth);
        if (device.Features.Contains("speaker"))
        {
            Add($"Play this PC's sound on {device.Name}", () => App.Live.Sound.IsRunning(device, StreamKind.SystemAudio), on =>
            {
                if (on) App.Live.Sound.Start(device, StreamKind.SystemAudio, null);
                else App.Live.Sound.Stop(device, StreamKind.SystemAudio);
            }, () => App.Live.Sound.FormatOf(device, StreamKind.SystemAudio)?.Description ?? "Connecting…");
        }
        if (device.CanShareMicrophone) AddIncoming(StreamKind.Microphone, $"Listen to the microphone of {device.Name}");
        if (!AudioLink.IsPossible) Children.Add(Ui.Text("Sound needs pacat and parec from the package pulseaudio-utils.", "secondary"));
    }

    private void AddIncoming(StreamKind kind, string title)
    {
        Add(title, () => AudioLink.IsPlaying(_device, kind), on => App.Hub.ControlStream(_device, kind, on ? new StreamAction.Request(SoundFormat.Wanted) : new StreamAction.Stop("")),
            () => AudioLink.FormatOf(_device, kind)?.Description ?? "");
        var volume = new Slider { Maximum = 1, Value = AudioLink.GetVolume(_device, kind) };
        Avalonia.Automation.AutomationProperties.SetName(volume, $"Volume: {title}");
        volume.ValueChanged += (_, e) => AudioLink.SetVolume(_device, kind, (float)e.NewValue);
        Children.Add(volume);
    }

    private void Add(string title, Func<bool> isOn, Action<bool> change, Func<string> text)
    {
        var button = new ToggleSwitch { Content = new TextBlock { Text = title, TextWrapping = Avalonia.Media.TextWrapping.Wrap }, IsEnabled = AudioLink.IsPossible, IsChecked = isOn() };
        Avalonia.Automation.AutomationProperties.SetName(button, title);
        var status = Ui.Text("", "secondary");
        button.IsCheckedChanged += (_, _) =>
        {
            if (!_updating) change(button.IsChecked == true);
        };
        _rows.Add((button, isOn, status, text));
        Children.Add(button);
        Children.Add(status);
    }

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        AudioLink.Changed += OnChanged;
        App.Live.Changed += Update;
        BluetoothSpeaker.Changed += ShowBluetooth;
        Update();
        ShowBluetooth();
        _ = BluetoothSpeaker.RefreshAsync();
    }

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        AudioLink.Changed -= OnChanged;
        App.Live.Changed -= Update;
        BluetoothSpeaker.Changed -= ShowBluetooth;
        base.OnDetachedFromVisualTree(e);
    }

    private void OnChanged() => Dispatcher.UIThread.Post(Update);

    private void Update()
    {
        _updating = true;
        foreach (var (button, isOn, status, text) in _rows)
        {
            button.IsChecked = isOn();
            status.Text = isOn() ? text() : "";
            status.IsVisible = status.Text.Length > 0;
        }
        _updating = false;
    }

    /// <summary>Works without any network, and keeps videos in step with their picture.</summary>
    private void ShowBluetooth()
    {
        _bluetooth.Children.Clear();
        if (_device.Kind == DeviceKind.Pc) return;
        var known = BluetoothSpeaker.Of(_device);
        var sources = known is not null ? [known] : BluetoothSpeaker.Sources;
        foreach (var source in sources)
        {
            var title = known is null ? $"Bluetooth speaker for \"{source.Name}\"" : "Use this PC as its Bluetooth speaker";
            var button = new ToggleSwitch { Content = new TextBlock { Text = title, TextWrapping = Avalonia.Media.TextWrapping.Wrap }, IsChecked = source.IsOn };
            Avalonia.Automation.AutomationProperties.SetName(button, title);
            button.IsCheckedChanged += async (_, _) =>
            {
                var on = button.IsChecked == true;
                // Otherwise the same sound would be heard twice.
                if (on) App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Stop(""));
                _bluetoothText = "Connecting…";
                ShowBluetooth();
                _bluetoothText = await BluetoothSpeaker.SetAsync(source, on) ?? "";
                ShowBluetooth();
            };
            _bluetooth.Children.Add(button);
        }
        if (sources.Count > 0) _bluetooth.Children.Add(Ui.Text(_bluetoothText.Length > 0 ? _bluetoothText : "Also without Wi-Fi, and right for videos. For music, the sound over Wi-Fi is better.", "secondary"));
    }
}
