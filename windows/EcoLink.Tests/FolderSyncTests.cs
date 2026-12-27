using EcoLink.Core;

namespace EcoLink.Tests;

public sealed class FolderSyncTests : HubTest
{
    private static readonly DateTime Old = new(2026, 1, 2, 3, 4, 6, DateTimeKind.Utc);
    private int _version;

    private void Write(string folder, string name, string text)
    {
        var path = Path.Combine(folder, name);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllText(path, text);
        // Each change has its own time, as in real life, and none is too recent to be copied.
        File.SetLastWriteTimeUtc(path, Old.AddMinutes(++_version));
    }

    private static string Read(string folder, string name) => File.ReadAllText(Path.Combine(folder, name));

    private void Check(DeviceHub hub, SyncedFolder folder)
    {
        hub.Sync.CheckNow(folder);
        WaitUntil(() => !folder.IsRunning, "check");
        Assert.Contains("p to date", folder.Status);
    }

    [Fact]
    public void AFolderOfADeviceIsCopiedAndKeptUpToDate()
    {
        var (pc, phone) = Pair();
        var trip = Path.Combine(phone.DownloadFolder, "Trip");
        var target = Path.Combine(_root, "copies");
        var longName = new string('ä', 110) + ".txt";
        Write(trip, "a.txt", "one");
        Write(trip, "day 1/b.txt", "two");
        Write(trip, "day 2/b.txt", "2.0");
        Write(trip, longName, "long");
        Directory.CreateDirectory(target);
        File.WriteAllText(Path.Combine(target, "a.txt"), "the user's own file");

        var folder = pc.Sync.AddFromDevice(pc.Devices[0], "Trip", "Trip", target);
        WaitUntil(() => !folder.IsRunning, "first copy");
        Assert.StartsWith("4 files copied", folder.Status);
        Assert.Equal("the user's own file", Read(target, "a.txt"));
        Assert.Equal("one", Read(target, "a (2).txt"));
        Assert.Equal("two", Read(target, "day 1/b.txt"));
        Assert.Equal("2.0", Read(target, "day 2/b.txt"));
        Assert.Empty(pc.Transfers.Items);
        Assert.Empty(Directory.GetFiles(pc.DownloadFolder));
        Check(pc, folder);
        Assert.StartsWith("Up to date", folder.Status);

        // Changed there: replaced. Changed on both sides: both stay.
        Write(trip, "a.txt", "one, new");
        Write(trip, "day 1/b.txt", "two, new");
        Write(target, "day 1/b.txt", "changed on the PC");
        Check(pc, folder);
        Assert.Equal("one, new", Read(target, "a (2).txt"));
        Assert.Equal("changed on the PC", Read(target, "day 1/b.txt"));
        Assert.Equal("two, new", Read(target, "day 1/b (from Pocket).txt"));

        // Deleting is never passed on, and a deleted copy does not come back.
        File.Delete(Path.Combine(target, "day 2/b.txt"));
        File.Delete(Path.Combine(trip, "a.txt"));
        pc.Restart();
        WaitUntil(() => pc.Sync.Folders[0].Status.StartsWith("Up to date") && !folder.IsRunning, "check after a restart");
        Assert.False(File.Exists(Path.Combine(target, "day 2/b.txt")));
        Assert.True(File.Exists(Path.Combine(target, "a (2).txt")));

        // New files while the device was away.
        phone.Stop();
        WaitUntil(() => folder.Status == "Waiting for Pocket", "offline");
        Write(trip, "late.txt", "late");
        phone.Start();
        WaitUntil(() => File.Exists(Path.Combine(target, "late.txt")) && !folder.IsRunning, "copied after coming back");
    }

    [Fact]
    public void AFolderOfThePcIsSentToADevice()
    {
        var (pc, phone) = Pair();
        var music = Path.Combine(_root, "Music");
        Write(music, "a.mp3", "one");
        Write(music, "album/b.mp3", "two");
        var folder = pc.Sync.AddToDevice(pc.Devices[0], music);
        WaitUntil(() => !folder.IsRunning, "first copy");
        var there = Path.Combine(phone.DownloadFolder, "Music");
        Assert.Equal("one", Read(there, "a.mp3"));
        Assert.Equal("two", Read(there, "album/b.mp3"));
        Assert.Empty(pc.Transfers.Items);

        Write(music, "c.mp3", "three");
        Check(pc, folder);
        Assert.StartsWith("1 file copied", folder.Status);
        Assert.Equal("three", Read(there, "c.mp3"));

        pc.Sync.Remove(folder);
        Assert.Empty(pc.Sync.Folders);
        Assert.True(File.Exists(Path.Combine(there, "a.mp3")));
    }

    [Fact]
    public void ManyFilesWithTheSameNameArriveInTheirPlaces()
    {
        var (pc, phone) = Pair();
        for (var i = 0; i < 60; i++) Write(phone.DownloadFolder, $"All/{i % 10}/{i / 10}/same.txt", $"{i:000}");
        var target = Path.Combine(_root, "copies");
        var folder = pc.Sync.AddFromDevice(pc.Devices[0], "All", "All", target);
        WaitUntil(() => !folder.IsRunning, "copied");
        Assert.StartsWith("60 files copied", folder.Status);
        for (var i = 0; i < 60; i++) Assert.Equal($"{i:000}", Read(target, $"{i % 10}/{i / 10}/same.txt"));
    }

    [Fact]
    public void FoldersThatWouldSendFilesInCirclesAreRefused()
    {
        var (pc, _) = Pair();
        var device = pc.Devices[0];
        var path = Path.Combine(_root, "Shared");
        Write(path, "a.txt", "one");
        Assert.Null(pc.Sync.FindProblem(device, true, "", path));
        pc.Sync.AddToDevice(device, path);
        Assert.NotNull(pc.Sync.FindProblem(device, false, "images", Path.Combine(path, "Photos")));
        Assert.NotNull(pc.Sync.FindProblem(device, true, "", path.ToUpperInvariant()));
        Assert.NotNull(pc.Sync.FindProblem(device, true, "", Path.GetPathRoot(_root)!));
        Assert.Null(pc.Sync.FindProblem(device, false, "images", path + " 2"));
    }

    [Theory]
    [InlineData("a:b?.txt", "a_b_.txt")]
    [InlineData("..", "file")]
    [InlineData(@"..\..\x.txt", "x.txt")]
    [InlineData("con.txt", "_con.txt")]
    [InlineData(".hidden ", "hidden")]
    [InlineData("invoice\u202Efdp.exe", "invoice_fdp.exe")]
    [InlineData("nul .txt", "_nul .txt")]
    [InlineData("com¹.txt", "_com¹.txt")]
    [InlineData("CONOUT$", "_CONOUT$")]
    public void NamesFromDevicesAreMadeSafe(string name, string expected) => Assert.Equal(expected, FolderSync.SafeName(name));
}
