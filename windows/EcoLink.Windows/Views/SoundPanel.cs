using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

/// <summary>Switches and volume for the sound that comes from one device.</summary>
public sealed partial class SoundPanel : StackPanel
{
    private readonly Device _device;
    private readonly List<(StreamKind Kind, ToggleSwitch Switch, TextBlock Status)> _rows = [];
    private bool _updating;

    public SoundPanel(Device device)
    {
        _device = device;
        Spacing = 16;
        Width = 300;
        if (device.CanShareSound) AddRow(StreamKind.SystemAudio, "Play its sound on this PC");
        Children.Add(_bluetooth);
        if (device.Features.Contains("speaker"))
        {
            _toDevice = new ToggleSwitch { Header = $"Play this PC's sound on {device.Name}", IsOn = App.PlaysOn(device) };
            _toDevice.Toggled += (_, _) =>
            {
                if (_updating || _toDevice.IsOn == App.PlaysOn(device)) return;
                if (_toDevice.IsOn) App.Live.Sound.Start(device, StreamKind.SystemAudio, null);
                else App.Live.Sound.Stop(device, StreamKind.SystemAudio);
            };
            Children.Add(new StackPanel { Spacing = 4, Children = { _toDevice, _toDeviceStatus } });
        }
        if (device.CanShareMicrophone) AddRow(StreamKind.Microphone, "Listen to its microphone");
        var mute = new ToggleSwitch { Header = "Mute this PC while its sound plays on a device", IsOn = EchoGuard.MutesThisPc };
        mute.Toggled += (_, _) =>
        {
            EchoGuard.MutesThisPc = mute.IsOn;
            App.GuardAgainstEcho();
        };
        Children.Add(mute);
        Children.Add(Switch("Send this PC's sound to the device that has the headphones", SoundFollow.IsEnabled, on =>
        {
            SoundFollow.IsEnabled = on;
            App.UpdateFollow();
        }));
        Children.Add(Switch("Pause music on this PC during phone calls", MusicPause.IsEnabled, on => MusicPause.IsEnabled = on));
        Children.Add(_headphones);
        Loaded += (_, _) =>
        {
            Headphones.Changed += ShowHeadphones;
            ShowHeadphones();
            AudioLink.Changed += OnChanged;
            App.Live.Changed += Update;
            BluetoothSpeaker.Changed += OnBluetooth;
            _ = BluetoothSpeaker.RefreshAsync();
            Update();
        };
        Unloaded += (_, _) =>
        {
            AudioLink.Changed -= OnChanged;
            App.Live.Changed -= Update;
            BluetoothSpeaker.Changed -= OnBluetooth;
            Headphones.Changed -= ShowHeadphones;
        };
    }

    private static ToggleSwitch Switch(string title, bool isOn, Action<bool> changed)
    {
        var toggle = new ToggleSwitch { Header = new TextBlock { Text = title, TextWrapping = TextWrapping.Wrap }, IsOn = isOn };
        AutomationProperties.SetName(toggle, title);
        toggle.Toggled += (_, _) => changed(toggle.IsOn);
        return toggle;
    }

    private readonly ToggleSwitch? _toDevice;
    private readonly TextBlock _toDeviceStatus = new() { Style = (Style)Application.Current.Resources["SecondaryText"], TextWrapping = TextWrapping.Wrap };

    // ---- This PC as a Bluetooth speaker ------------------------------------

    private readonly StackPanel _bluetooth = new() { Spacing = 4 };
    private string _bluetoothProblem = "";
    private bool _connects;

    private void OnBluetooth() => DispatcherQueue.TryEnqueue(ShowBluetooth);

    /// <summary>Works without any network, and keeps videos in step with their picture.</summary>
    private void ShowBluetooth()
    {
        _bluetooth.Children.Clear();
        if (_device.Kind == DeviceKind.Pc) return;
        var source = BluetoothSpeaker.Of(_device);
        // Windows only knows the Bluetooth name, which can be a different one.
        var sources = source is not null ? [source] : BluetoothSpeaker.Sources;
        if (sources.Count == 0) return;
        foreach (var item in sources)
        {
            var title = source is null ? $"Bluetooth speaker for \"{item.Name}\"" : "Use this PC as its Bluetooth speaker";
            _bluetooth.Children.Add(Switch(title, BluetoothSpeaker.IsOn(item), async on =>
            {
                (_connects, _bluetoothProblem) = (on, "");
                // Otherwise the same sound would be heard twice.
                if (on) App.Hub.ControlStream(_device, StreamKind.SystemAudio, new StreamAction.Stop(""));
                ShowBluetoothStatus();
                _bluetoothProblem = await BluetoothSpeaker.SetAsync(item, on) ?? "";
                _connects = false;
                ShowBluetooth();
            }));
        }
        _bluetooth.Children.Add(_bluetoothStatus);
        ShowBluetoothStatus();
    }

