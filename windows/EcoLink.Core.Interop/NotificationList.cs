using System.Collections.ObjectModel;
using System.Text.Json;

namespace EcoLink.Core;

public sealed record NotificationItem(Device Device, NotificationInfo Info)
{
    public string Source => $"{Info.AppName} · {Device.Name}";
    public string Time => Format.Date(Info.PostedAtMs).LocalDateTime.ToString("t");

    internal bool Is(Device device, string key) => Device == device && Info.Key == key;
}

/// <summary>The notifications that are on the other devices right now, newest first.</summary>
public sealed class NotificationList
{
    private const string MutedSetting = "muted_apps";
    private const string QuietSetting = "notifications_quiet";
    private const int MaxItems = 300;

    private readonly DeviceHub _hub;
    private readonly HashSet<string> _muted;

    internal NotificationList(DeviceHub hub)
    {
        _hub = hub;
        _muted = JsonSerializer.Deserialize<HashSet<string>>(hub.GetSetting(MutedSetting) ?? "[]") ?? [];
        // A device sends its current notifications after connecting.
        hub.Joined += Forget;
        hub.Removed += Forget;
        hub.MessageReceived += OnMessage;
        hub.PermissionChanged += (device, permission) =>
        {
            if (permission == DevicePermission.Notifications && !hub.IsAllowed(device, permission)) Forget(device);
        };
        hub.UsesChanged += group =>
        {
            if (group == "notifications") foreach (var item in Items.ToList()) Remove(item);
        };
    }

    public ObservableCollection<NotificationItem> Items { get; } = [];
    /// <summary>A new notification that should be shown to the user.</summary>
    public event Action<NotificationItem>? Alerted;
    public event Action<NotificationItem>? Dismissed;

    /// <summary>Notifications are listed, but do not pop up.</summary>
    public bool IsQuiet
    {
        get => _hub.GetSetting(QuietSetting) == "on";
        set => _hub.SetSetting(QuietSetting, value ? "on" : "off");
    }

    /// <summary>Also removes them from the devices.</summary>
    public void DismissAll(IEnumerable<NotificationItem> items)
    {
        foreach (var item in items.ToList()) Dismiss(item);
    }

    public void Dismiss(NotificationItem item)
    {
        Remove(item);
        _hub.Send(item.Device, new FeatureMessage.NotificationInput(new NotificationInput(item.Info.Key, null, "")));
    }

    /// <summary>Presses a button of the notification, with a text if it takes one.</summary>
    public void Press(NotificationItem item, uint button, string text = "") =>
        _hub.Send(item.Device, new FeatureMessage.NotificationInput(new NotificationInput(item.Info.Key, button, text)));

    public NotificationItem? Find(string deviceId, string key) =>
        Items.FirstOrDefault(i => i.Device.Id == deviceId && i.Info.Key == key);

    public bool IsMuted(string appId) => _muted.Contains(appId);

    /// <summary>A muted app stays in the list, but does not alert.</summary>
    public void SetMuted(string appId, bool muted)
    {
        if (muted ? _muted.Add(appId) : _muted.Remove(appId))
        {
            _hub.SetSetting(MutedSetting, JsonSerializer.Serialize(_muted));
        }
    }

    private void OnMessage(Device device, FeatureMessage message)
    {
        switch (message)
        {
            case FeatureMessage.NotificationPosted(var info) when _hub.IsAllowed(device, DevicePermission.Notifications):
                var old = Items.FirstOrDefault(i => i.Is(device, info.Key));
                if (old is not null) Items.Remove(old);
                var item = new NotificationItem(device, info);
                var newer = Items.TakeWhile(i => i.Info.PostedAtMs > info.PostedAtMs).Count();
                Items.Insert(newer, item);
                while (Items.Count > MaxItems) Items.RemoveAt(Items.Count - 1);
                if (info.Alerting && !IsQuiet && !IsMuted(info.AppId)) Alerted?.Invoke(item);
                break;
            case FeatureMessage.NotificationRemoved(var key) when Items.FirstOrDefault(i => i.Is(device, key)) is { } gone:
                Remove(gone);
                break;
        }
    }

    private void Remove(NotificationItem item)
    {
        if (Items.Remove(item)) Dismissed?.Invoke(item);
    }

    private void Forget(Device device)
    {
        foreach (var item in Items.Where(i => i.Device == device).ToList()) Remove(item);
    }
}
