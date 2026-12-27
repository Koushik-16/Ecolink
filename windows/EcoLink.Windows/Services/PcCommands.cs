using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using EcoLink.Core;

namespace EcoLink.App.Services;

/// <summary>Runs what the user set up under "Commands" in the settings.</summary>
internal static partial class PcCommands
{
    /// <summary>Returns what went wrong, or null.</summary>
    public static string? Run(PcCommand command)
    {
        try
        {
            switch (command.Kind)
            {
                case "lock":
                    return Lock() ? null : "Windows did not lock the screen.";
                case "sleep" or "hibernate":
                    // Off the UI thread: it returns only after the PC has woken up again.
                    Task.Run(() => SetSuspendState(command.Kind == "hibernate", false, false));
                    return null;
                case "restart" or "shut_down":
                    // Programs with unsaved work can still stop it.
                    Process.Start(new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "shutdown.exe"), command.Kind == "restart" ? "/r /t 5" : "/s /t 5") { CreateNoWindow = true })?.Dispose();
                    return null;
                case "link" when Uri.TryCreate(command.Target, UriKind.Absolute, out var link) && link.Scheme is "http" or "https":
                    Process.Start(new ProcessStartInfo(command.Target) { UseShellExecute = true })?.Dispose();
                    return null;
                case "run":
                    Process.Start(new ProcessStartInfo(command.Target, command.Arguments) { UseShellExecute = true, WorkingDirectory = Path.GetDirectoryName(command.Target) ?? "" })?.Dispose();
                    return null;
                default:
                    return "This command is not complete.";
            }
        }
        catch (Exception e) when (e is Win32Exception or InvalidOperationException or FileNotFoundException)
        {
            return e.Message;
        }
    }

    public static bool Lock() => LockWorkStation();

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool LockWorkStation();

    [LibraryImport("powrprof.dll")]
    [return: MarshalAs(UnmanagedType.U1)]
    private static partial bool SetSuspendState([MarshalAs(UnmanagedType.U1)] bool hibernate, [MarshalAs(UnmanagedType.U1)] bool force, [MarshalAs(UnmanagedType.U1)] bool wakeEventsDisabled);
}
