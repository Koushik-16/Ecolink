using System.Collections.Concurrent;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using EcoLink.Core;
using Windows.Storage;
using Windows.Storage.Provider;
using FileAttributes = System.IO.FileAttributes;

namespace EcoLink.App.Services;

/// <summary>
/// Shows the files of a device in Windows Explorer, next to OneDrive. They stay on the device; Windows gets a file
/// only when a program opens it. Nothing done in Explorer changes the device: a file deleted there comes back.
/// </summary>
internal sealed class PhoneDrive : IDisposable
{
    private const uint PartSize = 1024 * 1024;
    private const uint PageSize = 500;
    private const int MaxFiles = 20_000;
    /// <summary>Explorer reads a folder several times in a row.</summary>
    private static readonly TimeSpan Fresh = TimeSpan.FromSeconds(5);
    private static readonly Dictionary<string, PhoneDrive> Open = [];

    private readonly Device _device;
    private readonly string _root;
    private readonly long _connection;
    private readonly CloudFiles.Callback _onFolder, _onData, _onCancel; // must live as long as Windows uses them
    private readonly ConcurrentDictionary<long, bool> _cancelled = new();
    private readonly ConcurrentDictionary<string, (DateTime At, List<FileEntry> Files)> _folders = new();

    // ---- One for each device -----------------------------------------------

    private static string Setting(Device device) => $"explorer.{device.Id}";
    public static bool IsShown(Device device) => App.Hub.GetSetting(Setting(device)) == "on";

    public static string FolderOf(Device device) => Path.Combine(
        Environment.GetEnvironmentVariable("ECOLINK_DATA_DIR") is { Length: > 0 } ? App.DataDirectory : Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
        "EcoLink devices", FolderSync.SafeName(device.Name) + " " + device.Id[..4]);

    /// <summary>Returns what went wrong, or null.</summary>
    public static async Task<string?> ShowAsync(Device device, bool show)
    {
        App.Hub.SetSetting(Setting(device), show ? "on" : "off");
        try
        {
            if (Open.Remove(device.Id, out var old)) old.Dispose();
            if (show) Open[device.Id] = await StartAsync(device);
            else if (!await Task.Run(() => Remove(device))) return $"A program is using a file of {device.Name}. Close it, then switch this on and off again.";
            return null;
        }
        catch (Exception e) when (e is COMException or IOException or UnauthorizedAccessException or InvalidOperationException or ArgumentException)
        {
            return e.Message;
        }
    }

    public static async void ShowAll()
    {
        foreach (var device in App.Hub.Devices.Where(IsShown).ToList())
        {
            if (await ShowAsync(device, true) is { } problem) App.Report(new IOException($"Explorer: {problem}"));
        }
    }

    /// <summary>The device was unpaired.</summary>
    public static void Forget(Device device)
    {
        if (IsShown(device)) _ = ShowAsync(device, false);
    }

    public static void CloseAll()
    {
        foreach (var drive in Open.Values) drive.Dispose();
        Open.Clear();
    }

    private static string IdOf(Device device) => $"EcoLink!{WindowsIdentity.GetCurrent().User}!{device.Id}";

    private static async Task<PhoneDrive> StartAsync(Device device)
    {
        var root = FolderOf(device);
        await Task.Run(() =>
        {
            // What an earlier session left there may not be on the device any more.
            Remove(device);
            Directory.CreateDirectory(root);
        });
        var info = new StorageProviderSyncRootInfo
        {
            Id = IdOf(device),
            Path = await StorageFolder.GetFolderFromPathAsync(root),
            DisplayNameResource = device.Name,
            IconResource = Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.ico") + ",0",
            HydrationPolicy = StorageProviderHydrationPolicy.Progressive,
            HydrationPolicyModifier = StorageProviderHydrationPolicyModifier.AutoDehydrationAllowed,
            PopulationPolicy = StorageProviderPopulationPolicy.Full,
            InSyncPolicy = StorageProviderInSyncPolicy.Default,
            HardlinkPolicy = StorageProviderHardlinkPolicy.None,
            ShowSiblingsAsGroup = false,
            Version = DeviceHub.AppVersion,
            Context = CryptographicBufferOf(device.Id),
        };
        return await Task.Run(() =>
        {
            StorageProviderSyncRootManager.Register(info);
            return new PhoneDrive(device, root);
        });
    }

    private static Windows.Storage.Streams.IBuffer CryptographicBufferOf(string text) =>
        System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions.AsBuffer(Encoding.UTF8.GetBytes(text));

