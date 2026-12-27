using EcoLink.Core;
using Tmds.DBus;

namespace EcoLink.Linux.Services;

[DBusInterface("org.freedesktop.portal.RemoteDesktop")]
public interface IRemoteDesktop : IDBusObject
{
    Task<ObjectPath> CreateSessionAsync(IDictionary<string, object> options);
    Task<ObjectPath> SelectDevicesAsync(ObjectPath session, IDictionary<string, object> options);
    Task<ObjectPath> StartAsync(ObjectPath session, string parentWindow, IDictionary<string, object> options);
    Task NotifyPointerMotionAsync(ObjectPath session, IDictionary<string, object> options, double x, double y);
    Task NotifyPointerButtonAsync(ObjectPath session, IDictionary<string, object> options, int button, uint state);
    Task NotifyPointerAxisAsync(ObjectPath session, IDictionary<string, object> options, double x, double y);
    Task NotifyKeyboardKeysymAsync(ObjectPath session, IDictionary<string, object> options, int key, uint state);
    Task<T> GetAsync<T>(string property);
}

[DBusInterface("org.freedesktop.portal.Request")]
public interface IPortalRequest : IDBusObject
{
    Task<IDisposable> WatchResponseAsync(Action<(uint Response, IDictionary<string, object> Results)> handler, Action<Exception>? onError = null);
}

[DBusInterface("org.freedesktop.portal.Session")]
public interface IPortalSession : IDBusObject
{
    Task CloseAsync();
    Task<IDisposable> WatchClosedAsync(Action handler, Action<Exception>? onError = null);
}

/// <summary>
/// Moves the mouse and types for a device that the user allowed to do so. It uses the way that GNOME and KDE offer on
/// Wayland and X11: the desktop asks the user once itself, and shows while it is used.
/// </summary>
internal sealed class PcInput(DeviceHub hub)
{
    private const string Portal = "org.freedesktop.portal.Desktop", TokenSetting = "input_token";
    /// <summary>The same as in the Windows app.</summary>
    private const float PointerSpeed = 1.6f, WheelSpeed = 0.4f;
    private const int MaxText = 4000, LeftButton = 0x110, RightButton = 0x111, MiddleButton = 0x112;
    private static readonly Dictionary<string, object> NoOptions = [];
    private readonly Connection _bus = Connection.Session;
    private readonly IRemoteDesktop _desktop = Connection.Session.CreateProxy<IRemoteDesktop>(Portal, "/org/freedesktop/portal/desktop");
    private Task<ObjectPath?>? _session;
    private Task _last = Task.CompletedTask;
    private int _requests;

    public static bool IsPossible { get; private set; }

    /// <summary>Not every desktop has it, for example Sway and Hyprland do not.</summary>
    public static async Task FindAsync()
    {
        try
        {
            // 1: keyboard, 2: pointer
            IsPossible = (await Connection.Session.CreateProxy<IRemoteDesktop>(Portal, "/org/freedesktop/portal/desktop").GetAsync<uint>("AvailableDeviceTypes") & 3) == 3;
        }
        catch (Exception e) when (PcPlayer.IsBusError(e))
        {
            IsPossible = false;
        }
    }

    /// <summary>One after the other, so that letters do not change places.</summary>
    public void Handle(PointerInput input) => _last = _last.ContinueWith(_ => RunAsync(input), TaskScheduler.FromCurrentSynchronizationContext()).Unwrap();

    private async Task RunAsync(PointerInput input)
    {
        try
        {
            if (await (_session ??= OpenAsync()) is not { } session)
            {
                // The user said no. The next touch must not ask again at once.
                _ = Task.Delay(TimeSpan.FromSeconds(30)).ContinueWith(_ => _session = null, TaskScheduler.FromCurrentSynchronizationContext());
                return;
            }
            Task Button(int button, bool down) => _desktop.NotifyPointerButtonAsync(session, NoOptions, button, down ? 1u : 0);
            async Task Click(int button)
            {
                await Button(button, true);
                await Button(button, false);
            }
            switch (input.Action)
            {
                case "move":
                    await _desktop.NotifyPointerMotionAsync(session, NoOptions, input.ToX * PointerSpeed, input.ToY * PointerSpeed);
                    break;
                case "wheel":
                    // The content follows the fingers, as on a touch screen.
                    await _desktop.NotifyPointerAxisAsync(session, NoOptions, -input.ToX * WheelSpeed, -input.ToY * WheelSpeed);
                    break;
                case "click":
                    await Click(LeftButton);
                    break;
                case "double_click":
                    await Click(LeftButton);
                    await Click(LeftButton);
                    break;
                case "right_click":
                    await Click(RightButton);
                    break;
                case "middle_click":
                    await Click(MiddleButton);
                    break;
                case "button_down" or "button_up":
                    await Button(LeftButton, input.Action == "button_down");
                    break;
                case "text":
                    foreach (var rune in (input.Text.Length > MaxText ? input.Text[..MaxText] : input.Text).ReplaceLineEndings("\n").EnumerateRunes()) await PressAsync(session, [KeyOf(rune)]);
                    break;
                case "key" when KeysOf(input.Text) is { } keys:
                    await PressAsync(session, keys);
                    break;
            }
        }
        catch (Exception e) when (PcPlayer.IsBusError(e))
        {
            // The desktop ended the session, for example when the screen was locked. It is opened again.
            _session = null;
        }
    }

