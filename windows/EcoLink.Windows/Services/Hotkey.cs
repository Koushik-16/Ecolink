using System.Runtime.InteropServices;

namespace EcoLink.App.Services;

/// <summary>Ctrl + Alt + Shift + V, wherever the user is.</summary>
public sealed partial class Hotkey : IDisposable
{
    private const uint Alt = 1, Control = 2, Shift = 4, NoRepeat = 0x4000;
    private const uint HotkeyMessage = 0x0312;
    private const int Id = 1;

    private readonly nint _window;
    private readonly Action _pressed;
    private readonly WindowProcedure _procedure; // must live as long as the window uses it

    public Hotkey(nint window, Action pressed)
    {
        _window = window;
        _pressed = pressed;
        _procedure = OnMessage;
        SetWindowSubclass(window, _procedure, Id, 0);
        // Fails if another program has taken it; the page is still in the app.
        RegisterHotKey(window, Id, Control | Alt | Shift | NoRepeat, 'V');
    }

    public void Dispose()
    {
        UnregisterHotKey(_window, Id);
        RemoveWindowSubclass(_window, _procedure, Id);
    }

    private nint OnMessage(nint window, uint message, nint wParam, nint lParam, nuint id, nuint data)
    {
        if (message == HotkeyMessage && wParam == Id) _pressed();
        return DefSubclassProc(window, message, wParam, lParam);
    }

    private delegate nint WindowProcedure(nint window, uint message, nint wParam, nint lParam, nuint id, nuint data);

    [LibraryImport("comctl32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool SetWindowSubclass(nint window, WindowProcedure procedure, nuint id, nuint data);

    [LibraryImport("comctl32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool RemoveWindowSubclass(nint window, WindowProcedure procedure, nuint id);

    [LibraryImport("comctl32.dll")]
    private static partial nint DefSubclassProc(nint window, uint message, nint wParam, nint lParam);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool RegisterHotKey(nint window, int id, uint modifiers, uint key);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool UnregisterHotKey(nint window, int id);
}
