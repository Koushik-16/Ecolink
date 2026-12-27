using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Tests;

public sealed class ServiceTests : IDisposable
{
    private readonly string _root = Directory.CreateTempSubdirectory("ecolink-test-").FullName;

    public void Dispose() => Directory.Delete(_root, recursive: true);

    [Fact]
    public void TheBatteryOfAMouseIsNotTheOneOfThePc()
    {
        void Supply(string name, params (string File, string Text)[] files)
        {
            var folder = Directory.CreateDirectory(Path.Combine(_root, name)).FullName;
            foreach (var (file, text) in files) File.WriteAllText(Path.Combine(folder, file), text + "\n");
        }
        Assert.Equal((null, false), Battery.Read(_root));
        Supply("hidpp_battery_0", ("type", "Battery"), ("scope", "Device"), ("capacity", "12"));
        Supply("AC", ("type", "Mains"));
        Assert.Equal((null, false), Battery.Read(_root));
        Supply("BAT0", ("type", "Battery"), ("capacity", "81"), ("status", "Charging"));
        Assert.Equal((81, true), Battery.Read(_root));
        Supply("BAT0", ("status", "Discharging"));
        Assert.Equal((81, false), Battery.Read(_root));
    }

    [Theory]
    [InlineData("a b", "a|b")]
    [InlineData("--name \"two words\" x", "--name|two words|x")]
    [InlineData("  ", "")]
    public void ArgumentsAreSplitWithoutAShell(string arguments, string expected) => Assert.Equal(expected, string.Join('|', PcCommands.Split(arguments)));

    [Fact]
    public void SoundOutputsAreRead()
    {
        const string json = """[{"name":"hdmi","description":"HDMI","mute":true,"volume":{"front-left":{"value_percent":"40%"},"front-right":{"value_percent":"60%"}}}]""";
        var output = Assert.Single(PcSound.Read(json));
        Assert.Equal(("hdmi", "HDMI"), (output.Name, output.Description));
        Assert.InRange(PcSound.PercentOf(output)!.Value, 40u, 60u);
    }

    [Fact]
    public void TheVolumeScalesSamples()
    {
        var sound = new byte[4];
        BitConverter.TryWriteBytes(sound, (short)1000);
        BitConverter.TryWriteBytes(sound.AsSpan(2), (short)-2000);
        AudioLink.Scale(sound, 0.5f);
        Assert.Equal((500, -1000), (BitConverter.ToInt16(sound), BitConverter.ToInt16(sound, 2)));
    }

    [Fact]
    public void ASecondStartHandsItsFilesOver()
    {
        using var first = OnlyCopy.Take(_root, []);
        Assert.NotNull(first);
        var received = new System.Collections.Concurrent.BlockingCollection<string[]>();
        first.Listen(received.Add);
        Assert.Null(OnlyCopy.Take(_root, ["/one file.txt", "/two.txt"]));
        Assert.True(received.TryTake(out var files, TimeSpan.FromSeconds(5)));
        Assert.Equal(["/one file.txt", "/two.txt"], files);
        Assert.Null(OnlyCopy.Take(_root, []));
        Assert.True(received.TryTake(out files, TimeSpan.FromSeconds(5)));
        Assert.Empty(files);
    }

    [Fact]
    public void TurnedVideosChangeTheirShape()
    {
        Assert.Equal((1080, 2400), VideoLink.SizeOf(new StreamInfo(VideoLink.H264, 1080, 2400, 0, 0, 0)));
        Assert.Equal((2400, 1080), VideoLink.SizeOf(new StreamInfo(VideoLink.H264, 1081, 2400, 0, 0, 90)));
    }

    [Fact]
    public void KeysOfTextAreFound()
    {
        Assert.Equal('a', PcInput.KeyOf(new System.Text.Rune('a')));
        Assert.Equal(0xFF0D, PcInput.KeyOf(new System.Text.Rune('\n')));
        Assert.Equal(0xFF08, PcInput.KeyOf(new System.Text.Rune('\b')));
        // Outside of Latin-1, the number of the character with a mark in front.
        Assert.Equal(0x01000000 + '€', PcInput.KeyOf(new System.Text.Rune('€')));
    }
}
