using System.Runtime.InteropServices;
using EcoLink.Core;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace EcoLink.App.Services;

/// <summary>Records what this PC plays, without the sound that came from other devices, and its microphone.</summary>
internal sealed class PcRecorder : ISoundSource
{
    private const int Speech = 1, Music = 2;

    public static bool HasMicrophone
    {
        get
        {
            try
            {
                using var devices = new MMDeviceEnumerator();
                return devices.HasDefaultAudioEndpoint(DataFlow.Capture, Role.Communications);
            }
            catch (Exception e) when (e is COMException or InvalidCastException)
            {
                return false;
            }
        }
    }

    public int Channels(StreamKind kind) => kind == StreamKind.Microphone ? Speech : Music;

    /// <summary>What Windows mixes everything to. High resolution only makes sense if the user has chosen it there.</summary>
    public int BestRate(StreamKind kind)
    {
        if (kind == StreamKind.Microphone) return SoundFormat.UsualRate;
        try
        {
            using var devices = new MMDeviceEnumerator();
            using var speaker = devices.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
            using var client = speaker.AudioClient;
            return client.MixFormat.SampleRate;
        }
        catch (COMException)
        {
            return SoundFormat.UsualRate;
        }
    }

    public Task<IDisposable> RecordAsync(StreamKind kind, int rate, int channels, SoundReceived received, Action ended) => Task.Run<IDisposable>(() =>
    {
        try
        {
            if (kind == StreamKind.Microphone) return Record(new Microphone(rate, channels), received, ended);
            try
            {
                return new OtherSound(rate, channels, received, ended);
            }
            catch (Exception e) when (e is COMException or ArgumentException or NotImplementedException or InvalidCastException)
            {
                // An older Windows cannot leave out the sound of EcoLink.
                return Record(new Everything(rate, channels), received, ended);
            }
        }
        catch (UnauthorizedAccessException)
        {
            throw new IOException("Windows does not let EcoLink use the microphone. Allow it in the Windows settings under Privacy & security, Microphone.");
        }
        catch (COMException e)
        {
            throw new IOException(kind == StreamKind.Microphone ? $"The microphone of this PC cannot be used. {e.Message}" : "This PC has no sound output.");
        }
    });

    private static Stopper Record(WasapiCapture capture, SoundReceived received, Action ended)
    {
        capture.DataAvailable += (_, e) =>
        {
            if (e.BytesRecorded > 0 && !received(MemoryMarshal.Cast<byte, float>(e.Buffer.AsSpan(0, e.BytesRecorded)))) capture.StopRecording();
        };
        capture.RecordingStopped += (_, _) =>
        {
            ended();
            capture.Dispose();
        };
        try
        {
            capture.StartRecording();
        }
        catch
        {
            capture.Dispose();
            throw;
        }
        return new Stopper(capture.StopRecording);
    }

    /// <summary>NAudio's own loopback capture collects 50 ms and more, which is heard as a delay.</summary>
    private sealed class Everything : WasapiCapture
    {
        public Everything(int rate, int channels) : base(WasapiLoopbackCapture.GetDefaultLoopbackCaptureDevice(), false, 20) =>
            WaveFormat = WaveFormat.CreateIeeeFloatWaveFormat(rate, channels);

        protected override AudioClientStreamFlags GetAudioClientStreamFlags() => AudioClientStreamFlags.Loopback | base.GetAudioClientStreamFlags();
    }

    /// <summary>The one that calls use, for example that of a headset.</summary>
    private sealed class Microphone : WasapiCapture
    {
        public Microphone(int rate, int channels) : base(GetDefaultCaptureDevice(), true, 20) => WaveFormat = WaveFormat.CreateIeeeFloatWaveFormat(rate, channels);
    }

    private sealed class Stopper(Action stop) : IDisposable
    {
        private Action? _stop = stop;
        public void Dispose() => Interlocked.Exchange(ref _stop, null)?.Invoke();
    }
}