    private async Task PressAsync(ObjectPath session, int[] keys)
    {
        foreach (var key in keys) await _desktop.NotifyKeyboardKeysymAsync(session, NoOptions, key, 1);
        foreach (var key in keys.Reverse()) await _desktop.NotifyKeyboardKeysymAsync(session, NoOptions, key, 0);
    }

    /// <summary>The number X11 and Wayland give a character.</summary>
    internal static int KeyOf(System.Text.Rune rune) => rune.Value switch
    {
        '\n' => 0xFF0D,
        '\t' => 0xFF09,
        '\b' => 0xFF08,
        >= 0x20 and <= 0x7E or >= 0xA0 and <= 0xFF => rune.Value,
        _ => 0x01000000 | rune.Value,
    };

    private static readonly Dictionary<string, int> Keys = new()
    {
        ["enter"] = 0xFF0D, ["escape"] = 0xFF1B, ["backspace"] = 0xFF08, ["tab"] = 0xFF09, ["space"] = 0x20, ["delete"] = 0xFFFF, ["insert"] = 0xFF63,
        ["left"] = 0xFF51, ["up"] = 0xFF52, ["right"] = 0xFF53, ["down"] = 0xFF54, ["home"] = 0xFF50, ["end"] = 0xFF57, ["page_up"] = 0xFF55, ["page_down"] = 0xFF56,
        ["ctrl"] = 0xFFE3, ["shift"] = 0xFFE1, ["alt"] = 0xFFE9, ["win"] = 0xFFEB, ["menu"] = 0xFF67, ["print_screen"] = 0xFF61,
        ["volume_mute"] = 0x1008FF12, ["volume_down"] = 0x1008FF11, ["volume_up"] = 0x1008FF13,
        ["plus"] = '+', ["minus"] = '-', ["comma"] = ',', ["period"] = '.',
    };

    /// <summary>For example "ctrl+shift+a" or "f5". Null if a part is unknown.</summary>
    internal static int[]? KeysOf(string text)
    {
        var keys = text.ToLowerInvariant().Split('+', StringSplitOptions.RemoveEmptyEntries).Select(name =>
            Keys.TryGetValue(name, out var key) ? key
            : name.Length == 1 ? KeyOf(name.EnumerateRunes().First())
            : name[0] == 'f' && int.TryParse(name[1..], out var number) && number is >= 1 and <= 24 ? 0xFFBD + number
            : 0).ToArray();
        return keys.Length == 0 || keys.Contains(0) ? null : keys;
    }

    // ---- Permission of the desktop -----------------------------------------

    private async Task<ObjectPath?> OpenAsync()
    {
        var created = await AskAsync(o => _desktop.CreateSessionAsync(o), new() { ["session_handle_token"] = $"ecolink{Environment.ProcessId}" });
        if (created is null || !created.TryGetValue("session_handle", out var handle)) return null;
        var session = handle as ObjectPath? ?? new ObjectPath((string)handle);
        var devices = new Dictionary<string, object> { ["types"] = 3u, ["persist_mode"] = 2u };
        // The user allowed it before.
        if (hub.GetSetting(TokenSetting) is { Length: > 0 } token) devices["restore_token"] = token;
        if (await AskAsync(o => _desktop.SelectDevicesAsync(session, o), devices) is null) return null;
        if (await AskAsync(o => _desktop.StartAsync(session, "", o), []) is not { } started) return null;
        hub.SetSetting(TokenSetting, started.TryGetValue("restore_token", out var next) ? (string)next : "");
        await _bus.CreateProxy<IPortalSession>(Portal, session).WatchClosedAsync(() => _session = null);
        return session;
    }

    /// <summary>The answer comes as a signal of an object whose name is known before. Null if the user said no.</summary>
    private async Task<IDictionary<string, object>?> AskAsync(Func<IDictionary<string, object>, Task<ObjectPath>> ask, Dictionary<string, object> options)
    {
        var token = $"ecolink{++_requests}";
        options["handle_token"] = token;
        var sender = (await _bus.ConnectAsync()).LocalName.TrimStart(':').Replace('.', '_');
        var answer = new TaskCompletionSource<IDictionary<string, object>?>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var watch = await _bus.CreateProxy<IPortalRequest>(Portal, $"/org/freedesktop/portal/desktop/request/{sender}/{token}")
            .WatchResponseAsync(e => answer.TrySetResult(e.Response == 0 ? e.Results : null));
        await ask(options);
        return await answer.Task;
    }

    public async Task CloseAsync()
    {
        if (_session is not { IsCompletedSuccessfully: true, Result: { } session }) return;
        try
        {
            await _bus.CreateProxy<IPortalSession>(Portal, session).CloseAsync();
        }
        catch (Exception e) when (PcPlayer.IsBusError(e))
        {
            // It is gone already.
        }
    }
}
