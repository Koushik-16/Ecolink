using Microsoft.UI.Dispatching;
using Windows.System.Power;

namespace EcoLink.App.Services;

/// <summary>Reports this PC's battery on the UI thread, now and whenever it changes.</summary>
public sealed partial class BatteryMonitor : IDisposable
{
    private readonly DispatcherQueue _dispatcher;
    private readonly Action<int?, bool> _report;

    public BatteryMonitor(DispatcherQueue dispatcher, Action<int?, bool> report)
    {
        _dispatcher = dispatcher;
        _report = report;
        PowerManager.RemainingChargePercentChanged += OnChanged;
        PowerManager.BatteryStatusChanged += OnChanged;
        Report();
    }

    public void Dispose()
    {
        PowerManager.RemainingChargePercentChanged -= OnChanged;
        PowerManager.BatteryStatusChanged -= OnChanged;
    }

    private void OnChanged(object? sender, object e) => _dispatcher.TryEnqueue(Report);

    private void Report()
    {
        var status = PowerManager.BatteryStatus;
        if (status == BatteryStatus.NotPresent) _report(null, false);
        else _report(PowerManager.RemainingChargePercent, status == BatteryStatus.Charging);
    }
}
