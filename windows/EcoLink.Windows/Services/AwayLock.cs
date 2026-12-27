using EcoLink.Core;
using Microsoft.UI.Dispatching;

namespace EcoLink.App.Services;

/// <summary>
/// Locks this PC when the phone the user chose is gone. Only if it was lost, not if the user disconnected it, and
/// not at once: a phone changes between networks for a few seconds.
/// </summary>
internal sealed class AwayLock
{
    private const string Setting = "lock_without";
    private static readonly TimeSpan Patience = TimeSpan.FromSeconds(40);
    private readonly DispatcherQueueTimer _timer;
    private bool _wasHere;

    public static string DeviceId
    {
        get => App.Hub.GetSetting(Setting) ?? "";
        set => App.Hub.SetSetting(Setting, value);
    }

    public AwayLock(DispatcherQueue dispatcher)
    {
        _timer = dispatcher.CreateTimer();
        _timer.Interval = TimeSpan.FromSeconds(5);
        _timer.Tick += (_, _) => Check(DateTime.UtcNow);
        _timer.Start();
    }

    private DateTime _seen;
    private DateTime _checked;

    private void Check(DateTime now)
    {
        // After standby the phone needs time to come back.
        var slept = now - _checked > TimeSpan.FromSeconds(20);
        _checked = now;
        var phone = DeviceId is { Length: > 0 } id ? App.Hub.Devices.FirstOrDefault(d => d.Id == id) : null;
        if (phone is null || phone.IsPaused || slept) _wasHere = false;
        if (phone is { IsConnected: true }) (_wasHere, _seen) = (true, now);
        if (!_wasHere || now - _seen < Patience) return;
        _wasHere = false;
        PcCommands.Lock();
    }
}
