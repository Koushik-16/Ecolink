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
