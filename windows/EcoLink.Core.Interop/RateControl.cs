namespace EcoLink.Core;

/// <summary>
/// Lowers the data rate of a live video as soon as the network cannot carry it, and slowly tries more again. So
/// everything else, for example a file, keeps its share. It works in the same way on Android.
/// </summary>
/// <param name="now">In milliseconds.</param>
public sealed class RateControl(Func<long> now)
{
    private const float Least = 0.15f, Down = 0.6f, Up = 1.15f;
    private const long DownMs = 500, UpMs = 2000;
    private long _changed = now();

    /// <summary>1 is the usual rate.</summary>
    public float Share { get; private set; } = 1;

    /// <summary>For every picture. Returns true if <see cref="Share"/> changed.</summary>
    public bool Add(bool wasDropped)
    {
        var time = now();
        // One congestion drops many pictures in a row.
        if (wasDropped ? Share < 1 && time - _changed < DownMs : Share >= 1 || time - _changed < UpMs) return false;
        var share = Math.Clamp(Share * (wasDropped ? Down : Up), Least, 1);
        _changed = time;
        if (share == Share) return false;
        Share = share;
        return true;
    }
}
