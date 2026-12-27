using EcoLink.Core;

namespace EcoLink.Tests;

public sealed class SavingTests : HubTest
{
    [Fact]
    public void EverythingIsSavedInOrderWhenEcoLinkCloses()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        // As when a slider is dragged.
        for (var i = 0; i <= 500; i++) pc.SetSetting("volume", $"{i}");
        for (var i = 0; i < 50; i++) pc.SetSetting($"key{i}", $"{i}");
        Assert.Equal("500", pc.GetSetting("volume"));
        pc.Dispose();
        _hubs.Clear();

        var again = Open("Desk", DeviceKind.Pc);
        Assert.Equal("500", again.GetSetting("volume"));
        Assert.All(Enumerable.Range(0, 50), i => Assert.Equal($"{i}", again.GetSetting($"key{i}")));
        Assert.Null(again.GetSetting("never saved"));
    }

    [Fact]
    public void TheLogContainsWhatWasJustWrittenAndPairingsSurvive()
    {
        var (pc, _) = Pair();
        Assert.Equal(["paired", "connected"], pc.GetLog().Select(e => e.Kind).Order().Reverse());
        pc.ClearLog();
        Assert.Empty(pc.GetLog());
        var port = pc.Port;
        pc.Stop();
        pc.Start();
        // Nothing here could tell the phone about another port.
        Assert.Equal(port, pc.Port);
        Assert.Single(pc.Devices);
        WaitUntil(() => pc.Devices[0].IsConnected, "connected again");
    }

    [Fact]
    public void AListChangesOnlyWhereItDiffers()
    {
        var random = new Random(1);
        for (var round = 0; round < 2000; round++)
        {
            var before = Enumerable.Range(0, random.Next(round % 10 == 0 ? 80 : 12)).Select(_ => random.Next(6)).ToList();
            var after = Enumerable.Range(0, random.Next(round % 10 == 0 ? 80 : 12)).Select(_ => random.Next(6)).ToList();
            var shown = new ShownList<int>();
            shown.Show(before);
            shown.Show(after);
            Assert.Equal(after, shown);
        }

        var messages = new ShownList<string>();
        var changes = 0;
        messages.CollectionChanged += (_, _) => changes++;
        messages.Show([.. Enumerable.Range(0, 300).Select(i => $"{i}")]);
        Assert.Equal(1, changes);
        messages.Show([.. messages]);
        Assert.Equal(1, changes);
        messages.Show(["new", .. messages]);
        Assert.Equal(2, changes);
        Assert.Equal(301, messages.Count);
    }
}
