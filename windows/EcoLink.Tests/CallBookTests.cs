using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>The dialer of the PC, and headphones that change places.</summary>
public sealed class CallBookTests : HubTest
{
    private static RecentCallInfo Call(string name, string number, DateTime at, string kind, uint seconds = 0) =>
        new(name, number, new DateTimeOffset(at).ToUnixTimeMilliseconds(), kind, seconds, "", "");

    private static PhoneBookInfo Book(params RecentCallInfo[] calls) => new([], calls, [], [], false, false);

    [Theory]
    [InlineData("John Miller", "5646", true)]
    [InlineData("John Miller", "56466455", true)]
    [InlineData("John Miller", "6455", true)]
    [InlineData("John Miller", "56", true)]
    [InlineData("John Miller", "646", false)]
    [InlineData("Zoë Ünal", "963", true)]
    [InlineData("Zoë Ünal", "98", true)]
    [InlineData("John Miller", "0101", true)]
    [InlineData("John Miller", "mill", true)]
    [InlineData("John Miller", "smith", false)]
    [InlineData("राम", "7", false)]
    public void KeysFindNamesAndNumbers(string name, string search, bool found) =>
        Assert.Equal(found, new PhoneNumber(name, "+1 555 0101").Matches(search));

    [Fact]
    public void RepeatedCallsOfOneDayAreOneEntry()
    {
        var day = new DateTime(2026, 5, 4, 12, 0, 0);
        var book = Book(
            Call("Anna", "+49 170 5550100", day.AddHours(3), "missed"),
            Call("Anna", "0170 5550100", day.AddHours(2), "missed"),
            Call("Anna", "0170 5550100", day.AddHours(1), "outgoing", 65),
            Call("Ben", "5550101", day, "missed"),
            Call("Ben", "5550101", day.AddDays(-1), "missed"));

        Assert.Equal([2, 1, 1, 1], CallBook.Recent(book).Select(g => g.Calls.Count));
        Assert.Equal([2, 1, 1], CallBook.Recent(book, "missed").Select(g => g.Calls.Count));
        Assert.Equal(["Ben", "Ben"], CallBook.Recent(book, search: "236").Select(g => g.Latest.Name));
        Assert.Equal(3, CallBook.With(book, "01705550100").Count);
        Assert.Empty(CallBook.Recent(null));
    }

    [Fact]
    public void FavoritesKeysNotesAndRemindersSurviveARestart()
    {
        var port = FreePort();
        var pc = Open("Desk", DeviceKind.Pc, port);
        pc.CallBook.Save(pc.CallBook.Get("+49 170 5550100", "Anna") with { IsFavorite = true, Key = "2", Note = "Birthday in May" });
        pc.CallBook.Save(pc.CallBook.Get("5550101", "Ben") with { Key = "2" });
        pc.CallBook.Save(pc.CallBook.Get("5550102", "Cleo") with { Key = "3" });
        pc.CallBook.Save(pc.CallBook.Get("5550102") with { Key = "" });
        var now = DateTimeOffset.Now;
        pc.CallBook.Remind("phone", "5550101", "Ben", now.AddHours(1));
        pc.CallBook.Remind("phone", "5550101", "Ben", now.AddMinutes(10));
        pc.CallBook.Replies = ["  Later!  ", "", "On my way"];
        pc.Dispose();
        _hubs.Remove(pc);

        var book = Open("Desk", DeviceKind.Pc, port).CallBook;
        // The key has moved to Ben, the rest stays, also when the number is written differently.
        Assert.Equal(new CallPerson("+49 170 5550100", "Anna", true, "", "Birthday in May"), book.Get("0170 5550100"));
        Assert.Equal("Anna", Assert.Single(book.Favorites(null)).Name);
        Assert.Equal("Ben", book.ForKey("2")?.Name);
        Assert.Null(book.ForKey("3"));
        Assert.Equal(["Later!", "On my way"], book.Replies);

        var due = new List<CallReminder>();
        book.Due += due.Add;
        book.Check(now.AddMinutes(9));
        Assert.Empty(due);
        book.Check(now.AddMinutes(11));
        book.Check(now.AddMinutes(12));
        Assert.Equal("Ben", Assert.Single(due).Name);
        Assert.Empty(book.Reminders);
    }

