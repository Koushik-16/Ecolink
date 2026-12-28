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

    /// <summary>For example "12.4 MB/s" or "640 kB/s". Empty while nothing moves.</summary>
    public static string Speed(double bytesPerSecond) => bytesPerSecond switch
    {
        < 1 => "",
        < 999_500 => $"{Math.Max(bytesPerSecond / 1000, 1).ToString("0", CultureInfo.CurrentCulture)} kB/s",
        _ => $"{(bytesPerSecond / 1_000_000).ToString("0.0", CultureInfo.CurrentCulture)} MB/s",
    };

    /// <summary>For example "2:05 left".</summary>
    internal static string TimeLeft(double seconds)
    {
        var left = TimeSpan.FromSeconds(Math.Ceiling(Math.Clamp(seconds, 0, 359_999)));
        return left.TotalHours >= 1 ? $"{(int)left.TotalHours}:{left:mm\\:ss} left" : $"{left:m\\:ss} left";
    }

    /// <summary>Times come from other devices, so they can be anything: impossible ones become the nearest possible one.</summary>
    public static DateTimeOffset Date(long unixMs) => DateTimeOffset.FromUnixTimeMilliseconds(Math.Clamp(unixMs, 0, MaxUnixMs));

    /// <summary>The end of the year 9000, so that no time zone leads out of what .NET can show.</summary>
    private const long MaxUnixMs = 221_845_392_000_000;

    /// <summary>How long ago it was, but never less than nothing.</summary>
    public static TimeSpan Since(long unixMs) => DateTimeOffset.UtcNow - Date(unixMs) is { Ticks: > 0 } passed ? passed : TimeSpan.Zero;

    /// <summary>The time today, otherwise the date.</summary>
    public static string Time(long unixMs)
    {
        var time = Date(unixMs).LocalDateTime;
        return time.Date == DateTime.Today ? $"{time:t}" : time.Year == DateTime.Today.Year ? $"{time:d MMM}" : $"{time:d}";
    }
}
