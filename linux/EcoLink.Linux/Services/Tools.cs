using System.ComponentModel;
using System.Diagnostics;

namespace EcoLink.Linux.Services;

/// <summary>Programs that every Linux desktop has or can install, such as pactl and ffmpeg.</summary>
internal static class Tools
{
    private static readonly Dictionary<string, bool> Known = [];

    public static bool Has(string program)
    {
        lock (Known)
        {
            if (Known.TryGetValue(program, out var known)) return known;
        }
        return HasNow(program);
    }

    /// <summary>Looks again, because the user may have installed it meanwhile.</summary>
    public static bool HasNow(string program)
    {
        lock (Known)
        {
            return Known[program] = Find(program) is not null;
        }
    }

    /// <summary>
    /// Only in the folders for programs. .NET would look next to EcoLink and in the current folder first, where
    /// a downloaded file could have the same name.
    /// </summary>
    private static string? Find(string program) => program.Contains('/') ? program
        : (Environment.GetEnvironmentVariable("PATH") ?? "").Split(':').Where(Path.IsPathFullyQualified)
            .Select(folder => Path.Combine(folder, program)).FirstOrDefault(File.Exists);

    /// <summary>Null if the program does not exist or cannot start.</summary>
    public static Process? Start(string program, IEnumerable<string> arguments, bool reads = false, bool writes = false)
    {
        if (Find(program) is not { } path) return null;
        var info = new ProcessStartInfo(path) { RedirectStandardOutput = reads, RedirectStandardInput = writes, RedirectStandardError = reads || writes };
        foreach (var argument in arguments) info.ArgumentList.Add(argument);
        // The answers are read by EcoLink, not by the user.
        if (reads) info.Environment["LC_ALL"] = "C.UTF-8";
        try
        {
            var process = Process.Start(info);
            // Otherwise the program stops when nobody reads its messages.
            if (process is not null && info.RedirectStandardError) process.ErrorDataReceived += (_, _) => { };
            if (info.RedirectStandardError) process?.BeginErrorReadLine();
            return process;
        }
        catch (Exception e) when (e is Win32Exception or FileNotFoundException)
        {
            return null;
        }
    }

    /// <summary>What the program says, or null if it failed.</summary>
    public static async Task<string?> AskAsync(string program, params string[] arguments)
    {
        using var process = Start(program, arguments, reads: true);
        if (process is null) return null;
        var text = await process.StandardOutput.ReadToEndAsync();
        await process.WaitForExitAsync();
        return process.ExitCode == 0 ? text : null;
    }

    public static void Stop(Process? process)
    {
        try
        {
            process?.Kill(entireProcessTree: true);
        }
        catch (Exception e) when (e is InvalidOperationException or Win32Exception)
        {
            // It has ended already.
        }
    }
}
