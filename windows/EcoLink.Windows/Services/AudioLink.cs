using System.Collections.Concurrent;
using System.Globalization;
using EcoLink.Core;
using NAudio.CoreAudioApi;
using NAudio.Wave;
using NAudio.Wave.SampleProviders;

namespace EcoLink.App.Services;

/// <summary>Plays the live sound of other devices, each one until it ends.</summary>
internal static class AudioLink
{
    /// <summary>More than this waits when the PC was busy; it is skipped to stay in step.</summary>
    private static readonly TimeSpan MaxDelay = TimeSpan.FromMilliseconds(250), MaxBluetoothDelay = TimeSpan.FromMilliseconds(700);
    /// <summary>What waits at first, so that a packet that comes a little later leaves no gap.</summary>
    private static readonly TimeSpan Reserve = TimeSpan.FromMilliseconds(30), BluetoothReserve = TimeSpan.FromMilliseconds(180);

    /// <summary>A PC without speakers or headphones cannot play or share sound.</summary>
    public static IEnumerable<string> WithSound() =>
    [
        .. DeviceHub.BasicFeatures, "links", "player", "commands", "touchpad",
        .. Headphones.HasOutput ? ["system_audio", "speaker", "sound_settings", .. SoundFormat.Features] : Array.Empty<string>(),
        .. PcRecorder.HasMicrophone ? ["microphone"] : Array.Empty<string>(),
        .. PcCameras.HasAny ? ["camera", "camera_control"] : Array.Empty<string>(),
        .. App.Hub is not null && PcNotifications.IsOn ? ["notifications"] : Array.Empty<string>(),
        .. Headphones.HasOutput && Headphones.Known.Count > 0 ? ["headset_switch"] : Array.Empty<string>(),
    ];

    private static readonly ConcurrentDictionary<(string Device, StreamKind Kind), Sound> Playing = new();

    /// <summary>A sound started or stopped. Comes on any thread.</summary>
    public static event Action? Changed;

    public static bool IsPlaying(Device device, StreamKind kind) => Playing.ContainsKey((device.Id, kind));

    public static bool IsPlayingAnything => !Playing.IsEmpty;

    /// <summary>Where the sound of a device is heard on this PC.</summary>
    public static EchoGuard.Output? PlaceOf(Device device, StreamKind kind) => Playing.TryGetValue((device.Id, kind), out var sound) ? sound.Place : null;
    public static SoundFormat? FormatOf(Device device, StreamKind kind) => Playing.TryGetValue((device.Id, kind), out var sound) ? sound.Format : null;

    /// <summary>0 to 1, remembered for each device and kind.</summary>
    public static float GetVolume(Device device, StreamKind kind) =>
        float.TryParse(App.Hub.GetSetting(VolumeSetting(device, kind)), CultureInfo.InvariantCulture, out var volume) ? Math.Clamp(volume, 0, 1) : 1;

    public static void SetVolume(Device device, StreamKind kind, float volume)
    {
        App.Hub.SetSetting(VolumeSetting(device, kind), volume.ToString(CultureInfo.InvariantCulture));
        if (Playing.TryGetValue((device.Id, kind), out var sound)) sound.SetVolume(volume);
    }

    private static string VolumeSetting(Device device, StreamKind kind) => $"volume.{kind}.{device.Id}".ToLowerInvariant();

    public static void Play(Device device, StreamKind kind, MediaReceiver stream, StreamInfo info)
    {
        if (SoundFormat.From(info) is not { } format)
        {
            stream.Stop();
            stream.Dispose();
            return;
        }
        new Thread(() => Run(device, kind, stream, format)) { IsBackground = true, Name = "EcoLink audio", Priority = ThreadPriority.AboveNormal }.Start();
    }

    private static void Run(Device device, StreamKind kind, MediaReceiver stream, SoundFormat format)
    {
        var buffer = new BufferedWaveProvider(WaveFormat.CreateIeeeFloatWaveFormat(format.Rate, format.Channels)) { BufferDuration = TimeSpan.FromSeconds(2), DiscardOnBufferOverflow = true };
        var sound = new Sound(new VolumeSampleProvider(buffer.ToSampleProvider()), kind, format);
        var (reserve, most) = format.Codec == SoundFormat.Opus ? (BluetoothReserve, MaxBluetoothDelay) : (Reserve, MaxDelay);
        var silence = new byte[(int)(reserve.TotalSeconds * format.Rate) * format.Channels * sizeof(float)];
        var bytes = Array.Empty<byte>();
        WasapiOut? output = null;
        EchoGuard.Output? place = null;
        long nextCheck = 0;
        using var decoder = new SoundDecoder(format);
        try
        {
            Playing[(device.Id, kind)] = sound;
            while (stream.Next() is { } frame)
            {
                // Headphones may be connected or removed at any time.
                if (Environment.TickCount64 >= nextCheck)
                {
                    nextCheck = Environment.TickCount64 + 2000;
                    var best = EchoGuard.Choose(kind);
                    if (best != place || output is { PlaybackState: PlaybackState.Stopped })
                    {
                        output?.Dispose();
                        output = null;
                        place = best;
                        output = Open(best, sound, GetVolume(device, kind));
                        Changed?.Invoke();
                    }
                }
                var samples = System.Runtime.InteropServices.MemoryMarshal.AsBytes(decoder.Decode(frame.Data));
                // Nobody hears their own voice from a room where somebody makes a call.
                if (App.Hub.IsSilenced(device, kind)) continue;
                if (buffer.BufferedDuration > most) buffer.ClearBuffer();
                if (buffer.BufferedBytes == 0) buffer.AddSamples(silence, 0, silence.Length);
                if (bytes.Length < samples.Length) bytes = new byte[samples.Length];
                samples.CopyTo(bytes);
                buffer.AddSamples(bytes, 0, samples.Length);
            }
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // The sound service of Windows was restarted.
        }
        finally
        {
            output?.Dispose();
            stream.Stop();
            stream.Dispose();
            // A newer stream may already have taken the place.
            Playing.TryRemove(new((device.Id, kind), sound));
            Changed?.Invoke();
        }
    }

    /// <summary>Null if it cannot be used now. It is tried again later.</summary>
    private static WasapiOut? Open(EchoGuard.Output? place, Sound sound, float volume)
    {
        sound.Place = place;
        if (place is null) return null;
        sound.SetVolume(volume);
        WasapiOut? output = null;
        try
        {
            using var devices = new MMDeviceEnumerator();
            output = new WasapiOut(devices.GetDevice(place.Id), AudioClientShareMode.Shared, useEventSync: true, latency: 40);
            output.Init(sound.Provider.ToWaveProvider());
            output.Play();
            return output;
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            output?.Dispose();
            return null;
        }
    }

    private sealed class Sound(VolumeSampleProvider provider, StreamKind kind, SoundFormat format)
    {
        public VolumeSampleProvider Provider => provider;
        public SoundFormat Format => format;
        public EchoGuard.Output? Place { get; set; }
        public void SetVolume(float volume) => provider.Volume = Place is { } place ? EchoGuard.Limit(kind, place, volume) : volume;
    }
}