    [Fact]
    public void MissedCallsAreReportedOnce()
    {
        var (pc, phone) = Pair();
        var (device, desk) = (pc.Devices[0], phone.Devices[0]);
        var missed = new List<string>();
        pc.CallMissed += (_, call) => missed.Add(call.Name);
        var day = new DateTime(2026, 5, 4, 12, 0, 0);
        var old = Call("Old", "5550100", day, "missed");
        void Tell(params RecentCallInfo[] calls)
        {
            phone.Send(desk, new FeatureMessage.PhoneBook(Book(calls)));
            WaitUntil(() => device.PhoneBook?.RecentCalls.Length == calls.Length, "call history");
        }
        Tell(old);
        Assert.Empty(missed);
        Tell(Call("Ben", "5550101", day.AddMinutes(3), "missed"), Call("Cleo", "5550102", day.AddMinutes(2), "outgoing"), old);
        Assert.Equal(["Ben"], missed);
        Tell(Call("Ben", "5550101", day.AddMinutes(3), "missed"), old);
        Assert.Equal(["Ben"], missed);

    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void ACallCanBeDeclinedWithAMessage(bool canText)
    {
        var pc = Open("Desk", DeviceKind.Pc, FreePort());
        var phone = Open("Pocket", DeviceKind.Phone, FreePort(), canText ? ["calls", "sms"] : ["calls"]);
        var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted && pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
        var device = pc.Devices[0];
        var received = new List<FeatureMessage>();
        phone.Received += (sender, m) =>
        {
            received.Add(m);
            if (m is FeatureMessage.SmsSend(var sms)) phone.Send(sender, new FeatureMessage.SmsResult(new SmsResult(sms.SendId, true, "")));
        };
        var sent = pc.CallBook.DeclineAsync(device, new CallInfo("a", "5550101", "Ben", "ringing", 0, false, false, []), "Later!");
        WaitUntil(() => sent.IsCompleted, "message");
        Assert.Null(sent.Result);
        if (!canText)
        {
            // Then the phone app sends it.
            WaitUntil(() => received.Count == 1, "wish");
            Assert.Equal(new FeatureMessage.CallInput(new CallInput("reject_text", "a", "Later!", "")), received[0]);
            return;
        }
        Assert.Contains(received, m => m is FeatureMessage.CallInput(CallInput { Action: "reject", CallId: "a" }));
        Assert.Contains(received, m => m is FeatureMessage.SmsSend(SmsSend { Number: "5550101", Text: "Later!" }));
    }

    [Fact]
    public void DevicesKnowWhoHasTheHeadphonesAndCanAskForThem()
    {
        var (pc, phone) = Pair();
        pc.SetHeadphones("Buds");
        WaitUntil(() => phone.Devices[0].Status?.Headphones == "Buds", "headphones of the PC");
        var wanted = new List<bool>();
        pc.HeadphonesWanted += (_, connect) => wanted.Add(connect);
        phone.Change(phone.Devices[0], "headphones", "release");
        phone.Change(phone.Devices[0], "headphones", "nonsense");
        phone.Change(phone.Devices[0], "headphones", "connect");
        WaitUntil(() => wanted.Count == 2, "both wishes");
        Assert.Equal([false, true], wanted);
        pc.SetHeadphones("");
        WaitUntil(() => phone.Devices[0].Status?.Headphones == "", "headphones gone");
    }

    [Fact]
    public void FavoritesOfThePhoneAndOfThePcAreOneList()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        var book = new PhoneBookInfo(
            [new ContactInfo("Anna", ["5550100", "5550109"], "1", true, ["Mobile"]), new ContactInfo("Ben", ["5550101"], "2", false, [])],
            [], [], ["+1 555 0101"], true, true);
        pc.CallBook.Save(new CallPerson("5550102", "Cleo", IsFavorite: true));
        pc.CallBook.Save(new CallPerson("5550100", "Anna", IsFavorite: true, Key: "4"));
        Assert.Equal(["Anna 4", "Cleo "], pc.CallBook.Favorites(book).Select(p => $"{p.Name} {p.Key}"));
        Assert.Equal(["Mobile · 5550100", "5550109", "5550101"], PhoneNumber.Find(book, "").Select(n => n.Detail));
        Assert.True(CallBook.IsBlocked(book, "15550101"));
        Assert.Equal("1", CallBook.ContactOf(book, "5550109")?.Id);
    }

    [Fact]
    public void TheDatabaseAndItsKeyAreMovedTogetherOrNotAtAll()
    {
        var folder = Directory.CreateDirectory(Path.Combine(_root, "data")).FullName;
        foreach (var name in new[] { "db.key", "ecolink.db", "ecolink.db-wal" }) File.WriteAllText(Path.Combine(folder, name), name);
        // Linux moves a file also while it is open.
        if (OperatingSystem.IsWindows()) using (File.Open(Path.Combine(folder, "ecolink.db-wal"), FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            Assert.ThrowsAny<IOException>(() => DatabaseKey.MoveToBackup(folder));
        }
        Assert.Equal(3, Directory.GetFiles(folder).Length);
        Assert.Empty(Directory.GetDirectories(folder));

        var backup = DatabaseKey.MoveToBackup(folder);
        Assert.Empty(Directory.GetFiles(folder));
        Assert.Equal(3, Directory.GetFiles(backup).Length);
    }
}
