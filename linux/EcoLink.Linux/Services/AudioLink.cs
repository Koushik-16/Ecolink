using System.Collections.Concurrent;
using System.Diagnostics;
using System.Globalization;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Plays the live sound of a device, and sends what this PC plays. Always 16-bit PCM.</summary>
internal static class AudioLink
{
    private const int Rate = 48000, Channels = 2;
    /// <summary>10 ms of sound.</summary>
    private const int BlockBytes = Rate / 100 * Channels * 2;
    /// <summary>The sound may wait this long for the speaker, in milliseconds.</summary>
    private const int PlayDelay = 40;

    /// <summary>Both belong to the same package as pactl.</summary>
    public static bool IsPossible => Tools.Has("pacat") && Tools.Has("parec");

    private static readonly ConcurrentDictionary<(string Device, StreamKind Kind), Process> Playing = new();
    private static readonly Dictionary<Device, Process> Speakers = [];

    /// <summary>A sound started or stopped. Comes on any thread.</summary>
    public static event Action? Changed;

    public static bool IsPlaying(Device device, StreamKind kind) => Playing.ContainsKey((device.Id, kind));

    /// <summary>Whether a device plays the sound of this PC now.</summary>
    public static bool PlaysOn(Device device) => Speakers.ContainsKey(device);

    // ---- Sound of a device -------------------------------------------------

    public static void Play(Device device, StreamKind kind, MediaReceiver stream, StreamInfo info)
    {
        var player = info.Codec == "audio/raw" && info.SampleRate is >= 8000 and <= 192_000 && info.Channels is 1 or 2
            ? Tools.Start("pacat",
                [
                    "--playback", "--raw", "--format=s16le", $"--rate={info.SampleRate}", $"--channels={info.Channels}", $"--latency-msec={PlayDelay}",
                    "--client-name=EcoLink", $"--stream-name={device.Name}",
                ], writes: true)
            : null;
        if (player is null)
        {
            stream.Stop();
            stream.Dispose();
            return;
        }
        // Its own sound would come back otherwise.
        if (kind == StreamKind.SystemAudio) StopSpeaker(device);
        if (Playing.TryGetValue((device.Id, kind), out var old)) Tools.Stop(old);
        Playing[(device.Id, kind)] = player;
        Changed?.Invoke();
        new Thread(() => Run(device, kind, stream, player)) { IsBackground = true, Name = "EcoLink sound" }.Start();
    }

    private static void Run(Device device, StreamKind kind, MediaReceiver stream, Process player)
    {
        try
        {
            var speaker = player.StandardInput.BaseStream;
            while (stream.Next() is { } frame)
            {
                Scale(frame.Data, Volumes.GetOrAdd((device.Id, kind), _ => GetVolume(device, kind)));
                speaker.Write(frame.Data);
                speaker.Flush();
            }
        }
        catch (IOException)
        {
            // The sound server was restarted, or the user stopped it.
        }
        finally
        {
            Tools.Stop(player);
            stream.Stop();
            stream.Dispose();
            // A newer stream may already have taken the place.
            Playing.TryRemove(new((device.Id, kind), player));
            player.Dispose();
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

    internal static void Scale(byte[] sound, float volume)
    {
        if (volume >= 1) return;
        foreach (ref var sample in System.Runtime.InteropServices.MemoryMarshal.Cast<byte, short>(sound.AsSpan())) sample = (short)(sample * volume);
    }

    private static string VolumeSetting(Device device, StreamKind kind) => $"volume.{kind}.{device.Id}".ToLowerInvariant();

    // ---- Sound of this PC --------------------------------------------------

    /// <summary>A device wants to play what this PC plays.</summary>
    public static async void StartSpeaker(Device device)
    {
        StopSpeaker(device);
        // Two devices that play each other's sound would howl.
        if (IsPlaying(device, StreamKind.SystemAudio)) App.Hub.ControlStream(device, StreamKind.SystemAudio, new StreamAction.Stop(""));
        if (!IsPossible)
        {
            App.Hub.ControlStream(device, StreamKind.SystemAudio, new StreamAction.Stop("This PC cannot share its sound."));
            return;
        }
        MediaSender sender;
        try
        {
            sender = await App.Hub.OpenStreamAsync(device, StreamKind.SystemAudio, new StreamInfo("audio/raw", 0, 0, Rate, Channels, 0));
        }
        catch (CoreException)
        {
            // The device left meanwhile.
            return;
        }
        var recorder = Tools.Start("parec",
            ["--record", "--raw", "--device=@DEFAULT_MONITOR@", "--format=s16le", $"--rate={Rate}", $"--channels={Channels}", "--latency-msec=20", "--client-name=EcoLink"], reads: true);
        if (recorder is null)
        {
            sender.Stop();
            return;
        }
        // The device may have asked twice.
        StopSpeaker(device);
        Speakers[device] = recorder;
        Changed?.Invoke();
        new Thread(() => Record(device, sender, recorder)) { IsBackground = true, Name = "EcoLink speaker" }.Start();
    }

    private static void Record(Device device, MediaSender sender, Process recorder)
    {
        var sound = recorder.StandardOutput.BaseStream;
        long samples = 0;
        try
        {
            while (true)
            {
                var block = new byte[BlockBytes];
                sound.ReadExactly(block);
                var time = samples * 1_000_000 / Rate;
                samples += BlockBytes / (Channels * 2);
                // The sound must not get into a phone call.
                if (!device.IsInCall && sender.Send(new MediaFrame(block, time, true)) == SendOutcome.Closed) break;
            }
        }
        catch (IOException)
        {
            // It was stopped, or the sound server was restarted.
        }
        finally
        {
            sender.Stop();
            Tools.Stop(recorder);
            Avalonia.Threading.Dispatcher.UIThread.Post(() =>
            {
                if (Speakers.TryGetValue(device, out var current) && current == recorder) Speakers.Remove(device);
                Changed?.Invoke();
            });
        }
    }

    public static void StopSpeaker(Device device)
    {
        if (!Speakers.Remove(device, out var recorder)) return;
        Tools.Stop(recorder);
        Changed?.Invoke();
    }

    public static void StopAll()
    {
        foreach (var process in Speakers.Values.Concat(Playing.Values)) Tools.Stop(process);
        Speakers.Clear();
    }
}
