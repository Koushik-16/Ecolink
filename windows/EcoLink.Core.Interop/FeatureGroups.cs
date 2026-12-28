namespace EcoLink.Core;

/// <summary>Something the user can turn on or off for the whole device.</summary>
/// <param name="Id">The same on Android.</param>
/// <param name="Features">What it stands for in the list that every device gives to the others.</param>
public sealed record FeatureGroup(string Id, string Title, string Detail, string[] Features);

/// <summary>
/// What this device uses. A feature that is off works in neither direction: other devices do not see it here, and
/// what they offer of it is not shown here.
/// </summary>
public static class FeatureGroups
{
    public static readonly FeatureGroup[] All =
    [
        new("files", "Send and receive files", "Also needed for synced folders.", ["files"]),
        new("browse", "Look through folders", "Only what each device shares.", ["browse"]),
        new("clipboard", "Shared clipboard", "Copy on one device, paste on another.", ["clipboard"]),
        new("notifications", "Notifications", "Read, answer and dismiss them on other devices.", ["notifications"]),
        new("calls", "Calls", "Phone calls, contacts and call history.", ["calls", "dialer", "calls_off", "call_audio"]),
        new("sms", "Text messages", "SMS and MMS of your phones.", ["sms"]),
        new("screen", "Screen mirroring", "See and control the screen of a device.", ["screen", "input", "live_touch"]),
        new("apps", "Apps and links", "Open apps and web pages on another device.", ["apps", "links"]),
        new("camera", "Camera", "Live picture, photos and videos.", ["camera", "capture", "camera_control"]),
        new("sound", "Sound", "Hear one device on another.", ["system_audio"]),
        new("microphone", "Microphone", "Hear the microphone of another device.", ["microphone"]),
        new("player", "Music control", "See what plays, and control it.", ["player"]),
        new("sound_settings", "Volume and headphones", "Volume, ringer, do not disturb, and moving headphones between devices.", ["sound_settings", "do_not_disturb", "headset_switch"]),
        new("control", "Touchpad and commands", "Use a phone as a touchpad and keyboard, and run commands.", ["touchpad", "commands"]),
    ];

    private static readonly Dictionary<string, string> GroupOf = All.SelectMany(g => g.Features.Select(f => (f, g.Id))).ToDictionary();

    /// <summary>What is left with these groups turned off. "ping" always stays, so that a lost device can be found.</summary>
    public static IEnumerable<string> Filter(IEnumerable<string> features, IReadOnlySet<string> off) => features.Where(feature => feature switch
    {
        "viewer" => !off.Contains("screen") || !off.Contains("camera"),
        "speaker" => !off.Contains("sound") || !off.Contains("microphone"),
        // Files are opened by copying them.
        "browse" => !off.Contains("browse") && !off.Contains("files"),
        _ => !GroupOf.TryGetValue(feature, out var group) || !off.Contains(group),
    });

    /// <summary>The group a message belongs to, or null if it is always allowed.</summary>
    internal static string? Of(FeatureMessage message) => message switch
    {
        FeatureMessage.Clipboard => "clipboard",
        FeatureMessage.NotificationPosted or FeatureMessage.NotificationRemoved or FeatureMessage.NotificationInput => "notifications",
        FeatureMessage.NowPlaying or FeatureMessage.PlayerCommand => "player",
        FeatureMessage.Calls or FeatureMessage.CallInput or FeatureMessage.PhoneBook => "calls",
        FeatureMessage.SmsThreads or FeatureMessage.SmsRequest or FeatureMessage.SmsPage or FeatureMessage.SmsSend or FeatureMessage.SmsResult => "sms",
        FeatureMessage.AppsRequest or FeatureMessage.AppList or FeatureMessage.OpenApp or FeatureMessage.OpenLink => "apps",
        FeatureMessage.SettingInput => "sound_settings",
        FeatureMessage.CommandList or FeatureMessage.RunCommand => "control",
        FeatureMessage.Capture => "camera",
        // A phone gets it for its screen, a PC as a touchpad.
        FeatureMessage.PointerInput => null,
        _ => null,
    };

    internal static string Of(StreamKind kind) => kind switch
    {
        StreamKind.Screen => "screen",
        StreamKind.Camera => "camera",
        StreamKind.SystemAudio => "sound",
        _ => "microphone",
    };
}
