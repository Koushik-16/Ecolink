using Microsoft.UI.Windowing;
using Windows.Graphics;

namespace EcoLink.App.Services;

/// <summary>Remembers where the user put the main window. Read before the database is open.</summary>
internal static class WindowPlace
{
    private static string FilePath => Path.Combine(App.DataDirectory, "window.txt");

    public static RectInt32? Load()
    {
        try
        {
            var n = File.ReadAllText(FilePath).Split(' ').Select(int.Parse).ToArray();
            if (n is not [var x, var y, var width, var height] || width < 300 || height < 300) return null;
            // The screen it was on may be gone.
            var area = DisplayArea.GetFromRect(new RectInt32(x, y, width, height), DisplayAreaFallback.Nearest).WorkArea;
            width = Math.Min(width, area.Width);
            height = Math.Min(height, area.Height);
            return new RectInt32(
                Math.Clamp(x, area.X, area.X + area.Width - width), Math.Clamp(y, area.Y, area.Y + area.Height - height), width, height);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or FormatException or OverflowException)
        {
            return null;
        }
    }

    public static void Save(AppWindow window)
    {
        if (window.Presenter is OverlappedPresenter { State: not OverlappedPresenterState.Restored }) return;
        try
        {
            File.WriteAllText(FilePath, $"{window.Position.X} {window.Position.Y} {window.Size.Width} {window.Size.Height}");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // It opens at the usual place next time.
        }
    }
}
