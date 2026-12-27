namespace EcoLink.Linux.Services;

/// <summary>Starts EcoLink in the background when the user signs in.</summary>
internal static class Autostart
{
    private static string Folder => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "autostart");
    private static string Entry => Path.Combine(Folder, "ecolink.desktop");

    public static bool IsOn => File.Exists(Entry);

    public static void Set(bool on)
    {
        if (!on)
        {
            File.Delete(Entry);
            return;
        }
        Directory.CreateDirectory(Folder);
        // Inside an AppImage, the program itself is at another place each time.
        var program = Environment.GetEnvironmentVariable("APPIMAGE") ?? Environment.ProcessPath!;
        File.WriteAllText(Entry, $"""
            [Desktop Entry]
            Type=Application
            Name=EcoLink
            Exec="{program.Replace("\\", "\\\\").Replace("\"", "\\\"")}" {Program.BackgroundArgument}
            Icon=ecolink
            X-GNOME-Autostart-enabled=true

            """);
    }
}
