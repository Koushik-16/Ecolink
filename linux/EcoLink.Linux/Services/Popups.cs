using System.Net;
using System.Security.Cryptography;
using Avalonia.Threading;
using EcoLink.Core;
using Tmds.DBus;

namespace EcoLink.Linux.Services;

[DBusInterface("org.freedesktop.Notifications")]
public interface INotifications : IDBusObject
{
    Task<uint> NotifyAsync(string app, uint replaces, string icon, string title, string text, string[] actions, IDictionary<string, object> hints, int timeout);
    Task CloseNotificationAsync(uint id);
    Task<string[]> GetCapabilitiesAsync();
    Task<IDisposable> WatchActionInvokedAsync(Action<(uint Id, string Action)> handler, Action<Exception>? onError = null);
    Task<IDisposable> WatchNotificationClosedAsync(Action<(uint Id, uint Reason)> handler, Action<Exception>? onError = null);
    /// <summary>Only on desktops with answers inside the notification, such as KDE Plasma.</summary>
    Task<IDisposable> WatchNotificationRepliedAsync(Action<(uint Id, string Text)> handler, Action<Exception>? onError = null);
}

/// <summary>Notifications of the desktop for phone notifications, calls and received files.</summary>
internal sealed class Popups
{
    private const int MaxText = 1000, MaxButtons = 5;
    private const string InlineReply = "inline-reply";
    private readonly DeviceHub _hub;
    private readonly INotifications _desktop = Connection.Session.CreateProxy<INotifications>("org.freedesktop.Notifications", "/org/freedesktop/Notifications");
    /// <summary>What is shown now, by the device and its own name for it.</summary>
    private readonly Dictionary<string, uint> _shown = [];
    private readonly Dictionary<uint, Dictionary<string, Action<string>>> _actions = [];
    /// <summary>The shown text of each ringing call.</summary>
    private readonly Dictionary<string, string> _ringing = [];
    private readonly Dictionary<string, (int Count, DateTime Last)> _received = [];
    private HashSet<string> _can = [];

    public Popups(DeviceHub hub)
    {
        _hub = hub;
        hub.Notifications.Alerted += OnAlerted;
        hub.Notifications.Dismissed += item => Remove($"{item.Device.Id} {item.Info.Key}");
        hub.Transfers.Received += OnFileReceived;
        hub.CallsChanged += OnCallsChanged;
        hub.CallMissed += OnCallMissed;
        hub.CallBook.Due += OnCallDue;
        hub.Pinged += (device, text) => Show($"{device.Id} ping", text.Length > 0 ? text : "Ping!", $"From {device.Name}");
        hub.BatteryLow += (device, percent) => Show($"{device.Id} battery", $"{device.Name}: {percent}% battery", "Charge it soon.", [("", () => App.Window.Open("devices"))]);
        hub.PermissionWanted += OnPermissionWanted;
        hub.PermissionAnswered += (device, permission) => Remove($"{device.Id} {permission}");
        hub.Called += device => Show($"{device.Id} ring", $"{device.Name} is calling this PC", "Somebody is looking for it.", urgent: true, sound: "phone-incoming-call");
        Connect();
    }

    private async void Connect()
    {
        try
        {
            _can = [.. await _desktop.GetCapabilitiesAsync()];
            await _desktop.WatchActionInvokedAsync(e => Dispatcher.UIThread.Post(() => Run(e.Id, e.Action, "")));
            await _desktop.WatchNotificationRepliedAsync(e => Dispatcher.UIThread.Post(() => Run(e.Id, InlineReply, e.Text)));
            await _desktop.WatchNotificationClosedAsync(e => Dispatcher.UIThread.Post(() => Forget(e.Id)));
        }
        catch (Exception e) when (e is DBusException or ConnectException or DisconnectedException)
        {
            // Without a notification service, the Notifications page still shows everything.
        }
    }

    private void Run(uint id, string action, string text)
    {
        if (_actions.TryGetValue(id, out var actions) && actions.TryGetValue(action, out var run)) run(text);
    }

