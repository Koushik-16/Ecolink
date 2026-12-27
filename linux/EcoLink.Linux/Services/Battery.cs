using Avalonia.Threading;

namespace EcoLink.Linux.Services;

/// <summary>Reports the battery of this PC, if it has one.</summary>
internal static class Battery
{
    private const string Supplies = "/sys/class/power_supply";

    public static void Watch(Action<int?, bool> report)
    {
        void Look()
        {
            var (percent, charging) = Read(Supplies);
            report(percent, charging);
        }
        DispatcherTimer.Run(() =>
        {
            Look();
            return true;
        }, TimeSpan.FromMinutes(1));
        Look();
    }

    internal static (int? Percent, bool Charging) Read(string supplies)
    {
        try
        {
            if (!Directory.Exists(supplies)) return (null, false);
            foreach (var supply in Directory.GetDirectories(supplies))
            {
                string Value(string name) => File.Exists(Path.Combine(supply, name)) ? File.ReadAllText(Path.Combine(supply, name)).Trim() : "";
                // The batteries of mice and headphones have the scope "Device".
                if (Value("type") != "Battery" || Value("scope") == "Device" || !int.TryParse(Value("capacity"), out var percent)) continue;
                return (Math.Clamp(percent, 0, 100), Value("status") is "Charging" or "Full" or "Not charging");
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // It was removed just now.
        }
        return (null, false);
    }
}
