using System.Collections.ObjectModel;
using System.Text.Json;

namespace EcoLink.Core;

/// <param name="Source">Name of the device where it was copied.</param>
public sealed record ClipEntry(string Text, string Html, byte[] Image, string Source, DateTimeOffset Time)
{
    public bool IsImage => Image.Length > 0;
    public string Preview => IsImage ? "Picture" : Text.Trim() is { Length: > 300 } text ? text[..300] + "…" : Text.Trim();
    public string Detail => $"{Source} · {(Time.LocalDateTime.Date == DateTime.Today ? $"{Time.LocalDateTime:t}" : $"{Time.LocalDateTime:g}")}";

    internal bool SameContent(ClipEntry other) => Text == other.Text && Image.AsSpan().SequenceEqual(other.Image);
}

/// <summary>Shares what is copied on one device with all others, and keeps a history.</summary>
public sealed class ClipboardSync
{
    /// <summary>One switch for both directions, in earlier builds.</summary>
    private const string OldSetting = "clipboard_sync";
    private const string SendSetting = "clipboard_send";
    private const string ReceiveSetting = "clipboard_receive";
    private const string HistorySetting = "clipboard_history";
    private const int MaxHistory = 100;
    /// <summary>Of all pictures together, because they are only in memory.</summary>
    private const long MaxHistoryBytes = 60 * 1024 * 1024;
    /// <summary>More text than this is not kept in the history between restarts.</summary>
    private const int MaxSavedText = 100_000;
    public const int MaxImageBytes = 10 * 1024 * 1024;

    private readonly DeviceHub _hub;
    private ClipEntry? _last;

    internal ClipboardSync(DeviceHub hub)
    {
        _hub = hub;
        foreach (var entry in Load()) History.Add(entry);
        hub.MessageReceived += (device, message) =>
        {
            if (message is FeatureMessage.Clipboard(var item)) OnReceived(device, item);
        };
    }

    public ObservableCollection<ClipEntry> History { get; } = [];
    /// <summary>Put this on the clipboard of this PC.</summary>
    public event Action<ClipboardItem>? Received;

    /// <summary>Sharing in either direction.</summary>
    public bool IsEnabled
    {
        get => Sends || Receives;
        set => Sends = Receives = value;
    }

    /// <summary>What is copied here goes to the other devices.</summary>
    public bool Sends
    {
        get => (_hub.GetSetting(SendSetting) ?? _hub.GetSetting(OldSetting)) != "off";
        set => _hub.SetSetting(SendSetting, value ? "on" : "off");
    }

    /// <summary>What is copied on other devices comes here.</summary>
    public bool Receives
    {
        get => (_hub.GetSetting(ReceiveSetting) ?? _hub.GetSetting(OldSetting)) != "off";
        set => _hub.SetSetting(ReceiveSetting, value ? "on" : "off");
    }

    /// <summary>Something was copied on this PC.</summary>
    public void OnCopied(ClipboardItem item)
    {
        if (!Sends || (item.Text.Length == 0 && item.ImagePng.Length == 0)) return;
        var entry = new ClipEntry(item.Text, item.Html, item.ImagePng, "This PC", DateTimeOffset.Now);
        // Setting the clipboard to a received item is reported like a copy.
        if (_last is not null && _last.SameContent(entry)) return;
        _last = entry;
        if (!item.Sensitive) Remember(entry);
        foreach (var device in _hub.Devices.Where(d => d.IsConnected && d.Features.Contains("clipboard") && _hub.IsAllowed(d, DevicePermission.Clipboard)))
        {
            _hub.Send(device, new FeatureMessage.Clipboard(item));
        }
    }

    public void Remove(ClipEntry entry)
    {
        History.Remove(entry);
        Save();
    }

    public void Clear()
    {
        History.Clear();
        Save();
    }

    private void OnReceived(Device device, ClipboardItem item)
    {
        if (!Receives || !_hub.IsAllowed(device, DevicePermission.Clipboard)) return;
        _last = new ClipEntry(item.Text, item.Html, item.ImagePng, device.Name, DateTimeOffset.Now);
        if (!item.Sensitive) Remember(_last);
        Received?.Invoke(item);
    }

    private void Remember(ClipEntry entry)
    {
        if (History.FirstOrDefault(e => e.SameContent(entry)) is { } same) History.Remove(same);
        History.Insert(0, entry);
        while (History.Count > MaxHistory || History.Count > 1 && History.Sum(e => (long)e.Image.Length) > MaxHistoryBytes) History.RemoveAt(History.Count - 1);
        Save();
    }

    /// <summary>Pictures are kept only while the app runs.</summary>
    private void Save() => _hub.SetSetting(HistorySetting, JsonSerializer.Serialize(
        History.Where(e => !e.IsImage && e.Text.Length <= MaxSavedText).Select(e => e with { Html = "" })));

    private IEnumerable<ClipEntry> Load()
    {
        try
        {
            return JsonSerializer.Deserialize<ClipEntry[]>(_hub.GetSetting(HistorySetting) ?? "[]") ?? [];
        }
        catch (JsonException)
        {
            return []; // written by another version
        }
    }
}
