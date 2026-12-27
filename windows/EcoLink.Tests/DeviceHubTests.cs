using EcoLink.Core;

namespace EcoLink.Tests;

public sealed class DeviceHubTests : HubTest
{
    [Fact]
    public void PairedDeviceIsShownWithItsBatteryAndLogged()
    {
        var (pc, phone) = Pair();
        var device = Assert.Single(pc.Devices);
        Assert.Equal(("Pocket", DeviceKind.Phone, phone.DeviceId), (device.Name, device.Kind, device.Id));
        Assert.True(device.CanReceiveFiles);
        phone.SetStatus(42, charging: true);
        WaitUntil(() => device.BatteryText == "42% · charging", "battery");
        WaitUntil(() => device is { LatencyMs: not null, StatusText: "Connected" }, "latency");
        Assert.Equal(["connected", "paired"], pc.GetLog().Select(e => e.Kind));
    }

    [Fact]
    public void DevicesAreRememberedAndReconnectAfterARestart()
    {
        var (pc, phone) = Pair();
        var port = pc.Port;
        pc.Dispose();
        _hubs.Remove(pc);
        WaitUntil(() => !phone.Devices[0].IsConnected, "offline");
        Assert.Contains("last seen", phone.Devices[0].StatusText);

        var restarted = Open("Desk", DeviceKind.Pc, port);
        Assert.Equal("Pocket", Assert.Single(restarted.Devices).Name);
        Assert.NotNull(restarted.Devices[0].LastSeen);
        WaitUntil(() => restarted.Devices[0].IsConnected && phone.Devices[0].IsConnected, "reconnected");
    }

    [Fact]
    public void TheUserChoosesWhereFilesAreSaved()
    {
        var hub = Open("Desk", DeviceKind.Pc);
        var usual = hub.DownloadFolder;
        var root = Directory.CreateTempSubdirectory("ecolink-test").FullName;
        try
        {
            var chosen = Path.Combine(root, "Received");
            Assert.True(DeviceHub.CanSaveIn(chosen));
            Assert.Empty(Directory.GetFileSystemEntries(chosen));
            hub.ChangeDownloadFolder(chosen);
            Assert.Equal((chosen, false), (hub.DownloadFolder, hub.IsDownloadFolderMissing));

            // A folder that cannot exist, like one on a drive that is not connected.
            var file = Path.Combine(root, "file");
            File.WriteAllText(file, "");
            var missing = Path.Combine(file, "Received");
            Assert.False(DeviceHub.CanSaveIn(missing));
            hub.ChangeDownloadFolder(missing);
            Assert.Equal((usual, true), (hub.DownloadFolder, hub.IsDownloadFolderMissing));

            hub.ChangeDownloadFolder(chosen);
            Assert.Equal((chosen, false), (hub.DownloadFolder, hub.IsDownloadFolderMissing));
        }
        finally
        {
            Directory.Delete(root, recursive: true);
        }
    }

    [Fact]
    public void RemovingADeviceRemovesItOnBothSides()
    {
        var (pc, phone) = Pair();
        pc.Remove(pc.Devices[0]);
        WaitUntil(() => pc.Devices.Count == 0 && phone.Devices.Count == 0, "removed");
        Assert.Equal("removed", pc.GetLog()[0].Kind);
    }

    [Fact]
    public void AWakeUpCallRingsTheOtherDevice()
    {
        var (pc, phone) = Pair();
        var rings = new List<string>();
        phone.Called += caller => rings.Add(caller.Name);
        var call = pc.WakeAsync(pc.Devices[0]);
        Assert.Equal("Calling…", pc.Devices[0].StatusText);
        WaitUntil(() => rings.Count > 0, "ringing");
        Assert.Equal(["Desk"], rings);
        Assert.Equal("called_us", phone.GetLog()[0].Kind);
        Assert.Equal("called", pc.GetLog()[0].Kind);
        Assert.False(call.IsCompleted);
    }

    [Fact]
    public async Task ACallReachesADeviceThatWakesUpLater()
    {
        var (pc, phone) = Pair();
        var port = phone.Port;
        phone.Dispose();
        _hubs.Remove(phone);
        WaitUntil(() => !pc.Devices[0].IsConnected, "offline");
        var call = pc.WakeAsync(pc.Devices[0]);
        var signal = Assert.Single(_signals);
        Assert.Equal(19, signal.Data.Length); // more does not fit in a Bluetooth advertisement
        Assert.False(signal.Ended);

        var woken = Open("Pocket", DeviceKind.Phone, port);
        var rings = 0;
        woken.Called += _ => rings++;
        WaitUntil(() => rings > 0 && call.IsCompleted, "answered");
        Assert.True(await call);
        Assert.True(signal.Ended);
        Assert.False(pc.Devices[0].IsCalling);
    }

    [Fact]
    public void StatusTextsChangeWithoutTheUser()
    {
        var (pc, _) = Pair();
        var (phone, changed, days) = (pc.Devices[0], new List<string?>(), 0);
        phone.PropertyChanged += (_, e) => changed.Add(e.PropertyName);
        pc.DayChanged += () => days++;

        pc.Refresh(DateTime.Now);
        Assert.Equal("Connected", phone.StatusText);
        // Nothing was heard for a while.
        pc.Refresh(DateTime.Now + Device.Silence + TimeSpan.FromSeconds(1));
        Assert.Equal("Checking the connection…", phone.StatusText);
        Assert.Contains(nameof(Device.StatusText), changed);
        WaitUntil(() => phone.StatusText == "Connected", "heard again");

        var before = days;
        changed.Clear();
        pc.Refresh(DateTime.Now.AddDays(1));
        Assert.Equal(before + 1, days);
        Assert.Contains(nameof(Device.StatusText), changed);
        phone.Refresh(DateTime.Now, false);
        pc.Stop();
        Assert.StartsWith("Offline", phone.StatusText);
        pc.Refresh(DateTime.Now.AddDays(1));
        Assert.StartsWith("Offline", phone.StatusText);
    }

