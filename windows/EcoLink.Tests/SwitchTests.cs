using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>Features that the user turns off, warnings with their repairs, and the map of the connections.</summary>
public sealed class SwitchTests : HubTest
{
    private static readonly string[] PhoneFeatures = ["files", "browse", "clipboard", "ping", "notifications", "sms", "screen", "input", "camera", "system_audio"];

    private (DeviceHub Pc, DeviceHub Phone) PairWith(string[] features)
    {
        var pc = Open("Desk", DeviceKind.Pc, FreePort());
        var phone = Open("Pocket", DeviceKind.Phone, FreePort(), features);
        var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted, "pairing");
        pairing.GetAwaiter().GetResult();
        WaitUntil(() => pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
        return (pc, phone);
    }

    private static NotificationInfo Note(string key) => new(key, "chat", "Chat", "Sam", "Hello", 1000, [], [], true);

    [Fact]
    public void EveryFeatureBelongsToOneGroupAtMost()
    {
        var all = FeatureGroups.All.SelectMany(g => g.Features).ToList();
        Assert.Equal(all.Count, all.Distinct().Count());
        Assert.Equal(["ping", "viewer"], FeatureGroups.Filter(["ping", "sms", "viewer", "browse"], new HashSet<string> { "sms", "files", "screen" }));
        Assert.DoesNotContain("viewer", FeatureGroups.Filter(["viewer"], new HashSet<string> { "camera", "screen" }));
    }

    [Fact]
    public void AFeatureThatIsOffWorksInNeitherDirection()
    {
        var (pc, phone) = PairWith(PhoneFeatures);
        var (onPc, onPhone) = (pc.Devices[0], phone.Devices[0]);
        phone.Send(onPhone, new FeatureMessage.NotificationPosted(Note("one")));
        WaitUntil(() => pc.Notifications.Items.Count == 1, "notification");

        pc.SetUses("notifications", false);
        pc.SetUses("clipboard", false);
        Assert.Empty(pc.Notifications.Items);
        Assert.DoesNotContain("notifications", onPc.Features);
        WaitUntil(() => !onPhone.Features.Contains("clipboard"), "the phone knows it");
        Assert.False(pc.Send(onPc, new FeatureMessage.Clipboard(new ClipboardItem("secret", "", [], false))));

        // An older device could still send it.
        phone.Send(onPhone, new FeatureMessage.NotificationPosted(Note("two")));
        phone.Send(onPhone, new FeatureMessage.Clipboard(new ClipboardItem("text", "", [], false)));
        phone.Ping(onPhone, "last");
        var pinged = false;
        pc.Pinged += (_, _) => pinged = true;
        WaitUntil(() => pinged, "ping still works");
        Assert.Empty(pc.Notifications.Items);
        Assert.Empty(pc.Clipboard.History);

        pc.SetUses("notifications", true);
        Assert.Contains("notifications", onPc.Features);
        phone.Send(onPhone, new FeatureMessage.NotificationPosted(Note("three")));
        WaitUntil(() => pc.Notifications.Items is [{ Info.Key: "three" }], "on again");
    }

    [Fact]
    public void SwitchesAreRememberedAndHideTheSharedFolder()
    {
        var (pc, phone) = PairWith(PhoneFeatures);
        var port = pc.Port;
        pc.SetUses("browse", false);
        WaitUntil(() => !phone.Devices[0].CanBrowse, "browsing is off");
        // Not only the button: the folder itself is closed.
        var asked = phone.BrowseAsync(phone.Devices[0], "", 0, 10);
        WaitUntil(() => asked.IsCompleted, "answer");
        Assert.IsAssignableFrom<CoreException>(asked.Exception?.InnerException);

        pc.Dispose();
        _hubs.Remove(pc);
        var restarted = Open("Desk", DeviceKind.Pc, port);
        Assert.False(restarted.Uses("browse"));
        Assert.True(restarted.Uses("files"));
        WaitUntil(() => phone.Devices[0].IsConnected && !phone.Devices[0].CanBrowse, "connected without browsing");
    }

    // ---- Warnings ----------------------------------------------------------

    private sealed class Help : SystemHelp
    {
        public bool Repaired { get; private set; }
        public bool Blocked { get; set; } = true;

        public override IEnumerable<Problem> Find()
        {
            AllowInFirewall = Blocked ? new Fix("Allow", () => (Repaired, Blocked) = (true, false)) : null;
            return AllowInFirewall is { } allow ? [new Problem("firewall", "Blocked", "Text", ["Cause"], [allow])] : [];
        }
    }

