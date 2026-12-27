using System.Security.Cryptography;

namespace EcoLink.Core;

/// <summary>Small files next to the database. None of them grows without end.</summary>
public static class DataFiles
{
    private const long MaxLogBytes = 1024 * 1024;
    private const int MaxIcons = 300;
    private static readonly Lock LogLock = new();

    /// <summary>Adds an error to errors.log. It stays on this PC.</summary>
    public static void LogError(string directory, Exception error)
    {
        try
        {
            lock (LogLock)
            {
                Directory.CreateDirectory(directory);
                var log = Path.Combine(directory, "errors.log");
                if (new FileInfo(log) is { Exists: true, Length: > MaxLogBytes }) File.Move(log, Path.Combine(directory, "errors.old.log"), overwrite: true);
                File.AppendAllText(log, $"{DateTimeOffset.Now:u} {error}\n\n");
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // Nothing more can be done.
        }
    }

    /// <summary>Notifications of the desktop show pictures only from files. Null if it cannot be saved.</summary>
    public static string? Icon(string directory, byte[] picture)
    {
        if (picture.Length == 0) return null;
        try
        {
            var folder = Directory.CreateDirectory(Path.Combine(directory, "icons"));
            var file = Path.Combine(folder.FullName, $"{Convert.ToHexString(SHA256.HashData(picture))[..32]}.png");
            if (File.Exists(file))
            {
                File.SetLastWriteTimeUtc(file, DateTime.UtcNow);
                return file;
            }
            File.WriteAllBytes(file, picture);
            foreach (var old in folder.GetFiles("*.png").OrderByDescending(f => f.LastWriteTimeUtc).Skip(MaxIcons)) old.Delete();
            return file;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
