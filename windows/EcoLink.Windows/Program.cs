using EcoLink.App.Services;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;

// Libraries come from Windows or from inside EcoLink, never from the current folder or the ones in PATH.
[assembly: DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32)]

namespace EcoLink.App;

public static partial class Program
{
    /// <summary>Passed when Windows starts the app at sign-in: go straight to the tray.</summary>
    public const string BackgroundArgument = "--background";
    private const int AnyProcess = -1;

    [STAThread]
    private static void Main(string[] args)
    {
        // One copy per data folder, so a test copy can run next to the real app.
        // Not AppInstance: redirecting to a copy that is just exiting can hang forever.
        var folder = Encoding.UTF8.GetBytes(App.DataDirectory.ToUpperInvariant());
        var name = $@"Local\EcoLink-{Convert.ToHexString(SHA256.HashData(folder))}";
        // Pipes have a name space of their own.
        var pipe = Path.GetFileName(name);
        var files = SendTo.Files(args)?.Select(Path.GetFullPath).ToArray();
        // Not the folder EcoLink was started from: programs and libraries could be picked up there, and it could not be deleted.
        Environment.CurrentDirectory = AppContext.BaseDirectory;
        using var running = new Mutex(false, name);
        using var showRequest = new EventWaitHandle(false, EventResetMode.AutoReset, $"{name}-show");
        if (!TryOwn(running, TimeSpan.Zero))
        {
            AllowSetForegroundWindow(AnyProcess);
            if (files is not null && SendTo.HandOver($"{pipe}-send", files)) return;
            showRequest.Set();
            // Take over if the other copy turns out to be exiting. Windows can need several
            // seconds to clear away a copy that crashed or was ended in Task Manager.
            if (!TryOwn(running, TimeSpan.FromSeconds(10))) return;
        }
        showRequest.Reset();

        WinRT.ComWrappersSupport.InitializeComWrappers();
        Application.Start(parameters =>
        {
            SynchronizationContext.SetSynchronizationContext(
                new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread()));
            _ = new App(showRequest, startHidden: args.Contains(BackgroundArgument) || StartedByWindows(), pipe, files);
        });
    }

    /// <summary>A package is started with the user's session by a task, which has no arguments.</summary>
    private static bool StartedByWindows() => WindowsSettings.IsPackaged
        && Microsoft.Windows.AppLifecycle.AppInstance.GetCurrent().GetActivatedEventArgs()?.Kind
            == Microsoft.Windows.AppLifecycle.ExtendedActivationKind.StartupTask;

    private static bool TryOwn(Mutex mutex, TimeSpan patience)
    {
        try
        {
            return mutex.WaitOne(patience);
        }
        catch (AbandonedMutexException)
        {
            // The previous copy crashed or was ended; the lock is ours now.
            return true;
        }
    }

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool AllowSetForegroundWindow(int processId);
}
