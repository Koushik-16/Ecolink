using EcoLink.Core;
using NAudio.CoreAudioApi;

namespace EcoLink.App.Services;

/// <summary>Chooses speakers so that no sound is heard twice or gets back into a microphone.</summary>
internal static class EchoGuard
{
    private const string MuteSetting = "mute_while_playing_elsewhere";
    /// <summary>The speakers that EcoLink muted, so that they are not left silent after a crash.</summary>
    private const string MutedSetting = "muted_speaker";
    /// <summary>A microphone on a loudspeaker in the same room starts to howl when it is loud.</summary>
    private const float LoudspeakerLimit = 0.35f;
    private static readonly Lock Gate = new();
    private static List<string>? _muted;

    private static List<string> Muted => _muted ??= [.. (App.Hub.GetSetting(MutedSetting) ?? "").Split('|', StringSplitOptions.RemoveEmptyEntries)];

    /// <summary>Whether this PC is silent while a device plays its sound.</summary>
    public static bool MutesThisPc
    {
        get => App.Hub.GetSetting(MuteSetting) != "off";
        set => App.Hub.SetSetting(MuteSetting, value ? "on" : "off");
    }

    public sealed record Output(string Id, string Name, bool IsHeadphones);

    /// <summary>
    /// The sound of a device plays where all other sound of this PC does. Its microphone prefers headphones, if any
    /// are connected. Null without any output.
    /// </summary>
    public static Output? Choose(StreamKind kind)
    {
        using var devices = new MMDeviceEnumerator();
        if (!devices.HasDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia)) return null;
        using var usual = devices.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
        var output = Describe(usual);
        if (kind != StreamKind.Microphone || output.IsHeadphones) return output;
        foreach (var device in devices.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active))
        {
            using (device)
            {
                if (Describe(device) is { IsHeadphones: true } headphones) return headphones;
            }
        }
        return output;
    }

    private static Output Describe(MMDevice device)
    {
        // EndpointFormFactor: 3 headphones, 5 headset
        var form = device.Properties.Contains(PropertyKeys.PKEY_AudioEndpoint_FormFactor)
            ? Convert.ToInt32(device.Properties[PropertyKeys.PKEY_AudioEndpoint_FormFactor].Value)
            : 0;
        return new Output(device.ID, device.FriendlyName, form is 3 or 5);
    }

    public static float Limit(StreamKind kind, Output output, float volume) =>
        kind == StreamKind.Microphone && !output.IsHeadphones ? volume * LoudspeakerLimit : volume;

    private static readonly Lock Order = new();
    private static (bool Elsewhere, bool Here) _wanted;
    private static Task _last = Task.CompletedTask;

    /// <summary>Like <see cref="Update"/>, but does not wait: Windows can need seconds while headphones connect.</summary>
    public static void UpdateSoon(bool playsElsewhere, bool playsHere)
    {
        lock (Order)
        {
            _wanted = (playsElsewhere, playsHere);
            _last = _last.ContinueWith(_ => Apply(), TaskScheduler.Default);
        }
    }

    /// <param name="playsElsewhere">Whether a device plays the sound of this PC now.</param>
    /// <param name="playsHere">Whether EcoLink plays the sound of a device on this PC, which must stay audible.</param>
    public static void Update(bool playsElsewhere, bool playsHere)
    {
        lock (Order) _wanted = (playsElsewhere, playsHere);
        Apply();
    }

    private static void Apply()
    {
        lock (Gate)
        {
            // Always the newest wish, so that nothing older mutes the speaker again when EcoLink ends.
            var (playsElsewhere, playsHere) = _wanted;
            try
            {
                if (playsElsewhere && !playsHere && MutesThisPc) Mute();
                else Unmute();
            }
            catch (System.Runtime.InteropServices.COMException)
            {
                // The speaker was removed.
            }
        }
    }

    private static void Save() => App.Hub.SetSetting(MutedSetting, string.Join('|', Muted));

    /// <summary>Also when another speaker was chosen in the meantime.</summary>
    private static void Mute()
    {
        using var devices = new MMDeviceEnumerator();
        using var speaker = devices.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
        // Muted by the user: then it also stays muted afterwards.
        if (Muted.Contains(speaker.ID) || speaker.AudioEndpointVolume.Mute) return;
        Muted.Add(speaker.ID);
        Save();
        speaker.AudioEndpointVolume.Mute = true;
    }

    /// <summary>
    /// Also called at the start, after a crash or a power cut. Headphones that are not connected now get their sound
    /// back when they return.
    /// </summary>
    private static void Unmute()
    {
        if (Muted.Count == 0) return;
        using var devices = new MMDeviceEnumerator();
        foreach (var id in Muted.ToList())
        {
            try
            {
                using var speaker = devices.GetDevice(id);
                if (speaker.State != DeviceState.Active) continue;
                speaker.AudioEndpointVolume.Mute = false;
                Muted.Remove(id);
            }
            catch (System.Runtime.InteropServices.COMException e) when (e.HResult == NotFound)
            {
                Muted.Remove(id);
            }
            catch (System.Runtime.InteropServices.COMException)
            {
                // It was disconnected just now.
            }
        }
        Save();
    }

    /// <summary>The device was removed from Windows.</summary>
    private const int NotFound = unchecked((int)0x80070490);
}
