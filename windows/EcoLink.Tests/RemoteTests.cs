using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>What a phone may do on the PC: commands, mouse and keyboard, music and sound.</summary>
public class RemoteTests : HubTest
{
    private static readonly string[] PcFeatures = ["files", "commands", "touchpad", "player", "sound_settings", "ping"];

    private (DeviceHub Pc, DeviceHub Phone, List<FeatureMessage> AtPhone) PairRemote()
    {
        var pc = Open("Desk", DeviceKind.Pc, FreePort(), PcFeatures);
        var phone = Open("Pocket", DeviceKind.Phone, FreePort(), ["files", "ping", "capture"]);
        var received = new List<FeatureMessage>();
        phone.MessageReceived += (_, message) => received.Add(message);
        var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted && pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
        return (pc, phone, received);
    }

    [Fact]
    public void A_command_runs_only_after_the_user_allowed_it()
    {
        var (pc, phone, _) = PairRemote();
        var (started, asked) = (new List<string>(), 0);
        pc.Commands.Started += (_, command) => started.Add(command.Id);
        pc.PermissionWanted += (_, permission) => asked += permission == DevicePermission.Commands ? 1 : 0;
        var desk = phone.Devices[0];
        void Run(string id) => phone.Send(desk, new FeatureMessage.RunCommand(id));

        Run("lock");
        Run("lock");
        var pings = 0;
        pc.Pinged += (_, _) => pings++;
        phone.Ping(desk);
        WaitUntil(() => pings == 1, "ping after both commands");
        Assert.Equal(1, asked);
        pc.SetAllowed(pc.Devices[0], DevicePermission.Commands, true);
        Run("unknown");
        Run("sleep");
        WaitUntil(() => started.Count > 0, "command");
        Assert.Equal(["sleep"], started);
        Assert.Equal(1, asked);

        pc.SetAllowed(pc.Devices[0], DevicePermission.Commands, false);
        Run("lock");
        phone.Ping(desk);
        WaitUntil(() => pings == 2, "ping after the command");
        Assert.Equal(["sleep"], started);
        Assert.Equal(1, asked);
    }

    [Fact]
    public void Devices_learn_the_names_of_commands_but_not_what_they_start()
    {
        var (pc, phone, atPhone) = PairRemote();
        CommandInfo[] Known() => atPhone.OfType<FeatureMessage.CommandList>().LastOrDefault() is FeatureMessage.CommandList(var list) ? list.Commands : [];
        var own = new PcCommand("own", "Backup", "run", @"C:\secret\backup.exe", "--all", Confirm: true);
        pc.Commands.Save(own);
        WaitUntil(() => Known().Any(c => c.Id == "own"), "new command");
        Assert.Equal(new CommandInfo("own", "Backup", "run", true), Known().Single(c => c.Id == "own"));
        Assert.DoesNotContain("secret", string.Concat(Known().Select(c => c.ToString())));

        pc.Commands.Save(own with { Name = "Copy everything" });
        WaitUntil(() => Known().Any(c => c.Name == "Copy everything"), "new name");
        pc.Commands.Remove(own);
        WaitUntil(() => Known().All(c => c.Id != "own"), "removed command");
        Assert.Equal(["lock", "sleep", "restart", "shut_down"], pc.Commands.Items.Select(c => c.Id));
    }

    [Fact]
    public void Mouse_and_keyboard_need_permission()
    {
        var (pc, phone, _) = PairRemote();
        var keys = new List<string>();
        var asked = false;
        pc.Pointed += input => keys.Add(input.Text);
        pc.PermissionWanted += (_, permission) => asked |= permission == DevicePermission.Control;
        void Press(string key) => phone.Send(phone.Devices[0], new FeatureMessage.PointerInput(new PointerInput("key", 0, 0, 0, 0, 0, key, 0)));
        Press("a");
        WaitUntil(() => asked, "question");
        pc.SetAllowed(pc.Devices[0], DevicePermission.Control, true);
        Press("b");
        WaitUntil(() => keys.Count > 0, "key");
        Assert.Equal(["b"], keys);
    }

    [Fact]
    public void A_phone_sees_and_controls_music_and_volume_of_the_pc()
    {
        var (pc, phone, _) = PairRemote();
        var desk = phone.Devices[0];
        pc.SetPlaying(new NowPlayingInfo("Player", "Song", "Artist", true, 0, 1000, [], [], "p"));
        pc.SetSound(40, true, [new SoundOutput("a", "Speakers", true)]);
        WaitUntil(() => desk.NowPlaying?.Title == "Song" && desk.Status is { VolumePercent: 40, Muted: true, Outputs: [{ Name: "Speakers" }] }, "player and volume");

        PlayerCommand? pressed = null;
        SettingInput? changed = null;
        pc.PlayerControlled += command => pressed = command;
        pc.SettingWanted += setting => changed = setting;
        phone.Play(desk, "pause");
        phone.Change(desk, "volume", "55");
        WaitUntil(() => pressed?.Action == "pause" && changed is { Setting: "volume", Value: "55" }, "control");

        // A device that connects again gets the current state.
        phone.Restart();
        WaitUntil(() => !desk.IsConnected || desk.NowPlaying is null, "restart");
        WaitUntil(() => desk.NowPlaying?.Title == "Song", "player after connecting again");
    }

    [Fact]
    public void A_low_battery_is_reported_once()
    {
        var (pc, phone, _) = PairRemote();
        var warnings = new List<uint>();
        pc.BatteryLow += (_, percent) => warnings.Add(percent);
        void Report(int percent, bool charging)
        {
            phone.SetStatus(percent, charging);
            WaitUntil(() => pc.Devices[0].Status is { } s && s.BatteryPercent == percent && s.Charging == charging, "status");
        }
        Report(16, false);
        Report(15, false);
        Report(14, false);
        Assert.Equal([15], warnings);
        Report(14, true);
        Report(13, false);
        Assert.Equal([15, 13], warnings);
    }

    [Fact]
    public void Parts_of_a_file_can_be_read_without_copying_it()
    {
        var (pc, phone, _) = PairRemote();
        Directory.CreateDirectory(pc.DownloadFolder);
        var content = new byte[3_000_000];
        new Random(1).NextBytes(content);
        File.WriteAllBytes(Path.Combine(pc.DownloadFolder, "film.bin"), content);
        byte[] Read(ulong offset, uint length, string file = "film.bin")
        {
            var reading = Task.Run(() => phone.ReadFile(phone.Devices[0], file, offset, length));
            WaitUntil(() => reading.IsCompleted, "read");
            return reading.GetAwaiter().GetResult();
        }
        Assert.Equal(content[1_000_000..2_000_000], Read(1_000_000, 1_000_000));
        Assert.Equal(content[2_999_990..], Read(2_999_990, 1000));
        Assert.Empty(Read(9_000_000, 1000));
        Assert.Throws<CoreException.File>(() => Read(0, 10, "../ecolink.db"));
    }
}
