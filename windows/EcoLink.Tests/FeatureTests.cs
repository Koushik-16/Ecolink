using System.Security.Cryptography;
using EcoLink.Core;

namespace EcoLink.Tests;

public sealed class FeatureTests : HubTest
{
    private string CreateFile(string name, int size)
    {
        var path = Path.Combine(_root, name);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllBytes(path, RandomNumberGenerator.GetBytes(size));
        return path;
    }

    /// <summary>Runs work that needs the UI thread to go on.</summary>
    private T Result<T>(Task<T> task)
    {
        WaitUntil(() => task.IsCompleted, "result");
        return task.GetAwaiter().GetResult();
    }

    [Fact]
    public void AFolderArrivesWithAllItsFiles()
    {
        var (pc, phone) = Pair();
        var one = CreateFile("Trip/one.jpg", 100_000);
        var two = CreateFile("Trip/day 2/two.jpg", 3_000_000);
        Assert.Equal(2, Result(pc.Transfers.SendAsync(pc.Devices[0], [Path.Combine(_root, "Trip")])));
        WaitUntil(() => phone.Transfers.Items.Count(i => i.State == TransferState.Done) == 2, "received");
        WaitUntil(() => pc.Transfers.Items.All(i => i.State == TransferState.Done), "sent");
        Assert.Equal(File.ReadAllBytes(one), File.ReadAllBytes(Path.Combine(phone.DownloadFolder, "Trip", "one.jpg")));
        Assert.Equal(File.ReadAllBytes(two), File.ReadAllBytes(Path.Combine(phone.DownloadFolder, "Trip", "day 2", "two.jpg")));
        Assert.Equal(["sent", "sent"], pc.GetLog().Take(2).Select(e => e.Kind));
    }

    [Fact]
    public void AnUnfinishedFileIsSentAfterThisPcRestarted()
    {
        var (pc, phone) = Pair();
        var (pcPort, port) = (pc.Port, phone.Port);
        phone.Dispose();
        _hubs.Remove(phone);
        WaitUntil(() => !pc.Devices[0].IsConnected, "offline");
        var file = CreateFile("late.bin", 500_000);
        Result(pc.Transfers.SendAsync(pc.Devices[0], [file]));
        Assert.Equal(TransferState.Waiting, Assert.Single(pc.Transfers.Items).State);
        pc.Dispose();
        _hubs.Remove(pc);

        var restarted = Open("Desk", DeviceKind.Pc, pcPort);
        var woken = Open("Pocket", DeviceKind.Phone, port);
        WaitUntil(() => restarted.Transfers.Items is [{ State: TransferState.Done }], "sent");
        WaitUntil(() => woken.Transfers.Items is [{ State: TransferState.Done }], "received");
        Assert.Equal(File.ReadAllBytes(file), File.ReadAllBytes(woken.Transfers.Items[0].Path!));
    }

    [Fact]
    public void AMissingFileFailsAndCanBeRetried()
    {
        var (pc, _) = Pair();
        var file = Path.Combine(_root, "gone.txt");
        Result(pc.Transfers.SendAsync(pc.Devices[0], [file]));
        var item = Assert.Single(pc.Transfers.Items);
        Assert.Equal(TransferState.Failed, item.State);
        Assert.True(item.CanRetry);
        File.WriteAllText(file, "");
        pc.Transfers.Retry(item);
        WaitUntil(() => item.State == TransferState.Done, "sent");
    }

    [Fact]
    public void TheDownloadFolderCanBeBrowsedButNotLeft()
    {
        var (pc, phone) = Pair();
        Directory.CreateDirectory(Path.Combine(pc.DownloadFolder, "Photos"));
        File.WriteAllText(Path.Combine(pc.DownloadFolder, "Photos", "a.txt"), "hello");
        File.WriteAllText(Path.Combine(_root, "secret.txt"), "secret");
        var desk = phone.Devices[0];

        var photos = Assert.Single(Result(phone.BrowseAsync(desk, "", 0, 50)).Entries);
        Assert.True(photos.IsFolder);
        var file = Assert.Single(Result(phone.BrowseAsync(desk, photos.Id, 0, 50)).Entries);
        Assert.Equal(("a.txt", 5ul), (file.Name, file.Size));
        Result(phone.FetchAsync(desk, file.Id).ContinueWith(t => t.IsCompletedSuccessfully));
        WaitUntil(() => phone.Transfers.Items is [{ State: TransferState.Done }], "fetched");
        Assert.Equal("hello", File.ReadAllText(phone.Transfers.Items[0].Path!));

        foreach (var id in new[] { "..", "../secret.txt", "Photos/../../secret.txt", Path.Combine(_root, "secret.txt"), @"C:\Windows" })
        {
            Assert.IsType<CoreException.File>(Record.Exception(() => Result(phone.BrowseAsync(desk, id, 0, 50))));
            Assert.IsType<CoreException.File>(Record.Exception(() => Result(phone.FetchAsync(desk, id).ContinueWith(t =>
            {
                t.GetAwaiter().GetResult();
                return true;
            }))));
        }
    }

