using EcoLink.Core;

namespace EcoLink.Linux.Services;

/// <summary>Runs what the user set up under "Commands" in the settings.</summary>
internal static class PcCommands
{
    /// <summary>Returns what went wrong, or null.</summary>
    public static async Task<string?> RunAsync(PcCommand command) => command.Kind switch
    {
        "lock" => await Lock() ? null : "The desktop did not lock the screen.",
        "sleep" => await System("suspend"),
        "hibernate" => await System("hibernate"),
        // Programs with unsaved work can still stop it.
        "restart" => await System("reboot"),
        "shut_down" => await System("poweroff"),
        "link" when Uri.TryCreate(command.Target, UriKind.Absolute, out var link) && link.Scheme is "http" or "https" => Open(command.Target),
        "run" => Run(command.Target, command.Arguments),
        _ => "This command is not complete.",
    };

    public static async Task<bool> Lock() => await Tools.AskAsync("loginctl", "lock-session") is not null;

    private static async Task<string?> System(string verb) =>
        await Tools.AskAsync("systemctl", verb) is null ? "The system refused it. Another user may be signed in." : null;

    private static string? Open(string target)
    {
        Desktop.Open(target);
        return null;
    }

    private static string? Run(string target, string arguments)
    {
        if (target.Length == 0) return "This command is not complete.";
        // A document or folder opens in its program.
        if (Directory.Exists(target) || File.Exists(target) && (File.GetUnixFileMode(target) & UnixFileMode.UserExecute) == 0) return Open(target);
        using var process = Tools.Start(target, Split(arguments));
        return process is null ? $"{target} was not found." : null;
    }

    /// <summary>Spaces separate, except between quotes. No shell is involved, so nothing else has a meaning.</summary>
    internal static IEnumerable<string> Split(string arguments)
    {
        var (word, quoted, any) = (new global::System.Text.StringBuilder(), false, false);
        foreach (var character in arguments)
        {
            if (character == '"') (quoted, any) = (!quoted, true);
            else if (character != ' ' || quoted) (_, any) = (word.Append(character), true);
            else if (any)
            {
                yield return word.ToString();
                word.Clear();
                any = false;
            }
        }
        if (any) yield return word.ToString();
    }
}
