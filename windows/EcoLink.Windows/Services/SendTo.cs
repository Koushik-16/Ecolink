using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.UI.Dispatching;

namespace EcoLink.App.Services;

/// <summary>
/// "Send to > EcoLink" in the menu of files in Windows Explorer. Explorer starts EcoLink once more with the names
/// of the files, and that copy hands them to the one that is running.
/// </summary>
internal static class SendTo
{
    public const string Argument = "--send";
    private const int MaxLength = 1024 * 1024;

    private static string Shortcut => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.SendTo), "EcoLink.lnk");

    /// <summary>A package cannot be started by its path, so it has no entry there.</summary>
    public static bool IsPossible => !WindowsSettings.IsPackaged;
    public static bool IsShown => File.Exists(Shortcut);

    public static void Show(bool show)
    {
        if (!show)
        {
            File.Delete(Shortcut);
            return;
        }
        var link = (IShellLink)new ShellLink();
        link.SetPath(Environment.ProcessPath!);
        link.SetArguments(Argument);
        link.SetDescription("Send to a device with EcoLink");
        link.SetIconLocation(Environment.ProcessPath!, 0);
        ((System.Runtime.InteropServices.ComTypes.IPersistFile)link).Save(Shortcut, true);
        Marshal.ReleaseComObject(link);
    }

    /// <summary>The files from the command line, or null if there are none.</summary>
    public static string[]? Files(string[] args) => args is [Argument, .. { Length: > 0 } files] ? files : null;

    /// <summary>Returns false if the running copy does not answer.</summary>
    public static bool HandOver(string name, string[] files)
    {
        try
        {
            using var pipe = new NamedPipeClientStream(".", name, PipeDirection.Out, PipeOptions.CurrentUserOnly);
            pipe.Connect(3000);
            pipe.Write(Encoding.UTF8.GetBytes(string.Join('\n', files)));
            return true;
        }
        catch (Exception e) when (e is IOException or TimeoutException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    /// <summary>Waits for other copies. Only programs of the same user can connect.</summary>
    public static void Listen(string name, DispatcherQueue dispatcher, Action<string[]> received) => new Thread(() =>
    {
        while (true)
        {
            try
            {
                using var pipe = new NamedPipeServerStream(name, PipeDirection.In, 1, PipeTransmissionMode.Byte, PipeOptions.CurrentUserOnly);
                pipe.WaitForConnection();
                var data = new MemoryStream();
                var part = new byte[8192];
                while (data.Length < MaxLength && pipe.Read(part) is > 0 and var length) data.Write(part, 0, length);
                var files = Encoding.UTF8.GetString(data.ToArray()).Split('\n', StringSplitOptions.RemoveEmptyEntries).Where(Path.Exists).ToArray();
                if (files.Length > 0) dispatcher.TryEnqueue(() => received(files));
            }
            catch (IOException)
            {
                // The other copy ended early.
                Thread.Sleep(500);
            }
            catch (UnauthorizedAccessException)
            {
                // The name is taken by a program of another user.
                return;
            }
        }
    }) { IsBackground = true, Name = "EcoLink send to" }.Start();

    [ComImport, Guid("00021401-0000-0000-C000-000000000046")]
    private class ShellLink;

    [ComImport, Guid("000214F9-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IShellLink
    {
        void GetPath();
        void GetIDList();
        void SetIDList();
        void GetDescription();
        void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string text);
        void GetWorkingDirectory();
        void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string folder);
        void GetArguments();
        void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string arguments);
        void GetHotkey();
        void SetHotkey(short key);
        void GetShowCmd();
        void SetShowCmd(int command);
        void GetIconLocation();
        void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string file, int index);
        void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string path, uint reserved);
        void Resolve(nint window, uint flags);
        void SetPath([MarshalAs(UnmanagedType.LPWStr)] string path);
    }
}
