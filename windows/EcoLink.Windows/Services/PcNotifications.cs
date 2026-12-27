using System.Runtime.InteropServices;
using EcoLink.Core;
using Microsoft.UI.Dispatching;
using Windows.Storage.Streams;
using Windows.UI.Notifications;
using Windows.UI.Notifications.Management;

namespace EcoLink.App.Services;

/// <summary>
/// Shows the notifications of this PC on the other devices. Off until the user turns it on. Windows tells only
/// installed packages when something changes, so this looks every few seconds, and only while a device is there.
/// </summary>
internal sealed class PcNotifications
{
    private const string Setting = "share_notifications", Prefix = "pc.";
    private const int MaxText = 1000;
    private readonly DispatcherQueueTimer _timer;
    private readonly Dictionary<uint, NotificationInfo> _shown = [];
    private readonly Dictionary<string, byte[]> _icons = [];
    private bool _busy, _started;

    public static bool IsOn => App.Hub.GetSetting(Setting) == "on";

    /// <summary>Returns false if Windows does not allow it.</summary>
    public static async Task<bool> SetAsync(bool on)
    {
        try
        {
            if (on && await UserNotificationListener.Current.RequestAccessAsync() != UserNotificationListenerAccessStatus.Allowed) on = false;
        }
        catch (COMException)
        {
            on = false;
        }
        App.Hub.SetSetting(Setting, on ? "on" : "off");
        App.Hub.RefreshFeatures();
        return on;
    }

    public PcNotifications(DispatcherQueue dispatcher)
    {
        App.Hub.DeviceConnected += device =>
        {
            foreach (var info in _shown.Values) App.Hub.Send(device, new FeatureMessage.NotificationPosted(info with { Alerting = false }));
        };
        _timer = dispatcher.CreateTimer();
        _timer.Interval = TimeSpan.FromSeconds(2);
        _timer.Tick += async (_, _) => await LookAsync();
        _timer.Start();
    }

    /// <summary>A device dismissed one. Its buttons cannot be pressed from outside.</summary>
    public void Handle(NotificationInput input)
    {
        if (!IsOn || input.Button is not null || !input.Key.StartsWith(Prefix) || !uint.TryParse(input.Key[Prefix.Length..], out var id) || !_shown.ContainsKey(id)) return;
        try
        {
            UserNotificationListener.Current.RemoveNotification(id);
        }
        catch (COMException)
        {
            // It is gone already.
        }
    }

    private async Task LookAsync()
    {
        if (_busy) return;
        if (!IsOn)
        {
            Forget([.. _shown.Keys]);
            _started = false;
            return;
        }
        if (!App.Hub.Devices.Any(d => d.IsConnected)) return;
        _busy = true;
        try
        {
            var all = await UserNotificationListener.Current.GetNotificationsAsync(NotificationKinds.Toast);
            Forget(_shown.Keys.Except(all.Select(n => n.Id)).ToList());
            foreach (var notification in all.Where(n => !_shown.ContainsKey(n.Id)))
            {
                if (await ReadAsync(notification) is not { } info) continue;
                _shown[notification.Id] = info;
                foreach (var device in App.Hub.Devices.Where(d => d.IsConnected)) App.Hub.Send(device, new FeatureMessage.NotificationPosted(info));
            }
            _started = true;
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException)
        {
            // The user took the permission away in the Windows settings, or the service restarts.
        }
        finally
        {
            _busy = false;
        }
    }

    private void Forget(List<uint> ids)
    {
        foreach (var id in ids)
        {
            _shown.Remove(id);
            foreach (var device in App.Hub.Devices.Where(d => d.IsConnected)) App.Hub.Send(device, new FeatureMessage.NotificationRemoved(Prefix + id));
        }
    }

    /// <summary>Null for those that came from a device: they would go round in circles.</summary>
    private async Task<NotificationInfo?> ReadAsync(UserNotification notification)
    {
        try
        {
            var (app, name) = (notification.AppInfo.AppUserModelId, notification.AppInfo.DisplayInfo.DisplayName);
            if (name == "EcoLink" || app.Contains("YourPhone", StringComparison.OrdinalIgnoreCase)) return null;
            var texts = notification.Notification.Visual.GetBinding(KnownNotificationBindings.ToastGeneric)?.GetTextElements().Select(t => t.Text).Where(t => t.Length > 0).ToList() ?? [];
            if (texts.Count == 0) return null;
            var text = string.Join('\n', texts.Skip(1));
            return new NotificationInfo($"{Prefix}{notification.Id}", app, name, texts[0], text.Length > MaxText ? text[..MaxText] : text,
                notification.CreationTime.ToUnixTimeMilliseconds(), await IconAsync(app, notification.AppInfo.DisplayInfo), [], Alerting: _started);
        }
        catch (Exception e) when (e is COMException or FileNotFoundException or ArgumentException)
        {
            // Of a program that was removed.
            return null;
        }
    }

    private async Task<byte[]> IconAsync(string app, Windows.ApplicationModel.AppDisplayInfo display)
    {
        if (_icons.TryGetValue(app, out var known)) return known;
        try
        {
            using var stream = await display.GetLogo(new Windows.Foundation.Size(48, 48)).OpenReadAsync();
            var icon = new byte[stream.Size];
            await stream.AsStreamForRead().ReadExactlyAsync(icon);
            return _icons[app] = icon.Length < 100_000 ? icon : [];
        }
        catch (Exception e) when (e is COMException or IOException or ArgumentException)
        {
            return _icons[app] = [];
        }
    }
}
