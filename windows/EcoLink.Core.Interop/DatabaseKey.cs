using System.Security.Cryptography;

namespace EcoLink.Core;

/// <summary>
/// The random key of the local database. How it is protected on disk depends on the system, see <c>Wrap</c>.
/// </summary>
public static partial class DatabaseKey
{
    /// <summary>Returns the saved key, or creates one if the file does not exist.</summary>
    /// <exception cref="CryptographicException">The saved key can no longer be unwrapped.</exception>
    public static byte[] LoadOrCreate(string path) => LoadOrCreate(path, DefaultName);

    /// <summary>
    /// Moves the database and its key into a new folder, both or neither: one is worthless without the other.
    /// </summary>
    /// <exception cref="IOException">A file is still in use. Nothing was moved.</exception>
    public static string MoveToBackup(string directory)
    {
        var backup = Path.Combine(directory, $"backup-{DateTime.Now:yyyyMMdd-HHmmss}");
        Directory.CreateDirectory(backup);
        var moved = new List<(string From, string To)>();
        try
        {
            foreach (var name in new[] { "ecolink.db", "ecolink.db-wal", "ecolink.db-shm", "db.key" })
            {
                var (from, to) = (Path.Combine(directory, name), Path.Combine(backup, name));
                if (!File.Exists(from)) continue;
                File.Move(from, to);
                moved.Add((from, to));
            }
            return backup;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            foreach (var (from, to) in moved) File.Move(to, from);
            Directory.Delete(backup);
            throw;
        }
    }

    internal static byte[] LoadOrCreate(string path, string name)
    {
        if (File.Exists(path))
        {
            var saved = File.ReadAllBytes(path);
            return saved.Length < 2 ? throw new CryptographicException("The key file is damaged.") : Unwrap(saved, name);
        }
        var key = RandomNumberGenerator.GetBytes(32);
        // Written under another name first, so a crash cannot leave half a key behind.
        var temporary = path + ".new";
        WritePrivate(temporary, Wrap(key, name));
        File.Move(temporary, path);
        return key;
    }
}
