using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;
using Avalonia.Threading;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Volume and sound outputs of this PC. pactl works with PipeWire and with PulseAudio.</summary>
internal sealed class PcSound : IDisposable
{
    public static bool IsPossible => Tools.Has("pactl");

    private readonly DeviceHub _hub;
    private readonly DispatcherTimer _soon = new() { Interval = TimeSpan.FromMilliseconds(200) };
    private Process? _events;
    private bool _disposed;

    internal sealed record Output([property: JsonPropertyName("name")] string Name, [property: JsonPropertyName("description")] string Description,
        [property: JsonPropertyName("mute")] bool Mute, [property: JsonPropertyName("volume")] Dictionary<string, Volume>? Volume,
        [property: JsonPropertyName("sample_specification")] string? Samples = null);
    internal sealed record Volume([property: JsonPropertyName("value_percent")] string Percent);

    /// <summary>In which the sound server mixes everything, in Hz.</summary>
    public static int Rate { get; private set; } = SoundFormat.UsualRate;

    public static bool HasMicrophone { get; private set; }

    public PcSound(DeviceHub hub)
    {
        _hub = hub;
        _soon.Tick += async (_, _) =>
        {
            _soon.Stop();
            await ReportAsync();
            if (await LookForMicrophoneAsync()) _hub.RefreshFeatures();
        };
        if (!IsPossible) return;
        _soon.Start();
        new Thread(Listen) { IsBackground = true, Name = "EcoLink volume" }.Start();
    }

    /// <summary>Tells about every change, for example with the keys of the keyboard.</summary>
    private void Listen()
    {
        while (!_disposed)
        {
            using var events = _events = Tools.Start("pactl", ["subscribe"], reads: true);
            if (events is null) return;
            while (events.StandardOutput.ReadLine() is { } line)
            {
                if (line.Contains("sink #") || line.Contains("source #") || line.Contains("server") || line.Contains("card #")) Dispatcher.UIThread.Post(_soon.Start);
            }
            // The sound server was restarted.
            Thread.Sleep(3000);
        }
    }

    private async Task ReportAsync()
    {
        var usual = (await Tools.AskAsync("pactl", "get-default-sink"))?.Trim() ?? "";
        var outputs = Read(await Tools.AskAsync("pactl", "-f", "json", "list", "sinks") ?? "[]");
        var current = outputs.FirstOrDefault(o => o.Name == usual);
        Rate = RateOf(current);
        _hub.SetSound(PercentOf(current), current?.Mute == true, [.. outputs.Select(o => new SoundOutput(o.Name, o.Description, o.Name == usual))]);
    }

    /// <summary>Without a microphone, the source is what the PC plays.</summary>
    public static async Task<bool> LookForMicrophoneAsync()
    {
        var had = HasMicrophone;
        HasMicrophone = (await Tools.AskAsync("pactl", "get-default-source"))?.Trim() is { Length: > 0 } source && source != "@DEFAULT_SOURCE@" && !source.EndsWith(".monitor") && source != "auto_null";
        return HasMicrophone != had;
    }

    /// <summary>For example "float32le 2ch 96000Hz".</summary>
    internal static int RateOf(Output? output) =>
        output?.Samples?.Split(' ').FirstOrDefault(p => p.EndsWith("Hz")) is { } text && int.TryParse(text[..^2], out var rate) ? rate : SoundFormat.UsualRate;

    internal static List<Output> Read(string json)
    {
        try
        {
            return JsonSerializer.Deserialize<List<Output>>(json) ?? [];
        }
        catch (JsonException)
        {
            // pactl before version 16 knows no JSON.
            return [];
        }
    }

    internal static uint? PercentOf(Output? output) =>
        output?.Volume?.Values.Select(v => uint.TryParse(v.Percent.TrimEnd('%', ' '), out var percent) ? percent : (uint?)null).Max() is { } most ? Math.Min(most, 100) : null;

    /// <summary>What another device may change here.</summary>
    public async void Change(SettingInput input)
    {
        if (!IsPossible) return;
        switch (input.Setting)
        {
            case "volume" when uint.TryParse(input.Value, out var percent):
                await Tools.AskAsync("pactl", "set-sink-volume", "@DEFAULT_SINK@", $"{Math.Min(percent, 100)}%");
                break;
            case "mute":
                await Tools.AskAsync("pactl", "set-sink-mute", "@DEFAULT_SINK@", input.Value == "on" ? "1" : "0");
                break;
            // Only one that exists: the value comes from another device.
            case "output" when Read(await Tools.AskAsync("pactl", "-f", "json", "list", "sinks") ?? "[]").Any(o => o.Name == input.Value):
                await Tools.AskAsync("pactl", "set-default-sink", input.Value);
                break;
        }
        _soon.Start();
    }

    public void Dispose()
    {
        _disposed = true;
        Tools.Stop(_events);
    }
}
