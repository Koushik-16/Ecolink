using System.Diagnostics;

namespace EcoLink.Linux.Services;

/// <summary>Keeps the PC from going to sleep while files are on their way.</summary>
internal static class StayAwake
{
    private static Process? _running;

    public static void Set(bool on)
    {
        if (on == _running is not null) return;
        Tools.Stop(_running);
        _running?.Dispose();
        // It ends with EcoLink, also after a crash: tail waits for the process id.
        _running = on ? Tools.Start("systemd-inhibit",
            ["--what=idle:sleep", "--who=EcoLink", "--why=Files are being transferred", "tail", $"--pid={Environment.ProcessId}", "-f", "/dev/null"]) : null;
    }
}
