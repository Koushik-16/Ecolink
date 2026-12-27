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
        if (device.CanShareMicrophone) AddRow(StreamKind.Microphone, "Listen to its microphone");
        var mute = new ToggleSwitch { Header = "Mute this PC while its sound plays on a device", IsOn = EchoGuard.MutesThisPc };
        mute.Toggled += (_, _) =>
        {
            EchoGuard.MutesThisPc = mute.IsOn;
            App.GuardAgainstEcho();
        };
        Children.Add(new TextBlock
        {
            Style = (Style)Application.Current.Resources["SecondaryText"],
            Text = App.PlaysOn(device)
                ? $"The sound of this PC is playing on {device.Name}."
                : $"To hear this PC on {device.Name}, start it in EcoLink on the device.",
        });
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
            Update();
        };
        Unloaded += (_, _) =>
        {
            AudioLink.Changed -= OnChanged;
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
                ? new StreamAction.Request(new StreamOptions(["audio/raw"], 0, 0, 0, null))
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
            status.Text = (kind, AudioLink.PlaceOf(_device, kind)) switch
            {
                (_, null) => "",
                (StreamKind.Microphone, { IsHeadphones: false } place) => $"Plays quietly on {place.Name}. Connect headphones to hear it without echo.",
                (_, { } place) => $"Plays on {place.Name}.",
            };
        }
        _updating = false;
    }
}
