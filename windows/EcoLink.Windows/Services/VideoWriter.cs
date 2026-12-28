using System.Runtime.InteropServices;

namespace EcoLink.App.Services;

/// <summary>
/// Compresses pictures to H.264 with the encoder of Windows, in hardware if the PC can: as a live stream, or as an MP4
/// file with sound. All methods throw a COMException if Windows cannot do it. Use it on one thread at a time.
/// </summary>
internal sealed unsafe class VideoWriter : IDisposable
{
    private const int NoVideo = -1;
    private nint _writer, _sink, _grabber, _encoder;
    private readonly Received? _received;
    private readonly int _pictureBytes;
    private readonly long _pictureTime;
    private int _audio = NoVideo;
    private readonly (int Rate, int Channels) _sound;
    private bool _hasStarted;

    /// <param name="Rate">48000 for AAC.</param>
    public sealed record Format(int Width, int Height, int Fps, int Kbps);

    private VideoWriter(Format format, Action<byte[], long, bool>? received, string? file, (int Rate, int Channels) sound, bool inHardware)
    {
        _pictureBytes = format.Width * format.Height * 3 / 2;
        _pictureTime = 10_000_000 / format.Fps;
        _sound = sound;
        Check(MFStartup(0x00020070, 1));
        try
        {
            nint settings, output, input;
            Check(MFCreateAttributes(&settings, 4));
            Set(settings, "a634a91c-822b-41b9-a494-4de4643612b0", inHardware ? 1 : 0); // hardware encoders
            Set(settings, "08b845d8-2b74-4afe-9d53-be16d2d5ae4f", 1); // no throttling: pictures come in real time
            if (file is null) Set(settings, LowLatency, 1);
            output = VideoType("34363248-0000-0010-8000-00aa00389b71", format);
            Set(output, "20332624-fb0d-4d9e-bd0d-cbf6786c102e", format.Kbps * 1000);
            Set(output, "ad76a80b-2d5c-4e0b-b375-64e520137036", 77); // main profile
            // A device that joins late or lost something asks for a key frame, so they can be rare.
            Set(output, "c16eb52b-73a1-476f-8d62-839d6a020652", format.Fps * (file is null ? 4 : 2));
            input = VideoType("3231564e-0000-0010-8000-00aa00389b71", format);
            Set(input, "644b4e48-1e02-4516-b0eb-c01ca9d49ac6", format.Width);
            try
            {
                nint writer;
                if (file is null)
                {
                    _received = new Received(received!);
                    var callback = Marshal.GetComInterfaceForObject<Received, ISampleGrabberSinkCallback>(_received);
                    nint grabber, sink;
                    var created = MFCreateSampleGrabberSinkActivate(output, callback, &grabber);
                    Marshal.Release(callback);
                    Check(created);
                    _grabber = grabber;
                    Set(_grabber, "0efda2c0-2b69-4e2e-ab8d-46dcbff7d25d", 1); // hands everything on at once
                    var mediaSink = new Guid("6ef2a660-47c0-4666-b13d-cbb717f2fa2c");
                    Check(((delegate* unmanaged[Stdcall]<nint, Guid*, nint*, int>)Method(_grabber, 33))(_grabber, &mediaSink, &sink));
                    _sink = sink;
                    Check(MFCreateSinkWriterFromMediaSink(_sink, settings, &writer));
                    _writer = writer;
                }
                else
                {
                    fixed (char* path = file) Check(MFCreateSinkWriterFromURL(path, 0, settings, &writer));
                    _writer = writer;
                    AddStream(output);
                    if (sound.Rate > 0) _audio = AddSound();
                }
                Set(settings, "95f31b26-95a4-41aa-9303-246a7fc6eef1", format.Fps * (file is null ? 4 : 2));
                Check(((delegate* unmanaged[Stdcall]<nint, int, nint, nint, int>)Method(_writer, 4))(_writer, 0, input, 0));
                Check(((delegate* unmanaged[Stdcall]<nint, int>)Method(_writer, 5))(_writer));
                _hasStarted = true;
                var codecApi = new Guid("901db4c7-31ce-41a2-85dc-8fa0bf41b8da");
                var none = Guid.Empty;
                nint encoder;
                // Without it, key frames only come from time to time.
                if (((delegate* unmanaged[Stdcall]<nint, int, Guid*, Guid*, nint*, int>)Method(_writer, 12))(_writer, 0, &none, &codecApi, &encoder) >= 0) _encoder = encoder;
            }
            finally
            {
                Release(ref settings);
                Release(ref output);
                Release(ref input);
            }
        }
        catch (COMException)
        {
            Dispose();
            throw;
        }
    }

