using System.Runtime.InteropServices;
using EcoLink.Core;

namespace EcoLink.App.Services;

/// <summary>
/// Moves the mouse, types and draws for a device that the user allowed to do so. Windows itself keeps this away
/// from programs that run as administrator, from its own questions and from the lock screen.
/// </summary>
internal static partial class PcInput
{
    /// <summary>A finger moves the pointer a bit further than itself; Windows adds its own acceleration.</summary>
    private const float PointerSpeed = 1.6f;
    private const float WheelSpeed = 2.5f;
    private const int MaxText = 4000;
    private static (float X, float Y) _move, _wheel;

    public static void Handle(PointerInput input)
    {
        switch (input.Action)
        {
            case "move":
                var (x, y) = Whole(ref _move, input.ToX * PointerSpeed, input.ToY * PointerSpeed);
                if ((x, y) != (0, 0)) Mouse(MouseMove, x, y);
                break;
            case "wheel":
                var (right, down) = Whole(ref _wheel, input.ToX * WheelSpeed, input.ToY * WheelSpeed);
                // The content follows the fingers, as on a touch screen.
                if (down != 0) Mouse(Wheel, data: down);
                if (right != 0) Mouse(HorizontalWheel, data: -right);
                break;
            case "click":
                Click(LeftDown, LeftUp);
                break;
            case "double_click":
                Click(LeftDown, LeftUp);
                Click(LeftDown, LeftUp);
                break;
            case "right_click":
                Click(RightDown, RightUp);
                break;
            case "middle_click":
                Click(MiddleDown, MiddleUp);
                break;
            case "button_down":
                Mouse(LeftDown);
                _isHeld = true;
                break;
            case "button_up":
                Mouse(LeftUp);
                _isHeld = false;
                break;
            case "text":
                Type(input.Text.Length > MaxText ? input.Text[..MaxText] : input.Text);
                break;
            case "key":
                Press(input.Text);
                break;
            case "pen_down" or "pen_move" or "pen_up":
                Pen.Draw(input);
                break;
        }
    }

    private static bool _isHeld;

    /// <summary>A device that disappears while it drags something must not leave the mouse button pressed.</summary>
    public static void Release()
    {
        if (!_isHeld) return;
        _isHeld = false;
        Mouse(LeftUp);
    }

    /// <summary>Slow movements are less than a pixel each; nothing of them is lost.</summary>
    private static (int, int) Whole(ref (float X, float Y) rest, float x, float y)
    {
        if (!float.IsFinite(x) || !float.IsFinite(y)) return (0, 0);
        rest = (Math.Clamp(rest.X + x, -5000, 5000), Math.Clamp(rest.Y + y, -5000, 5000));
        var whole = ((int)rest.X, (int)rest.Y);
        rest = (rest.X - whole.Item1, rest.Y - whole.Item2);
        return whole;
    }

    // ---- Keys --------------------------------------------------------------

    /// <summary>Letters and digits are their own key code.</summary>
    private static readonly Dictionary<string, ushort> Keys = new()
    {
        ["enter"] = 0x0D, ["escape"] = 0x1B, ["backspace"] = 0x08, ["tab"] = 0x09, ["space"] = 0x20, ["delete"] = 0x2E, ["insert"] = 0x2D,
        ["left"] = 0x25, ["up"] = 0x26, ["right"] = 0x27, ["down"] = 0x28, ["home"] = 0x24, ["end"] = 0x23, ["page_up"] = 0x21, ["page_down"] = 0x22,
        ["ctrl"] = 0xA2, ["shift"] = 0xA0, ["alt"] = 0xA4, ["win"] = 0x5B, ["menu"] = 0x5D, ["print_screen"] = 0x2C,
        ["volume_mute"] = 0xAD, ["volume_down"] = 0xAE, ["volume_up"] = 0xAF,
        ["plus"] = 0xBB, ["minus"] = 0xBD, ["comma"] = 0xBC, ["period"] = 0xBE,
    };

    /// <summary>These share their code with the number pad.</summary>
    private static readonly HashSet<ushort> Extended = [0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5D, 0xAD, 0xAE, 0xAF];

    /// <summary>Null for an unknown name.</summary>
    internal static ushort? KeyCode(string name)
    {
        name = name.Trim().ToLowerInvariant();
        if (Keys.TryGetValue(name, out var code)) return code;
        if (name is [>= 'a' and <= 'z' or >= '0' and <= '9']) return char.ToUpperInvariant(name[0]);
        return name.StartsWith('f') && int.TryParse(name[1..], out var number) && number is >= 1 and <= 24 ? (ushort)(0x70 + number - 1) : null;
    }

    private static void Press(string combination)
    {
        var keys = combination.Split('+').Select(KeyCode).ToList();
        // Half of a combination could do something else, for example close a window.
        if (keys.Count is 0 or > 4 || keys.Any(k => k is null)) return;
        var down = keys.Select(k => Key(k!.Value, 0));
        var up = Enumerable.Reverse(keys).Select(k => Key(k!.Value, KeyUp));
        Send([.. down, .. up]);
    }

    private static Input Key(ushort code, uint flags) => new()
    {
        Type = 1,
        Key = new KeyboardInput { Code = code, Scan = (ushort)MapVirtualKey(code, 0), Flags = flags | (Extended.Contains(code) ? ExtendedKey : 0) },
    };