    private readonly TextBlock _bluetoothStatus = new() { Style = (Style)Application.Current.Resources["SecondaryText"], TextWrapping = TextWrapping.Wrap };

    private void ShowBluetoothStatus() => _bluetoothStatus.Text = _bluetoothProblem.Length > 0 ? _bluetoothProblem
        : _connects ? "Connecting…" : "Also without Wi-Fi, and right for videos. For music, the sound over Wi-Fi is better.";

    // ---- Bluetooth headphones ----------------------------------------------

    private readonly StackPanel _headphones = new() { Spacing = 8 };
    private string? _switching;
    private string _problem = "";

    private void ShowHeadphones()
    {
        _headphones.Children.Clear();
        if (Headphones.Known.Count == 0) return;
        _headphones.Children.Add(new TextBlock { Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"], Text = "Bluetooth headphones" });
        foreach (var item in Headphones.Known)
        {
            var owner = App.Hub.Devices.FirstOrDefault(d => d.IsConnected && d.Status?.Headphones == item.Name);
            var place = string.Join(" and ", new[] { item.IsConnected ? "this PC" : "", owner?.Name ?? "" }.Where(t => t.Length > 0));
            var button = new Button { Content = item.IsConnected ? "Let go" : "Use here", IsEnabled = _switching is null, VerticalAlignment = VerticalAlignment.Center };
            AutomationProperties.SetName(button, $"{button.Content}: {item.Name}");
            button.Click += async (_, _) =>
            {
                (_switching, _problem) = (item.Name, "");
                ShowHeadphones();
                _problem = await Headphones.SwitchAsync(item, !item.IsConnected) ?? "";
                _switching = null;
                ShowHeadphones();
            };
            Grid.SetColumn(button, 1);
            _headphones.Children.Add(new Grid
            {
                ColumnSpacing = 8,
                ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } },
                Children =
                {
                    new StackPanel
                    {
                        Children =
                        {
                            new TextBlock { Text = item.Name, TextTrimming = TextTrimming.CharacterEllipsis },
                            new TextBlock
                            {
                                Style = (Style)Application.Current.Resources["SecondaryText"],
                                Text = _switching == item.Name ? "Switching…" : place.Length > 0 ? $"Connected to {place}" : "Not connected",
                            },
                        },
                    },
                    button,
                },
            });
        }
        if (_problem.Length > 0) _headphones.Children.Add(new TextBlock { Style = (Style)Application.Current.Resources["SecondaryText"], Text = _problem, TextWrapping = TextWrapping.Wrap });
    }

    private void AddRow(StreamKind kind, string title)
    {
        var toggle = new ToggleSwitch { Header = title };
        var status = new TextBlock { Style = (Style)Application.Current.Resources["SecondaryText"] };
        var volume = new Slider { Maximum = 100, Value = AudioLink.GetVolume(_device, kind) * 100, Header = "Volume" };
        AutomationProperties.SetName(volume, $"Volume: {title}");
        toggle.Toggled += (_, _) =>
        {
            if (_updating) return;
            App.Hub.ControlStream(_device, kind, toggle.IsOn
                ? new StreamAction.Request(SoundFormat.Wanted)
                : new StreamAction.Stop(""));
            status.Text = toggle.IsOn ? $"Allow it on {_device.Name}." : "";
        };
        volume.ValueChanged += (_, e) => AudioLink.SetVolume(_device, kind, (float)(e.NewValue / 100));
        Children.Add(new StackPanel { Spacing = 4, Children = { toggle, status, volume } });
        _rows.Add((kind, toggle, status));
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Update);

    private void Update()
    {
        _updating = true;
        foreach (var (kind, toggle, status) in _rows)
        {
            toggle.IsOn = AudioLink.IsPlaying(_device, kind);
            var format = AudioLink.FormatOf(_device, kind)?.Description is { } quality ? $" {quality}." : "";
            status.Text = (kind, AudioLink.PlaceOf(_device, kind)) switch
            {
                (_, null) => "",
                (StreamKind.Microphone, { IsHeadphones: false } place) => $"Plays quietly on {place.Name}. Connect headphones to hear it without echo.",
                (_, { } place) => $"Plays on {place.Name}.{format}",
            };
        }
        if (_toDevice is not null)
        {
            _toDevice.IsOn = App.PlaysOn(_device);
            _toDeviceStatus.Text = !_toDevice.IsOn ? "" : App.Live.Sound.FormatOf(_device, StreamKind.SystemAudio) is { } sent ? $"{sent.Description}." : "Connecting…";
        }
        _updating = false;
    }
}
