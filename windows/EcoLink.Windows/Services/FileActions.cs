using System.ComponentModel;
using System.Diagnostics;
using EcoLink.Core;

namespace EcoLink.App.Services;

public static class FileActions
{
    /// <summary>The whole path, so that no other program with this name can take its place.</summary>
    private static readonly string Explorer = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "explorer.exe");

    /// <summary>A program from another device is only shown, so that one click does not run it.</summary>
    public static void Open(string file)
    {
        if (!File.Exists(file) || ReceivedFile.IsProgram(file)) ShowInFolder(file);
        else Start(new ProcessStartInfo(file) { UseShellExecute = true });
    }

    public static void ShowInFolder(string file)
    {
        if (File.Exists(file)) Start(new ProcessStartInfo(Explorer, $"/select,\"{file}\""));
        else if (Path.GetDirectoryName(file) is { } folder && Directory.Exists(folder)) OpenFolder(folder);
    }

    public static void OpenFolder(string folder) =>
        Start(new ProcessStartInfo(Explorer, $"\"{folder}\""));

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