    [Fact]
    public void AWarningDisappearsWhenItIsRepaired()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        var help = new Help();
        var problems = new ProblemList(pc, help);
        _ = problems.CheckAsync();
        WaitUntil(() => problems.Items.Any(p => p.Id == "firewall"), "found");
        var problem = problems.Items.First(p => p.Id == "firewall");
        Assert.Equal("Text\nPossible cause: Cause", problem.Details);
        _ = problems.RunAsync(problem.Fixes[0]);
        WaitUntil(() => problems.Items.All(p => p.Id != "firewall"), "gone");
        Assert.True(help.Repaired);
    }

    [Fact]
    public void AHiddenWarningComesBackOnlyWhenItHappensAgain()
    {
        var pc = Open("Desk", DeviceKind.Pc);
        var help = new Help();
        var problems = new ProblemList(pc, help);
        void Check()
        {
            var check = problems.CheckAsync();
            WaitUntil(() => check.IsCompleted, "checked");
        }
        bool IsShown() => problems.Items.Any(p => p.Id == "firewall");
        Check();
        problems.Hide(problems.Items.First(p => p.Id == "firewall"));
        Check();
        Assert.False(IsShown());
        help.Blocked = false;
        Check();
        help.Blocked = true;
        Check();
        Assert.True(IsShown());
    }

    [Fact]
    public void ADeviceSaysWhatIsMissingAndTheButtonsHelp()
    {
        var (pc, phone) = PairWith(["files", "browse", "clipboard", "ping", "calls_off", "screen"]);
        var problems = new ProblemList(pc, new Help { Blocked = false });
        var device = pc.Devices[0];
        Assert.Equal(["calls", "input", "notifications", "sms"], problems.For(device).Select(p => p.Id.Split(' ')[0]).Order());

        var asked = false;
        phone.Received += (_, message) => asked |= message is FeatureMessage.CallInput(CallInput { Action: "ask" });
        _ = problems.RunAsync(problems.For(device).First(p => p.Id.StartsWith("calls")).Fixes[0]);
        WaitUntil(() => asked, "asked on the phone");

        // The user does not want it, so nothing is missing; but it can be turned on again.
        pc.SetUses("calls", false);
        pc.SetUses("clipboard", false);
        var off = problems.For(device).Single(p => p.Id.StartsWith("off"));
        Assert.DoesNotContain(problems.For(device), p => p.Id.StartsWith("calls "));
        Assert.Equal(["Turn on shared clipboard", "Turn on calls"], off.Fixes.Select(f => f.Title));
        _ = problems.RunAsync(off.Fixes[0]);
        WaitUntil(() => pc.Uses("clipboard"), "on");

        pc.SetPaused(device, true);
        WaitUntil(() => !device.IsConnected, "disconnected");
        var paused = problems.For(device)[0];
        Assert.StartsWith("paused", paused.Id);
        _ = problems.RunAsync(paused.Fixes[0]);
        WaitUntil(() => device.IsConnected, "connected again");
    }

    [Fact]
    public void ManyLostConnectionsAreReported()
    {
        var (pc, _) = PairWith(PhoneFeatures);
        var problems = new ProblemList(pc, new Help { Blocked = false });
        var device = pc.Devices[0];
        problems.AddDrop(device, DateTime.UtcNow.AddMinutes(-30));
        problems.AddDrop(device, DateTime.UtcNow.AddMinutes(-2));
        problems.AddDrop(device, DateTime.UtcNow.AddMinutes(-1));
        Assert.DoesNotContain(problems.For(device), p => p.Id.StartsWith("drops"));
        problems.AddDrop(device, DateTime.UtcNow);
        Assert.Contains(problems.For(device), p => p.Id.StartsWith("drops"));
    }

    [Theory]
    [InlineData("tun0", "tun", true)]
    [InlineData("Fortune adapter", "tun", false)]
    [InlineData("WireGuard Tunnel", "wireguard", true)]
    [InlineData("wg0-home", "wg", true)]
    public void VpnNamesAreWholeWords(string text, string word, bool found) => Assert.Equal(found, ProblemList.IsWordIn(text, word));

    // ---- Code --------------------------------------------------------------

    [Fact]
    public void ACodeIsReadFromAPicture()
    {
        const string text = "ecolink:a-test-code-that-is-about-as-long-as-a-real-one-0123456789";
        var code = new ZXing.QrCode.QRCodeWriter().encode(text, ZXing.BarcodeFormat.QR_CODE, 300, 300);
        const int width = 640, height = 480;
        var picture = new byte[width * height];
        Array.Fill(picture, (byte)200);
        for (var y = 0; y < 300; y++) for (var x = 0; x < 300; x++) picture[(y + 90) * width + x + 170] = code[x, y] ? (byte)40 : (byte)210;
        Assert.Equal(text, QrReader.Read(picture, width, height));
        Assert.Null(QrReader.Read(new byte[width * height], width, height));
        Assert.Null(QrReader.Read([], width, height));
    }

    // ---- Map ---------------------------------------------------------------

    [Fact]
    public void TheMapShowsLinksAndTheDirectionOfFiles()
    {
        var (pc, phone) = PairWith(PhoneFeatures);
        var link = Assert.Single(ConnectionMap.Build(pc));
        Assert.Equal((LinkKind.Network, null, false, false), (link.Link, link.Through, link.Sends, link.Receives));

        var file = Path.Combine(_root, "large.bin");
        File.WriteAllBytes(file, new byte[60_000_000]);
        _ = phone.Transfers.SendAsync(phone.Devices[0], [file]);
        var seen = false;
        WaitUntil(() => (seen |= ConnectionMap.Build(pc)[0] is { Receives: true, Sends: false }) && pc.Transfers.Items is [{ State: TransferState.Done }], "file");
        Assert.False(ConnectionMap.Build(pc)[0].Receives);

        phone.Dispose();
        _hubs.Remove(phone);
        WaitUntil(() => ConnectionMap.Build(pc)[0].Link == LinkKind.None, "offline");
    }

    [Fact]
    public void NamesOnTheMapDoNotTouchEachOther()
    {
        (double X, double Y)[] places = [(0, 0), (80, 10), (0, 200), (30, 230)];
        Assert.Equal(76, ConnectionMap.LabelWidth(places[0], places));
        Assert.Equal(ConnectionMap.MinLabelWidth, ConnectionMap.LabelWidth(places[2], places));
        Assert.Equal(ConnectionMap.MaxLabelWidth, ConnectionMap.LabelWidth((500, 0), places));
    }
}
