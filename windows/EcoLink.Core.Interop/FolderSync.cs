using System.Collections.ObjectModel;
using System.Text;
using System.Text.Json;
using CommunityToolkit.Mvvm.ComponentModel;

namespace EcoLink.Core;

/// <summary>A folder whose new and changed files are copied automatically, in one direction.</summary>
public sealed partial class SyncedFolder : ObservableObject
{
    internal SyncedFolder(string id, string deviceId, string deviceName, string remoteId, string name, string localPath, bool toDevice)
    {
        Id = id;
        DeviceId = deviceId;
        DeviceName = deviceName;
        RemoteId = remoteId;
        Name = name;
        LocalPath = localPath;
        ToDevice = toDevice;
        Status = $"Waiting for {deviceName}";
    }

    public string Id { get; }
    public string DeviceId { get; }
    public string DeviceName { get; }
    /// <summary>The folder on the device. Empty when files go to the device.</summary>
    public string RemoteId { get; }
    public string Name { get; }
    public string LocalPath { get; }
    public bool ToDevice { get; }
    public string Direction => ToDevice ? $"From this PC to {DeviceName}" : $"From {DeviceName} to this PC";

    [ObservableProperty]
    public partial string Status { get; internal set; }

    [ObservableProperty]
    public partial bool IsRunning { get; internal set; }

    internal int Copied { get; set; }
    internal int Failed { get; set; }
    /// <summary>What has been copied, by the id of the remote file or the relative path of a local one.</summary>
    internal Dictionary<string, SyncedFile> Files { get; set; } = [];
    /// <summary>Everything was copied once, so a quick check of the newest files is enough.</summary>
    internal bool IsComplete { get; set; }
    /// <summary>Stopped by the user of the device; not asked for again until a restart.</summary>
    internal HashSet<string> Refused { get; } = [];
    internal CancellationTokenSource? Run { get; set; }
    internal bool RunAgain { get; set; }
    internal DateTime SavedAt { get; set; }
    internal DateTime CheckedAt { get; set; }
}

/// <param name="Path">The copy on this PC. Empty when the file went to a device.</param>
/// <param name="CopyMs">When the copy was changed last, to notice changes on this PC.</param>
internal sealed record SyncedFile(ulong Size, long ModifiedMs, string Path = "", long CopyMs = 0);

/// <summary>
/// Keeps chosen folders in step: new and changed files are copied, nothing is ever deleted, and a file
/// that was changed on both sides is kept twice. Use it from the UI thread only.
/// </summary>
public sealed class FolderSync
{
    private const string Setting = "synced_folders";
    private const uint PageSize = 500;
    private const int MaxDepth = 32;
    /// <summary>A broken device could list files without end.</summary>
    private const int MaxEntries = 500_000;
    private const int Parallel = 4;
    /// <summary>Between checks for new files while a device is connected.</summary>
    private static readonly TimeSpan CheckInterval = TimeSpan.FromMinutes(2);
    /// <summary>Looking through all subfolders of a phone costs battery.</summary>
    private static readonly TimeSpan DeepCheckInterval = TimeSpan.FromMinutes(10);
    /// <summary>A file that does not move for so long is asked for again.</summary>
    private static readonly TimeSpan Patience = TimeSpan.FromMinutes(2);
    /// <summary>A file changed so recently may still be written.</summary>
    private static readonly TimeSpan SettleTime = TimeSpan.FromSeconds(3);
    /// <summary>These list the newest files first.</summary>
    private static readonly HashSet<string> NewestFirst = ["images", "videos", "audio"];

    private readonly DeviceHub _hub;
    private readonly Action<Action> _dispatch;
    /// <summary>Files on their way here, by device and name.</summary>
    private readonly Dictionary<(string Device, string Name), Copy> _incoming = [];
    private readonly Dictionary<string, Copy> _outgoing = [];
    private Timer? _timer;

