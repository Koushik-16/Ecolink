using System.Security.Cryptography;

namespace EcoLink.Core;

/// <summary>
/// On Linux, only the user's account can read the file. A keyring would be locked when EcoLink starts with the
/// session, and many desktops have none, so the devices could not connect.
/// </summary>
public static partial class DatabaseKey
{
    private const byte Plain = 3;
    private const int ChecksumBytes = 8;
    private const string DefaultName = "";

    private static byte[] Wrap(byte[] key, string name) => [Plain, .. key, .. SHA256.HashData(key).AsSpan(0, ChecksumBytes)];

    private static byte[] Unwrap(byte[] saved, string name)
    {
        if (saved[0] == Plain && saved.Length == 1 + 32 + ChecksumBytes)
        {
            var key = saved[1..33];
            if (SHA256.HashData(key).AsSpan(0, ChecksumBytes).SequenceEqual(saved.AsSpan(33))) return key;
        }
        throw new CryptographicException("The key file is damaged.");
    }

    private static void WritePrivate(string path, byte[] wrapped)
    {
        if (OperatingSystem.IsWindows()) throw new PlatformNotSupportedException();
        File.Delete(path); // left over from a crash
        // Private from the first moment: the rights are set when the file is made.
        using var file = new FileStream(path, new FileStreamOptions
        {
            Mode = FileMode.CreateNew, Access = FileAccess.Write, UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite,
        });
        file.Write(wrapped);
        file.Flush(flushToDisk: true);
    }
}
