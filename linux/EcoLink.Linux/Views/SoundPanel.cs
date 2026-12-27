using Avalonia;
using Avalonia.Controls;
using Avalonia.Threading;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

/// <summary>Plays the sound or the microphone of a device on this PC.</summary>
public sealed class SoundPanel : StackPanel
{
    private static readonly StreamOptions Raw = new(["audio/raw"], 0, 0, 0, null);
    private readonly List<(StreamKind Kind, ToggleSwitch Switch)> _switches = [];
    private readonly Device _device;
    private bool _updating;

    public SoundPanel(Device device)
    {
        (_device, Spacing, Width) = (device, 8, 280);
        if (device.CanShareSound) Add(StreamKind.SystemAudio, $"Play the sound of {device.Name} here");
        if (device.CanShareMicrophone) Add(StreamKind.Microphone, $"Listen to the microphone of {device.Name}");
        if (!AudioLink.IsPossible) Children.Add(Ui.Text("Sound needs pacat and parec from the package pulseaudio-utils.", "secondary"));
    }

    private void Add(StreamKind kind, string title)
    {
        var button = new ToggleSwitch { Content = title, IsEnabled = AudioLink.IsPossible, IsChecked = AudioLink.IsPlaying(_device, kind) };
        button.IsCheckedChanged += (_, _) =>
        {
            if (!_updating) App.Hub.ControlStream(_device, kind, button.IsChecked == true ? new StreamAction.Request(Raw) : new StreamAction.Stop(""));
        };
        var volume = new Slider { Maximum = 1, Value = AudioLink.GetVolume(_device, kind) };
        Avalonia.Automation.AutomationProperties.SetName(volume, "Volume");
        volume.ValueChanged += (_, e) => AudioLink.SetVolume(_device, kind, (float)e.NewValue);
        _switches.Add((kind, button));
        Children.Add(button);
        Children.Add(volume);
    }

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        AudioLink.Changed += OnChanged;
    }

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        AudioLink.Changed -= OnChanged;
        base.OnDetachedFromVisualTree(e);
    }

    private void OnChanged() => Dispatcher.UIThread.Post(() =>
    {
        _updating = true;
        foreach (var (kind, button) in _switches) button.IsChecked = AudioLink.IsPlaying(_device, kind);
        _updating = false;
    });
}