    /// <summary>
    /// Removes the stand-ins and the copies of opened files, but nothing the user has put into the folder. Returns
    /// false if a program is using one of them.
    /// </summary>
    private static bool Remove(Device device)
    {
        var folder = FolderOf(device);
        try
        {
            // The device may have had another name then.
            folder = StorageProviderSyncRootManager.GetSyncRootInformationForId(IdOf(device)).Path.Path;
        }
        catch (Exception e) when (e is COMException or IOException)
        {
            // It was not registered, or its folder is gone.
        }
        // First, because Windows turns the copies into ordinary files when the folder is given up. The folder itself
        // stays until then: without it, Windows would keep the entry in Explorer.
        Directory.CreateDirectory(folder);
        if (!Clean(folder)) return false;
        try
        {
            StorageProviderSyncRootManager.Unregister(IdOf(device));
        }
        catch (COMException)
        {
            // It was not registered.
        }
        DeleteIfEmpty(folder);
        return true;
    }

    /// <summary>Returns false if a file could not be deleted.</summary>
    private static bool Clean(string folder)
    {
        var isClean = true;
        try
        {
            foreach (var inner in Directory.EnumerateDirectories(folder).ToList())
            {
                isClean &= Clean(inner);
                DeleteIfEmpty(inner);
            }
            foreach (var file in Directory.EnumerateFiles(folder).Where(CloudFiles.IsPlaceholder).ToList())
            {
                try
                {
                    Delete(file);
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException)
                {
                    isClean = false;
                }
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // A folder that was never opened cannot be read now, but there is nothing in it either.
        }
        return isClean;
    }

    private static void DeleteIfEmpty(string folder)
    {
        try
        {
            Directory.Delete(folder);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // Something of the user is in it, or a program shows it.
        }
    }

    private static void Delete(string file)
    {
        // The stand-ins are write-protected, because changes would not reach the device.
        File.SetAttributes(file, FileAttributes.Normal);
        File.Delete(file);
    }

    // ---- Answers to Windows ------------------------------------------------

    private PhoneDrive(Device device, string root)
    {
        (_device, _root) = (device, root);
        _onFolder = OnFolder;
        _onData = OnData;
        _onCancel = (in CloudFiles.CallbackInfo info, in CloudFiles.CallbackParameters _) => _cancelled[info.Transfer] = true;
        CloudFiles.Registration[] callbacks =
        [
            new() { Type = CloudFiles.FetchPlaceholders, Callback = Marshal.GetFunctionPointerForDelegate(_onFolder) },
            new() { Type = CloudFiles.FetchData, Callback = Marshal.GetFunctionPointerForDelegate(_onData) },
            new() { Type = CloudFiles.CancelFetchData, Callback = Marshal.GetFunctionPointerForDelegate(_onCancel) },
            new() { Type = CloudFiles.None },
        ];
        Marshal.ThrowExceptionForHR(CloudFiles.CfConnectSyncRoot(root, callbacks, 0, CloudFiles.BlockSelfHydration, out _connection));
    }

    public void Dispose() => CloudFiles.CfDisconnectSyncRoot(_connection);

    private static string IdentityOf(in CloudFiles.CallbackInfo info) => info.FileId == info.RootFileId || info.IdentityLength == 0 ? ""
        : Marshal.PtrToStringUTF8(info.Identity, (int)info.IdentityLength);

    private void OnFolder(in CloudFiles.CallbackInfo info, in CloudFiles.CallbackParameters parameters)
    {
        try
        {
            var folder = Marshal.PtrToStringUni(info.VolumeName) + Marshal.PtrToStringUni(info.Path);
            var files = List(IdentityOf(info));
            var known = Update(folder, files);
            Answer(info, files.Where(f => !known.Contains(f.Name)).ToList());
        }
        catch (Exception e) when (e is CoreException or ObjectDisposedException)
        {
            // The device is away. What is known already stays visible.
            CloudFiles.Send(info, [], 0);
        }
        catch (Exception e)
        {
            // Nothing may escape into Windows, which would end EcoLink.
            App.Report(e);
            CloudFiles.Send(info, [], CloudFiles.Unsuccessful);
        }
    }

    private List<FileEntry> List(string id)
    {
        if (_folders.TryGetValue(id, out var recent) && DateTime.UtcNow - recent.At < Fresh) return recent.Files;
        var files = new List<FileEntry>();
        for (var more = true; more && files.Count < MaxFiles;)
        {
            var page = App.Hub.Browse(_device, id, (uint)files.Count, PageSize);
            files.AddRange(page.Entries);
            more = page.HasMore && page.Entries.Length > 0;
        }
        files = WithNames(files);
        _folders[id] = (DateTime.UtcNow, files);
        return files;
    }

    /// <summary>Android allows names that Windows does not, and the same name twice.</summary>
    private static List<FileEntry> WithNames(IEnumerable<FileEntry> files)
    {
        var used = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        return files.Select(file =>
        {
            var name = FolderSync.SafeName(file.Name);
            for (var i = 2; !used.Add(name); i++) name = $"{Path.GetFileNameWithoutExtension(FolderSync.SafeName(file.Name))} ({i}){Path.GetExtension(file.Name)}";
            return file with { Name = name };
        }).ToList();
    }

    /// <summary>Removes stand-ins that are gone or different on the device. Returns the names that are still there.</summary>
    private static HashSet<string> Update(string folder, List<FileEntry> files)
    {
        var now = files.ToDictionary(f => f.Name, StringComparer.OrdinalIgnoreCase);
        var kept = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var entry in new DirectoryInfo(folder).EnumerateFileSystemInfos().ToList())
        {
            var isSame = now.TryGetValue(entry.Name, out var file)
                && (entry is DirectoryInfo ? file.IsFolder : !file.IsFolder && ((FileInfo)entry).Length == (long)file.Size && Math.Abs((entry.LastWriteTimeUtc - TimeOf(file)).TotalSeconds) < 2);
            if (isSame || !CloudFiles.IsPlaceholder(entry.FullName))
            {
                kept.Add(entry.Name);
                continue;
            }
            try
            {
                if (entry is DirectoryInfo inner)
                {
                    Clean(inner.FullName);
                    DeleteIfEmpty(inner.FullName);
                }
                else Delete(entry.FullName);
                if (Path.Exists(entry.FullName)) kept.Add(entry.Name);
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                // A program is using it.
                kept.Add(entry.Name);
            }
        }
        return kept;
    }

