namespace EcoLink.Linux.Services;

/// <summary>
/// Zoom, brightness and white balance for the raw pictures of a camera (yuv420p). Few cameras of PCs can do that
/// themselves, and those that can all do it differently.
/// </summary>
internal sealed class CameraPicture(int width, int height)
{
    private const int Black = 16, White = 235, Gray = 128;
    private readonly byte[] _light = new byte[256], _blue = new byte[256], _red = new byte[256];
    private readonly byte[] _result = new byte[SizeOf(width, height)];
    private float _zoom = 1;
    private bool _changesColors;

    public static readonly string[] Balances = ["auto", "daylight", "cloudy", "incandescent", "fluorescent"];

    public static int SizeOf(int width, int height) => width * height * 3 / 2;

    /// <param name="exposure">In steps of light: 1 is twice as bright.</param>
    public void Set(float zoom, float exposure, string balance)
    {
        lock (_result)
        {
            _zoom = Math.Max(zoom, 1);
            // The values follow the eye, not the light.
            var gain = Math.Pow(2, exposure / 2.2);
            var (blue, red) = balance switch { "daylight" => (-4, 4), "cloudy" => (-10, 10), "incandescent" => (14, -14), "fluorescent" => (6, 4), _ => (0, 0) };
            _changesColors = exposure != 0 || blue != 0 || red != 0;
            for (var i = 0; i < 256; i++)
            {
                _light[i] = (byte)Math.Clamp(Math.Round(Black + (i - Black) * gain), Black, White);
                _blue[i] = (byte)Math.Clamp(Math.Round(Gray + (i - Gray) * gain + blue), Black, 240);
                _red[i] = (byte)Math.Clamp(Math.Round(Gray + (i - Gray) * gain + red), Black, 240);
            }
        }
    }

    /// <summary>Valid until the next call.</summary>
    public byte[] Apply(byte[] picture)
    {
        lock (_result)
        {
            if (_zoom <= 1 && !_changesColors) return picture;
            var (light, color) = (width * height, width / 2 * (height / 2));
            Part(picture, 0, width, height, _light);
            Part(picture, light, width / 2, height / 2, _blue);
            Part(picture, light + color, width / 2, height / 2, _red);
            return _result;
        }
    }

    private void Part(byte[] from, int start, int across, int down, byte[] values)
    {
        var source = from.AsSpan(start, across * down);
        var target = _result.AsSpan(start, across * down);
        if (_zoom <= 1)
        {
            for (var i = 0; i < source.Length; i++) target[i] = values[source[i]];
            return;
        }
        // The middle of the picture, drawn larger. Positions are in 1/256 of a pixel and count from the middle of a pixel.
        var step = (int)(256 / _zoom);
        var (left, top) = ((across - 1) * (256 - step) / 2, (down - 1) * (256 - step) / 2);
        for (var y = 0; y < down; y++)
        {
            var at = top + y * step;
            var (row, part) = (Math.Min(at >> 8, down - 2), at & 255);
            var upper = source.Slice(row * across, across);
            var lower = source.Slice((row + 1) * across, across);
            var line = target.Slice(y * across, across);
            var x = left;
            for (var i = 0; i < line.Length; i++, x += step)
            {
                var (column, side) = (Math.Min(x >> 8, across - 2), x & 255);
                var above = upper[column] * (256 - side) + upper[column + 1] * side;
                var below = lower[column] * (256 - side) + lower[column + 1] * side;
                line[i] = values[(above * (256 - part) + below * part) >> 16];
            }
        }
    }
}