    /// <summary>Independent of the keyboard layout, so every character arrives as it is.</summary>
    private static void Type(string text)
    {
        var inputs = new List<Input>();
        foreach (var character in text.ReplaceLineEndings("\n"))
        {
            if (character is '\n' or '\t')
            {
                var code = (ushort)(character == '\n' ? 0x0D : 0x09);
                inputs.AddRange([Key(code, 0), Key(code, KeyUp)]);
            }
            else if (!char.IsControl(character))
            {
                inputs.Add(new Input { Type = 1, Key = new KeyboardInput { Scan = character, Flags = Unicode } });
                inputs.Add(new Input { Type = 1, Key = new KeyboardInput { Scan = character, Flags = Unicode | KeyUp } });
            }
        }
        Send([.. inputs]);
    }

    // ---- Mouse -------------------------------------------------------------

    private static void Click(uint down, uint up)
    {
        Mouse(down);
        Mouse(up);
    }

    private static void Mouse(uint flags, int x = 0, int y = 0, int data = 0) =>
        Send([new Input { Mouse = new MouseInput { X = x, Y = y, Data = data, Flags = flags } }]);

    private static void Send(Input[] inputs)
    {
        if (inputs.Length > 0) SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<Input>());
    }

    private const uint MouseMove = 0x1, LeftDown = 0x2, LeftUp = 0x4, RightDown = 0x8, RightUp = 0x10, MiddleDown = 0x20, MiddleUp = 0x40,
        Wheel = 0x800, HorizontalWheel = 0x1000;
    private const uint ExtendedKey = 0x1, KeyUp = 0x2, Unicode = 0x4;

    [StructLayout(LayoutKind.Explicit, Size = 40)]
    private struct Input
    {
        [FieldOffset(0)] public uint Type;
        [FieldOffset(8)] public MouseInput Mouse;
        [FieldOffset(8)] public KeyboardInput Key;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MouseInput
    {
        public int X, Y, Data;
        public uint Flags, Time;
        public nint Extra;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KeyboardInput
    {
        public ushort Code, Scan;
        public uint Flags, Time;
        public nint Extra;
    }

    [LibraryImport("user32.dll")]
    private static partial uint SendInput(uint count, [In] Input[] inputs, int size);

    [LibraryImport("user32.dll", EntryPoint = "MapVirtualKeyW")]
    private static partial uint MapVirtualKey(uint code, uint kind);

    // ---- Pen ---------------------------------------------------------------

    /// <summary>The drawing pad covers the main screen.</summary>
    private static partial class Pen
    {
        private const uint PenKind = 3, InRange = 0x2, InContact = 0x4, Primary = 0x2000, Down = 0x10000, Update = 0x20000, Up = 0x40000;
        private static nint _device;
        private static bool _touches;

        public static void Draw(PointerInput input)
        {
            if (!float.IsFinite(input.X) || !float.IsFinite(input.Y) || !float.IsFinite(input.Pressure)) return;
            if (_device == 0) _device = CreateSyntheticPointerDevice(PenKind, 1, 1);
            if (_device == 0) return;
            // Lost messages must not leave the pen on the paper or lift it twice.
            if (input.Action != "pen_up" && !_touches) (_touches, input) = (true, input with { Action = "pen_down" });
            else if (input.Action == "pen_up" && !_touches) return;
            else if (input.Action == "pen_down") input = input with { Action = "pen_move" };
            else if (input.Action == "pen_up") _touches = false;
            var info = new PenInfo
            {
                Type = PenKind,
                PointerType = PenKind,
                Flags = Primary | input.Action switch
                {
                    "pen_down" => InRange | InContact | Down,
                    "pen_move" => InRange | InContact | Update,
                    _ => Up,
                },
                X = (int)(Math.Clamp(input.X, 0, 1) * (GetSystemMetrics(0) - 1)),
                Y = (int)(Math.Clamp(input.Y, 0, 1) * (GetSystemMetrics(1) - 1)),
                Mask = 1,
                Pressure = (uint)(Math.Clamp(input.Pressure, 0, 1) * 1024),
            };
            InjectSyntheticPointerInput(_device, in info, 1);
        }

        /// <summary>POINTER_TYPE_INFO with a POINTER_PEN_INFO, on 64-bit Windows.</summary>
        [StructLayout(LayoutKind.Explicit, Size = 152)]
        private struct PenInfo
        {
            [FieldOffset(0)] public uint Type;
            [FieldOffset(8)] public uint PointerType;
            [FieldOffset(20)] public uint Flags;
            [FieldOffset(40)] public int X;
            [FieldOffset(44)] public int Y;
            [FieldOffset(108)] public uint Mask;
            [FieldOffset(112)] public uint Pressure;
        }

        [LibraryImport("user32.dll")]
        private static partial nint CreateSyntheticPointerDevice(uint kind, uint count, uint feedback);

        [LibraryImport("user32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static partial bool InjectSyntheticPointerInput(nint device, in PenInfo info, uint count);

        [LibraryImport("user32.dll")]
        private static partial int GetSystemMetrics(int index);
    }
}