    /// <summary>A live stream.</summary>
    /// <param name="received">Annex B, with the codec configuration in front of key frames, the time in 100 ns, and whether it is a key frame.</param>
    public static VideoWriter ToStream(Format format, Action<byte[], long, bool> received) => Create(hardware => new(format, received, null, default, hardware));

    /// <param name="sound">Without a rate, the file has no sound.</param>
    public static VideoWriter ToFile(string file, Format format, (int Rate, int Channels) sound) => Create(hardware => new(format, null, file, sound, hardware));

    private static VideoWriter Create(Func<bool, VideoWriter> create)
    {
        try
        {
            return create(true);
        }
        catch (COMException)
        {
            // Some graphics chips cannot do this size, or have no encoder left.
            return create(false);
        }
    }

    // ---- Writing -----------------------------------------------------------

    /// <param name="picture">NV12 without gaps.</param>
    public void WriteVideo(ReadOnlySpan<byte> picture, long time)
    {
        ArgumentOutOfRangeException.ThrowIfNotEqual(picture.Length, _pictureBytes);
        Write(0, picture, time, _pictureTime);
    }

    public void WriteSound(ReadOnlySpan<short> samples, long time)
    {
        if (_audio >= 0 && samples.Length > 0) Write(_audio, MemoryMarshal.AsBytes(samples), time, samples.Length / _sound.Channels * 10_000_000L / _sound.Rate);
    }

    private void Write(int stream, ReadOnlySpan<byte> data, long time, long duration)
    {
        nint sample = 0, buffer = 0;
        try
        {
            Check(MFCreateMemoryBuffer(data.Length, &buffer));
            byte* target;
            Check(((delegate* unmanaged[Stdcall]<nint, byte**, int*, int*, int>)Method(buffer, 3))(buffer, &target, null, null));
            data.CopyTo(new Span<byte>(target, data.Length));
            Check(((delegate* unmanaged[Stdcall]<nint, int>)Method(buffer, 4))(buffer));
            Check(((delegate* unmanaged[Stdcall]<nint, int, int>)Method(buffer, 6))(buffer, data.Length));
            Check(MFCreateSample(&sample));
            Check(((delegate* unmanaged[Stdcall]<nint, nint, int>)Method(sample, 42))(sample, buffer));
            Check(((delegate* unmanaged[Stdcall]<nint, long, int>)Method(sample, 36))(sample, time));
            Check(((delegate* unmanaged[Stdcall]<nint, long, int>)Method(sample, 38))(sample, duration));
            Check(((delegate* unmanaged[Stdcall]<nint, int, nint, int>)Method(_writer, 6))(_writer, stream, sample));
        }
        finally
        {
            Release(ref sample);
            Release(ref buffer);
        }
    }

    public void WantKeyFrame() => Tell("398c1b98-8353-475a-9ef2-8f265d260345", 1);

    /// <summary>Not every encoder can change it while it works. Then the pictures that do not fit are left out.</summary>
    public void SetRate(int kbps) => Tell("f7222374-2144-4815-b550-a37f8e12ee52", (uint)kbps * 1000);

    private void Tell(string setting, uint number)
    {
        if (_encoder == 0) return;
        // A VARIANT with an unsigned number.
        var value = stackalloc long[3];
        (value[0], value[1]) = (19, number);
        var id = new Guid(setting);
        _ = ((delegate* unmanaged[Stdcall]<nint, Guid*, void*, int>)Method(_encoder, 9))(_encoder, &id, value);
    }

