using System.Runtime.InteropServices;
using EcoLink.Core;
using Microsoft.UI.Dispatching;
using NAudio.CoreAudioApi;

namespace EcoLink.App.Services;

/// <summary>
/// Volume and sound output of this PC, for the other devices. Windows can need seconds to answer while headphones
/// connect, so everything happens in the background, one after another.
/// </summary>
internal sealed class PcSound : IDisposable
{
    private readonly DispatcherQueueTimer _soon;
    private readonly Lock _order = new();
    private Task _last = Task.CompletedTask;
    private MMDevice? _output;

    public PcSound(DispatcherQueue dispatcher)
    {
        // A finger on the volume slider causes dozens of changes a second.
        _soon = dispatcher.CreateTimer();
        _soon.Interval = TimeSpan.FromMilliseconds(150);
        _soon.IsRepeating = false;
        _soon.Tick += (_, _) => Report(dispatcher);
        _changed = _ => dispatcher.TryEnqueue(() => _soon.Start());
        Refresh();
    }

    private readonly AudioEndpointVolumeNotificationDelegate _changed;

    /// <summary>An output was connected, removed or chosen.</summary>
    public void Refresh() => Do(() =>
    {
        Forget();
        using var devices = new MMDeviceEnumerator();
        if (devices.HasDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia))
        {
            _output = devices.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
            _output.AudioEndpointVolume.OnVolumeNotification += _changed;
        }
        _changed(null!);
    });

    /// <param name="wanted">volume (0 to 100), mute (on, off) or output (id).</param>
    public void Change(SettingInput wanted) => Do(() =>
    {
        switch (wanted.Setting)
        {
            case "volume" when _output is not null && int.TryParse(wanted.Value, out var percent):
                _output.AudioEndpointVolume.MasterVolumeLevelScalar = Math.Clamp(percent, 0, 100) / 100f;
                break;
            case "mute" when _output is not null:
                _output.AudioEndpointVolume.Mute = wanted.Value == "on";
                break;
            case "output" when Outputs().Any(o => o.Id == wanted.Value):
                var policy = (IPolicyConfig)new PolicyConfig();
                foreach (var role in new[] { Role.Console, Role.Multimedia, Role.Communications }) policy.SetDefaultEndpoint(wanted.Value, role);
                Marshal.ReleaseComObject(policy);
                break;
        }
    });

    private void Report(DispatcherQueue dispatcher) => Do(() =>
    {
        var volume = _output is null ? (uint?)null : (uint)Math.Round(_output.AudioEndpointVolume.MasterVolumeLevelScalar * 100);
        var muted = _output?.AudioEndpointVolume.Mute ?? false;
        var outputs = Outputs();
        dispatcher.TryEnqueue(() => App.Hub.SetSound(volume, muted, outputs));
    });

    private static SoundOutput[] Outputs()
    {
        using var devices = new MMDeviceEnumerator();
        if (!devices.HasDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia)) return [];
        using var usual = devices.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
        var found = new List<SoundOutput>();
        foreach (var device in devices.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active))
        {
            using (device) found.Add(new SoundOutput(device.ID, device.FriendlyName, device.ID == usual.ID));
        }
        return [.. found];
    }

    private void Do(Action work)
    {
        lock (_order)
        {
            _last = _last.ContinueWith(_ =>
            {
                try
                {
                    work();
                }
                catch (COMException)
                {
                    // The output was removed just now; Refresh follows.
                }
                catch (Exception e)
                {
                    App.Report(e);
                }
            }, TaskScheduler.Default);
        }
    }

    private void Forget()
    {
        if (_output is null) return;
        var old = _output;
        _output = null;
        old.AudioEndpointVolume.OnVolumeNotification -= _changed;
        old.Dispose();
    }

    public void Dispose()
    {
        _soon.Stop();
        Do(Forget);
    }

    /// <summary>What the sound settings of Windows use themselves. It is not documented, so it may stop working one day.</summary>
    [ComImport, Guid("870AF99C-171D-4F9E-AF0D-E63DF40C2BC9")]
    private class PolicyConfig;

    [ComImport, Guid("F8679F50-850A-41CF-9C72-430F290290C8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPolicyConfig
    {
        void GetMixFormat();
        void GetDeviceFormat();
        void ResetDeviceFormat();
        void SetDeviceFormat();
        void GetProcessingPeriod();
        void SetProcessingPeriod();
        void GetShareMode();
        void SetShareMode();
        void GetPropertyValue();
        void SetPropertyValue();
        void SetDefaultEndpoint([MarshalAs(UnmanagedType.LPWStr)] string id, Role role);
    }
}
