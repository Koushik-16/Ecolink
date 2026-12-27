using Avalonia;
using EcoLink.Linux.Services;

namespace EcoLink.Linux;

internal static class Program
{
    public const string BackgroundArgument = "--background", SendArgument = "--send";

    public static OnlyCopy Copy { get; private set; } = null!;

    [STAThread]
    private static int Main(string[] arguments)
    {
        // ecolink --send <files>, as in the "Send to" menu of file managers
        var files = arguments is [SendArgument, ..] ? arguments[1..].Select(Path.GetFullPath).Where(Path.Exists).ToArray() : [];
        // Nobody else on this PC may look inside.
        Directory.CreateDirectory(App.DataDirectory, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        // The folder may be older than this rule.
        File.SetUnixFileMode(App.DataDirectory, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        if (OnlyCopy.Take(App.DataDirectory, files) is not { } copy) return 0;
        using (Copy = copy)
        {
            (App.StartsHidden, App.FilesToSend) = (arguments.Contains(BackgroundArgument), files);
            return Build().StartWithClassicDesktopLifetime(arguments, Avalonia.Controls.ShutdownMode.OnExplicitShutdown);
        }
    }

    public static AppBuilder Build() => AppBuilder.Configure<App>().UsePlatformDetect().WithInterFont()
        .With(new X11PlatformOptions { WmClass = "ecolink" });
}
