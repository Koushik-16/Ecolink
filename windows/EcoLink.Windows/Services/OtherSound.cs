using System.Runtime.InteropServices;
using EcoLink.Core;

namespace EcoLink.App.Services;

/// <summary>
/// Records everything this PC plays except EcoLink itself. Without that, the sound of a device that EcoLink
/// plays here would travel back to the device, again and again. Needs Windows 10 build 20348 or newer.
/// </summary>
internal sealed partial class OtherSound : IDisposable
{
    private const string ProcessLoopback = @"VAD\Process_Loopback";
    private const int Loopback = 0x00020000, EventCallback = 0x00040000, AutoConvert = unchecked((int)0x80000000), GoodQuality = 0x08000000;
    private const long BufferTime = 20 * 10_000;
    private readonly AutoResetEvent _ready = new(false);
    private readonly IAudioClient _client;
    private readonly IAudioCaptureClient _capture;
    private volatile bool _stopped;

    /// <summary>Call it away from the UI thread. Throws a COMException if this Windows cannot do it.</summary>
    /// <param name="received">Returns false to end the recording.</param>
    public OtherSound(int sampleRate, int channels, SoundReceived received, Action ended)
    {
        _client = Activate();
        var frameSize = channels * sizeof(float);
        var format = Marshal.AllocHGlobal(18);
        try
        {
            // WAVEFORMATEX with floating point samples
            Marshal.WriteInt16(format, 0, 3);
            Marshal.WriteInt16(format, 2, (short)channels);
            Marshal.WriteInt32(format, 4, sampleRate);
            Marshal.WriteInt32(format, 8, sampleRate * frameSize);
            Marshal.WriteInt16(format, 12, (short)frameSize);
            Marshal.WriteInt16(format, 14, 32);
            Marshal.WriteInt16(format, 16, 0);
            _client.Initialize(0, Loopback | EventCallback | AutoConvert | GoodQuality, BufferTime, 0, format, 0);
        }
        finally
        {
            Marshal.FreeHGlobal(format);
        }
        _client.SetEventHandle(_ready.SafeWaitHandle.DangerousGetHandle());
        _capture = (IAudioCaptureClient)_client.GetService(typeof(IAudioCaptureClient).GUID);
        _client.Start();
        new Thread(() => Run(channels, received, ended)) { IsBackground = true, Name = "EcoLink PC sound", Priority = ThreadPriority.AboveNormal }.Start();
    }

    private void Run(int channels, SoundReceived received, Action ended)
    {
        var samples = Array.Empty<float>();
        try
        {
            while (!_stopped)
            {
                _ready.WaitOne(200);
                while (!_stopped && _capture.GetNextPacketSize() > 0)
                {
                    _capture.GetBuffer(out var data, out var frames, out var flags, out _, out _);
                    var count = frames * channels;
                    if (samples.Length < count) samples = new float[count];
                    const int silent = 2;
                    if ((flags & silent) == 0) Marshal.Copy(data, samples, 0, count);
                    else Array.Clear(samples, 0, count);
                    _capture.ReleaseBuffer(frames);
                    if (count > 0 && !received(samples.AsSpan(0, count))) _stopped = true;
                }
            }
            _client.Stop();
        }
        catch (COMException)
        {
            // The sound service of Windows was restarted.
        }
        finally
        {
            Marshal.ReleaseComObject(_capture);
            Marshal.ReleaseComObject(_client);
            _ready.Dispose();
            ended();
        }
    }

    public void Dispose() => _stopped = true;

    private static IAudioClient Activate()
    {
        // AUDIOCLIENT_ACTIVATION_PARAMS: process loopback without the process and what it started.
        var settings = Marshal.AllocHGlobal(12);
        var variant = Marshal.AllocHGlobal(24);
        try
        {
            Marshal.WriteInt32(settings, 0, 1);
            Marshal.WriteInt32(settings, 4, Environment.ProcessId);
            Marshal.WriteInt32(settings, 8, 1);
            // PROPVARIANT with a VT_BLOB
            Marshal.WriteInt64(variant, 0, 65);
            Marshal.WriteInt64(variant, 8, 12);
            Marshal.WriteIntPtr(variant, 16, settings);
            var done = new Completion();
            ActivateAudioInterfaceAsync(ProcessLoopback, typeof(IAudioClient).GUID, variant, done, out var operation);
            if (!done.Wait(TimeSpan.FromSeconds(3))) throw new COMException("Windows did not open its sound.");
            operation.GetActivateResult(out var result, out var client);
            Marshal.ThrowExceptionForHR(result);
            return (IAudioClient)client;
        }
        finally
        {
            Marshal.FreeHGlobal(variant);
            Marshal.FreeHGlobal(settings);
        }
    }

    [ComVisible(true)]
    private sealed class Completion : IActivateAudioInterfaceCompletionHandler
    {
        private readonly ManualResetEventSlim _done = new();
        public void ActivateCompleted(IActivateAudioInterfaceAsyncOperation operation) => _done.Set();
        public bool Wait(TimeSpan time) => _done.Wait(time);
    }

    [DllImport("mmdevapi.dll", ExactSpelling = true, PreserveSig = false)]
    private static extern void ActivateAudioInterfaceAsync(
        [MarshalAs(UnmanagedType.LPWStr)] string path, [MarshalAs(UnmanagedType.LPStruct)] Guid type, nint settings,
        IActivateAudioInterfaceCompletionHandler handler, out IActivateAudioInterfaceAsyncOperation operation);

    [ComImport, Guid("41D949AB-9862-444A-80F6-C261334DA5EB"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IActivateAudioInterfaceCompletionHandler
    {
        void ActivateCompleted(IActivateAudioInterfaceAsyncOperation operation);
    }

    [ComImport, Guid("72A22D78-CDE4-431D-B8CC-843A71199B6D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IActivateAudioInterfaceAsyncOperation
    {
        void GetActivateResult(out int result, [MarshalAs(UnmanagedType.IUnknown)] out object client);
    }

    [ComImport, Guid("1CB9AD4C-DBFA-4C32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioClient
    {
        void Initialize(int shareMode, int flags, long bufferTime, long period, nint format, nint session);
        int GetBufferSize();
        long GetStreamLatency();
        int GetCurrentPadding();
        void IsFormatSupported(int shareMode, nint format, out nint closest);
        nint GetMixFormat();
        void GetDevicePeriod(out long usual, out long shortest);
        void Start();
        void Stop();
        void Reset();
        void SetEventHandle(nint handle);
        [return: MarshalAs(UnmanagedType.IUnknown)]
        object GetService([MarshalAs(UnmanagedType.LPStruct)] Guid type);
    }

    [ComImport, Guid("C8ADBD64-E71E-48A0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioCaptureClient
    {
        void GetBuffer(out nint data, out int frames, out int flags, out long position, out long time);
        void ReleaseBuffer(int frames);
        int GetNextPacketSize();
    }
}
