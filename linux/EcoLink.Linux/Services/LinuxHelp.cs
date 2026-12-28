using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Finds what is missing or turned off on a Linux PC.</summary>
internal sealed class LinuxHelp : SystemHelp
{
    private static readonly (string Program, string Package, string Use)[] Wanted =
    [
        ("ffmpeg", "ffmpeg", "show the screen and camera of other devices, or share the camera of this PC"),
        ("pactl", "pulseaudio-utils", "share sound and change the volume"),
        ("xdg-open", "xdg-utils", "open files and links"),
    ];

    public override Fix? OpenNetworkSettings
    {
        get
        {
            (string Program, string[] Arguments)[] known =
                [("gnome-control-center", ["wifi"]), ("systemsettings", ["kcm_networkmanagement"]), ("nm-connection-editor", [])];
            return known.FirstOrDefault(k => Tools.Has(k.Program)) is { Program: { } program } found ? new("Network settings", () => Tools.Start(program, found.Arguments)?.Dispose()) : null;
        }
    }

    public override Fix ChooseFolder => new("Choose a folder", async () =>
    {
        if (await Views.Ui.PickFolderAsync("Folder for received files") is { } folder && DeviceHub.CanSaveIn(folder)) App.Hub.ChangeDownloadFolder(folder);
    });

    public override IEnumerable<Problem> Find()
    {
        List<Problem> found = [];
        AllowInFirewall = null;
        if (FindFirewall() is { } allow)
        {
            AllowInFirewall = new("Allow EcoLink in the firewall", async () => await Tools.AskAsync("pkexec", allow));
            // Only the administrator may read the rules, so this is not certain.
            if (App.Hub.Devices.Count > 0 && App.Hub.Devices.All(d => !d.IsConnected)) found.Add(new("firewall", "The firewall may keep your devices away",
                "A firewall is on, and no device is connected.", [$"It has no rule for UDP port {App.Hub.Port}, on which EcoLink receives connections."], [AllowInFirewall]));
        }
        var missing = Wanted.Where(w => !Tools.HasNow(w.Program)).ToList();
        if (missing.Count > 0)
        {
            var packages = missing.Select(m => m.Package).ToArray();
            var install = InstallCommand(packages);
            var asks = install is not null && Tools.Has("pkexec");
            found.Add(new($"missing {string.Join(' ', packages)}", missing.Count == 1 ? "A program is missing" : "Some programs are missing",
                $"Without {string.Join(", ", packages)}, EcoLink cannot {string.Join(", or ", missing.Select(m => m.Use))}.{(install is null || asks ? "" : $" Install with: sudo {string.Join(' ', install)}")}", [],
                asks ? [new(missing.Count == 1 ? $"Install {packages[0]}" : "Install them", async () => await Tools.AskAsync("pkexec", install!))] : []));
        }
        return found;
    }

    /// <summary>The command that opens the port, if a firewall that EcoLink knows is on.</summary>
    private static string[]? FindFirewall()
    {
        var port = $"{App.Hub.Port}/udp";
        try
        {
            if (File.Exists("/etc/ufw/ufw.conf") && File.ReadLines("/etc/ufw/ufw.conf").Any(l => l.Trim() == "ENABLED=yes") && !HasRule("/etc/ufw/user.rules", App.Hub.Port)) return ["ufw", "allow", port];
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return ["ufw", "allow", port];
        }
        // This exists only while the service runs. The rule is for now and for after a restart, with one question for the password.
        if (File.Exists("/run/firewalld.pid") || Directory.Exists("/run/firewalld"))
            return ["sh", "-c", $"firewall-cmd --add-port={port} && firewall-cmd --permanent --add-port={port}"];
        return null;
    }

    private static bool HasRule(string file, int port) => File.Exists(file) && File.ReadLines(file).Any(l => l.StartsWith("### tuple ### allow") && l.Contains($" {port} "));

    private static string[]? InstallCommand(string[] packages) =>
        Tools.Has("apt-get") ? ["apt-get", "install", "-y", .. packages]
        : Tools.Has("dnf") ? ["dnf", "install", "-y", .. packages]
        : Tools.Has("zypper") ? ["zypper", "--non-interactive", "install", .. packages]
        : null;
}
