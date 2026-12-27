using System.Runtime.InteropServices;

namespace EcoLink.Core;

/// <summary>Files from other devices are treated with the same care as downloads from the internet.</summary>
public static partial class ReceivedFile
{
    /// <summary>Opening one of these runs a program or changes the system, which must not happen with one click.</summary>
    private static readonly HashSet<string> Programs = new(StringComparer.OrdinalIgnoreCase)
    {
        // Windows
        ".appinstaller", ".application", ".appref-ms", ".appx", ".appxbundle", ".bat", ".chm", ".cmd", ".com", ".cpl", ".diagcab", ".dll", ".exe", ".gadget",
        ".hta", ".img", ".inf", ".iso", ".jnlp", ".js", ".jse", ".library-ms", ".lnk", ".msc", ".msi", ".msix", ".msixbundle", ".msp", ".mst", ".pif",
        ".ps1", ".ps1xml", ".psd1", ".psm1", ".rdp", ".reg", ".scf", ".scr", ".sct", ".search-ms", ".settingcontent-ms", ".sys", ".theme", ".themepack",
        ".url", ".vb", ".vbe", ".vbs", ".vhd", ".vhdx", ".website", ".ws", ".wsc", ".wsf", ".wsh", ".xbap", ".xll",
        // Linux
        ".appimage", ".deb", ".desktop", ".flatpakref", ".flatpakrepo", ".rpm", ".run", ".sh", ".snap",
        // Both
        ".jar", ".pl", ".py", ".pyc", ".pyw", ".pyz", ".rb",
    };

    public static bool IsProgram(string file)
    {
        var extension = Path.GetExtension(file.TrimEnd(' ', '.'));
        if (Programs.Contains(extension)) return true;
        if (OperatingSystem.IsWindows()) return extension.Length > 1 && AssocIsDangerous(extension);
        return File.Exists(file) && (File.GetUnixFileMode(file) & (UnixFileMode.UserExecute | UnixFileMode.GroupExecute | UnixFileMode.OtherExecute)) != 0;
    }

    /// <summary>
    /// The same mark that browsers set. Windows then checks a program before it runs, and Office opens a document
    /// protected, without its macros.
    /// </summary>
    public static void Mark(string file)
    {
        if (!OperatingSystem.IsWindows()) return;
        try
        {
            var changed = File.GetLastWriteTimeUtc(file);
            File.WriteAllText($"{file}:Zone.Identifier", "[ZoneTransfer]\r\nZoneId=3\r\n");
            File.SetLastWriteTimeUtc(file, changed);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or NotSupportedException or ArgumentException)
        {
            // Memory cards and some network drives cannot keep it.
        }
    }

    /// <summary>What Windows itself knows, also about programs that were installed later.</summary>
    [LibraryImport("shlwapi.dll", EntryPoint = "AssocIsDangerous", StringMarshalling = StringMarshalling.Utf16)]
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool AssocIsDangerous(string extension);
}