    internal FolderSync(DeviceHub hub, Action<Action> dispatch)
    {
        _hub = hub;
        _dispatch = dispatch;
        foreach (var folder in Load()) Folders.Add(folder);
        hub.Connected += device =>
        {
            foreach (var folder in Folders.Where(f => f.DeviceId == device.Id).ToList()) _ = RunAsync(folder, full: true);
        };
        hub.Removed += device =>
        {
            foreach (var folder in Folders.Where(f => f.DeviceId == device.Id).ToList()) Remove(folder);
        };
    }

    public ObservableCollection<SyncedFolder> Folders { get; } = [];
    public bool IsBusy => Folders.Any(f => f.IsRunning);
    public event Action? Changed;

    /// <summary>Why these two folders cannot be synced, or null.</summary>
    public string? FindProblem(Device device, bool toDevice, string remoteId, string localPath)
    {
        if (!Path.IsPathFullyQualified(localPath) || Path.GetFileName(Path.TrimEndingDirectorySeparator(localPath)).Length == 0)
        {
            return "Choose a folder, not a whole drive.";
        }
        foreach (var other in Folders.Where(f => f.DeviceId == device.Id && Overlap(f.LocalPath, localPath)))
        {
            // The files would go back and forth and multiply.
            if (other.ToDevice != toDevice) return $"This folder is already synced in the other direction with {device.Name}.";
            if (toDevice || other.RemoteId == remoteId) return "This folder is already synced.";
        }
        return null;
    }

    public SyncedFolder AddFromDevice(Device device, string remoteId, string name, string localPath) =>
        Add(new SyncedFolder(NewId(), device.Id, device.Name, remoteId, name, Path.GetFullPath(localPath), toDevice: false));

    /// <summary>The files arrive in a folder with the same name, where the device saves received files.</summary>
    public SyncedFolder AddToDevice(Device device, string localPath)
    {
        var path = Path.TrimEndingDirectorySeparator(Path.GetFullPath(localPath));
        return Add(new SyncedFolder(NewId(), device.Id, device.Name, "", Path.GetFileName(path), path, toDevice: true));
    }

    /// <summary>Ends the syncing. All files stay where they are.</summary>
    public void Remove(SyncedFolder folder)
    {
        if (!Folders.Remove(folder)) return;
        folder.Run?.Cancel();
        foreach (var copy in _outgoing.Values.Concat(_incoming.Values).Where(c => c.Folder == folder).ToList())
        {
            if (copy.TransferId is { } id) _hub.CancelTransfer(id);
            Finish(copy);
        }
        _hub.SetSetting(FilesSetting(folder), "");
        SaveFolders();
        Changed?.Invoke();
    }

    public void CheckNow(SyncedFolder folder) => _ = RunAsync(folder, full: true);

    internal void Start() =>
        _timer = new Timer(_ => _dispatch(OnTick), null, CheckInterval, CheckInterval);

    /// <summary>The core forgets its transfers now; the next check finds what is missing.</summary>
    internal void Stop()
    {
        _timer?.Dispose();
        _timer = null;
        foreach (var copy in _outgoing.Values.Concat(_incoming.Values).ToList()) Finish(copy);
        foreach (var folder in Folders)
        {
            folder.Run?.Cancel();
            SaveFiles(folder);
        }
    }

    internal void OnOffline(Device device)
    {
        foreach (var folder in Folders.Where(f => f.DeviceId == device.Id))
        {
            folder.Run?.Cancel();
            folder.Status = $"Waiting for {folder.DeviceName}";
        }
    }

    internal void OnTick()
    {
        if (_timer is null) return;
        var late = DateTime.UtcNow - Patience;
        foreach (var copy in _incoming.Values.Where(c => c.LastSign < late).ToList())
        {
            copy.Folder.Failed++;
            Finish(copy);
        }
        foreach (var folder in Folders.Where(f => _hub.Find(f.DeviceId) is { IsConnected: true }).ToList())
        {
            var isQuick = folder.ToDevice || NewestFirst.Contains(folder.RemoteId);
            if (isQuick || DateTime.UtcNow - folder.CheckedAt >= DeepCheckInterval) _ = RunAsync(folder, full: false);
        }
    }