    [Theory]
    [InlineData("192.168.1.7:47800", "Connected")]
    [InlineData("bluetooth", "Connected over Bluetooth")]
    [InlineData("relay:ab12", "Connected through Sofa")]
    [InlineData("bluetooth:ab12", "Connected through Sofa over Bluetooth")]
    [InlineData("relay:unknown", "Connected through another device")]
    public void TheStatusTellsTheWay(string address, string status)
    {
        var pc = Open("Desk", DeviceKind.Pc);
        pc.Devices.Add(Known("ab12", "Sofa"));
        pc.Devices.Add(Known("cd34", "Pocket"));
        pc.Handle(new NodeEvent.SessionUp("cd34", address, []));
        Assert.Equal(status, pc.Devices[1].StatusText);
    }

    private static Device Known(string id, string name) =>
        new(new PeerRecord(id, name, DeviceKind.Phone, "", [], [], [], 0, [], [], []));

    [Fact]
    public void AChangeOfTheWayIsNoNewConnection()
    {
        var (pc, phone) = Pair();
        var device = pc.Devices[0];
        var info = new NotificationInfo("1", "app.chat", "Chat", "Anna", "Hi", 1, [], [], true);
        phone.Send(phone.Devices[0], new FeatureMessage.NotificationPosted(info));
        WaitUntil(() => pc.Notifications.Items.Count == 1, "notification");
        var log = pc.GetLog().Count(e => e.Kind == "connected");

        pc.Handle(new NodeEvent.SessionUp(device.Id, $"relay:{device.Id}", ["files"]));
        Assert.Equal($"Connected through {device.Name}", device.StatusText);
        pc.Handle(new NodeEvent.SessionUp(device.Id, "192.168.1.7:47800", ["files", "screen"]));
        Assert.Equal("Connected", device.StatusText);
        Assert.True(device.CanMirror);
        Assert.Single(pc.Notifications.Items);
        Assert.Equal(log, pc.GetLog().Count(e => e.Kind == "connected"));

        // After a real interruption the device sends what is still there.
        pc.Handle(new NodeEvent.SessionDown(device.Id, DisconnectReason.Lost));
        pc.Handle(new NodeEvent.SessionUp(device.Id, "192.168.1.7:47800", ["files"]));
        Assert.Empty(pc.Notifications.Items);
    }

    [Fact]
    public void LargeFilesWaitForWiFiWhileBluetoothIsPartOfTheWay()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        var device = Known("ab12", "Pocket");
        pc.Devices.Add(device);
        var large = new TransferItem("1", device.Id, "Pocket", "film.mp4", true, TransferList.MaxOverBluetooth + 1);
        var small = new TransferItem("2", device.Id, "Pocket", "note.txt", true, 5);
        pc.Transfers.Items.Add(large);
        pc.Transfers.Items.Add(small);
        Assert.Equal("Waiting for Pocket", large.StatusText);

        pc.Handle(new NodeEvent.SessionUp(device.Id, $"bluetooth:{device.Id}", ["files"]));
        Assert.Equal("Connected through Pocket over Bluetooth", device.StatusText);
        Assert.False(device.CanMirror || device.CanShareCamera || device.CanShareAudio);
        Assert.Contains("Wi-Fi", large.StatusText);
        Assert.Equal("Waiting for Pocket", small.StatusText);

        pc.Handle(new NodeEvent.SessionUp(device.Id, "bluetooth", ["files"]));
        Assert.True(large.NeedsWiFi);
        pc.Handle(new NodeEvent.SessionUp(device.Id, $"relay:{device.Id}", ["files", "screen"]));
        Assert.Equal(("Connected through Pocket", true, false), (device.StatusText, device.CanMirror, large.NeedsWiFi));
        pc.Handle(new NodeEvent.SessionDown(device.Id, DisconnectReason.Lost));
        Assert.Equal("Waiting for Pocket", large.StatusText);
    }

    [Fact]
    public void AfterARestartOnlyTheNewConnectionCounts()
    {
        var (pc, phone) = Pair();
        pc.Restart();
        Assert.False(pc.Devices[0].IsConnected);
        WaitUntil(() => pc.Devices[0].IsConnected && phone.Devices[0].IsConnected, "reconnected");
        // A message arrives after everything that was still queued.
        phone.Send(phone.Devices[0], new FeatureMessage.NotificationPosted(new NotificationInfo("1", "app.chat", "Chat", "Anna", "Hi", 1, [], [], true)));
        WaitUntil(() => pc.Notifications.Items.Count == 1, "message");
        Assert.True(pc.Devices[0].IsConnected);
    }

    [Fact]
    public void AHiddenCodeCannotBeUsed()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        var phone = Open("Pocket", DeviceKind.Phone);
        var code = pc.ShowCode(TimeSpan.FromMinutes(1)).Text;
        pc.HideCode();
        var pairing = phone.PairAsync(code);
        WaitUntil(() => pairing.IsCompleted, "pairing");
        Assert.Throws<CoreException.CodeExpired>(() => pairing.GetAwaiter().GetResult());
        Assert.Empty(pc.Devices);
    }
}