    private void Forget(uint id)
    {
        _actions.Remove(id);
        foreach (var key in _shown.Where(s => s.Value == id).Select(s => s.Key).ToList()) _shown.Remove(key);
    }

    private void OnAlerted(NotificationItem item)
    {
        var info = item.Info;
        var actions = new List<(string, Action<string>)> { ("", _ => App.Window.Open("notifications")) };
        var hints = new Dictionary<string, object>();
        foreach (var (index, button) in info.Buttons.Take(MaxButtons).Index())
        {
            if (!button.AcceptsText) actions.Add((button.Title, _ => _hub.Notifications.Press(item, (uint)index)));
            // Otherwise it can be answered on the Notifications page.
            else if (!_can.Contains(InlineReply)) actions.Add((button.Title, _ => App.Window.Open("notifications")));
            else if (hints.TryAdd("x-kde-reply-placeholder-text", button.Title)) actions.Add((InlineReply, text => { if (text.Length > 0) _hub.Notifications.Press(item, (uint)index, text); }));
        }
        Show($"{item.Device.Id} {info.Key}", info.Title.Length > 0 ? info.Title : info.AppName,
            $"{(info.Text.Length > MaxText ? info.Text[..MaxText] : info.Text)}\n{item.Source}", actions, DataFiles.Icon(App.DataDirectory, info.IconPng) ?? "", hints);
    }

    private void OnFileReceived(TransferItem item)
    {
        var (count, last) = _received.GetValueOrDefault(item.DeviceId);
        count = DateTime.UtcNow - last < TimeSpan.FromSeconds(30) ? count + 1 : 1;
        _received[item.DeviceId] = (count, DateTime.UtcNow);
        List<(string, Action)> actions = [("", () => App.Window.Open("transfers"))];
        if (count == 1) actions.Add(("Open", () => Desktop.OpenFile(item.Path!)));
        actions.Add(("Show in folder", () => Desktop.ShowInFolder(item.Path!)));
        // Many files update one notification instead of showing many.
        Show($"{item.DeviceId} received", count == 1 ? item.Name : $"{count} files received", $"From {item.DeviceName}", actions);
    }

    private void OnCallsChanged(Device phone)
    {
        var ringing = phone.Calls?.Calls.Where(c => c.State == "ringing").DistinctBy(c => c.Id).ToDictionary(c => $"{phone.Id} call {c.Id}") ?? [];
        foreach (var gone in _ringing.Keys.Where(id => id.StartsWith(phone.Id) && !ringing.ContainsKey(id)).ToList())
        {
            _ringing.Remove(gone);
            Remove(gone);
        }
        foreach (var (id, call) in ringing)
        {
            // The number or the name often arrives a moment after the ringing.
            var title = call.Name.Length > 0 ? call.Name : call.Number.Length > 0 ? call.Number : "Unknown number";
            var isNew = !_ringing.TryGetValue(id, out var shown);
            if (shown == title) continue;
            _ringing[id] = title;
            Show(id, title,
                $"{(call.Name.Length > 0 ? call.Number : "Incoming call")}\nCall on {phone.Name}",
                [("", () => App.Window.Open("calls")), ("Answer", () => _hub.Call(phone, "answer", call.Id)), ("Decline", () => _hub.Call(phone, "reject", call.Id))],
                urgent: true, sound: isNew ? "phone-incoming-call" : "");
        }
    }

    private void OnCallMissed(Device phone, RecentCallInfo call)
    {
        // Then the phone's own notification is shown here.
        if (phone.Features.Contains("notifications")) return;
        List<(string, Action)> actions = [("", () => App.Window.Open("calls"))];
        if (call.Number.Length > 0)
        {
            actions.Add(("Call back", () => CallPerson(phone.Id, call.Number)));
            actions.Add(("Remind me in 1 hour", () => _hub.CallBook.Remind(phone.Id, call.Number, call.Name, DateTimeOffset.Now.AddHours(1))));
        }
        Show($"{phone.Id} missed {call.Number}", $"Missed call from {(call.Name.Length > 0 ? call.Name : call.Number.Length > 0 ? call.Number : "a hidden number")}", $"On {phone.Name}", actions);
    }

