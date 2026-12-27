using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;

namespace EcoLink.Core;

/// <summary>Phones call the PC, so Windows Firewall must let this program receive connections.</summary>
public static class Firewall
{
    private const int Inbound = 1;
    private const int Block = 0;
    private const int Udp = 17;
    private const int AnyProtocol = 256;
    private static readonly int[] Profiles = [1, 2, 4]; // domain, private, public

    /// <summary>
    /// Whether <paramref name="program"/> may receive UDP on every kind of network. One kind is not enough: when a
    /// device joins the hotspot of this PC, Windows applies another profile, and a rule for only one stops working.
    /// True if the firewall cannot be read, so that nobody is warned without reason.
    /// </summary>
    public static bool Allows(string program)
    {
        try
        {
            dynamic policy = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FwPolicy2", throwOnError: true)!)!;
            int allowed = 0, blocked = 0;
            foreach (var rule in policy.Rules)
            {
                if (rule.ApplicationName is not string path
                    || !path.Equals(program, StringComparison.OrdinalIgnoreCase)
                    || !rule.Enabled || rule.Direction != Inbound
                    || rule.Protocol is not (Udp or AnyProtocol)) continue;
                if (rule.Action == Block) blocked |= (int)rule.Profiles;
                else allowed |= (int)rule.Profiles;
            }
            return Profiles.All(p => !policy.FirewallEnabled[p] || ((allowed & ~blocked) & p) != 0);
        }
        catch (COMException)
        {
            return true;
        }
    }

    /// <summary>
    /// Replaces the program's rules with one that allows UDP from the local network.
    /// Windows asks for administrator approval; returns false if that was refused.
    /// </summary>
    public static async Task<bool> AllowAsync(string program)
    {
        // Whole paths and no autorun: this runs as administrator, so it must be exactly these programs.
        var system = Environment.SystemDirectory;
        var netsh = $"\"{Path.Combine(system, "netsh.exe")}\" advfirewall firewall";
        var start = new ProcessStartInfo(Path.Combine(system, "cmd.exe"))
        {
            // The old rules go first, because a blocking rule wins over an allowing one.
            Arguments = $"/d /c \"{netsh} delete rule name=all dir=in program=\"{program}\" & " +
                        $"{netsh} add rule name=\"EcoLink\" dir=in action=allow protocol=udp " +
                        $"program=\"{program}\" remoteip=localsubnet profile=any\"",
            Verb = "runas",
            UseShellExecute = true,
            WindowStyle = ProcessWindowStyle.Hidden,
        };
        try
        {
            using var process = Process.Start(start)!;
            await process.WaitForExitAsync();
            return process.ExitCode == 0;
        }
        catch (Win32Exception)
        {
            return false; // the approval was refused
        }
    }
}