    /// <summary>Returns true if the transfer belongs to a synced folder.</summary>
    internal bool Handle(Transfer change)
    {
        Copy? copy;
        if (change.Outgoing)
        {
            if (!_outgoing.TryGetValue(change.Id, out copy)) return false;
        }
        else
        {
            copy = _incoming.Values.FirstOrDefault(c => c.TransferId == change.Id);
            if (copy is null)
            {
                if (!_incoming.TryGetValue((change.DeviceId, change.Name), out copy) || copy.TransferId is not null) return false;
                if (copy.File.Size != 0 && copy.File.Size != change.Size) return false;
                copy.TransferId = change.Id;
            }
        }
        copy.LastSign = DateTime.UtcNow;
        switch (change.State)
        {
            case TransferState.Done when change.Outgoing:
                Finish(copy, copy.File);
                break;
            case TransferState.Done:
                Keep(copy, change);
                break;
            case TransferState.Cancelled:
                copy.Folder.Refused.Add(copy.Key);
                Finish(copy);
                break;
            case TransferState.Failed:
                copy.Folder.Failed++;
                Finish(copy);
                break;
        }
        return true;
    }

    // ---- Finding what is new -----------------------------------------------

    private async Task RunAsync(SyncedFolder folder, bool full)
    {
        if (folder.IsRunning)
        {
            folder.RunAgain |= full;
            return;
        }
        var device = _hub.Find(folder.DeviceId);
        if (device is not { IsConnected: true })
        {
            folder.Status = $"Waiting for {folder.DeviceName}";
            return;
        }
        if (folder.ToDevice ? !device.CanReceiveFiles : !device.CanBrowse)
        {
            folder.Status = $"{device.Name} does not allow this now.";
            return;
        }
        using var run = new CancellationTokenSource();
        folder.Run = run;
        folder.CheckedAt = DateTime.UtcNow;
        (folder.Copied, folder.Failed) = (0, 0);
        folder.IsRunning = true;
        folder.Status = "Looking for changes…";
        Changed?.Invoke();
        try
        {
            var copies = new List<Task>();
            if (folder.ToDevice) await SendNewAsync(folder, device, copies, run.Token);
            else await FetchNewAsync(folder, device, full || !folder.IsComplete, copies, run.Token);
            await Task.WhenAll(copies).WaitAsync(run.Token);
            folder.IsComplete = folder.Failed == 0;
            var time = $"{DateTime.Now:t}";
            folder.Status = folder.Failed > 0
                ? $"{Count(folder.Failed)} could not be copied. EcoLink will try again."
                : folder.Copied > 0 ? $"{Count(folder.Copied)} copied · up to date at {time}" : $"Up to date at {time}";
        }
        catch (OperationCanceledException)
        {
            folder.Status = $"Waiting for {folder.DeviceName}";
        }
        catch (CoreException e)
        {
            folder.IsComplete = false;
            folder.Status = e is CoreException.File { reason: "not_allowed" or "not_found" }
                ? $"{device.Name} does not share this folder any more."
                : $"{device.Name} did not answer. EcoLink will try again.";
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            folder.Status = $"The folder on this PC cannot be read: {e.Message}";
        }
        finally
        {
            folder.Run = null;
            folder.IsRunning = false;
        }
        if (!Folders.Contains(folder) || _timer is null) return;
        SaveFiles(folder);
        if (folder.Copied > 0) _hub.Log("synced", device, Count(folder.Copied));
        Changed?.Invoke();
        if (!folder.RunAgain) return;
        folder.RunAgain = false;
        _ = RunAsync(folder, full: true);
    }

    private static string Count(int files) => files == 1 ? "1 file" : $"{files} files";