    private void OnCallDue(CallReminder reminder) => Show($"{reminder.DeviceId} due {reminder.Number}",
        $"Call {(reminder.Name.Length > 0 ? reminder.Name : reminder.Number)}", "You wanted to be reminded.",
        [
            ("", () => App.Window.Open("calls")), ("Call", () => CallPerson(reminder.DeviceId, reminder.Number)),
            ("In 1 hour", () => _hub.CallBook.Remind(reminder.DeviceId, reminder.Number, reminder.Name, DateTimeOffset.Now.AddHours(1))),
        ], urgent: true);

    private void CallPerson(string deviceId, string number)
    {
        if (_hub.Devices.FirstOrDefault(d => d.Id == deviceId) is { CanCallPeople: true } phone) Views.CallsPage.Dial(phone, number);
        // The page says what is missing.
        else App.Window.Open("calls");
    }

    /// <summary>Only the user of this PC can decide it, so the question appears here.</summary>
    private void OnPermissionWanted(Device device, DevicePermission permission)
    {
        var (title, text) = DeviceHub.QuestionOf(device, permission);
        List<(string, Action)> answers = [("", () => App.Window.OpenDevice(device))];
        if (permission is DevicePermission.Camera or DevicePermission.Microphone) answers.Add(("Allow once", () => _hub.Answer(device, permission, PermissionAnswer.Once)));
        answers.Add(("Always allow", () => _hub.Answer(device, permission, PermissionAnswer.Always)));
        answers.Add(("Do not allow", () => _hub.Answer(device, permission, PermissionAnswer.No)));
        Show($"{device.Id} {permission}", title, text, answers, urgent: true);
    }

    public void ShowProblem(string title, string text) => Show($"problem {title}", title, text);

    private void Show(string key, string title, string text, List<(string Title, Action Run)>? actions = null, bool urgent = false, string sound = "") =>
        Show(key, title, text, (actions ?? []).Select(a => (a.Title, (Action<string>)(_ => a.Run()))).ToList(), "", [], urgent, sound);

    /// <param name="actions">The one without a title belongs to a click on the notification itself.</param>
    private async void Show(string key, string title, string text, List<(string Title, Action<string> Run)> actions, string icon, Dictionary<string, object> hints, bool urgent = false, string sound = "")
    {
        try
        {
            hints["desktop-entry"] = "ecolink";
            if (urgent) hints["urgency"] = (byte)2;
            if (sound.Length > 0) hints["sound-name"] = sound;
            var named = actions.Select((a, i) => (Id: a.Title.Length == 0 ? "default" : a.Title == InlineReply ? InlineReply : $"action{i}", a.Title, a.Run)).ToList();
            var body = _can.Contains("body-markup") ? WebUtility.HtmlEncode(text) : text;
            var id = await _desktop.NotifyAsync("EcoLink", _shown.GetValueOrDefault(key), icon.Length > 0 ? icon : "ecolink", title, body,
                [.. named.SelectMany(a => new[] { a.Id, a.Title.Length == 0 ? "Open" : a.Title == InlineReply ? "Reply" : a.Title })], hints, -1);
            _shown[key] = id;
            _actions[id] = named.ToDictionary(a => a.Id, a => a.Run);
        }
        catch (Exception e) when (e is DBusException or ConnectException or DisconnectedException)
        {
            // Notifications are turned off or the service restarts.
        }
    }

    private async void Remove(string key)
    {
        if (!_shown.Remove(key, out var id)) return;
        _actions.Remove(id);
        try
        {
            await _desktop.CloseNotificationAsync(id);
        }
        catch (Exception e) when (e is DBusException or ConnectException or DisconnectedException)
        {
            // It was not shown any more.
        }
    }
}
