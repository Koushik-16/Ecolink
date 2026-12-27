using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>More than one PC among the devices.</summary>
public sealed class SeveralPcTests : HubTest
{
    private void PairWith(DeviceHub scanner, DeviceHub shower)
    {
        var pairing = scanner.PairAsync(shower.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted, "pairing");
        pairing.GetAwaiter().GetResult();
    }

    private static Device? Of(DeviceHub hub, DeviceHub other) => hub.Devices.FirstOrDefault(d => d.Id == other.DeviceId);
    private static bool Connected(DeviceHub one, DeviceHub other) => Of(one, other) is { IsConnected: true } && Of(other, one) is { IsConnected: true };

    private void SendFile(DeviceHub from, DeviceHub to, string name, int size)
    {
        var bytes = new byte[size];
        new Random(size).NextBytes(bytes);
        var file = Path.Combine(_root, name);
        File.WriteAllBytes(file, bytes);
        _ = from.Transfers.SendAsync(Of(from, to)!, [file]);
        var arrived = Path.Combine(to.DownloadFolder, name);
        WaitUntil(() => to.Transfers.Items.Any(t => t is { Outgoing: false, IsRunning: false } && t.Name == name) && File.Exists(arrived), $"{name} arrives");
        Assert.Equal(bytes, File.ReadAllBytes(arrived));
    }

    [Fact]
    public void TwoPcsShareFilesInBothDirectionsAndFindEachOtherAgain()
    {
        var desk = Open("Desk", DeviceKind.Pc, FreePort());
        var port = FreePort();
        var laptop = Open("Laptop", DeviceKind.Pc, port);
        PairWith(laptop, desk);
        WaitUntil(() => Connected(desk, laptop), "the PCs connect");
        Assert.Equal(DeviceKind.Pc, Of(desk, laptop)!.Kind);
        SendFile(desk, laptop, "to the laptop.bin", 3_000_000);
        SendFile(laptop, desk, "to the desk.bin", 2_000_000);

        laptop.Dispose();
        _hubs.Remove(laptop);
        WaitUntil(() => desk.Devices is [{ IsConnected: false }], "the laptop is gone");
        laptop = Open("Laptop", DeviceKind.Pc, port);
        WaitUntil(() => Connected(desk, laptop), "connected again");
        SendFile(desk, laptop, "after the restart.bin", 1000);
    }

    [Fact]
    public void ANewPcAlsoMeetsThePhonesOfTheFirstOne()
    {
        var (desk, phone) = Pair();
        var laptop = Open("Laptop", DeviceKind.Pc, FreePort());
        PairWith(laptop, desk);
        WaitUntil(() => Connected(laptop, phone), "the first PC introduces the phone and the laptop");
        Assert.True(Connected(desk, phone));
        Assert.Equal(2, phone.Devices.Count);
        SendFile(phone, laptop, "photo.bin", 500_000);
    }

    [Fact]
    public void WithoutIntroductionsEveryPairIsMadeByHand()
    {
        var (desk, phone) = Pair();
        desk.ConnectsDevices = false;
        var laptop = Open("Laptop", DeviceKind.Pc, FreePort());
        laptop.ConnectsDevices = false;
        PairWith(laptop, desk);
        WaitUntil(() => Connected(desk, laptop), "the PCs connect");
        Assert.Null(Of(laptop, phone));
        PairWith(phone, laptop);
        WaitUntil(() => Connected(laptop, phone), "the phone and the laptop connect");
        Assert.Equal(2, phone.Devices.Count);
    }

    [Fact]
    public void AfterADeviceIsRemovedOnOnePcTheOtherKeepsIt()
    {
        var (desk, phone) = Pair();
        var laptop = Open("Laptop", DeviceKind.Pc, FreePort());
        PairWith(laptop, desk);
        WaitUntil(() => Connected(laptop, phone) && Connected(desk, laptop), "all are connected");
        laptop.Remove(Of(laptop, desk)!);
        WaitUntil(() => Of(desk, laptop) is null, "the PCs forget each other");
        Assert.True(Connected(desk, phone));
    }
}
