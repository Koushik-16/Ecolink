using System.Collections.Concurrent;
using Windows.Media.Core;
using Windows.Media.MediaProperties;

namespace EcoLink.App.Services;

/// <summary>The video formats of live streams that Windows can decode on this PC.</summary>
internal static class VideoFormats
{
    public const string H264 = "video/avc", Hevc = "video/hevc", Av1 = "video/av01", Vp9 = "video/x-vnd.on2.vp9";
    /// <summary>MFVideoFormat_AV1. Windows.Media has no name for it.</summary>
    private const string Av1Subtype = "{31305641-0000-0010-8000-00AA00389B71}";

    /// <summary>
    /// Best first. HEVC needs about a third less data than H.264, and nearly every device encodes it in hardware.
    /// AV1 and VP9 come last, because most devices encode them slowly in software.
    /// </summary>
    private static readonly (string Mime, string Name, string Subtype)[] All =
    [
        (Hevc, "HEVC (H.265)", CodecSubtypes.VideoFormatHevc),
        (H264, "H.264", CodecSubtypes.VideoFormatH264),
        (Av1, "AV1", Av1Subtype),
        (Vp9, "VP9", CodecSubtypes.VideoFormatVP90),
    ];

    private static readonly ConcurrentDictionary<string, bool> Decodable = new();

    /// <summary>Some decoders are extensions from the Microsoft Store that the user can add or remove.</summary>
    public static async Task FindAsync()
    {
        try
        {
            var query = new CodecQuery();
            foreach (var (mime, _, subtype) in All)
            {
                Decodable[mime] = (await query.FindAllAsync(CodecKind.Video, CodecCategory.Decoder, subtype)).Count > 0;
            }
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // Then H.264 is used, which every Windows can decode.
        }
    }

    public static IEnumerable<(string Mime, string Name)> Available =>
        All.Where(f => CanDecode(f.Mime)).Select(f => (f.Mime, f.Name));

    /// <summary>Windows found the decoder, but it failed.</summary>
    public static void Exclude(string mime) => Decodable[mime] = false;

    public static bool CanDecode(string mime) => mime == H264 || Decodable.GetValueOrDefault(mime);

    /// <param name="wanted">What the user chose, or empty.</param>
    public static string[] InOrder(string? wanted) =>
        [.. Available.Select(f => f.Mime).OrderByDescending(m => m == wanted)];

    public static VideoEncodingProperties Describe(string mime, uint width, uint height)
    {
        var format = mime switch
        {
            Hevc => VideoEncodingProperties.CreateHevc(),
            Vp9 => VideoEncodingProperties.CreateVp9(),
            Av1 => new VideoEncodingProperties { Subtype = Av1Subtype },
            _ => VideoEncodingProperties.CreateH264(),
        };
        (format.Width, format.Height) = (width, height);
        return format;
    }

    /// <summary>
    /// Android puts a description in front of key frames. H.264 and HEVC need it, but for AV1 and VP9 it is one for
    /// files, which a decoder does not understand.
    /// </summary>
    public static byte[] Clean(string mime, byte[] frame)
    {
        // An av1C box starts with 0x81, which cannot start a frame.
        if (mime == Av1 && frame is [0x81, _, _, _, _, ..]) return frame[4..];
        if (mime != Vp9) return frame;
        // CodecPrivate of VP9: entries of an id from 1 to 4, the length 1 and a value. A frame starts with the bits 10.
        var start = 0;
        while (start + 3 < frame.Length && frame[start] is >= 1 and <= 4 && frame[start + 1] == 1) start += 3;
        return start == 0 ? frame : frame[start..];
    }
}