    private async Task FetchNewAsync(SyncedFolder folder, Device device, bool full, List<Task> copies, CancellationToken stop)
    {
        var slots = new SemaphoreSlim(Parallel);
        var waiting = new Stack<(string Id, string Path, int Depth)>([(folder.RemoteId, "", 0)]);
        var seen = 0;
        while (seen < MaxEntries && waiting.TryPop(out var current))
        {
            for (uint offset = 0; ;)
            {
                var page = await _hub.BrowseAsync(device, current.Id, offset, PageSize);
                stop.ThrowIfCancellationRequested();
                var foundNew = false;
                foreach (var entry in page.Entries)
                {
                    if (entry.IsFolder)
                    {
                        if (current.Depth < MaxDepth) waiting.Push((entry.Id, Path.Combine(current.Path, SafeName(entry.Name)), current.Depth + 1));
                        continue;
                    }
                    if (folder.Refused.Contains(entry.Id)) continue;
                    if (folder.Files.TryGetValue(entry.Id, out var known) && known.Size == entry.Size && known.ModifiedMs == entry.ModifiedMs) continue;
                    foundNew = true;
                    await slots.WaitAsync(stop);
                    copies.Add(FetchAsync(folder, device, entry, current.Path, slots));
                }
                if (!page.HasMore || page.Entries.Length == 0 || (seen += page.Entries.Length) >= MaxEntries) break;
                if (!full && !foundNew && NewestFirst.Contains(current.Id)) break;
                offset += (uint)page.Entries.Length;
            }
        }
    }

    private async Task FetchAsync(SyncedFolder folder, Device device, FileEntry entry, string path, SemaphoreSlim slots)
    {
        try
        {
            var name = SafeName(entry.Name);
            var file = new SyncedFile(entry.Size, entry.ModifiedMs, Path.Combine(path, name));
            if (!folder.Files.ContainsKey(entry.Id))
            {
                // Copied earlier, before this folder was removed and added again.
                var there = await Task.Run(() => Describe(Path.Combine(folder.LocalPath, file.Path)));
                if (there is { } info && info.Size == file.Size && IsSameTime(info.ModifiedMs, file.ModifiedMs))
                {
                    folder.Files[entry.Id] = file with { CopyMs = info.ModifiedMs };
                    return;
                }
            }
            while (_incoming.TryGetValue((device.Id, name), out var other))
            {
                await other.Finished.Task;
                if (!Folders.Contains(folder) || (other.Folder == folder && other.Key == entry.Id)) return;
            }
            var copy = new Copy(folder, entry.Id, file) { Slot = (device.Id, name) };
            _incoming[copy.Slot] = copy;
            try
            {
                await _hub.FetchAsync(device, entry.Id);
            }
            catch (CoreException)
            {
                if (!copy.Finished.Task.IsCompleted) folder.Failed++;
                Finish(copy);
            }
            await copy.Finished.Task;
        }
        finally
        {
            slots.Release();
        }
    }

    private async Task SendNewAsync(SyncedFolder folder, Device device, List<Task> copies, CancellationToken stop)
    {
        var slots = new SemaphoreSlim(Parallel);
        var files = await Task.Run(() => Scan(folder.LocalPath), stop);
        foreach (var file in files)
        {
            var key = file.Path;
            if (folder.Refused.Contains(key)) continue;
            if (folder.Files.TryGetValue(key, out var known) && known.Size == file.Size && known.ModifiedMs == file.ModifiedMs) continue;
            if (_outgoing.Values.FirstOrDefault(c => c.Folder == folder && c.Key == key) is { } running)
            {
                copies.Add(running.Finished.Task);
                continue;
            }
            await slots.WaitAsync(stop);
            var copy = new Copy(folder, key, file with { Path = "" });
            try
            {
                var source = new FileSource(new FileHandle.Path(Path.Combine(folder.LocalPath, key)), $"{folder.Name}/{key.Replace('\\', '/')}", file.ModifiedMs);
                copy.TransferId = _hub.SendFile(device.Id, source);
            }
            catch (CoreException)
            {
                // Deleted meanwhile, or open in another program.
                folder.Failed++;
                slots.Release();
                continue;
            }
            _outgoing[copy.TransferId] = copy;
            copies.Add(copy.Finished.Task);
            _ = copy.Finished.Task.ContinueWith(_ => slots.Release(), TaskScheduler.Default);
        }
    }

