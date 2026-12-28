using System.Collections.Concurrent;
using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Plays the live sound of other devices, each one until it ends.</summary>
internal static class AudioLink
{
    /// <summary>The sound may wait this long for the speaker, in milliseconds. Packets come less evenly over Bluetooth.</summary>
    private const int Delay = 40, BluetoothDelay = 200;
    /// <summary>This much later than usual, the PC was busy. Then sound is skipped to stay in step.</summary>
    private const long MaxLate = 250;

    /// <summary>Both belong to the same package as pactl.</summary>
    public static bool IsPossible => Tools.Has("pacat") && Tools.Has("parec");

    private sealed record Sound(Process Player, SoundFormat Format);

    private static readonly ConcurrentDictionary<(string Device, StreamKind Kind), Sound> Playing = new();

    /// <summary>A sound started or stopped. Comes on any thread.</summary>
    public static event Action? Changed;

    public static bool IsPlaying(Device device, StreamKind kind) => Playing.ContainsKey((device.Id, kind));
    public static SoundFormat? FormatOf(Device device, StreamKind kind) => Playing.TryGetValue((device.Id, kind), out var sound) ? sound.Format : null;

    public static void Play(Device device, StreamKind kind, MediaReceiver stream, StreamInfo info)
    {
        var format = SoundFormat.From(info);
        var player = format is not null
            ? Tools.Start("pacat",
                [
                    "--playback", "--raw", "--format=float32le", $"--rate={format.Rate}", $"--channels={format.Channels}",
                    $"--latency-msec={(format.Codec == SoundFormat.Opus ? BluetoothDelay : Delay)}", "--client-name=EcoLink", $"--stream-name={device.Name}",
                ], writes: true)
            : null;
        if (player is null)
        {
            stream.Stop();
            stream.Dispose();
            return;
        }
        // What this PC plays is what it sends: the device would hear itself.
        App.Live.Sound.Stop(device, StreamKind.SystemAudio);
        if (Playing.TryGetValue((device.Id, kind), out var old)) Tools.Stop(old.Player);
        var sound = new Sound(player, format!);
        Playing[(device.Id, kind)] = sound;
        Changed?.Invoke();
        new Thread(() => Run(device, kind, stream, sound)) { IsBackground = true, Name = "EcoLink sound", Priority = ThreadPriority.AboveNormal }.Start();
    }

    /// <summary>Two devices that play each other's sound would howl, and nobody wants to hear their own voice.</summary>
    public static void StopWhatComesBack()
    {
        foreach (var device in App.Live.Sound.Listeners(StreamKind.SystemAudio).Where(d => IsPlaying(d, StreamKind.Microphone)))
        {
            App.Hub.ControlStream(device, StreamKind.Microphone, new StreamAction.Stop(""));
            if (Playing.TryGetValue((device.Id, StreamKind.Microphone), out var sound)) Tools.Stop(sound.Player);
        }
    }

    private static void Run(Device device, StreamKind kind, MediaReceiver stream, Sound sound)
    {
        var clock = Stopwatch.StartNew();
        // How late a packet is compared to the earliest one.
        long? usual = null;
        using var decoder = new SoundDecoder(sound.Format);
        var ready = Array.Empty<float>();
        try
        {
            var speaker = sound.Player.StandardInput.BaseStream;
            while (stream.Next() is { } frame)
            {
                var samples = decoder.Decode(frame.Data);
                // Nobody hears their own voice from a room where somebody makes a call.
                if (App.Hub.IsSilenced(device, kind)) continue;
                var late = clock.ElapsedMilliseconds - frame.TimeUs / 1000;
                if (usual is null || late < usual) usual = late;
                if (late - usual > MaxLate) continue;
                if (ready.Length != samples.Length) ready = new float[samples.Length];
                var volume = Volumes.GetOrAdd((device.Id, kind), _ => GetVolume(device, kind));
                Scale(samples, ready, volume);
                speaker.Write(MemoryMarshal.AsBytes(ready.AsSpan()));
                speaker.Flush();
            }
        }
        catch (IOException)
        {
            // The sound server was restarted, or the user stopped it.
        }
        finally
        {
            Tools.Stop(sound.Player);
            stream.Stop();
            stream.Dispose();
            // A newer stream may already have taken the place.
            Playing.TryRemove(new((device.Id, kind), sound));
            sound.Player.Dispose();
            Changed?.Invoke();
        }
    }

    /// <summary>0 to 1, remembered for each device and kind.</summary>
    public static float GetVolume(Device device, StreamKind kind) =>
        float.TryParse(App.Hub.GetSetting(VolumeSetting(device, kind)), CultureInfo.InvariantCulture, out var volume) ? Math.Clamp(volume, 0, 1) : 1;

    private static readonly ConcurrentDictionary<(string Device, StreamKind Kind), float> Volumes = new();

    public static void SetVolume(Device device, StreamKind kind, float volume)
    {
        Volumes[(device.Id, kind)] = volume;
        App.Hub.SetSetting(VolumeSetting(device, kind), volume.ToString(CultureInfo.InvariantCulture));
    }

    internal static void Scale(ReadOnlySpan<float> sound, Span<float> result, float volume)
    {
        for (var i = 0; i < sound.Length; i++) result[i] = sound[i] * volume;
    }

    private static string VolumeSetting(Device device, StreamKind kind) => $"volume.{kind}.{device.Id}".ToLowerInvariant();

    public static void StopAll()
    {
        foreach (var sound in Playing.Values) Tools.Stop(sound.Player);
    }
}
