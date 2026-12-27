using System.Collections.Concurrent;
using System.Globalization;
using EcoLink.Core;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace EcoLink.App.Services;

/// <summary>Plays one live audio stream (16-bit PCM) until it ends.</summary>
internal static class AudioLink
{
    /// <summary>More than this waits when the PC was busy; it is skipped to stay in step.</summary>
    private static readonly TimeSpan MaxDelay = TimeSpan.FromMilliseconds(250);

    /// <summary>A PC without speakers or headphones cannot play or share sound.</summary>
    public static IEnumerable<string> WithSound() =>
    [
        .. DeviceHub.BasicFeatures, "links", "player", "commands", "touchpad",
        .. Headphones.HasOutput ? ["system_audio", "speaker", "sound_settings"] : Array.Empty<string>(),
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
        if (info.Codec != "audio/raw" || info.SampleRate is < 8000 or > 192_000 || info.Channels is < 1 or > 2)
        {
            stream.Stop();
            return;
        }
        new Thread(() => Run(device, kind, stream, new WaveFormat((int)info.SampleRate, 16, (int)info.Channels)))
        {
            IsBackground = true,
            Name = "EcoLink audio",
        }.Start();
    }

    private static void Run(Device device, StreamKind kind, MediaReceiver stream, WaveFormat format)
    {
        var buffer = new BufferedWaveProvider(format) { BufferDuration = TimeSpan.FromSeconds(2), DiscardOnBufferOverflow = true };
        var sound = new Sound(new VolumeWaveProvider16(buffer), kind);
        WasapiOut? output = null;
        EchoGuard.Output? place = null;
        long nextCheck = 0;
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
                if (buffer.BufferedDuration > MaxDelay) buffer.ClearBuffer();
                buffer.AddSamples(frame.Data, 0, frame.Data.Length);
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
            output.Init(sound.Provider);
            output.Play();
            return output;
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            output?.Dispose();
            return null;
        }
    }

    private sealed class Sound(VolumeWaveProvider16 provider, StreamKind kind)
    {
        public VolumeWaveProvider16 Provider => provider;
        public EchoGuard.Output? Place { get; set; }
        public void SetVolume(float volume) => provider.Volume = Place is { } place ? EchoGuard.Limit(kind, place, volume) : volume;
    }

    private static long _lastSound;

    /// <summary>How long this PC has played nothing that is sent to a device.</summary>
    public static TimeSpan SilentFor => TimeSpan.FromMilliseconds(Environment.TickCount64 - Interlocked.Read(ref _lastSound));

    /// <summary>
    /// Sends what this PC plays, without the sound that came from other devices. Ends when the result is disposed or
    /// the receiver stops.
    /// </summary>
    /// <param name="isPaused">The sound must not get into a phone call.</param>
    public static async Task<IDisposable> CaptureAsync(MediaSender sender, WaveFormat format, Func<bool> isPaused, Action ended)
    {
        long samples = 0;
        Interlocked.Exchange(ref _lastSound, Environment.TickCount64);
        bool Send(byte[] sound)
        {
            var time = samples * 1_000_000 / format.SampleRate;
            samples += sound.Length / format.BlockAlign;
            if (sound.AsSpan().ContainsAnyExcept((byte)0)) Interlocked.Exchange(ref _lastSound, Environment.TickCount64);
            return isPaused() || sender.Send(new MediaFrame(sound, time, true)) != SendOutcome.Closed;
        }
        void End()
        {
            sender.Stop();
            ended();
        }
        try
        {
            return await Task.Run(() => new OtherSound(format.SampleRate, format.Channels, Send, End));
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or ArgumentException or NotImplementedException or InvalidCastException)
        {
            // An older Windows cannot leave out the sound of EcoLink.
            return await Task.Run(() => CaptureEverything(format, Send, End));
        }
    }

    private static Stopper CaptureEverything(WaveFormat format, Func<byte[], bool> send, Action ended)
    {
        // Windows converts to the wanted format, so every device gets plain 16-bit PCM.
        var capture = new ShortLoopback { WaveFormat = format };
        capture.DataAvailable += (_, e) =>
        {
            if (e.BytesRecorded > 0 && !send(e.Buffer.AsSpan(0, e.BytesRecorded).ToArray())) capture.StopRecording();
        };
        capture.RecordingStopped += (_, _) =>
        {
            ended();
            capture.Dispose();
        };
        capture.StartRecording();
        return new Stopper(capture.StopRecording);
    }

    /// <summary>NAudio's own loopback capture collects 50 ms and more, which is heard as a delay.</summary>
    private sealed class ShortLoopback() : WasapiCapture(WasapiLoopbackCapture.GetDefaultLoopbackCaptureDevice(), false, 20)
    {
        protected override AudioClientStreamFlags GetAudioClientStreamFlags() =>
            AudioClientStreamFlags.Loopback | base.GetAudioClientStreamFlags();
    }

    private sealed class Stopper(Action stop) : IDisposable
    {
        private Action? _stop = stop;
        public void Dispose() => Interlocked.Exchange(ref _stop, null)?.Invoke();
    }
}
