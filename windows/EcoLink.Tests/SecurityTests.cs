using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>What a paired device could try, or send because it is broken.</summary>
public sealed class SecurityTests : HubTest
{
    [Theory]
    [InlineData(long.MinValue)]
    [InlineData(-1)]
    [InlineData(long.MaxValue)]
    public void ImpossibleTimesAreShownAsPossibleOnes(long unixMs)
    {
        Assert.NotEmpty(Format.Time(unixMs));
        Assert.NotEmpty(Format.Date(unixMs).LocalDateTime.ToString("g"));
        Assert.InRange(Format.Since(unixMs), TimeSpan.Zero, TimeSpan.FromDays(100_000));
    }

    [Fact]
    public void ImpossibleValuesDoNotStopThePc()
    {
        var (pc, phone) = Pair();
        var desk = phone.Devices[0];
        foreach (var time in new[] { long.MinValue, -1, long.MaxValue })
        {
            var ringing = new CallInfo("same", "123", "Ann", "ringing", time, false, false, []);
            phone.Send(desk, new FeatureMessage.NotificationPosted(new NotificationInfo($"n{time}", "app", "App", "Title", "Text", time, [], [], true)));
            phone.Send(desk, new FeatureMessage.Calls(new CallsInfo([ringing, ringing], false, [], true, "")));
            phone.Send(desk, new FeatureMessage.NowPlaying(new NowPlayingInfo("Player", "Song", "", true, time, time, [], [], "")));
        }
        WaitUntil(() => pc.Notifications.Items.Count == 3 && pc.Devices[0].Calls is not null && pc.Devices[0].NowPlaying is { DurationMs: long.MaxValue }, "arrived");
        Assert.All(pc.Notifications.Items, i => Assert.NotEmpty(i.Time));
        Assert.True(pc.Devices[0].PlayerPositionMs >= 0);
        Assert.True(pc.Devices[0].IsConnected);
    }

    [Fact]
    public void AMessageThatCannotBeHandledIsLeftOut()
    {
        var (pc, phone) = Pair();
        var errors = new List<Exception>();
        pc.EventFailed += errors.Add;
        pc.Pinged += (_, text) => { if (text == "bad") throw new InvalidOperationException(text); };
        var pings = 0;
        pc.Pinged += (_, _) => pings++;
        phone.Ping(phone.Devices[0], "bad");
        phone.Ping(phone.Devices[0], "good");
        WaitUntil(() => pings == 1, "the next message");
        Assert.Equal("bad", Assert.Single(errors).Message);
        Assert.True(pc.Devices[0].IsConnected);
    }

    [Fact]
    public void TheSharedFolderShowsNothingElse()
    {
        var root = Path.Combine(_root, "shared");
        Directory.CreateDirectory(Path.Combine(root, ".private"));
        Directory.CreateDirectory(Path.Combine(_root, "shared too"));
        File.WriteAllText(Path.Combine(root, "open.txt"), "open");
        File.WriteAllText(Path.Combine(root, ".private", "secret.txt"), "secret");
        File.WriteAllText(Path.Combine(_root, "outside.txt"), "outside");
        File.WriteAllText(Path.Combine(_root, "shared too", "other.txt"), "other");
        var folder = new SharedFolder(root, () => true);
        Assert.Equal("open.txt", Assert.Single(folder.List("", 0, uint.MaxValue).Entries).Name);
        Assert.Equal("open"u8.ToArray(), folder.Read("open.txt", 0, uint.MaxValue));
        Assert.Empty(folder.Read("open.txt", ulong.MaxValue, 10));

        List<string> forbidden = ["../outside.txt", "../shared too/other.txt", ".private/secret.txt", Path.Combine(_root, "outside.txt")];
        if (OperatingSystem.IsWindows())
        {
            File.WriteAllText(Path.Combine(root, "hidden.txt"), "hidden");
            File.SetAttributes(Path.Combine(root, "hidden.txt"), FileAttributes.Hidden);
            forbidden.AddRange(["hidden.txt", "hidden.txt::$DATA", "open.txt:other", @"..\outside.txt", @"\\localhost\c$\Windows\win.ini", @"C:\Windows\win.ini"]);
        }
        foreach (var id in forbidden)
        {
            Assert.Throws<FileProviderException.NotAllowed>(() => folder.Read(id, 0, 10));
            Assert.Throws<FileProviderException.NotAllowed>(() => folder.Open(id));
        }
        Assert.Throws<FileProviderException.NotAllowed>(() => folder.List("..", 0, 10));
        Assert.Throws<FileProviderException.NotAllowed>(() => folder.List(".private", 0, 10));
        Assert.Throws<FileProviderException.NotAllowed>(() => new SharedFolder(root, () => false).List("", 0, 10));
    }

    [Fact]
    public void ErrorsDoNotTellTheOtherDeviceWhereTheFolderIs()
    {
        var root = Directory.CreateDirectory(Path.Combine(_root, "user name")).FullName;
        File.WriteAllText(Path.Combine(root, "locked.txt"), "x");
        using var _ = new FileStream(Path.Combine(root, "locked.txt"), FileMode.Open, FileAccess.ReadWrite, FileShare.None);
        var error = Assert.Throws<FileProviderException.Failed>(() => new SharedFolder(root, () => true).Read("locked.txt", 0, 1));
        Assert.DoesNotContain("user name", error.ToString());
    }

    [Theory]
    [InlineData("photo.jpg", false)]
    [InlineData("letter.docx", false)]
    [InlineData("song.flac", false)]
    [InlineData("no extension", false)]
    [InlineData("setup.EXE", true)]
    [InlineData("invoice.pdf.scr", true)]
    [InlineData("trick.exe. .", true)]
    [InlineData("disk.iso", true)]
    [InlineData("start.desktop", true)]
    [InlineData("tool.AppImage", true)]
    public void ProgramsAreNotOpenedWithOneClick(string name, bool isProgram) => Assert.Equal(isProgram, ReceivedFile.IsProgram(Path.Combine(_root, name)));

    [Fact]
    public async Task ReceivedFilesCarryTheMarkOfDownloads()
    {
        var (pc, phone) = Pair();
        var sent = Path.Combine(_root, "tool.exe");
        File.WriteAllText(sent, "program");
        var time = new DateTime(2025, 3, 4, 5, 6, 8, DateTimeKind.Utc);
        File.SetLastWriteTimeUtc(sent, time);
        TransferItem? received = null;
        pc.Transfers.Received += item => received = item;
        var sending = phone.Transfers.SendAsync(phone.Devices[0], [sent]);
        WaitUntil(() => sending.IsCompleted && received is not null, "received");
        Assert.Equal(1, await sending);
        Assert.Equal("program", File.ReadAllText(received!.Path!));
        Assert.Equal(time, File.GetLastWriteTimeUtc(received.Path!));
        if (OperatingSystem.IsWindows()) Assert.Contains("ZoneId=3", File.ReadAllText($"{received.Path}:Zone.Identifier"));
    }

    [Fact]
    public void TheErrorLogAndThePicturesDoNotGrowWithoutEnd()
    {
        var error = new InvalidOperationException(new string('x', 400_000));
        for (var i = 0; i < 12; i++) DataFiles.LogError(_root, error);
        Assert.InRange(new DirectoryInfo(_root).GetFiles("errors*").Sum(f => f.Length), 400_000, 3_500_000);
        for (var i = 0; i < 320; i++) Assert.True(File.Exists(DataFiles.Icon(_root, BitConverter.GetBytes(i))));
        Assert.Equal(300, Directory.GetFiles(Path.Combine(_root, "icons")).Length);
    }
}