    [Fact]
    public void CopiedTextIsSharedOnceAndPasswordsAreNotKept()
    {
        var (pc, phone) = Pair();
        var received = new List<string>();
        // Windows reports a received text as a new copy; it must not be sent back.
        phone.Clipboard.Received += item =>
        {
            received.Add(item.Text);
            phone.Clipboard.OnCopied(item);
        };
        pc.Clipboard.Received += _ => Assert.Fail("echo");
        pc.Clipboard.OnCopied(new ClipboardItem("one", "", [], false));
        pc.Clipboard.OnCopied(new ClipboardItem("secret", "", [], true));
        pc.Clipboard.OnCopied(new ClipboardItem("", "", RandomNumberGenerator.GetBytes(2_000_000), false));
        WaitUntil(() => received.Count == 3, "clipboard");
        Assert.Equal(["one", "secret", ""], received.Order(StringComparer.Ordinal).OrderBy(t => t.Length == 0));
        foreach (var hub in new[] { pc, phone })
        {
            Assert.Equal(2, hub.Clipboard.History.Count);
            Assert.DoesNotContain(hub.Clipboard.History, e => e.Text == "secret");
        }
        phone.Clipboard.IsEnabled = false;
        pc.Clipboard.OnCopied(new ClipboardItem("two", "", [], false));
        pc.Send(pc.Devices[0], new FeatureMessage.NowPlaying(new NowPlayingInfo("Music", "Song", "", true, 0, 0, [], [], "")));
        WaitUntil(() => phone.Devices[0].HasPlayer, "later message");
        Assert.Equal(3, received.Count);
    }

