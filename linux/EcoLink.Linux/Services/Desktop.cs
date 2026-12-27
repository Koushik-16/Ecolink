using EcoLink.Core;
using Tmds.DBus;

namespace EcoLink.Linux.Services;

/// <summary>Opens files, folders and web pages with the programs the user prefers.</summary>
internal static class Desktop
{
    public static void Open(string fileOrLink) => Tools.Start("xdg-open", [fileOrLink])?.Dispose();

    /// <summary>A file from another device. A program is only shown, so that one click does not run it.</summary>
    public static void OpenFile(string file)
    {
        if (!File.Exists(file) || ReceivedFile.IsProgram(file)) ShowInFolder(file);
        else Open(file);
    }

    public static void OpenFolder(string folder)
    {
        Directory.CreateDirectory(folder);
        Open(folder);
    }

    /// <summary>Selects the file, if the file manager can do that.</summary>
    public static async void ShowInFolder(string file)
    {
        try
        {
            await Connection.Session.CreateProxy<IFileManager>("org.freedesktop.FileManager1", "/org/freedesktop/FileManager1")
                .ShowItemsAsync([new Uri(file).AbsoluteUri], "");
        }
        catch (Exception e) when (e is DBusException or ConnectException or DisconnectedException)
        {
            Open(Path.GetDirectoryName(file) ?? file);
        }
    }

    /// <summary>The folder for downloads in the language of the user.</summary>
    public static string Downloads => UserFolder("DOWNLOAD") ?? Path.Combine(Home, "Downloads");
    public static string Pictures => UserFolder("PICTURES") ?? Path.Combine(Home, "Pictures");

    private static string Home => Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);

    private static string? UserFolder(string name)
    {
        var file = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "user-dirs.dirs");
        if (!File.Exists(file)) return null;
        var start = $"XDG_{name}_DIR=\"";
        var line = File.ReadLines(file).FirstOrDefault(l => l.StartsWith(start, StringComparison.Ordinal));
        return line?[start.Length..].TrimEnd().TrimEnd('"').Replace("$HOME", Home) is { Length: > 0 } folder ? folder : null;
    }
}

[DBusInterface("org.freedesktop.FileManager1")]
public interface IFileManager : IDBusObject
{
    Task ShowItemsAsync(string[] uris, string startupId);
}
