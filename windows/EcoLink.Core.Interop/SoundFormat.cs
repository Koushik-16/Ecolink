using System.Buffers.Binary;
using Concentus;
using Concentus.Enums;

namespace EcoLink.Core;

/// <summary>How live sound travels between devices.</summary>
/// <param name="Codec">One of <see cref="Playable"/>.</param>
public sealed record SoundFormat(string Codec, int Rate, int Channels)
{
    public const string Raw16 = "audio/raw", Raw24 = "audio/raw24", Opus = "audio/opus";
    public const int UsualRate = 48_000, BestRate = 96_000;

    /// <summary>What this PC can play, best first.</summary>
    public static readonly string[] Playable = [Raw24, Raw16, Opus];

    /// <summary>For the list of features.</summary>
    public static readonly string[] Features = ["opus", "hires_audio"];

    /// <summary>Asks for the best sound the way allows.</summary>
    public static StreamOptions Wanted { get; } = new(Playable, 0, 0, 0, null, BestRate);

    /// <param name="wanted">What the receiver asked for, or null if the sound starts here.</param>
    /// <param name="bestRate">More than the source has would only cost data.</param>
    public static SoundFormat For(Device device, StreamOptions? wanted, int channels, int bestRate)
    {
        if (device.IsOnBluetooth) return new(Opus, UsualRate, channels);
        var hasRaw24 = wanted is null ? device.Features.Contains("hires_audio") : wanted.Codecs.Contains(Raw24);
        if (!hasRaw24) return new(Raw16, UsualRate, channels);
        var most = wanted is { MaxSampleRate: > 0 } ? (int)Math.Min(wanted.MaxSampleRate, BestRate) : BestRate;
        return new(Raw24, Math.Min(bestRate, most) >= BestRate ? BestRate : UsualRate, channels);
    }

    /// <summary>Null if this PC does not know it. What arrives comes from another device, so nothing is taken for granted.</summary>
    public static SoundFormat? From(StreamInfo info) =>
        Playable.Contains(info.Codec) && info.SampleRate is >= 8000 and <= 192_000 && info.Channels is 1 or 2
        && (info.Codec != Opus || info.SampleRate == UsualRate)
            ? new(info.Codec, (int)info.SampleRate, (int)info.Channels)
            : null;

    public StreamInfo ToInfo() => new(Codec, 0, 0, (uint)Rate, (uint)Channels, 0);

    public string Description => Codec switch
    {
        Opus => "Compressed for Bluetooth",
        Raw24 => $"High resolution, 24 bit, {Rate / 1000} kHz",
        _ => $"Uncompressed, 16 bit, {Rate / 1000} kHz",
    };

    /// <summary>10 ms, or the 20 ms that Opus needs, in samples of all channels.</summary>
    public int BlockSamples => Rate / (Codec == Opus ? 50 : 100) * Channels;
}

/// <summary>Makes packets from samples between -1 and 1. The channels follow each other.</summary>
public sealed class SoundEncoder : IDisposable
{
    private const int BluetoothBitsPerChannel = 64_000;
    private readonly SoundFormat _format;
    private readonly float[] _block;
    private readonly IOpusEncoder? _opus;
    private readonly byte[] _packet = new byte[1500];
    private int _filled;
    private long _blocks;

    public SoundEncoder(SoundFormat format)
    {
        _format = format;
        _block = new float[format.BlockSamples];
        if (format.Codec != SoundFormat.Opus) return;
        _opus = OpusCodecFactory.CreateEncoder(format.Rate, format.Channels, OpusApplication.OPUS_APPLICATION_AUDIO);
        (_opus.Bitrate, _opus.Complexity) = (BluetoothBitsPerChannel * format.Channels, 5);
    }

    /// <param name="send">Gets each full packet. Returns false to stop.</param>
    public bool Add(ReadOnlySpan<float> samples, Func<MediaFrame, bool> send)
    {
        while (samples.Length > 0)
        {
            var count = Math.Min(samples.Length, _block.Length - _filled);
            samples[..count].CopyTo(_block.AsSpan(_filled));
            samples = samples[count..];
            _filled += count;
            if (_filled < _block.Length) return true;
            _filled = 0;
            var time = _blocks++ * (_block.Length / _format.Channels) * 1_000_000 / _format.Rate;
            if (!send(new MediaFrame(Encode(), time, true))) return false;
        }
        return true;
    }

    private byte[] Encode()
    {
        if (_opus is not null)
        {
            var length = _opus.Encode(_block, _block.Length / _format.Channels, _packet, _packet.Length);
            return _packet[..length];
        }
        if (_format.Codec == SoundFormat.Raw16)
        {
            var data = new byte[_block.Length * 2];
            for (var i = 0; i < _block.Length; i++) BinaryPrimitives.WriteInt16LittleEndian(data.AsSpan(i * 2), (short)Whole(_block[i], short.MaxValue));
            return data;
        }
        var wide = new byte[_block.Length * 3];
        for (var i = 0; i < _block.Length; i++)
        {
            var value = Whole(_block[i], 0x7FFFFF);
            (wide[i * 3], wide[i * 3 + 1], wide[i * 3 + 2]) = ((byte)value, (byte)(value >> 8), (byte)(value >> 16));
        }
        return wide;
    }

    private static int Whole(float sample, int most) => float.IsFinite(sample) ? (int)MathF.Round(Math.Clamp(sample, -1, 1) * most) : 0;

    public void Dispose() => _opus?.Dispose();
}

/// <summary>Makes samples between -1 and 1 from the packets of a device.</summary>
public sealed class SoundDecoder : IDisposable
{
    /// <summary>The longest packet that Opus knows.</summary>
    private const int LongestMs = 120;
    private readonly SoundFormat _format;
    private readonly IOpusDecoder? _opus;
    private float[] _samples;

    public SoundDecoder(SoundFormat format)
    {
        _format = format;
        _samples = new float[format.Rate * format.Channels * LongestMs / 1000];
        if (format.Codec == SoundFormat.Opus) _opus = OpusCodecFactory.CreateDecoder(format.Rate, format.Channels);
    }

    /// <summary>Valid until the next call. Empty if the packet is damaged.</summary>
    public ReadOnlySpan<float> Decode(byte[] packet)
    {
        if (_opus is not null)
        {
            try
            {
                return _samples.AsSpan(0, _opus.Decode(packet, _samples, _samples.Length / _format.Channels, false) * _format.Channels);
            }
            catch (Exception e) when (e is OpusException or ArgumentException or IndexOutOfRangeException)
            {
                return [];
            }
        }
        var size = _format.Codec == SoundFormat.Raw16 ? 2 : 3;
        // A part of a sample would turn everything after it into noise.
        var count = packet.Length / (size * _format.Channels) * _format.Channels;
        if (_samples.Length < count) _samples = new float[count];
        for (var i = 0; i < count; i++)
        {
            _samples[i] = size == 2
                ? BinaryPrimitives.ReadInt16LittleEndian(packet.AsSpan(i * 2)) / 32768f
                : ((packet[i * 3] | packet[i * 3 + 1] << 8 | packet[i * 3 + 2] << 16) << 8 >> 8) / 8388608f;
        }
        return _samples.AsSpan(0, count);
    }

    public void Dispose() => _opus?.Dispose();
}