    [Fact]
    public void NotificationsAppearChangeAndDisappear()
    {
        var (pc, phone) = Pair();
        var desk = phone.Devices[0];
        NotificationInfo Info(string key, string text, long time, bool alerting = true) =>
            new(key, "app.chat", "Chat", "Sam", text, time, [], [new NotificationButton("Reply", true)], alerting);
        var alerts = new List<string>();
        var dismissed = new List<string>();
        pc.Notifications.Alerted += item => alerts.Add(item.Info.Text);
        pc.Notifications.Dismissed += item => dismissed.Add(item.Info.Key);

        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("1", "first", 1)));
        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("2", "old", 0, alerting: false)));
        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("1", "changed", 2)));
        WaitUntil(() => alerts.Count == 2, "alerts");
        Assert.Equal(["first", "changed"], alerts);
        Assert.Equal(["changed", "old"], pc.Notifications.Items.Select(i => i.Info.Text));

        pc.Notifications.SetMuted("app.chat", true);
        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("3", "muted", 3)));
        phone.Send(desk, new FeatureMessage.NotificationRemoved("2"));
        WaitUntil(() => dismissed.Count == 1, "removed");
        Assert.Equal(["3", "1"], pc.Notifications.Items.Select(i => i.Info.Key));
        Assert.Equal(2, alerts.Count);
    }

    [Fact]
    public void ADeviceCanOnlyDoWhatTheUserAllows()
    {
        var (pc, phone) = Pair();
        var (desk, pocket) = (phone.Devices[0], pc.Devices[0]);
        NotificationInfo Info(string key) => new(key, "app.chat", "Chat", "Sam", key, 1, [], [], true);
        void Settle(string name)
        {
            phone.Send(desk, new FeatureMessage.NowPlaying(new NowPlayingInfo("Music", name, "", true, 0, 0, [], [], "")));
            WaitUntil(() => pocket.NowPlaying?.Title == name, name);
        }
        var alerts = 0;
        var calls = 0;
        pc.Notifications.Alerted += _ => alerts++;
        pc.Called += _ => calls++;
        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("1")));
        WaitUntil(() => alerts == 1, "alert");

        pc.Notifications.IsQuiet = true;
        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("2")));
        Settle("quiet");
        Assert.Equal(1, alerts);
        Assert.Equal(2, pc.Notifications.Items.Count);

        foreach (var permission in Enum.GetValues<DevicePermission>()) pc.SetAllowed(pocket, permission, false);
        Assert.Empty(pc.Notifications.Items);
        phone.Send(desk, new FeatureMessage.NotificationPosted(Info("3")));
        phone.Clipboard.OnCopied(new ClipboardItem("from phone", "", [], false));
        pc.Clipboard.OnCopied(new ClipboardItem("from pc", "", [], false));
        Settle("forbidden");
        Assert.Empty(pc.Notifications.Items);
        Assert.Equal(["from pc"], pc.Clipboard.History.Select(c => c.Text));
        Assert.Equal(["from phone"], phone.Clipboard.History.Select(c => c.Text));

        pc.SetAllowed(pocket, DevicePermission.Clipboard, true);
        pc.Clipboard.Sends = false;
        pc.Clipboard.OnCopied(new ClipboardItem("kept here", "", [], false));
        phone.Clipboard.OnCopied(new ClipboardItem("again", "", [], false));
        WaitUntil(() => pc.Clipboard.History.Any(c => c.Text == "again"), "receiving still works");
        Assert.DoesNotContain(phone.Clipboard.History, c => c.Text == "kept here");

        // The caller keeps ringing for a while, so look at what arrived here.
        _ = phone.WakeAsync(desk);
        WaitUntil(() => pc.GetLog()[0].Kind == "called_us", "call that may not ring");
        Assert.Equal(0, calls);
    }

    [Fact]
    public void ThePlayerPositionMovesOnlyWhilePlaying()
    {
        var (pc, phone) = Pair();
        var pocket = pc.Devices[0];
        void Play(bool playing, long at, long length) => phone.Send(phone.Devices[0],
            new FeatureMessage.NowPlaying(new NowPlayingInfo("Music", "Song", "", playing, at, length, [], [], "")));
        Play(false, 5000, 9000);
        WaitUntil(() => pocket.HasPlayer, "paused");
        Thread.Sleep(50);
        Assert.Equal(5000, pocket.PlayerPositionMs);
        Play(true, 5000, 9000);
        WaitUntil(() => pocket.IsPlaying, "playing");
        Thread.Sleep(50);
        Assert.InRange(pocket.PlayerPositionMs, 5030, 9000);
        Play(true, 8990, 9000);
        WaitUntil(() => pocket.NowPlaying!.PositionMs == 8990, "near the end");
        Thread.Sleep(50);
        Assert.Equal(9000, pocket.PlayerPositionMs); // never beyond the end
    }

    [Fact]
    public void ALiveStreamArrivesFrameByFrame()
    {
        var (pc, phone) = Pair();
        ulong? stream = null;
        var ended = false;
        phone.StreamControlled += async (device, kind, action) =>
        {
            Assert.IsType<StreamAction.Request>(action);
            using var sender = await phone.OpenStreamAsync(device, kind, new StreamInfo("video/avc", 1080, 1920, 0, 0, 90));
            for (var i = 0; i < 5; i++) sender.Send(new MediaFrame([(byte)i], i * 1000, i == 0));
            sender.Stop();
        };
        pc.StreamStarted += (_, info, kind, id) =>
        {
            Assert.Equal((StreamKind.Screen, 90u), (kind, info.Rotation));
            stream = id;
        };
        pc.StreamEnded += id => ended |= id == stream;
        pc.ControlStream(pc.Devices[0], StreamKind.Screen, new StreamAction.Request(new StreamOptions(["video/avc"], 1920, 60, 0, null)));
        WaitUntil(() => stream is not null, "stream");
        using var receiver = pc.TakeStream(stream!.Value)!;
        var frames = Result(Task.Run(() =>
        {
            var data = new List<byte>();
            while (receiver.Next() is { } frame) data.AddRange(frame.Data);
            return data;
        }));
        Assert.Equal([0, 1, 2, 3, 4], frames);
        WaitUntil(() => ended, "end");
    }

    /// <summary>The PC introduces its devices, so each one is connected to all others.</summary>
    private static bool IsComplete(DeviceHub hub, int others) =>
        hub.Devices.Count == others && hub.Devices.All(d => d.IsConnected) && hub.Devices[0].Name == "Desk";

    [Fact]
    public void FourteenDevicesWorkAtTheSameTime()
    {
        const int count = 14;
        var pc = Open("Desk", DeviceKind.Pc);
        var phones = Enumerable.Range(0, count)
            .Select(i => Open($"Mobile {i}", i % 2 == 0 ? DeviceKind.Phone : DeviceKind.Tablet)).ToList();
        foreach (var phone in phones)
        {
            Result(phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text).ContinueWith(t => t.IsCompletedSuccessfully));
        }
        WaitUntil(() => pc.Devices.Count(d => d.IsConnected) == count && phones.All(p => IsComplete(p, count)), "connected");

        var toAll = CreateFile("to all.bin", 4_000_000);
        for (var i = 0; i < count; i++)
        {
            var file = CreateFile($"from {i}.bin", 4_000_000);
            _ = phones[i].Transfers.SendAsync(phones[i].Devices[0], [file]);
            _ = pc.Transfers.SendAsync(pc.Devices[i], [toAll]);
            var info = new NotificationInfo($"{i}", "app.chat", "Chat", $"Mobile {i}", "Hi", i, [], [], true);
            phones[i].Send(phones[i].Devices[0], new FeatureMessage.NotificationPosted(info));
        }
        pc.Clipboard.OnCopied(new ClipboardItem("for everyone", "", [], false));

        WaitUntil(() => pc.Transfers.Items.Count == 2 * count && pc.Transfers.Items.All(t => t.State == TransferState.Done), "files at the PC");
        WaitUntil(() => phones.All(p => p.Transfers.Items.Count(t => t is { Outgoing: false, State: TransferState.Done }) == 1), "files at the devices");
        WaitUntil(() => pc.Notifications.Items.Count == count, "notifications");
        WaitUntil(() => phones.All(p => p.Clipboard.History is [{ Text: "for everyone" }]), "clipboard");
        for (var i = 0; i < count; i++)
        {
            var name = $"from {i}.bin";
            Assert.Equal(File.ReadAllBytes(Path.Combine(_root, name)), File.ReadAllBytes(Path.Combine(pc.DownloadFolder, name)));
        }
        Assert.All(phones, p => Assert.Equal(File.ReadAllBytes(toAll), File.ReadAllBytes(p.Transfers.Items.Single(t => !t.Outgoing).Path!)));
    }

    [Fact]
    public void OnlyControlsThatADeviceSupportsAreOffered()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        string[] features = ["files", "screen", "microphone"];
        var tablet = Open("Slate", DeviceKind.Tablet, features: features);
        Result(tablet.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text).ContinueWith(t => t.IsCompletedSuccessfully));
        WaitUntil(() => pc.Devices is [{ IsConnected: true }], "connected");
        var device = pc.Devices[0];
        Assert.True(device is { CanReceiveFiles: true, CanMirror: true, CanShareMicrophone: true, CanShareAudio: true });
        Assert.True(device is { CanBrowse: false, CanShareCamera: false, CanShareSound: false, CanCallPeople: false, HasNoControls: false });
        // The user allows another permission while connected.
        features[0] = "camera";
        tablet.SetStatus(50, charging: false);
        WaitUntil(() => device.CanShareCamera, "new capability");
        Assert.False(device.CanReceiveFiles);
        tablet.Stop();
        WaitUntil(() => !device.IsConnected, "offline");
        Assert.True(device is { CanReceiveFiles: false, CanMirror: false, CanShareAudio: false, HasNoControls: false });
    }

    /// <summary>All sides wait for answers from each other while connections break and come back.</summary>
    [Fact]
    public void DevicesThatWaitForEachOtherDoNotDeadlock()
    {
        const int count = 14;
        var pc = Open("Desk", DeviceKind.Pc, FreePort());
        var phones = Enumerable.Range(0, count).Select(i => Open($"Mobile {i}", DeviceKind.Phone, FreePort())).ToList();
        foreach (var phone in phones)
        {
            Result(phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text).ContinueWith(t => t.IsCompletedSuccessfully));
        }
        WaitUntil(() => pc.Devices.Count(d => d.IsConnected) == count && phones.All(p => IsComplete(p, count)), "connected");

        for (var round = 0; round < 4; round++)
        {
            var questions = new List<Task>();
            for (var i = 0; i < 20; i++)
            {
                questions.AddRange(pc.Devices.Select(d => (Task)pc.BrowseAsync(d, "", 0, 50)));
                questions.AddRange(phones.Select(p => (Task)p.BrowseAsync(p.Devices[0], "", 0, 50)));
            }
            // Leaves while questions are open in both directions.
            phones[round].Restart();
            if (round == 3) pc.Restart();
            WaitUntil(() => questions.All(q => q.IsCompleted), $"answers in round {round}");
            Assert.True(questions.Count(q => q.IsCompletedSuccessfully) > 0 || round == 3);
            Assert.All(questions.Where(q => q.IsFaulted), q => Assert.IsAssignableFrom<CoreException>(q.Exception!.InnerException));
            WaitUntil(() => pc.Devices.All(d => d.IsConnected) && phones.All(p => IsComplete(p, count)), $"connected after round {round}");
        }
    }

    [Fact]
    public void ThePcConnectsItsDevicesUnlessTurnedOff()
    {
        var pc = Open("Desk", DeviceKind.Pc, FreePort());
        Assert.True(pc.ConnectsDevices);
        pc.ConnectsDevices = false;
        pc.Restart();
        DeviceHub[] devices = [Open("Pocket", DeviceKind.Phone), Open("Slate", DeviceKind.Tablet)];
        foreach (var device in devices)
        {
            Result(device.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text).ContinueWith(t => t.IsCompletedSuccessfully));
        }
        WaitUntil(() => pc.Devices.Count(d => d.IsConnected) == 2, "connected");
        var until = DateTime.UtcNow.AddSeconds(1);
        WaitUntil(() => DateTime.UtcNow > until, "a second");
        Assert.All(devices, d => Assert.Single(d.Devices));

        pc.ConnectsDevices = true;
        WaitUntil(() => devices.All(d => IsComplete(d, 2)), "introduced");
        // A device the user removes stays away, also after a restart of the PC.
        devices[0].Remove(devices[0].Devices[1]);
        WaitUntil(() => devices.All(d => d.Devices.Count == 1), "separated");
        pc.Restart();
        WaitUntil(() => pc.Devices.All(d => d.IsConnected) && devices.All(d => IsComplete(d, 1)), "reconnected");
        until = DateTime.UtcNow.AddSeconds(1);
        WaitUntil(() => DateTime.UtcNow > until, "a second");
        Assert.All(devices, d => Assert.Single(d.Devices));
    }

    [Fact]
    public void DevicesWithTheSameNameCanBeToldApart()
    {
        Device New(string id, string name, string model) => new(new PeerRecord(id, name, DeviceKind.Phone, model, [], [], [], 0, [], [], []));
        Device[] devices = [New("a", "Galaxy", "A56"), New("b", "Pocket", "X"), New("c", "Galaxy", "S24"), New("d", "Galaxy", "A56")];
        Device.SetLabels(devices);
        Assert.Equal(["Galaxy (A56)", "Pocket", "Galaxy (S24)", "Galaxy (A56) 2"], devices.Select(d => d.Label));
        Device.SetLabels(devices[..2]);
        Assert.Equal(["Galaxy", "Pocket"], devices[..2].Select(d => d.Label));
    }

    [Fact]
    public void ASecondPcCannotJoin()
    {
        var (pc, phone) = Pair();
        var other = Open("Laptop", DeviceKind.Pc);
        Exception? Try(DeviceHub scanner, DeviceHub shower) => Record.Exception(() =>
            Result(scanner.PairAsync(shower.ShowCode(TimeSpan.FromMinutes(1)).Text).ContinueWith(t => { t.GetAwaiter().GetResult(); return true; })));
        Assert.IsType<CoreException.SecondPc>(Try(phone, other));
        Assert.IsType<CoreException.SecondPc>(Try(other, phone));
        Assert.IsType<CoreException.SecondPc>(Try(other, pc));
        Assert.Null(Try(phone, pc)); // the same PC again
        Assert.Empty(other.Devices);
    }

    [Fact]
    public void TextMessagesAreShownReadAndSent()
    {
        var (pc, phone) = Pair();
        var desk = phone.Devices[0];
        var texts = Enumerable.Range(1, 60).Select(i => new SmsMessage($"{i}", $"Text {i}", i * 1000, i % 2 == 0, "sent", "", [])).ToList();
        SmsThread Thread(string id, uint unread) => new(id, id == "a" ? "Sam" : "", ["5550100"], texts[^1].Text, texts[^1].AtMs, unread);
        phone.Received += (_, message) =>
        {
            if (message is FeatureMessage.SmsRequest(var request))
            {
                var older = texts.Where(t => request.BeforeMs == 0 || t.AtMs < request.BeforeMs).Reverse().ToList();
                var page = older.Take((int)request.Limit).ToArray();
                phone.Send(desk, new FeatureMessage.SmsPage(new SmsPage(request.ThreadId, page, older.Count > page.Length, request.BeforeMs)));
            }
            else if (message is FeatureMessage.SmsSend(var send))
            {
                var fails = send.Text == "fail";
                if (!fails) texts.Add(new SmsMessage("new", send.Text, 61_000, true, "sent", "", []));
                phone.Send(desk, new FeatureMessage.SmsResult(new SmsResult(send.SendId, !fails, fails ? "No signal" : "")));
                phone.Send(desk, new FeatureMessage.SmsThreads(new SmsThreads([Thread("a", 0)], [])));
            }
        };
        phone.Send(desk, new FeatureMessage.SmsThreads(new SmsThreads([Thread("a", 3), Thread("b", 1)], [])));
        WaitUntil(() => pc.Messages.Conversations.Count == 2, "conversations");
        Assert.Equal(4, pc.Messages.Unread);
        var chat = pc.Messages.Find(pc.Devices[0], "a")!;
        Assert.Equal("Sam", chat.Title);

        pc.Messages.Load(chat);
        WaitUntil(() => chat.Messages.Count == 50, "latest messages");
        Assert.Equal(1, pc.Messages.Unread); // only "b" is left
        Assert.True(chat.HasMore);
        pc.Messages.LoadOlder(chat);
        WaitUntil(() => chat.Messages.Count == 60, "older messages");
        Assert.False(chat.HasMore);
        Assert.Equal(texts, chat.Messages);

        Assert.Equal("No signal", Result(pc.Messages.SendAsync(pc.Devices[0], "5550100", "fail")));
        Assert.Null(Result(pc.Messages.SendAsync(pc.Devices[0], "5550100", "Hi there")));
        WaitUntil(() => chat.Messages[^1].Text == "Hi there", "own message");
        Assert.Equal(61, chat.Messages.Count);
        Assert.Same(chat, Assert.Single(pc.Messages.Conversations)); // "b" was deleted on the phone
    }

    [Fact]
    public void ATextWithoutConfirmationIsNotCalledFailed()
    {
        var (pc, phone) = Pair();
        phone.Received += (_, _) => phone.Stop();
        var result = Result(pc.Messages.SendAsync(pc.Devices[0], "5550100", "Hi"));
        Assert.Contains("did not confirm", result);
    }

    [Fact]
    public void AnsweringOnOnePhoneHoldsTheCallOnTheOther()
    {
        var (pc, first) = Pair();
        var second = Open("Work", DeviceKind.Phone, FreePort());
        var pairing = second.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted && pc.Devices.Count == 2 && pc.Devices.All(d => d.IsConnected), "two phones");
        WaitUntil(() => first.Devices.Any(d => d.Name == "Desk" && d.IsConnected) && second.Devices.Any(d => d.Name == "Desk" && d.IsConnected), "both see the PC");
        var inputs = new List<(string Phone, CallInput Input)>();
        first.Received += (_, m) => { if (m is FeatureMessage.CallInput(var input)) inputs.Add(("first", input)); };
        second.Received += (_, m) => { if (m is FeatureMessage.CallInput(var input)) inputs.Add(("second", input)); };
        static void Tell(DeviceHub phone, CallInfo call) =>
            phone.Send(phone.Devices.First(d => d.Name == "Desk"), new FeatureMessage.Calls(new CallsInfo([call], false, [], true)));

        Tell(first, new CallInfo("a", "5550100", "Anna", "active", 1, true, false, []));
        Tell(second, new CallInfo("b", "5550101", "Ben", "ringing", 0, false, false, []));
        var (one, two) = (pc.Devices.First(d => d.Name == "Pocket"), pc.Devices.First(d => d.Name == "Work"));
        WaitUntil(() => one.IsInCall && two.Calls is { Calls.Length: 1 }, "calls on both");
        Assert.False(two.IsInCall);

        pc.Call(two, "answer", "b");
        WaitUntil(() => inputs.Count == 2, "answered and held");
        Assert.Contains(("first", new CallInput("hold", "a", "")), inputs);
        Assert.Contains(("second", new CallInput("answer", "b", "")), inputs);
    }
}
