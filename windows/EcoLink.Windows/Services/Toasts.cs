using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using EcoLink.Core;
using Microsoft.UI.Dispatching;
using Microsoft.Windows.AppNotifications;
using Microsoft.Windows.AppNotifications.Builder;

namespace EcoLink.App.Services;

/// <summary>Windows notifications for phone notifications, calls and received files.</summary>
public sealed class Toasts : IDisposable
{
    private const string Reply = "reply";
    private const int MaxButtons = 5;
    private const int MaxText = 1000;

    private readonly DeviceHub _hub;
    private readonly DispatcherQueue _dispatcher;
    private readonly bool _supported;
    private readonly HashSet<string> _ringing = [];
    private readonly Dictionary<string, (int Count, DateTime Last)> _received = [];

    public Toasts(DeviceHub hub, DispatcherQueue dispatcher)
    {
        _hub = hub;
        _dispatcher = dispatcher;
        _supported = AppNotificationManager.IsSupported();
        if (!_supported) return;
        var manager = AppNotificationManager.Default;
        manager.NotificationInvoked += (_, e) => _dispatcher.TryEnqueue(() => OnInvoked(e));
        // A package brings its name and icon with it.
        if (WindowsSettings.IsPackaged) manager.Register();
        else manager.Register("EcoLink", new Uri(Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.png")));
        hub.Notifications.Alerted += Show;
        hub.Notifications.Dismissed += item => Remove(item.Device.Id, item.Info.Key);
        hub.Transfers.Received += OnFileReceived;
        hub.CallsChanged += OnCallsChanged;
        hub.CallMissed += OnCallMissed;
        hub.CallBook.Due += OnCallDue;
        hub.Pinged += OnPinged;
        hub.BatteryLow += OnBatteryLow;
        hub.PermissionWanted += OnPermissionWanted;
    }

    public void Dispose()
    {
        if (_supported) AppNotificationManager.Default.Unregister();
    }

    private void Show(NotificationItem item)
    {
        var info = item.Info;
        var toast = new AppNotificationBuilder()
            .AddArgument("open", "notification")
            .AddArgument("device", item.Device.Id)
            .AddArgument("key", info.Key)
            .AddText(info.Title.Length > 0 ? info.Title : info.AppName)
            .AddText(info.Text.Length > MaxText ? info.Text[..MaxText] : info.Text)
            .SetAttributionText(item.Source)
            .SetTimeStamp(DateTimeOffset.FromUnixTimeMilliseconds(info.PostedAtMs).LocalDateTime);
        if (IconFile(info) is { } icon) toast.SetAppLogoOverride(new Uri(icon));
        var hasReply = false;
        foreach (var (index, button) in info.Buttons.Take(MaxButtons).Index())
        {
            var action = new AppNotificationButton(button.Title)
                .AddArgument("device", item.Device.Id)
                .AddArgument("key", info.Key)
                .AddArgument("button", index.ToString());
            if (button.AcceptsText)
            {
                if (hasReply) continue;
                hasReply = true;
                toast.AddTextBox(Reply, button.Title, "");
                action.SetInputId(Reply).AddArgument("text", "1");
            }
            toast.AddButton(action);
        }
        Show(toast, item.Device.Id, info.Key);
    }

    private void OnFileReceived(TransferItem item)
    {
        var (count, last) = _received.GetValueOrDefault(item.DeviceId);
        count = DateTime.UtcNow - last < TimeSpan.FromSeconds(30) ? count + 1 : 1;
        _received[item.DeviceId] = (count, DateTime.UtcNow);
        var toast = new AppNotificationBuilder()
            .AddArgument("open", "transfers")
            .AddText(count == 1 ? item.Name : $"{count} files received")
            .AddText($"From {item.DeviceName}");
        if (count == 1) toast.AddButton(new AppNotificationButton("Open").AddArgument("file", item.Path!));
        else toast.MuteAudio();
        toast.AddButton(new AppNotificationButton("Show in folder").AddArgument("folder", item.Path!));
        // The same tag: many files update one notification instead of showing many.
        Show(toast, item.DeviceId, "received");
    }

    private void OnCallsChanged(Device phone)
    {
        var ringing = phone.Calls?.Calls.Where(c => c.State == "ringing").ToDictionary(c => $"{phone.Id} {c.Id}") ?? [];
        foreach (var gone in _ringing.Where(id => id.StartsWith(phone.Id) && !ringing.ContainsKey(id)).ToList())
        {
            _ringing.Remove(gone);
            Remove(phone.Id, "call " + gone);
        }
        foreach (var (id, call) in ringing)
        {
            if (!_ringing.Add(id)) continue;
            AppNotificationButton Button(string title, string action, AppNotificationButtonStyle style) =>
                new AppNotificationButton(title).AddArgument("device", phone.Id).AddArgument("call", call.Id)
                    .AddArgument("action", action).SetButtonStyle(style);
            var toast = new AppNotificationBuilder()
                .SetScenario(AppNotificationScenario.IncomingCall)
                .AddArgument("open", "calls")
                .AddText(call.Name.Length > 0 ? call.Name : call.Number.Length > 0 ? call.Number : "Unknown number")
                .AddText(call.Name.Length > 0 ? call.Number : "Incoming call")
                .SetAttributionText($"Call on {phone.Name}")
                .AddButton(Button("Answer", "answer", AppNotificationButtonStyle.Success))
                .AddButton(Button("Decline", "reject", AppNotificationButtonStyle.Critical));
            Show(toast, phone.Id, "call " + id);
        }
    }

    private static AppNotificationButton PersonButton(string title, string action, string deviceId, string number, string name) =>
        new AppNotificationButton(title).AddArgument("person", action).AddArgument("device", deviceId)
            .AddArgument("number", number).AddArgument("name", name);

    private void OnCallMissed(Device phone, RecentCallInfo call)
    {
        // Then the phone's own notification is shown here.
        if (phone.Features.Contains("notifications")) return;
        var toast = new AppNotificationBuilder()
            .AddArgument("open", "calls")
            .AddText($"Missed call from {(call.Name.Length > 0 ? call.Name : call.Number.Length > 0 ? call.Number : "a hidden number")}")
            .SetAttributionText($"On {phone.Name}")
            .SetTimeStamp(DateTimeOffset.FromUnixTimeMilliseconds(call.AtMs).LocalDateTime);
        if (call.Number.Length > 0)
        {
            toast.AddButton(PersonButton("Call back", "call", phone.Id, call.Number, call.Name));
            if (phone.CanText) toast.AddButton(PersonButton("Message", "write", phone.Id, call.Number, call.Name));
            toast.AddButton(PersonButton("Remind me in 1 hour", "later", phone.Id, call.Number, call.Name));
        }
        Show(toast, phone.Id, "missed " + call.Number);
    }

    private void OnCallDue(CallReminder reminder)
    {
        var toast = new AppNotificationBuilder()
            .SetScenario(AppNotificationScenario.Reminder)
            .AddArgument("open", "calls")
            .AddText($"Call {(reminder.Name.Length > 0 ? reminder.Name : reminder.Number)}")
            .AddText("You wanted to be reminded.")
            .AddButton(PersonButton("Call", "call", reminder.DeviceId, reminder.Number, reminder.Name))
            .AddButton(PersonButton("In 1 hour", "later", reminder.DeviceId, reminder.Number, reminder.Name));
        Show(toast, reminder.DeviceId, "due " + reminder.Number);
    }

    public void ShowProblem(string title, string text) => Show(new AppNotificationBuilder().AddText(title).AddText(text), "problem", title);

    private void OnPinged(Device device, string text) =>
        Show(new AppNotificationBuilder().AddText(text.Length > 0 ? text : "Ping!").AddText($"From {device.Name}"), device.Id, "ping");

    /// <summary>Like the warnings of the device itself, but where the user is looking.</summary>
    private void OnBatteryLow(Device device, uint percent)
    {
        if (!WindowsSettings.WarnsOfLowBattery) return;
        Show(new AppNotificationBuilder().AddArgument("open", "devices").AddText($"{device.Name}: {percent}% battery").AddText("Charge it soon."), device.Id, "battery");
    }

    /// <summary>Only the user of this PC can decide it, so the question appears here.</summary>
    private void OnPermissionWanted(Device device, DevicePermission permission)
    {
        AppNotificationButton Button(string title, string allow) => new AppNotificationButton(title)
            .AddArgument("device", device.Id).AddArgument("permission", permission.ToString()).AddArgument("allow", allow);
        var toast = new AppNotificationBuilder()
            .SetScenario(AppNotificationScenario.Reminder)
            .AddArgument("open", "devices")
            .AddText(permission == DevicePermission.Control ? $"Let {device.Name} control mouse and keyboard?" : $"Let {device.Name} run commands on this PC?")
            .AddText(permission == DevicePermission.Control ? "Then it can do everything you can do here." : "Only those listed in the settings of EcoLink.")
            .AddButton(Button("Allow", "yes"))
            .AddButton(Button("Do not allow", "no"));
        Show(toast, device.Id, permission.ToString());
    }

    private void OnPerson(string action, Device? phone, string deviceId, PhoneNumber number)
    {
        if (action == "later")
        {
            _hub.CallBook.Remind(deviceId, number.Number, number.Name, DateTimeOffset.Now.AddHours(1));
        }
        else if (action == "write" && phone is { CanText: true })
        {
            App.Window.WriteTo(phone, number);
        }
        else if (phone is { CanCallPeople: true })
        {
            Views.CallsPage.Dial(phone, number.Number);
        }
        else
        {
            // The page says what is missing.
            App.Window.Open("calls");
        }
    }

    private void OnInvoked(AppNotificationActivatedEventArgs e)
    {
        var arguments = e.Arguments;
        string? Value(string name) => arguments.TryGetValue(name, out var value) ? value : null;
        var device = Value("device") is { } id ? _hub.Devices.FirstOrDefault(d => d.Id == id) : null;
        if (Value("button") is { } button && Value("key") is { } key)
        {
            if (device is null || _hub.Notifications.Find(device.Id, key) is not { } item) return;
            var text = Value("text") is not null && e.UserInput.TryGetValue(Reply, out var typed) ? typed : "";
            if (Value("text") is null || text.Length > 0) _hub.Notifications.Press(item, uint.Parse(button), text);
        }
        else if (Value("permission") is { } name)
        {
            if (device is not null && Enum.TryParse<DevicePermission>(name, out var permission)) _hub.SetAllowed(device, permission, Value("allow") == "yes");
        }
        else if (Value("person") is { } wanted)
        {
            OnPerson(wanted, device, Value("device") ?? "", new PhoneNumber(Value("name") ?? "", Value("number") ?? ""));
        }
        else if (Value("action") is { } action)
        {
            if (device is not null) _hub.Call(device, action, Value("call") ?? "");
        }
        else if (Value("file") is { } file)
        {
            FileActions.Open(file);
        }
        else if (Value("folder") is { } folder)
        {
            FileActions.ShowInFolder(folder);
        }
        else if (Value("open") is { } page)
        {
            App.Window.Open(page switch { "transfers" => "transfers", "calls" => "calls", "devices" => "devices", _ => "notifications" });
        }
    }

    private void Show(AppNotificationBuilder toast, string group, string tag)
    {
        try
        {
            AppNotificationManager.Default.Show(toast.SetGroup(Short(group)).SetTag(Short(tag)).BuildNotification());
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or ArgumentException)
        {
            // Too long, or notifications are blocked; the Notifications page still shows it.
            Debug.WriteLine(e);
        }
    }

    private async void Remove(string group, string tag)
    {
        try
        {
            await AppNotificationManager.Default.RemoveByTagAndGroupAsync(Short(tag), Short(group));
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // It was not shown any more.
        }
    }

    /// <summary>Windows allows only short tags.</summary>
    private static string Short(string text) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text)))[..32];

    /// <summary>Notifications can only show pictures from files.</summary>
    private static string? IconFile(NotificationInfo info)
    {
        if (info.IconPng.Length == 0) return null;
        try
        {
            var folder = Directory.CreateDirectory(Path.Combine(App.DataDirectory, "icons")).FullName;
            var file = Path.Combine(folder, Convert.ToHexString(SHA256.HashData(info.IconPng))[..32] + ".png");
            if (!File.Exists(file)) File.WriteAllBytes(file, info.IconPng);
            return file;
        }
        catch (IOException)
        {
            return null;
        }
    }
}
