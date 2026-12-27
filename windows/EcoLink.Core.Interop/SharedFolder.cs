namespace EcoLink.Core;

/// <summary>Lets paired devices look through the download folder and take files from it.</summary>
/// <param name="isOn">Whether the user shares it at the moment. Asked on any thread.</param>
internal sealed class SharedFolder(string root, Func<bool> isOn) : FileProvider
{
    /// <summary>On Linux, "Downloads" and "downloads" are two folders.</summary>
    private static readonly StringComparison PathComparison =
        OperatingSystem.IsWindows() ? StringComparison.OrdinalIgnoreCase : StringComparison.Ordinal;
    /// <summary>More than the core ever asks for at once.</summary>
    private const uint MaxPart = 16 * 1024 * 1024, MaxPage = 10_000;
    private readonly string _root = Path.TrimEndingDirectorySeparator(Path.GetFullPath(root));

    public FolderPage List(string folder, uint offset, uint limit) => Guard(() =>
    {
        var count = (int)Math.Min(limit, MaxPage);
        var entries = new DirectoryInfo(Resolve(folder)).EnumerateFileSystemInfos()
            .Where(IsShown)
            .OrderByDescending(e => e is DirectoryInfo)
            .ThenBy(e => e.Name, StringComparer.CurrentCultureIgnoreCase)
            .Skip((int)Math.Min(offset, int.MaxValue))
            .Take(count + 1)
            .ToList();
        var page = entries.Take(count).Select(e => new FileEntry(
            Path.GetRelativePath(_root, e.FullName).Replace('\\', '/'),
            e.Name,
            e is DirectoryInfo,
            e is FileInfo file ? (ulong)file.Length : 0,
            ToUnixMs(e.LastWriteTimeUtc),
            ""));
        return new FolderPage(page.ToArray(), entries.Count > count);
    });

    public byte[] Thumbnail(string id, uint size) => throw new FileProviderException.Unsupported();

    public FileSource Open(string id) => Guard(() =>
    {
        var file = new FileInfo(Resolve(id));
        if (!file.Exists) throw new FileProviderException.NotFound();
        return new FileSource(new FileHandle.Path(file.FullName), file.Name, ToUnixMs(file.LastWriteTimeUtc));
    });

    public byte[] Read(string id, ulong offset, uint length) => Guard(() =>
    {
        using var file = File.OpenHandle(Resolve(id), options: FileOptions.RandomAccess);
        var left = RandomAccess.GetLength(file) - (long)Math.Min(offset, long.MaxValue);
        var part = new byte[Math.Clamp(left, 0, Math.Min(length, MaxPart))];
        var read = 0;
        while (read < part.Length && RandomAccess.Read(file, part.AsSpan(read), (long)offset + read) is > 0 and var more) read += more;
        return read == part.Length ? part : part[..read];
    });

    public void Delete(string id) => throw new FileProviderException.NotAllowed();

    /// <summary>Ids come from other devices, so they must not lead out of the folder.</summary>
    private string Resolve(string id)
    {
        if (!isOn()) throw new FileProviderException.NotAllowed();
        var path = Path.GetFullPath(Path.Combine(_root, id));
        var inside = path.Equals(_root, PathComparison)
            || path.StartsWith(_root + Path.DirectorySeparatorChar, PathComparison);
        // On Windows, "file:name" is a second, invisible content of a file.
        if (!inside || OperatingSystem.IsWindows() && path.AsSpan(_root.Length).Contains(':')) throw new FileProviderException.NotAllowed();
        // A link inside the folder could still point anywhere, and what is not listed cannot be guessed either.
        for (var part = path; part.Length > _root.Length; part = Path.GetDirectoryName(part)!)
        {
            FileSystemInfo entry = Directory.Exists(part) ? new DirectoryInfo(part) : new FileInfo(part);
            if (entry.Exists && !IsShown(entry)) throw new FileProviderException.NotAllowed();
        }
        return path;
    }

    private static bool IsShown(FileSystemInfo entry) =>
        (entry.Attributes & (FileAttributes.Hidden | FileAttributes.System | FileAttributes.ReparsePoint)) == 0
        && !entry.Name.StartsWith('.');

    private static long ToUnixMs(DateTime utc) => new DateTimeOffset(utc).ToUnixTimeMilliseconds();

    private static T Guard<T>(Func<T> work)
    {
        try
        {
            return work();
        }
        catch (Exception e) when (e is DirectoryNotFoundException or FileNotFoundException)
        {
            throw new FileProviderException.NotFound();
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException)
        {
            // The message of the system contains the whole path, and with it the name of the user.
            throw new FileProviderException.Failed("The file cannot be read.");
        }
    }
}