    private static DateTime TimeOf(FileEntry file) => file.ModifiedMs > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(file.ModifiedMs).UtcDateTime : DateTime.UnixEpoch;

    private static void Answer(in CloudFiles.CallbackInfo info, List<FileEntry> files)
    {
        var memory = new List<nint>();
        try
        {
            var placeholders = files.Select(file =>
            {
                var identity = Encoding.UTF8.GetBytes(file.Id);
                var (name, id) = (Marshal.StringToHGlobalUni(file.Name), Marshal.AllocHGlobal(Math.Max(identity.Length, 1)));
                memory.AddRange([name, id]);
                Marshal.Copy(identity, 0, id, identity.Length);
                var time = TimeOf(file).ToFileTimeUtc();
                return new CloudFiles.Placeholder
                {
                    Name = name, Created = time, Accessed = time, Written = time, Changed = time,
                    Attributes = (uint)(file.IsFolder ? FileAttributes.Directory : FileAttributes.ReadOnly),
                    FileSize = file.IsFolder ? 0 : (long)file.Size,
                    Identity = id, IdentityLength = (uint)identity.Length, Flags = CloudFiles.InSync,
                };
            }).ToArray();
            CloudFiles.Send(info, placeholders, 0);
        }
        finally
        {
            memory.ForEach(Marshal.FreeHGlobal);
        }
    }

    private void OnData(in CloudFiles.CallbackInfo info, in CloudFiles.CallbackParameters parameters)
    {
        var (offset, end) = (parameters.Offset, parameters.Offset + parameters.Length);
        try
        {
            var id = IdentityOf(info);
            _cancelled.TryRemove(info.Transfer, out _);
            while (offset < end && !_cancelled.TryRemove(info.Transfer, out _))
            {
                var wanted = (int)Math.Min(PartSize, end - offset);
                var part = App.Hub.ReadFile(_device, id, (ulong)offset, (uint)wanted);
                // Shorter than it was when the folder was read: a part of another version would be worse than nothing.
                if (part.Length != wanted || CloudFiles.Send(info, part, offset) < 0) break;
                offset += part.Length;
            }
            if (offset < end) CloudFiles.Fail(info, offset, end - offset, CloudFiles.Unsuccessful);
        }
        catch (Exception e) when (e is CoreException or ObjectDisposedException)
        {
            CloudFiles.Fail(info, offset, end - offset, CloudFiles.NetworkUnavailable);
        }
        catch (Exception e)
        {
            App.Report(e);
            CloudFiles.Fail(info, offset, end - offset, CloudFiles.Unsuccessful);
        }
    }
}
