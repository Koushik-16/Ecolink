using System.Runtime.InteropServices;
using EcoLink.Core;
using Windows.ApplicationModel;
using Microsoft.Win32;

namespace EcoLink.App.Services;

public static partial class WindowsSettings
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValue = "EcoLink";

    /// <summary>
    /// A folder in the user's Downloads folder, which may have been moved. Paired devices can look through
    /// it, so its name must not be one that something else is likely to use, such as "EcoLink".
    /// </summary>
    public static string DefaultDownloadFolder
    {
        get
        {
            // Tests with their own data folder must not write into the real one.
            if (Environment.GetEnvironmentVariable("ECOLINK_DATA_DIR") is { Length: > 0 }) return Path.Combine(App.DataDirectory, "Downloads");
            var downloads = SHGetKnownFolderPath(DownloadsFolder, 0, 0, out var path) == 0
                ? path
                : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
            return Path.Combine(downloads, "EcoLink Files");
        }
    }

    /// <summary>Not in Pictures or Documents, because Windows may upload those to OneDrive.</summary>
    public static string DefaultSyncFolder(string device, string folder)
    {
        var root = Environment.GetEnvironmentVariable("ECOLINK_DATA_DIR") is { Length: > 0 }
            ? App.DataDirectory
            : Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        return Path.Combine(root, "EcoLink synced", FolderSync.SafeName(device), FolderSync.SafeName(folder));
    }

    /// <summary>Whether this PC stays awake for its devices while it is plugged in, also when it is locked.</summary>
    public static bool StaysConnected
    {
        get => App.Hub.GetSetting("stay_connected") == "on";
        set => App.Hub.SetSetting("stay_connected", value ? "on" : "off");
    }

    public static bool WarnsOfLowBattery
    {
        get => App.Hub.GetSetting("low_battery") != "off";
        set => App.Hub.SetSetting("low_battery", value ? "on" : "off");
    }

    /// <summary>Keeps the PC from going to sleep. The screen may still turn off.</summary>
    public static void StayAwake(bool on) => SetThreadExecutionState(on ? Continuous | SystemRequired : Continuous);

    private static readonly Guid DownloadsFolder = new("374DE290-123F-4565-9164-39C4925E467B");
    private const uint Continuous = 0x80000000;
    private const uint SystemRequired = 0x1;

    [LibraryImport("shell32.dll", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int SHGetKnownFolderPath(in Guid folder, uint flags, nint token, out string path);

    [LibraryImport("kernel32.dll")]
    private static partial uint SetThreadExecutionState(uint flags);

    /// <summary>Installed from the Microsoft Store or another package.</summary>
    public static bool IsPackaged { get; } = GetCurrentPackageFullName(out _, 0) != NoPackage;

    private const int NoPackage = 15700;
    private const string StartupTaskId = "EcoLinkStartup"; // also in Package.appxmanifest

    [LibraryImport("kernel32.dll")]
    private static partial int GetCurrentPackageFullName(out uint length, nint name);

    public static async Task<bool> StartsWithWindowsAsync() => IsPackaged
        ? (await StartupTask.GetAsync(StartupTaskId)).State is StartupTaskState.Enabled or StartupTaskState.EnabledByPolicy
        : RunsAtStart;

    /// <summary>Returns what is set now: Windows keeps it off if the user turned it off in Task Manager.</summary>
    public static async Task<bool> SetStartsWithWindowsAsync(bool on)
    {
        if (IsPackaged)
        {
            var task = await StartupTask.GetAsync(StartupTaskId);
            if (on) await task.RequestEnableAsync();
            else task.Disable();
        }
        else
        {
            RunsAtStart = on;
        }
        return await StartsWithWindowsAsync();
    }

    private static bool RunsAtStart
    {
        get
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKey);
            return key?.GetValue(RunValue) is string;
        }
        set
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKey);
            if (value) key.SetValue(RunValue, $"\"{Environment.ProcessPath}\" {Program.BackgroundArgument}");
            else key.DeleteValue(RunValue, throwOnMissingValue: false);
        }
    }
}