    /// <summary>Completes the file.</summary>
    public void Finish()
    {
        if (!_hasStarted) return;
        _hasStarted = false;
        Check(((delegate* unmanaged[Stdcall]<nint, int>)Method(_writer, 11))(_writer));
    }

    public void Dispose()
    {
        Release(ref _encoder);
        Release(ref _writer);
        if (_sink != 0) ((delegate* unmanaged[Stdcall]<nint, int>)Method(_sink, 11))(_sink); // Shutdown
        Release(ref _sink);
        if (_grabber != 0) ((delegate* unmanaged[Stdcall]<nint, int>)Method(_grabber, 34))(_grabber);
        Release(ref _grabber);
    }

    // ---- Formats -----------------------------------------------------------

    private const string LowLatency = "9c27891a-ed7a-40e1-88e8-b22727a024ee";

    private static nint VideoType(string subtype, Format format)
    {
        var type = NewType("73646976-0000-0010-8000-00aa00389b71", subtype);
        Set(type, "1652c33d-d6b2-4012-b834-72030849a37d", format.Width, format.Height);
        Set(type, "c459a2e8-3d2c-4e44-b132-fee5156c7bb0", format.Fps, 1);
        Set(type, "c6376a1e-8d0a-4027-be45-6d9a0ad39bb6", 1, 1);
        Set(type, "e2724bb8-e676-4806-b4b2-a8d6efb44ccd", 2); // progressive
        return type;
    }

    private int AddSound()
    {
        nint Sound(string subtype)
        {
            var type = NewType("73647561-0000-0010-8000-00aa00389b71", subtype);
            Set(type, "37e48bf5-645e-4c5b-89de-ada9e29b696a", _sound.Channels);
            Set(type, "5faeeae7-0290-4c31-9e8a-c534f68d9dba", _sound.Rate);
            Set(type, "f2deb57f-40fa-4764-aa33-ed4f2d1ff669", 16);
            return type;
        }
        nint aac = Sound("00001610-0000-0010-8000-00aa00389b71"), pcm = Sound("00000001-0000-0010-8000-00aa00389b71");
        try
        {
            Set(aac, "1aab75c8-cfef-451c-ab95-ac034b8e1731", 20_000); // 160 kbit/s
            var stream = AddStream(aac);
            Set(pcm, "322de230-9eeb-43bd-ab7a-ff412251541d", _sound.Channels * 2);
            Set(pcm, "1aab75c8-cfef-451c-ab95-ac034b8e1731", _sound.Channels * 2 * _sound.Rate);
            Check(((delegate* unmanaged[Stdcall]<nint, int, nint, nint, int>)Method(_writer, 4))(_writer, stream, pcm, 0));
            return stream;
        }
        finally
        {
            Release(ref aac);
            Release(ref pcm);
        }
    }

    private int AddStream(nint type)
    {
        int stream;
        Check(((delegate* unmanaged[Stdcall]<nint, nint, int*, int>)Method(_writer, 3))(_writer, type, &stream));
        return stream;
    }

    private static nint NewType(string major, string subtype)
    {
        nint type;
        Check(MFCreateMediaType(&type));
        Set(type, "48eba18e-f8c9-4687-bf11-0a74c9f96a8f", new Guid(major));
        Set(type, "f7e34c9a-42e8-4714-b74b-cb29d72c35e5", new Guid(subtype));
        return type;
    }

    // ---- Media Foundation --------------------------------------------------

    private static void* Method(nint of, int index) => (*(void***)of)[index];

    private static void Set(nint attributes, string name, int value)
    {
        var key = new Guid(name);
        Check(((delegate* unmanaged[Stdcall]<nint, Guid*, int, int>)Method(attributes, 21))(attributes, &key, value));
    }

    private static void Set(nint attributes, string name, int first, int second)
    {
        var key = new Guid(name);
        Check(((delegate* unmanaged[Stdcall]<nint, Guid*, long, int>)Method(attributes, 22))(attributes, &key, (long)first << 32 | (uint)second));
    }

