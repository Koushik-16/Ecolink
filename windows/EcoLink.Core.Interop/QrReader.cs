using ZXing;
using ZXing.Common;

namespace EcoLink.Core;

/// <summary>Finds a QR code in a picture of a camera.</summary>
public static class QrReader
{
    private static readonly BarcodeReaderGeneric Reader = new()
    {
        Options = new DecodingOptions { PossibleFormats = [BarcodeFormat.QR_CODE], TryHarder = true, TryInverted = true },
    };

    /// <param name="gray">One byte for each pixel, row by row without gaps.</param>
    /// <returns>Null if there is none. The text can be a secret: do not log it.</returns>
    public static string? Read(byte[] gray, int width, int height)
    {
        if (width <= 0 || height <= 0 || gray.Length < width * height) return null;
        lock (Reader) return Reader.Decode(gray, width, height, RGBLuminanceSource.BitmapFormat.Gray8)?.Text;
    }
}
