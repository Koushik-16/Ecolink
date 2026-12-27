namespace EcoLink.Core;

public enum LinkKind { None, Network, Bluetooth }

/// <summary>One device on the map, with the last part of the way to it.</summary>
/// <param name="X">0 is the left border of the map, 1 the right one.</param>
/// <param name="Through">The device that passes everything on. Null: the line starts at this PC.</param>
/// <param name="Sends">Files are on their way from this PC to the device.</param>
public sealed record MapDevice(Device Device, double X, double Y, LinkKind Link, MapDevice? Through, bool Sends, bool Receives)
{
    /// <summary>For the tooltip and for screen readers.</summary>
    public string Text => string.Join(", ", new[]
    {
        Device.Label,
        Link switch
        {
            LinkKind.None => Device.StatusText.ToLowerInvariant(),
            LinkKind.Bluetooth => "connected over Bluetooth",
            _ => "connected over the network",
        },
        Through is null ? "" : $"through {Through.Device.Label}",
        (Sends, Receives) switch { (true, true) => "sending and receiving files", (true, false) => "receives files from this PC", (false, true) when !Device.SendsStream => "sends files to this PC", _ => "" },
        Link != LinkKind.None && Device.SendsStream ? "streams to this PC" : "",
    }.Where(t => t.Length > 0));
}

/// <summary>Where the devices are around this PC and how they are connected. This PC is in the middle, at 0.5, 0.5.</summary>
public static class ConnectionMap
{
    /// <summary>Dots on the lines move this far in a second, in units of the screen.</summary>
    public const double Speed = 36;
    /// <summary>From one dot to the next.</summary>
    public const double DotDistance = 18;
    /// <summary>Without a transfer, one faint dot goes each way at this speed: both devices can send at any time.</summary>
    public const double IdleSpeed = 24;
    public const double IdleOpacity = 0.4;

    /// <summary>The radius of the circle around a device.</summary>
    public const double Radius = 22;
    public const double LabelHeight = 20, MaxLabelWidth = 104, MinLabelWidth = 44;

    /// <summary>How wide the name under a device can be without touching its neighbours.</summary>
    /// <param name="places">The middle of every circle on the map, also of this one.</param>
    public static double LabelWidth((double X, double Y) at, IEnumerable<(double X, double Y)> places)
    {
        var width = MaxLabelWidth;
        foreach (var (x, y) in places.Where(p => p != at && Math.Abs(p.Y - at.Y) < 2 * Radius + LabelHeight))
        {
            // Next to another name, and next to its circle.
            width = Math.Min(width, Math.Min(Math.Abs(x - at.X) - 4, 2 * (Math.Abs(x - at.X) - Radius)));
        }
        return Math.Max(width, MinLabelWidth);
    }

    public static IReadOnlyList<MapDevice> Build(DeviceHub hub)
    {
        // A device that is reached through another one follows it, so that lines do not cross.
        List<Device> order = [];
        foreach (var direct in hub.Devices.Where(d => MiddleOf(hub, d) is null))
        {
            order.Add(direct);
            order.AddRange(hub.Devices.Where(d => MiddleOf(hub, d) == direct));
        }
        order.AddRange(hub.Devices.Except(order).ToList());

        var map = new Dictionary<Device, MapDevice>();
        // The first one is to the right; with two, the second is to the left. Nothing is straight below this PC, where
        // its name is.
        var turn = order.Count % 4 == 0 ? 0.5 : 0;
        for (var i = 0; i < order.Count; i++)
        {
            var device = order[i];
            var angle = 2 * Math.PI * (i + turn) / order.Count;
            var middle = MiddleOf(hub, device) is { } other ? map.GetValueOrDefault(other) : null;
            var (sends, receives) = FilesOf(hub, device);
            map[device] = new MapDevice(device, 0.5 + 0.5 * Math.Cos(angle), 0.5 + 0.5 * Math.Sin(angle), LinkOf(device, middle), middle, sends, receives);
        }
        // What goes to a device behind another one also passes the first part of the way.
        foreach (var far in map.Values.Where(m => m.Through is not null).ToList())
        {
            var near = map[far.Through!.Device];
            map[near.Device] = near with { Sends = near.Sends || far.Sends, Receives = near.Receives || far.Receives };
        }
        return [.. order.Select(d => map[d])];
    }

    private static Device? MiddleOf(DeviceHub hub, Device device) =>
        device is { IsConnected: true, ThroughId.Length: > 0 } ? hub.Devices.FirstOrDefault(d => d.Id == device.ThroughId && d is { IsConnected: true, ThroughId.Length: 0 }) : null;

    private static LinkKind LinkOf(Device device, MapDevice? middle) =>
        !device.IsConnected ? LinkKind.None
        // Bluetooth is a part of the way: the first one, if the device in between itself uses it.
        : device.IsOnBluetooth && middle is not { Link: LinkKind.Bluetooth } ? LinkKind.Bluetooth
        : LinkKind.Network;

    private static (bool Sends, bool Receives) FilesOf(DeviceHub hub, Device device)
    {
        if (!device.IsConnected) return default;
        var running = hub.Transfers.Items.Where(t => t.IsRunning && t.DeviceId == device.Id).Select(t => t.Outgoing)
            .Concat(hub.Sync.Folders.Where(f => f.IsRunning && f.DeviceId == device.Id).Select(f => f.ToDevice)).ToList();
        return (running.Contains(true), running.Contains(false) || device.SendsStream);
    }
}
