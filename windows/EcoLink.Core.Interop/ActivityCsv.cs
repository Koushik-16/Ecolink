using System.Text;

namespace EcoLink.Core;

public static class ActivityCsv
{
    public static string Create(IEnumerable<LogEntry> entries)
    {
        var csv = new StringBuilder("Time,Event,Device,Device ID\r\n");
        foreach (var entry in entries)
        {
            var time = DateTimeOffset.FromUnixTimeMilliseconds(entry.AtMs).ToLocalTime();
            csv.Append($"{time:yyyy-MM-dd HH:mm:ss zzz},{Field(entry.Kind)},{Field(entry.DeviceName)},{Field(entry.DeviceId)}\r\n");
        }
        return csv.ToString();
    }

    private static string Field(string text)
    {
        // Names come from other devices; without the quote a spreadsheet could run them as formulas.
        if (text.Length > 0 && "=+-@\t\r".Contains(text[0])) text = "'" + text;
        return text.AsSpan().ContainsAny("\",\r\n") ? $"\"{text.Replace("\"", "\"\"")}\"" : text;
    }
}
