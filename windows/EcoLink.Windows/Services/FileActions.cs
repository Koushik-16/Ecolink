using System.ComponentModel;
using System.Diagnostics;

namespace EcoLink.App.Services;

public static class FileActions
{
    /// <summary>Opening one of these runs a program, which must not happen with one click.</summary>
    private static readonly HashSet<string> Programs = new(StringComparer.OrdinalIgnoreCase)
    {
        ".appinstaller", ".application", ".bat", ".cmd", ".com", ".cpl", ".exe", ".hta", ".jar", ".js", ".jse", ".lnk",
        ".msc", ".msi", ".msix", ".msp", ".ps1", ".psm1", ".reg", ".scf", ".scr", ".url", ".vbe", ".vbs", ".wsf", ".wsh",
    };

    public static void Open(string file)
    {
        if (!File.Exists(file) || Programs.Contains(Path.GetExtension(file))) ShowInFolder(file);
        else Start(new ProcessStartInfo(file) { UseShellExecute = true });
    }

    public static void ShowInFolder(string file)
    {
        if (File.Exists(file)) Start(new ProcessStartInfo("explorer.exe", $"/select,\"{file}\""));
        else if (Path.GetDirectoryName(file) is { } folder && Directory.Exists(folder)) OpenFolder(folder);
    }

    public static void OpenFolder(string folder) =>
        Start(new ProcessStartInfo("explorer.exe", $"\"{folder}\""));

    /// <summary>In the browser of the user. Other kinds of links could start programs.</summary>
    public static void OpenLink(Uri link)
    {
        if (link.Scheme is "http" or "https") Start(new ProcessStartInfo(link.AbsoluteUri) { UseShellExecute = true });
    }

    private static void Start(ProcessStartInfo start)
    {
        try
        {
            Process.Start(start)?.Dispose();
        }
        catch (Win32Exception)
        {
            // No program for this file type; Windows has already said so.
        }
    }
}
