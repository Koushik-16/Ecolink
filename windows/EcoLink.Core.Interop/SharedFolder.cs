namespace EcoLink.Core;

/// <summary>Lets paired devices look through the download folder and take files from it.</summary>
internal sealed class SharedFolder(string root) : FileProvider
{
    private readonly string _root = Path.TrimEndingDirectorySeparator(Path.GetFullPath(root));

    public FolderPage List(string folder, uint offset, uint limit) => Guard(() =>
    {
        var entries = new DirectoryInfo(Resolve(folder)).EnumerateFileSystemInfos()
            .Where(IsShown)
            .OrderByDescending(e => e is DirectoryInfo)
            .ThenBy(e => e.Name, StringComparer.CurrentCultureIgnoreCase)
            .Skip((int)Math.Min(offset, int.MaxValue))
            .Take((int)limit + 1)
            .ToList();
        var page = entries.Take((int)limit).Select(e => new FileEntry(
            Path.GetRelativePath(_root, e.FullName).Replace('\\', '/'),
            e.Name,
            e is DirectoryInfo,
            e is FileInfo file ? (ulong)file.Length : 0,
            ToUnixMs(e.LastWriteTimeUtc),
            ""));
        return new FolderPage(page.ToArray(), entries.Count > limit);
    });

    public byte[] Thumbnail(string id, uint size) => throw new FileProviderException.Unsupported();

    public FileSource Open(string id) => Guard(() =>
    {
        var file = new FileInfo(Resolve(id));
        if (!file.Exists || !IsShown(file)) throw new FileProviderException.NotFound();
        return new FileSource(new FileHandle.Path(file.FullName), file.Name, ToUnixMs(file.LastWriteTimeUtc));
    });

    public byte[] Read(string id, ulong offset, uint length) => Guard(() =>
    {
        var path = Resolve(id);
        if (!IsShown(new FileInfo(path))) throw new FileProviderException.NotFound();
        using var file = File.OpenHandle(path, options: FileOptions.RandomAccess);
        var left = RandomAccess.GetLength(file) - (long)Math.Min(offset, long.MaxValue);
        var part = new byte[Math.Clamp(left, 0, length)];
        var read = 0;
        while (read < part.Length && RandomAccess.Read(file, part.AsSpan(read), (long)offset + read) is > 0 and var more) read += more;
        return read == part.Length ? part : part[..read];
    });

    public void Delete(string id) => throw new FileProviderException.NotAllowed();

    /// <summary>Ids come from other devices, so they must not lead out of the folder.</summary>
    private string Resolve(string id)
    {
        var path = Path.GetFullPath(Path.Combine(_root, id));
        var inside = path.Equals(_root, StringComparison.OrdinalIgnoreCase)
            || path.StartsWith(_root + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
        if (!inside) throw new FileProviderException.NotAllowed();
        // A link inside the folder could still point anywhere.
        for (var part = path; part.Length > _root.Length; part = Path.GetDirectoryName(part)!)
        {
            if (File.Exists(part) || Directory.Exists(part))
            {
                if (File.GetAttributes(part).HasFlag(FileAttributes.ReparsePoint)) throw new FileProviderException.NotAllowed();
            }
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
            throw new FileProviderException.Failed(e.Message);
        }
    }
}
