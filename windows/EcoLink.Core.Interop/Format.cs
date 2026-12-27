using System.Globalization;

namespace EcoLink.Core;

public static class Format
{
    /// <summary>For example "3.4 GB".</summary>
    public static string Size(ulong bytes)
    {
        string[] units = ["bytes", "KB", "MB", "GB", "TB"];
        double value = bytes;
        var unit = 0;
        while (value >= 1024 && unit < units.Length - 1)
        {
            value /= 1024;
            unit++;
        }
        var digits = unit > 0 && value < 10 ? "0.0" : "0";
        return $"{value.ToString(digits, CultureInfo.CurrentCulture)} {units[unit]}";
    }

    /// <summary>The time today, otherwise the date.</summary>
    public static string Time(long unixMs)
    {
        var time = DateTimeOffset.FromUnixTimeMilliseconds(unixMs).LocalDateTime;
        return time.Date == DateTime.Today ? $"{time:t}" : time.Year == DateTime.Today.Year ? $"{time:d MMM}" : $"{time:d}";
    }
}