    private static void Set(nint attributes, string name, Guid value)
    {
        var key = new Guid(name);
        Check(((delegate* unmanaged[Stdcall]<nint, Guid*, Guid*, int>)Method(attributes, 24))(attributes, &key, &value));
    }

    private static void Release(ref nint pointer)
    {
        if (pointer != 0) Marshal.Release(pointer);
        pointer = 0;
    }

    private static void Check(int result) => Marshal.ThrowExceptionForHR(result, -1);

    [ComVisible(true)]
    private sealed class Received(Action<byte[], long, bool> received) : ISampleGrabberSinkCallback
    {
        private byte[] _configuration = [];

        public void OnClockStart(long time, long offset) { }
        public void OnClockStop(long time) { }
        public void OnClockPause(long time) { }
        public void OnClockRestart(long time) { }
        public void OnClockSetRate(long time, float rate) { }
        public void OnSetPresentationClock(nint clock) { }
        public void OnShutdown() { }

        public void OnProcessSample(ref Guid type, int flags, long time, long duration, nint data, int size)
        {
            var frame = new byte[size];
            Marshal.Copy(data, frame, 0, size);
            // The mark at the start of a picture says nothing, and some decoders expect the configuration first.
            if (frame is [0, 0, 0, 1, 9, _, 0, ..]) frame = frame[6..];
            var (isKey, configuration) = Look(frame);
            if (configuration.Length > 0) _configuration = configuration;
            // A decoder can only start with the configuration.
            else if (isKey) frame = [.. _configuration, .. frame];
            received(frame, time, isKey);
        }

        /// <summary>Whether a picture is complete in itself, and the SPS and PPS in front of it.</summary>
        private static (bool IsKey, byte[] Configuration) Look(byte[] frame)
        {
            var (start, end) = (-1, -1);
            for (var i = 0; i + 3 < frame.Length; i++)
            {
                if (frame[i] != 0 || frame[i + 1] != 0 || frame[i + 2] != 1) continue;
                var type = frame[i + 3] & 0x1F;
                var begin = i > 0 && frame[i - 1] == 0 ? i - 1 : i;
                if (type is 7 or 8 && start < 0) start = begin;
                if (type is not (7 or 8) && start >= 0 && end < 0) end = begin;
                if (type is 1 or 5) return (type == 5, start >= 0 ? frame[start..(end < 0 ? begin : end)] : []);
                i += 3;
            }
            return (false, []);
        }
    }

    [ComImport, Guid("8c7b80bf-ee42-4b59-b1df-55668e1bdca8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ISampleGrabberSinkCallback
    {
        void OnClockStart(long time, long offset);
        void OnClockStop(long time);
        void OnClockPause(long time);
        void OnClockRestart(long time);
        void OnClockSetRate(long time, float rate);
        void OnSetPresentationClock(nint clock);
        void OnProcessSample(ref Guid type, int flags, long time, long duration, nint data, int size);
        void OnShutdown();
    }

    [DllImport("mfplat.dll", ExactSpelling = true)] private static extern int MFStartup(int version, int flags);
    [DllImport("mfplat.dll", ExactSpelling = true)] private static extern int MFCreateAttributes(nint* attributes, int size);
    [DllImport("mfplat.dll", ExactSpelling = true)] private static extern int MFCreateMediaType(nint* type);
    [DllImport("mfplat.dll", ExactSpelling = true)] private static extern int MFCreateSample(nint* sample);
    [DllImport("mfplat.dll", ExactSpelling = true)] private static extern int MFCreateMemoryBuffer(int length, nint* buffer);
    [DllImport("mf.dll", ExactSpelling = true)] private static extern int MFCreateSampleGrabberSinkActivate(nint type, nint callback, nint* activate);
    [DllImport("mfreadwrite.dll", ExactSpelling = true)] private static extern int MFCreateSinkWriterFromMediaSink(nint sink, nint attributes, nint* writer);
    [DllImport("mfreadwrite.dll", ExactSpelling = true)] private static extern int MFCreateSinkWriterFromURL(char* url, nint stream, nint attributes, nint* writer);
}
