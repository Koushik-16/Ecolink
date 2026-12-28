namespace EcoLink.Core;

/// <summary>The average speed of the last seconds, as on all devices with EcoLink.</summary>
internal sealed class SpeedMeter
{
    private const int WindowMs = 3000, FirstMs = 500;
    private readonly Queue<(long Ms, ulong Bytes)> _samples = new();
    private (long Ms, ulong Bytes) _last;
    private long _start;

    public void Add(long nowMs, ulong bytes)
    {
        if (_samples.Count == 0 || bytes < _last.Bytes)
        {
            _samples.Clear();
            _start = nowMs;
        }
        _last = (nowMs, bytes);
        _samples.Enqueue(_last);
        Trim(nowMs);
    }

    public void Clear() => _samples.Clear();

    /// <summary>Bytes in one second. 0 while it is unknown, and when nothing arrived for some time.</summary>
    public double At(long nowMs)
    {
        Trim(nowMs);
        if (_samples.Count == 0) return 0;
        var first = _samples.Peek();
        return nowMs - first.Ms < FirstMs ? 0 : (_last.Bytes - first.Bytes) * 1000.0 / (nowMs - first.Ms);
    }

    /// <summary>Before that, the time that is left would jump.</summary>
    public bool IsSteady(long nowMs) => _samples.Count > 0 && nowMs - _start >= WindowMs;

    /// <summary>One sample before the window stays, so that the average covers all of it.</summary>
    private void Trim(long nowMs)
    {
        while (_samples.Count > 1 && nowMs - _samples.ElementAt(1).Ms >= WindowMs) _samples.Dequeue();
        if (_samples.Count == 1 && nowMs - _samples.Peek().Ms >= WindowMs)
        {
            _samples.Dequeue();
            _samples.Enqueue(_last with { Ms = nowMs });
        }
    }
}
