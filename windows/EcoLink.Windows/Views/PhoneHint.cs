using EcoLink.Core;

namespace EcoLink.App.Views;

/// <summary>Explains why calls or text messages are not available.</summary>
internal static class PhoneHint
{
    public static (string Title, string Text) For(string what)
    {
        var devices = App.Hub.Devices;
        if (devices.FirstOrDefault(d => d is { IsConnected: true, Kind: DeviceKind.Phone }) is { } phone)
        {
            return ($"{phone.Name} does not allow {what} yet", $"Open the settings of EcoLink on {phone.Name} and allow {what}."
                + (what == "text messages" ? " If they are missing there, it is the edition from the Play Store, which may not read them." : ""));
        }
        if (devices.FirstOrDefault(d => d.Kind == DeviceKind.Phone) is { } offline)
        {
            return ($"{offline.Name} is not connected", "Open EcoLink on the phone. Both devices must be on the same network or hotspot and have EcoLink 0.2 or newer.");
        }
        return devices.Count > 0
            ? ("This needs a phone", $"{devices[0].Name} cannot do this. Pair your phone on the Devices page.")
            : ("No phone paired yet", "Pair your phone on the Devices page.");
    }
}
