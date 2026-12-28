using System.Diagnostics;
using System.Runtime.InteropServices;
using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Records what this PC plays, and its microphone.</summary>
internal sealed class PcRecorder : ISoundSource
{
    public int Channels(StreamKind kind) => kind == StreamKind.Microphone ? 1 : 2;

    /// <summary>What the sound server mixes everything to. High resolution only makes sense if the user has chosen it there.</summary>
    public int BestRate(StreamKind kind) => kind == StreamKind.Microphone ? SoundFormat.UsualRate : PcSound.Rate;

    public Task<IDisposable> RecordAsync(StreamKind kind, int rate, int channels, SoundReceived received, Action ended) => Task.Run<IDisposable>(() =>
    {
        var recorder = Tools.Start("parec",
            [
                "--record", "--raw", kind == StreamKind.Microphone ? "--device=@DEFAULT_SOURCE@" : "--device=@DEFAULT_MONITOR@", "--format=float32le",
                $"--rate={rate}", $"--channels={channels}", "--latency-msec=20", "--client-name=EcoLink",
            ], reads: true) ?? throw new IOException("This PC cannot share sound: parec from the package pulseaudio-utils is missing.");
        new Thread(() => Read(recorder, rate / 100 * channels, received, ended)) { IsBackground = true, Name = "EcoLink recorder", Priority = ThreadPriority.AboveNormal }.Start();
        return new Recording(recorder);
    });

    /// <param name="blockSamples">10 ms of sound.</param>
    private static void Read(Process recorder, int blockSamples, SoundReceived received, Action ended)
    {
        var block = new float[blockSamples];
        try
        {
            var sound = recorder.StandardOutput.BaseStream;
            do sound.ReadExactly(MemoryMarshal.AsBytes(block.AsSpan()));
            while (received(block));
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException)
        {
            // It was stopped, or the sound server was restarted.
        }
        finally
        {
            Tools.Stop(recorder);
            ended();
        }
    }

    private sealed class Recording(Process recorder) : IDisposable
    {
        public void Dispose() => Tools.Stop(recorder);
    }
}
