namespace EcoLink.Core;

/// <summary>
/// The mouse or a finger on the picture of a device. A device with "live_touch" feels every movement at once; older ones
/// get a finished tap or swipe. Used on the UI thread. All positions are from 0 to 1.
/// </summary>
public sealed class RemotePointer(DeviceHub hub, Device device)
{
    /// <summary>More would only fill the network: no screen shows it.</summary>
    private const long MoveMs = 8;
    private const int WheelMs = 50;
    private const double WheelStep = 0.2;
    private static readonly TimeSpan LongPress = TimeSpan.FromMilliseconds(500);

    private (double X, double Y) _start, _last;
    private long _downAt, _movedAt;
    private bool _isLive, _isWaiting, _hasMoved;

    public bool IsDown { get; private set; }

    public void Down(double x, double y)
    {
        // Another button, or the release got lost.
        if (IsDown) Up();
        (_start, _last) = ((x, y), (x, y));
        _downAt = Environment.TickCount64;
        _movedAt = _downAt;
        (IsDown, _hasMoved) = (true, false);
        _isLive = device.Features.Contains("live_touch");
        if (_isLive) Touch("touch_down");
    }

    public void Move(double x, double y)
    {
        if (!IsDown || (x, y) == _last) return;
        _last = (x, y);
        _hasMoved = true;
        if (!_isLive || _isWaiting) return;
        if (Environment.TickCount64 - _movedAt >= MoveMs) SendMove();
        else SendMoveSoon();
    }

    private async void SendMoveSoon()
    {
        _isWaiting = true;
        await Task.Delay((int)MoveMs);
        _isWaiting = false;
        if (IsDown && _hasMoved) SendMove();
    }

    private void SendMove()
    {
        _hasMoved = false;
        _movedAt = Environment.TickCount64;
        Touch("touch_move");
    }

    /// <summary>Also when the pointer leaves the window, so that no finger stays on the screen of the device.</summary>
    public void Up()
    {
        if (!IsDown) return;
        IsDown = false;
        if (_isLive)
        {
            Touch("touch_up");
            return;
        }
        var time = TimeSpan.FromMilliseconds(Environment.TickCount64 - _downAt);
        var moved = Math.Max(Math.Abs(_last.X - _start.X), Math.Abs(_last.Y - _start.Y)) > 0.015;
        if (moved) Send("swipe", _start, _last, time);
        else Send(time >= LongPress ? "long_press" : "tap", _start);
    }

    private void Touch(string action) => Send(action, _last, default, TimeSpan.FromMilliseconds(Environment.TickCount64 - _downAt));

    // ---- Wheel -------------------------------------------------------------

    private double _wheel;
    private (double X, double Y) _wheelAt;

    /// <param name="steps">1 for one step of the wheel away from the user.</param>
    public async void Wheel(double x, double y, double steps)
    {
        var isWaiting = _wheel != 0;
        _wheel += steps;
        _wheelAt = (x, y);
        if (isWaiting) return;
        await Task.Delay(WheelMs);
        var distance = _wheel * WheelStep;
        _wheel = 0;
        if (distance != 0) Send("scroll", _wheelAt, (_wheelAt.X, Math.Clamp(_wheelAt.Y + distance, 0, 1)), TimeSpan.FromMilliseconds(120));
    }

    /// <summary>For example "back", "home" or "text".</summary>
    public void Send(string action, (double X, double Y) at = default, (double X, double Y) to = default, TimeSpan time = default, string text = "") =>
        hub.Send(device, new FeatureMessage.PointerInput(new PointerInput(
            action, (float)at.X, (float)at.Y, (float)to.X, (float)to.Y, (uint)Math.Clamp(time.TotalMilliseconds, 0, 60_000), text, 0)));
}