    private static List<SyncedFile> Scan(string root)
    {
        var options = new EnumerationOptions
        {
            RecurseSubdirectories = true,
            IgnoreInaccessible = true,
            AttributesToSkip = FileAttributes.Hidden | FileAttributes.System | FileAttributes.ReparsePoint,
        };
        var settled = DateTime.UtcNow - SettleTime;
        return new DirectoryInfo(root).EnumerateFiles("*", options)
            .Where(f => !f.Name.StartsWith('.') && f.LastWriteTimeUtc < settled)
            .Select(f => new SyncedFile((ulong)f.Length, ToUnixMs(f.LastWriteTimeUtc), Path.GetRelativePath(root, f.FullName)))
            .ToList();
    }

    // ---- Files that have arrived -------------------------------------------

    /// <summary>Moves a received file from the download folder to its place.</summary>
    private async void Keep(Copy copy, Transfer change)
    {
        var folder = copy.Folder;
        folder.Files.TryGetValue(copy.Key, out var before);
        try
        {
            var path = await Task.Run(() =>
            {
                ReceivedFile.Mark(change.Path!);
                return Place(change.Path!, folder.LocalPath, copy.File.Path, before, folder.DeviceName);
            });
            var info = Describe(Path.Combine(folder.LocalPath, path));
            Finish(copy, copy.File with { Path = path, CopyMs = info?.ModifiedMs ?? 0 });
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // It stays in the download folder.
            folder.Failed++;
            Finish(copy);
        }
    }

    /// <summary>Returns the relative path. Replaces only a copy that nobody has changed since.</summary>
    internal static string Place(string received, string root, string wanted, SyncedFile? before, string deviceName)
    {
        var relative = before?.Path is { Length: > 0 } old ? old : wanted;
        var target = Path.Combine(root, relative);
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        var there = Describe(target);
        if (there is { } info && before is not null && info.Size == before.Size && IsSameTime(info.ModifiedMs, before.CopyMs))
        {
            File.Move(received, target, overwrite: true);
            return relative;
        }
        var stem = Path.Combine(Path.GetDirectoryName(target)!, Path.GetFileNameWithoutExtension(target));
        if (there is not null && before is not null) stem += $" (from {SafeName(deviceName)})";
        var extension = Path.GetExtension(target);
        for (var number = 1; ; number++)
        {
            var free = number == 1 ? stem + extension : $"{stem} ({number}){extension}";
            if (File.Exists(free) || Directory.Exists(free)) continue;
            try
            {
                File.Move(received, free);
                return Path.GetRelativePath(root, free);
            }
            catch (IOException) when (File.Exists(free) && File.Exists(received))
            {
                // Another file has just taken the name.
            }
        }
    }

    private static (ulong Size, long ModifiedMs)? Describe(string path)
    {
        var file = new FileInfo(path);
        return file.Exists ? ((ulong)file.Length, ToUnixMs(file.LastWriteTimeUtc)) : null;
    }

    /// <summary>Memory cards and network drives keep times only to two seconds.</summary>
    private static bool IsSameTime(long one, long other) => Math.Abs(one - other) <= 2000;

    private static long ToUnixMs(DateTime utc) => new DateTimeOffset(utc).ToUnixTimeMilliseconds();

    /// <summary>Must give the same names as the core, which reports received files with them.</summary>
    public static string SafeName(string name)
    {
        var clean = name.Split('/', '\\')
            .Select(part => string.Concat(part.Select(c => char.IsControl(c) || TurnsText(c) || "<>:\"|?*".Contains(c) ? '_' : c)).TrimEnd('.', ' ').TrimStart('.', ' '))
            .LastOrDefault(part => part.Length > 0) ?? "file";
        var stem = clean.Split('.')[0].TrimEnd().ToUpperInvariant();
        var reserved = stem is "CON" or "PRN" or "AUX" or "NUL" or "CONIN$" or "CONOUT$"
            || (stem.Length == 4 && (stem.StartsWith("COM") || stem.StartsWith("LPT")) && (char.IsAsciiDigit(stem[3]) || stem[3] is '¹' or '²' or '³'));
        var result = Shorten(clean);
        return reserved ? $"_{result}" : result;
    }

    /// <summary>These change the direction of the text, so that "fdp.exe" can look like "exe.pdf".</summary>
    private static bool TurnsText(char c) => c is >= '\u202A' and <= '\u202E' or >= '\u2066' and <= '\u2069';

