using EcoLink.Core;
using Microsoft.UI.Dispatching;
using NAudio.CoreAudioApi;

namespace EcoLink.App.Services;

/// <summary>
/// The sound of this PC goes to the device that has the headphones, and comes back when that ends. The headphones
/// themselves stay where they are.
/// </summary>
internal sealed class SoundFollow
{
    private const string Setting = "sound_follows_headphones";
    private const float Audible = 0.001f;
    private static readonly TimeSpan Silence = TimeSpan.FromMinutes(1);

    private readonly Action<Device> _start;
    private readonly Action<Device> _stop;
    private readonly DispatcherQueueTimer _timer;
    private Device? _target;
    private int _heard;
    /// <summary>The user stopped it there. It is not started again for the same headphones.</summary>
    private string _refused = "";

    public SoundFollow(DispatcherQueue dispatcher, Action<Device> start, Action<Device> stop)
    {
        (_start, _stop) = (start, stop);
        _timer = dispatcher.CreateTimer();
        _timer.Interval = TimeSpan.FromSeconds(1);
        _timer.Tick += (_, _) => Check();
        Update();
    }

    /// <summary>Off at first: headphones on a device do not say who wears them.</summary>
    public static bool IsEnabled
    {
        get => App.Hub.GetSetting(Setting) == "on";
        set => App.Hub.SetSetting(Setting, value ? "on" : "off");
    }

    /// <summary>Call it when the setting changed.</summary>
    public void Update()
    {
        if (IsEnabled) _timer.Start();
        else
        {
            _timer.Stop();
            End();
        }
    }

    public void StoppedBy(Device device)
    {
        if (device != _target) return;
        _refused = KeyOf(device);
        _target = null;
    }

    private static string KeyOf(Device device) => $"{device.Id} {device.Status?.Headphones}";

    private static bool HasHeadphones(Device device) =>
        device is { IsConnected: true, IsOnBluetooth: false, IsInCall: false, Status.Headphones.Length: > 0 };

    private bool _checking;

    private async void Check()
    {
        if (_checking) return;
        _checking = true;
        try
        {
            // Windows can need seconds for an answer while headphones connect.
            var (here, peak) = await Task.Run(() => (EchoGuard.Choose(StreamKind.SystemAudio), Peak()));
            if (!_timer.IsRunning) return;
            if (_target is not null)
            {
                if (here is not { IsHeadphones: false } || !HasHeadphones(_target) || App.Live.Sound.SilentFor > Silence) End();
                return;
            }
            var next = App.Hub.Devices.FirstOrDefault(HasHeadphones);
            if (next is null) _refused = "";
            // What a device plays here is not sent back to it.
            if (next is null || KeyOf(next) == _refused || here is not { IsHeadphones: false } || AudioLink.IsPlayingAnything || App.PlaysOn(next))
            {
                _heard = 0;
                return;
            }
            // Not for a short signal of Windows.
            _heard = peak > Audible ? _heard + 1 : 0;
            if (_heard < 3) return;
            _heard = 0;
            _target = next;
            _start(next);
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // Sound outputs are changing right now.
        }
        finally
        {
            _checking = false;
        }
    }

    private void End()
    {
        _heard = 0;
        if (_target is not { } target) return;
        _target = null;
        _stop(target);
    }

    private static float Peak()
    {
        using var devices = new MMDeviceEnumerator();
        if (!devices.HasDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia)) return 0;
        using var speaker = devices.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
        return speaker.AudioMeterInformation.MasterPeakValue;
    }
}
