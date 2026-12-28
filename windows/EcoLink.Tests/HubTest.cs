using System.Collections.Concurrent;
using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>Complete hubs talking over 127.0.0.1, through the C# bindings and the Rust core.</summary>
public class HubTest : IDisposable
{
    protected readonly string _root = Directory.CreateTempSubdirectory("ecolink-test-").FullName;
    protected readonly BlockingCollection<Action> _ui = [];
    protected readonly List<DeviceHub> _hubs = [];
    protected readonly List<Signal> _signals = [];

    public void Dispose()
    {
        // A deadlock must fail the test instead of freezing the whole run.
        var disposing = Task.Run(() => _hubs.ForEach(hub => hub.Dispose()));
        Assert.True(disposing.Wait(TimeSpan.FromSeconds(20)), "Closing the hubs hangs");
        Directory.Delete(_root, recursive: true);
    }

    protected DeviceHub Open(string name, DeviceKind kind, ushort port = 0, string[]? features = null, TimeSpan? patience = null)
    {
        // As in the app: what follows an await goes on in the UI thread.
        SynchronizationContext.SetSynchronizationContext(new UiThread(_ui));
        var options = new DeviceHub.Options(Path.Combine(_root, name), port, "127.0.0.1", Discovery: false, kind, Advertise,
            Features: features is null ? null : () => features, Patience: patience ?? TimeSpan.Zero);
        var hub = new DeviceHub(options, _ui.Add);
        _hubs.Add(hub);
        hub.SetSetting("device_name", name);
        hub.Start();
        return hub;
    }

    /// <summary>As in the app, where a restarted device is found at the same address.</summary>
    protected static ushort FreePort()
    {
        using var free = new System.Net.Sockets.UdpClient(0);
        return (ushort)((System.Net.IPEndPoint)free.Client.LocalEndPoint!).Port;
    }

    private Signal Advertise(byte[] data)
    {
        _signals.Add(new Signal(data));
        return _signals[^1];
    }

    private sealed class UiThread(BlockingCollection<Action> queue) : SynchronizationContext
    {
        public override void Post(SendOrPostCallback work, object? state) => queue.Add(() => work(state));
    }

    protected sealed class Signal(byte[] data) : IDisposable
    {
        public byte[] Data => data;
        public bool Ended { get; private set; }
        public void Dispose() => Ended = true;
    }

    /// <summary>Plays the UI thread until the condition holds.</summary>
    protected void WaitUntil(Func<bool> condition, string what, int seconds = 20)
    {
        var deadline = DateTime.UtcNow.AddSeconds(seconds);
        while (!condition())
        {
            Assert.True(DateTime.UtcNow < deadline, $"Timed out: {what}");
            if (_ui.TryTake(out var action, 50)) action();
        }
    }

    /// <summary>Plays the UI thread for a while.</summary>
    protected void Pump(TimeSpan time)
    {
        var end = DateTime.UtcNow + time;
        while (end - DateTime.UtcNow is { Ticks: > 0 } left)
        {
            if (_ui.TryTake(out var action, left)) action();
        }
    }

    protected (DeviceHub Pc, DeviceHub Phone) Pair()
    {
        var pc = Open("Desk", DeviceKind.Pc, FreePort());
        var phone = Open("Pocket", DeviceKind.Phone, FreePort());
        var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted, "pairing");
        pairing.GetAwaiter().GetResult();
        WaitUntil(() => pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
        return (pc, phone);
    }
}