    private static string Shorten(string name)
    {
        const int max = 200;
        if (Encoding.UTF8.GetByteCount(name) <= max) return name;
        var dot = name.LastIndexOf('.');
        var extension = dot >= 0 && Encoding.UTF8.GetByteCount(name.AsSpan(dot + 1)) <= 16 ? name[dot..] : "";
        var stem = extension.Length > 0 ? name[..dot] : name;
        var start = new StringBuilder();
        var left = max - Encoding.UTF8.GetByteCount(extension);
        foreach (var rune in stem.EnumerateRunes())
        {
            left -= rune.Utf8SequenceLength;
            if (left < 0) break;
            start.Append(rune);
        }
        return $"{start}{extension}";
    }

    private void Finish(Copy copy, SyncedFile? result = null)
    {
        if (copy.TransferId is { } id && _outgoing.GetValueOrDefault(id) == copy) _outgoing.Remove(id);
        if (_incoming.GetValueOrDefault(copy.Slot) == copy) _incoming.Remove(copy.Slot);
        if (result is not null && copy.Finished.Task is { IsCompleted: false })
        {
            var folder = copy.Folder;
            folder.Files[copy.Key] = result;
            folder.Copied++;
            if (folder.IsRunning) folder.Status = $"{Count(folder.Copied)} copied…";
            if (DateTime.UtcNow - folder.SavedAt > TimeSpan.FromSeconds(30)) SaveFiles(folder);
        }
        copy.Finished.TrySetResult();
    }

    /// <summary>One file on its way.</summary>
    private sealed class Copy(SyncedFolder folder, string key, SyncedFile file)
    {
        public SyncedFolder Folder => folder;
        public string Key => key;
        public SyncedFile File => file;
        public (string Device, string Name) Slot { get; init; } = ("", "");
        public string? TransferId { get; set; }
        public DateTime LastSign { get; set; } = DateTime.UtcNow;
        public TaskCompletionSource Finished { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }

    // ---- Storage -----------------------------------------------------------

    private static string NewId() => Guid.NewGuid().ToString("N");

    private static bool Overlap(string one, string other)
    {
        static string Full(string path) => Path.TrimEndingDirectorySeparator(Path.GetFullPath(path)) + Path.DirectorySeparatorChar;
        var (a, b) = (Full(one), Full(other));
        return a.StartsWith(b, StringComparison.OrdinalIgnoreCase) || b.StartsWith(a, StringComparison.OrdinalIgnoreCase);
    }

    private SyncedFolder Add(SyncedFolder folder)
    {
        Folders.Add(folder);
        SaveFolders();
        _ = RunAsync(folder, full: true);
        return folder;
    }

    private sealed record Saved(string Id, string DeviceId, string DeviceName, string RemoteId, string Name, string LocalPath, bool ToDevice);

    private static string FilesSetting(SyncedFolder folder) => $"synced_files.{folder.Id}";

    private void SaveFolders() => _hub.SetSetting(Setting, JsonSerializer.Serialize(
        Folders.Select(f => new Saved(f.Id, f.DeviceId, f.DeviceName, f.RemoteId, f.Name, f.LocalPath, f.ToDevice))));

    private void SaveFiles(SyncedFolder folder)
    {
        folder.SavedAt = DateTime.UtcNow;
        _hub.SetSetting(FilesSetting(folder), JsonSerializer.Serialize(folder.Files));
    }

    private List<SyncedFolder> Load()
    {
        var folders = Read<Saved[]>(Setting) ?? [];
        return folders.Select(s =>
        {
            var folder = new SyncedFolder(s.Id, s.DeviceId, s.DeviceName, s.RemoteId, s.Name, s.LocalPath, s.ToDevice);
            folder.Files = Read<Dictionary<string, SyncedFile>>(FilesSetting(folder)) ?? [];
            return folder;
        }).ToList();
    }

    private T? Read<T>(string setting) where T : class
    {
        try
        {
            return _hub.GetSetting(setting) is { Length: > 0 } json ? JsonSerializer.Deserialize<T>(json) : null;
        }
        catch (JsonException)
        {
            return null; // written by another version
        }
    }
}
