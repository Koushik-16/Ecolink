using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>Live sound, the camera of a PC, and the finger on a mirrored screen.</summary>
public sealed class LiveTests : HubTest
{
    private static readonly string[] All = [.. DeviceHub.BasicFeatures, "system_audio", "speaker", "microphone", "camera", "camera_control", "input", "live_touch", "touchpad", "calls", .. SoundFormat.Features];

    private (DeviceHub Pc, DeviceHub Phone) PairAll(TimeSpan? patience = null)
    {
        var pc = Open("Desk", DeviceKind.Pc, FreePort(), All, patience);
        var phone = Open("Pocket", DeviceKind.Phone, FreePort(), All, patience);
        var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted, "pairing");
        WaitUntil(() => pc.Devices is [{ IsConnected: true }] && phone.Devices is [{ IsConnected: true }], "connected");
        WaitUntil(() => pc.Devices[0].Features.Contains("opus") && phone.Devices[0].Features.Contains("opus"), "features");
        return (pc, phone);
    }

    private sealed class FakeSound : ISoundSource
    {
        public readonly List<Recording> Recordings = [];
        public int BestRate(StreamKind kind) => 96_000;
        public int Channels(StreamKind kind) => kind == StreamKind.Microphone ? 1 : 2;

        public Task<IDisposable> RecordAsync(StreamKind kind, int rate, int channels, SoundReceived received, Action ended)
        {
            var recording = new Recording(kind, rate, channels, received, ended);
            Recordings.Add(recording);
            return Task.FromResult<IDisposable>(recording);
        }

        public sealed record Recording(StreamKind Kind, int Rate, int Channels, SoundReceived Received, Action Ended) : IDisposable
        {
            private int _ended;
            public bool IsOver => _ended != 0;
            public void Dispose()
            {
                if (Interlocked.Exchange(ref _ended, 1) == 0) Ended();
            }
            /// <summary>Plays a tone of 10 ms.</summary>
            public void Play(float loud = 0.5f)
            {
                var samples = new float[Rate / 100 * Channels];
                Array.Fill(samples, loud);
                if (!IsOver && !Received(samples)) Dispose();
            }
        }
    }

    private sealed class FakeCamera(CameraLens[] lenses) : ICameraSource
    {
        public readonly List<Opened> Cameras = [];
        public string FailsAtOnce = "", CannotOpen = "";
        public Task<CameraLens[]> FindAsync() => Task.FromResult(lenses);

        public Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed)
        {
            var camera = new Opened(lens, received, failed);
            if (CannotOpen == lens.Id) throw new IOException("Another program uses it.");
            Cameras.Add(camera);
            if (FailsAtOnce.Length > 0) failed(FailsAtOnce);
            return Task.FromResult<ICamera>(camera);
        }

        public sealed class Opened(CameraLens lens, Action<MediaFrame> received, Action<string> failed) : ICamera
        {
            public CameraLens Lens => lens;
            public int KeyFrames;
            public bool IsClosed;
            public string? Video;
            public Action<string> Failed => failed;
            public StreamInfo Info => new("video/avc", 640, 480, 0, 0, 0);
            public CameraState Abilities => new([], "", -2, 2, 0.5f, ["auto"], true, null, null, "");
            public void WantKeyFrame() => KeyFrames++;
            public void SetRate(float share)
            {
            }
            public void Show(byte id) => received(new MediaFrame([id], id * 33_000, true));
            public Task<CameraOptions> ApplyAsync(CameraOptions options) => Task.FromResult(options with { Exposure = Math.Clamp(options.Exposure, -2, 2) });
            public Task TakePhotoAsync(string file, CameraOptions options) => File.WriteAllTextAsync(file, $"photo {lens.Id}");
            public Task StartVideoAsync(string file, bool withSound)
            {
                Video = file;
                return Task.CompletedTask;
            }
            public Task StopVideoAsync() => Video is { } file ? File.WriteAllTextAsync(file, "video") : throw new IOException("No video.");
            public ValueTask DisposeAsync()
            {
                IsClosed = true;
                return ValueTask.CompletedTask;
            }
        }
    }

    private static readonly CameraLens[] TwoLenses = [new("a", "Front camera", "front", 1, 1, false), new("b", "USB camera", "external", 1, 1, false)];

    private static List<byte[]> Collect(DeviceHub hub, ulong stream)
    {
        var frames = new List<byte[]>();
        var receiver = hub.TakeStream(stream)!;
        new Thread(() =>
        {
            while (receiver.Next() is { } frame) lock (frames) frames.Add(frame.Data);
        }) { IsBackground = true }.Start();
        return frames;
    }

    private static int CountOf(List<byte[]> frames)
    {
        lock (frames) return frames.Count;
    }

    private static CallInfo Call(string state, string number = "5550100", string name = "") => new("a", number, name, state, 0, false, false, []);

    private static CallsInfo Calls(params CallInfo[] calls) => new(calls, false, [], true, "");

    // ---- Formats -----------------------------------------------------------

    [Theory]
    [InlineData(SoundFormat.Raw16, 48_000, 2, 0.0001)]
    [InlineData(SoundFormat.Raw24, 96_000, 2, 0.0000003)]
    [InlineData(SoundFormat.Opus, 48_000, 1, 0.05)]
    public void SoundSurvivesTheWay(string codec, int rate, int channels, double error)
    {
        var format = new SoundFormat(codec, rate, channels);
        Assert.Equal(format, SoundFormat.From(format.ToInfo()));
        using var encoder = new SoundEncoder(format);
        using var decoder = new SoundDecoder(format);
        var sound = Enumerable.Range(0, rate / 2 * channels).Select(i => (float)(0.6 * Math.Sin(i / channels * 2 * Math.PI * 440 / rate))).ToArray();
        var heard = new List<float>();
        var times = new List<long>();
        // In odd parts, as sound cards give it.
        for (var at = 0; at < sound.Length; at += 777) Assert.True(encoder.Add(sound.AsSpan(at, Math.Min(777, sound.Length - at)), frame =>
        {
            times.Add(frame.TimeUs);
            heard.AddRange(decoder.Decode(frame.Data));
            return true;
        }));
        Assert.Equal(sound.Length, heard.Count);
        var step = codec == SoundFormat.Opus ? 20_000 : 10_000;
        Assert.Equal(Enumerable.Range(0, times.Count).Select(i => (long)i * step), times);
        // Opus is a little late, which is known and always the same.
        var late = codec == SoundFormat.Opus ? 312 * channels : 0;
        var start = codec == SoundFormat.Opus ? 4800 * channels : 0;
        Assert.InRange(Enumerable.Range(start, sound.Length - start - late).Max(i => Math.Abs(sound[i] - heard[i + late])), 0, error);
    }

    [Fact]
    public void DamagedSoundDoesNoHarm()
    {
        var random = new Random(1);
        foreach (var codec in SoundFormat.Playable)
        {
            using var decoder = new SoundDecoder(new SoundFormat(codec, 48_000, 2));
            for (var i = 0; i < 300; i++)
            {
                var packet = new byte[random.Next(0, 3000)];
                random.NextBytes(packet);
                foreach (var sample in decoder.Decode(packet)) Assert.True(float.IsFinite(sample));
            }
        }
        Assert.Null(SoundFormat.From(new StreamInfo("audio/raw", 0, 0, 48_000, 6, 0)));
        Assert.Null(SoundFormat.From(new StreamInfo("audio/raw", 0, 0, 0, 2, 0)));
        Assert.Null(SoundFormat.From(new StreamInfo("audio/opus", 0, 0, 44_100, 2, 0)));
        Assert.Null(SoundFormat.From(new StreamInfo("audio/mp3", 0, 0, 48_000, 2, 0)));
        using var encoder = new SoundEncoder(new SoundFormat(SoundFormat.Raw16, 48_000, 1));
        Assert.True(encoder.Add(Enumerable.Repeat(float.NaN, 480).ToArray(), frame => frame.Data.All(b => b == 0)));
    }

    // ---- Sound of this PC --------------------------------------------------

    [Fact]
    public void ThePcPlaysOnADeviceInTheBestQuality()
    {
        var (pc, phone) = PairAll();
        var source = new FakeSound();
        var live = new LiveShare(pc, source, new FakeCamera([]));
        (StreamInfo Info, StreamKind Kind, ulong Id)? started = null;
        phone.StreamStarted += (_, info, kind, id) => started = (info, kind, id);

        // It starts here, without a request.
        live.Sound.Start(pc.Devices[0], StreamKind.SystemAudio, null);
        WaitUntil(() => started is not null && source.Recordings.Count == 1, "sound arrives");
        Assert.Equal((SoundFormat.Raw24, 96_000u, 2u, StreamKind.SystemAudio), (started!.Value.Info.Codec, started.Value.Info.SampleRate, started.Value.Info.Channels, started.Value.Kind));
        var frames = Collect(phone, started.Value.Id);
        source.Recordings[0].Play();
        WaitUntil(() => CountOf(frames) == 1, "first sound");
        Assert.Equal(96_000 / 100 * 2 * 3, frames[0].Length);
        Assert.True(live.Sound.IsRunning(pc.Devices[0], StreamKind.SystemAudio));

        // The other device does not want it any more.
        phone.ControlStream(phone.Devices[0], StreamKind.SystemAudio, new StreamAction.Stop(""));
        WaitUntil(() => !live.Sound.IsRunning(pc.Devices[0], StreamKind.SystemAudio) && source.Recordings[0].IsOver, "stopped");
    }

    [Fact]
    public void AnOlderDeviceGetsTheSoundItKnows()
    {
        var (pc, phone) = PairAll();
        var source = new FakeSound();
        _ = new LiveShare(pc, source, new FakeCamera([]));
        StreamInfo? started = null;
        phone.StreamStarted += (_, info, _, _) => started = info;
        // This is what version 0.3 asks for.
        phone.ControlStream(phone.Devices[0], StreamKind.SystemAudio, new StreamAction.Request(new StreamOptions(["audio/raw"], 0, 0, 0, null, 0)));
        WaitUntil(() => started is not null, "sound arrives");
        Assert.Equal((SoundFormat.Raw16, 48_000u), (started!.Codec, started.SampleRate));
    }

    [Fact]
    public void NobodyHearsTheirOwnVoiceDuringACall()
    {
        var (pc, phone) = PairAll();
        var source = new FakeSound();
        var live = new LiveShare(pc, source, new FakeCamera([]));
        ulong? started = null;
        phone.StreamStarted += (_, _, _, id) => started = id;
        pc.SetAllowed(pc.Devices[0], DevicePermission.Microphone, true);
        phone.ControlStream(phone.Devices[0], StreamKind.Microphone, new StreamAction.Request(SoundFormat.Wanted));
        WaitUntil(() => started is not null && source.Recordings.Count == 1, "microphone");
        var frames = Collect(phone, started!.Value);
        source.Recordings[0].Play();
        WaitUntil(() => CountOf(frames) == 1, "voice");

        // Ringing is no call yet.
        phone.Send(phone.Devices[0], new FeatureMessage.Calls(Calls(Call("ringing"))));
        WaitUntil(() => pc.Devices[0].Calls is { Calls.Length: 1 }, "ringing");
        Assert.False(pc.IsSilenced(pc.Devices[0], StreamKind.Microphone));
        phone.Send(phone.Devices[0], new FeatureMessage.Calls(Calls(Call("active"))));
        WaitUntil(() => pc.IsSilenced(pc.Devices[0], StreamKind.Microphone) && pc.IsSilenced(pc.Devices[0], StreamKind.SystemAudio), "silent");
        for (var i = 0; i < 20; i++) source.Recordings[0].Play();
        phone.Send(phone.Devices[0], new FeatureMessage.Calls(Calls()));
        WaitUntil(() => !pc.IsSilenced(pc.Devices[0], StreamKind.Microphone), "call ended");
        source.Recordings[0].Play();
        WaitUntil(() => CountOf(frames) == 2, "voice again");
        Assert.True(live.Sound.IsRunning(pc.Devices[0], StreamKind.Microphone));
    }

    [Fact]
    public void StartingAndStoppingQuicklyLeavesNothingBehind()
    {
        var (pc, phone) = PairAll();
        var source = new FakeSound();
        var live = new LiveShare(pc, source, new FakeCamera([]));
        var device = pc.Devices[0];
        for (var i = 0; i < 25; i++)
        {
            live.Sound.Start(device, StreamKind.SystemAudio, null);
            if (i % 3 == 0) live.Sound.Stop(device, StreamKind.SystemAudio);
            if (i % 4 == 0) phone.ControlStream(phone.Devices[0], StreamKind.SystemAudio, new StreamAction.Request(SoundFormat.Wanted));
        }
        WaitUntil(() => source.Recordings.Count(r => !r.IsOver) <= 1 && live.Sound.FormatOf(device, StreamKind.SystemAudio) is not null, "one is left");
        live.Sound.Stop(device, StreamKind.SystemAudio);
        WaitUntil(() => source.Recordings.All(r => r.IsOver), "none is left");
        Assert.Empty(live.Sound.Listeners(StreamKind.SystemAudio));
    }

    // ---- Permission --------------------------------------------------------

    [Fact]
    public void TheMicrophoneOfAPcIsAskedForEachTime()
    {
        var (pc, phone) = PairAll();
        var source = new FakeSound();
        var live = new LiveShare(pc, source, new FakeCamera([]));
        var asked = new List<DevicePermission>();
        pc.PermissionWanted += (_, permission) => asked.Add(permission);
        string? refused = null;
        phone.StreamControlled += (_, _, action) => { if (action is StreamAction.Stop(var reason)) refused = reason; };
        void Request() => phone.ControlStream(phone.Devices[0], StreamKind.Microphone, new StreamAction.Request(SoundFormat.Wanted));

        Request();
        WaitUntil(() => asked.Count == 1, "question");
        Assert.Empty(source.Recordings);
        pc.Answer(pc.Devices[0], DevicePermission.Microphone, PermissionAnswer.No);
        WaitUntil(() => refused == "declined", "declined");

        Request();
        WaitUntil(() => asked.Count == 2, "question again");
        pc.Answer(pc.Devices[0], DevicePermission.Microphone, PermissionAnswer.Once);
        WaitUntil(() => source.Recordings.Count == 1 && live.Watchers.Contains("Pocket uses the microphone"), "allowed once");
        live.StopWatchers();
        WaitUntil(() => source.Recordings[0].IsOver, "stopped here");
        Assert.Equal("", live.Watchers);

        Request();
        WaitUntil(() => asked.Count == 3, "question a third time");
        pc.Answer(pc.Devices[0], DevicePermission.Microphone, PermissionAnswer.Always);
        WaitUntil(() => source.Recordings.Count == 2, "always allowed");
        live.StopWatchers();
        Request();
        WaitUntil(() => source.Recordings.Count == 3, "without a question");
        Assert.Equal(3, asked.Count);
    }

    [Fact]
    public void AWithdrawnQuestionDisappears()
    {
        var (pc, phone) = PairAll();
        var camera = new FakeCamera(TwoLenses);
        _ = new LiveShare(pc, new FakeSound(), camera);
        var (asked, answered) = (false, false);
        pc.PermissionWanted += (_, _) => asked = true;
        pc.PermissionAnswered += (_, _) => answered = true;
        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Request(new StreamOptions(["video/avc"], 0, 0, 0, null, 0)));
        WaitUntil(() => asked, "question");
        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Stop(""));
        WaitUntil(() => answered, "question closed");
        Assert.Empty(camera.Cameras);
    }

    // ---- Camera ------------------------------------------------------------

    [Fact]
    public void AnotherDeviceControlsTheCameraOfThePc()
    {
        var (pc, phone) = PairAll();
        var source = new FakeCamera(TwoLenses);
        var live = new LiveShare(pc, new FakeSound(), source);
        pc.SetAllowed(pc.Devices[0], DevicePermission.Camera, true);
        var streams = new List<ulong>();
        phone.StreamStarted += (_, _, _, id) => streams.Add(id);
        var control = new CameraControl(phone, phone.Devices[0]);
        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Request(new StreamOptions(["video/avc"], 0, 0, 0, control.Options, 0)));
        WaitUntil(() => streams.Count == 1 && control.State is not null, "picture");
        Assert.Equal("a", control.State!.CameraId);
        Assert.True(control is { CanCapture: true, HasExposure: true, HasLight: false, IsRecording: false });
        var frames = Collect(phone, streams[0]);
        source.Cameras[0].Show(1);
        WaitUntil(() => CountOf(frames) == 1, "frame");
        Assert.Contains("Pocket uses the camera", live.Watchers);

        control.TakePhoto();
        WaitUntil(() => phone.Transfers.Items.Any(i => i.State == TransferState.Done && i.Name.EndsWith(".jpg")), "photo arrives");
        control.RecordVideo(true);
        WaitUntil(() => control.IsRecording, "recording");
        Assert.True(live.Camera.IsRecording);

        // The other camera: the video ends and is sent, and a new picture comes.
        control.Switch();
        WaitUntil(() => streams.Count == 2 && control.State.CameraId == "b" && !control.IsRecording, "other camera");
        WaitUntil(() => phone.Transfers.Items.Any(i => i.State == TransferState.Done && i.Name.EndsWith(".mp4")), "video arrives");
        Assert.True(source.Cameras[0].IsClosed);

        control.Set(control.Options with { Exposure = 9 });
        WaitUntil(() => control.State.Options?.Exposure == 2, "exposure in its limits");

        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Stop(""));
        WaitUntil(() => source.Cameras.All(c => c.IsClosed), "camera off");
        Assert.Equal("", live.Watchers);
    }

    [Fact]
    public void AnUnpluggedCameraIsExplained()
    {
        var (pc, phone) = PairAll();
        var source = new FakeCamera(TwoLenses);
        _ = new LiveShare(pc, new FakeSound(), source);
        pc.SetAllowed(pc.Devices[0], DevicePermission.Camera, true);
        string? reason = null;
        phone.StreamControlled += (_, _, action) => { if (action is StreamAction.Stop(var why)) reason ??= why; };
        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Request(new StreamOptions(["video/avc"], 0, 0, 0, null, 0)));
        WaitUntil(() => source.Cameras.Count == 1, "camera on");
        source.Cameras[0].Failed("It was unplugged.");
        WaitUntil(() => reason == "It was unplugged." && source.Cameras[0].IsClosed, "explained");
    }

    [Fact]
    public void ACameraThatFailsWhileItStartsIsExplained()
    {
        var (pc, phone) = PairAll();
        var source = new FakeCamera(TwoLenses) { FailsAtOnce = "It was unplugged." };
        var live = new LiveShare(pc, new FakeSound(), source);
        pc.SetAllowed(pc.Devices[0], DevicePermission.Camera, true);
        var reasons = new List<string>();
        phone.StreamControlled += (_, _, action) => { if (action is StreamAction.Stop(var why)) reasons.Add(why); };
        void Ask() => phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Request(new StreamOptions(["video/avc"], 0, 0, 0, null, 0)));
        Ask();
        WaitUntil(() => reasons.Count == 1 && source.Cameras is [{ IsClosed: true }], "explained");
        Assert.Equal("It was unplugged.", reasons[0]);

        // It works again, and a late message of the old camera does not end the new one.
        source.FailsAtOnce = "";
        Ask();
        WaitUntil(() => source.Cameras.Count == 2 && live.Camera.Viewers.Count == 1, "camera on again");
        source.Cameras[0].Failed("Old news.");

        // The other lens is in use elsewhere: that is told too, and nothing stays open.
        source.CannotOpen = "b";
        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Camera(new CameraOptions(true, 1, false, "b", 0, null, "off", "auto")));
        WaitUntil(() => reasons.Count > 1 && live.Camera.Viewers.Count == 0 && source.Cameras.All(c => c.IsClosed), "explained again");
        Assert.All(reasons.Skip(1), r => Assert.Equal("Another program uses it.", r));
    }

    [Fact]
    public void TheVideoLeavesRoomForOtherThings()
    {
        long time = 0;
        var rate = new RateControl(() => time);
        Assert.False(rate.Add(wasDropped: false));
        Assert.True(rate.Add(wasDropped: true));
        // The next pictures belong to the same congestion.
        for (var i = 0; i < 10; i++, time += 33) Assert.False(rate.Add(wasDropped: true));
        time += 500;
        Assert.True(rate.Add(wasDropped: true));
        Assert.Equal(0.36f, rate.Share, 2);
        for (var i = 0; i < 100; i++, time += 500) rate.Add(wasDropped: true);
        Assert.Equal(0.15f, rate.Share, 2);
        // All of it again, but not at once.
        for (var i = 0; i < 300; i++, time += 33) rate.Add(wasDropped: false);
        Assert.InRange(rate.Share, 0.2f, 0.5f);
        for (var i = 0; i < 900; i++, time += 33) rate.Add(wasDropped: false);
        Assert.Equal(1, rate.Share);
    }

    [Fact]
    public void OnePressTakesOnePhoto()
    {
        var (pc, phone) = PairAll();
        var source = new FakeCamera(TwoLenses);
        var live = new LiveShare(pc, new FakeSound(), source);
        pc.SetAllowed(pc.Devices[0], DevicePermission.Camera, true);
        var seen = 0;
        pc.StreamControlled += (_, _, action) => { if (action is StreamAction.Capture) seen++; };
        var control = new CameraControl(phone, phone.Devices[0]);
        phone.ControlStream(phone.Devices[0], StreamKind.Camera, new StreamAction.Request(new StreamOptions(["video/avc"], 0, 0, 0, null, 0)));
        WaitUntil(() => live.Camera.Viewers.Count == 1 && control.CanCapture, "camera on");
        for (var i = 1; i <= 20; i++)
        {
            control.TakePhoto();
            WaitUntil(() => seen >= i, "photo wanted");
        }
        Pump(TimeSpan.FromMilliseconds(500));
        Assert.Equal(20, seen);
    }

    // ---- Calls -------------------------------------------------------------

    [Fact]
    public void AnUnknownNumberGetsTheNameFromAnyPhone()
    {
        var (pc, first) = PairAll();
        var second = Open("Work", DeviceKind.Phone, FreePort(), All);
        var pairing = second.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
        WaitUntil(() => pairing.IsCompleted && pc.Devices.Count == 2 && pc.Devices.All(d => d.IsConnected), "two phones");
        WaitUntil(() => first.Devices.Any(d => d.Name == "Desk" && d.IsConnected) && second.Devices.Any(d => d.Name == "Desk" && d.IsConnected), "both see the PC");
        static Device Desk(DeviceHub phone) => phone.Devices.First(d => d.Name == "Desk");
        var pocket = pc.Devices.First(d => d.Name == "Pocket");
        var shown = new List<string>();
        pc.CallsChanged += phone => { if (phone.Calls is { Calls: [var call, ..] }) shown.Add(call.Name); };

        // This phone may not read its contacts.
        first.Send(Desk(first), new FeatureMessage.Calls(Calls(Call("ringing", "+49 151 55512345"))));
        WaitUntil(() => pocket.Calls is { Calls.Length: 1 }, "ringing");
        Assert.Equal("", pocket.Calls!.Calls[0].Name);
        // The contacts of the other one arrive while it rings.
        second.Send(Desk(second), new FeatureMessage.PhoneBook(new PhoneBookInfo([new ContactInfo("Anna Smith", ["0151 55512345"], "", false, ["Mobile"])], [], [], [], false, false)));
        WaitUntil(() => pocket.Calls!.Calls[0].Name == "Anna Smith", "name");
        Assert.Equal("Anna Smith", shown[^1]);
        // Also for the next call at once.
        first.Send(Desk(first), new FeatureMessage.Calls(Calls(Call("active", "015155512345"))));
        WaitUntil(() => pocket.Calls!.Calls[0] is { State: "active", Name: "Anna Smith" }, "known now");
        first.Send(Desk(first), new FeatureMessage.Calls(Calls(Call("ringing", ""))));
        WaitUntil(() => pocket.Calls!.Calls[0] is { State: "ringing", Name: "" }, "a hidden number stays hidden");
    }

    // ---- Connection --------------------------------------------------------

    [Fact]
    public void AShortBreakChangesNothingOnTheScreen()
    {
        var (pc, phone) = PairAll(TimeSpan.FromSeconds(30));
        var device = pc.Devices[0];
        var source = new FakeSound();
        var live = new LiveShare(pc, source, new FakeCamera([]));
        live.Sound.Start(device, StreamKind.SystemAudio, null);
        WaitUntil(() => source.Recordings.Count == 1, "sound");
        var wentOffline = false;
        pc.DeviceDisconnected += _ => wentOffline = true;
        phone.Restart();
        WaitUntil(() => device.StatusText == "Checking the connection…", "break");
        Assert.True(device is { IsConnected: true, CanReceiveFiles: true });
        // Nothing can be sent in between, but nothing breaks either.
        pc.Send(device, new FeatureMessage.Ping("hello"));
        source.Recordings[0].Play();
        WaitUntil(() => device.StatusText == "Connected", "back");
        WaitUntil(() =>
        {
            source.Recordings[^1].Play();
            return source.Recordings.Count > 1 && live.Sound.FormatOf(device, StreamKind.SystemAudio) is not null;
        }, "sound goes on");
        Assert.False(wentOffline);
    }

    // ---- Speed -------------------------------------------------------------

    [Fact]
    public void SpeedIsTheAverageOfThreeSeconds()
    {
        var meter = new SpeedMeter();
        meter.Add(1000, 0);
        Assert.Equal(0, meter.At(1200));
        for (var i = 1; i <= 50; i++) meter.Add(1000 + i * 100, (ulong)i * 1_000_000);
        Assert.InRange(meter.At(6000), 9_900_000, 10_100_000);
        Assert.True(meter.IsSteady(6000));
        // Then it stands still: slower and slower, and nothing in the end.
        Assert.InRange(meter.At(7500), 4_500_000, 5_500_000);
        Assert.Equal(0, meter.At(12_000));
        Assert.Equal("12.4 MB/s", Format.Speed(12_400_000).Replace(',', '.'));
        Assert.Equal("640 kB/s", Format.Speed(640_000));
        Assert.Equal("1.0 MB/s", Format.Speed(999_900).Replace(',', '.'));
        Assert.Equal("", Format.Speed(0));
        Assert.Equal("1:20 left", Format.TimeLeft(79.5));
        Assert.Equal("2:00:05 left", Format.TimeLeft(7205));
    }

    [Fact]
    public void RunningTransfersShowTheirSpeed()
    {
        var (pc, phone) = PairAll();
        var file = Path.Combine(_root, "large.bin");
        using (var data = File.Create(file)) data.SetLength(3_000_000_000);
        _ = pc.Transfers.SendAsync(pc.Devices[0], [file]);
        WaitUntil(() => pc.Transfers.Summary.Contains("/s") && pc.Devices[0].TransferText.StartsWith("Sending 1 file · "), "speed here");
        Assert.Contains("/s", pc.Transfers.Items[0].StatusText);
        WaitUntil(() => phone.Devices[0].TransferText.StartsWith("Receiving 1 file"), "speed there");
        pc.Transfers.PauseAll();
        WaitUntil(() => pc.Transfers.Summary == "" && pc.Devices[0].TransferText == "", "no speed while paused");
        Assert.DoesNotContain("/s", pc.Transfers.Items[0].StatusText);
        pc.Transfers.Cancel(pc.Transfers.Items[0]);
    }

    // ---- Touch -------------------------------------------------------------

    [Fact]
    public void AFingerIsFeltAtOnce()
    {
        var (pc, phone) = PairAll();
        var felt = new List<PointerInput>();
        phone.Received += (_, m) => { if (m is FeatureMessage.PointerInput(var input)) felt.Add(input); };
        phone.Pointed += felt.Add;
        phone.SetAllowed(phone.Devices[0], DevicePermission.Control, true);
        var pointer = new RemotePointer(pc, pc.Devices[0]);
        pointer.Down(0.1, 0.1);
        for (var i = 1; i <= 200; i++) pointer.Move(0.1 + i * 0.004, 0.1);
        pointer.Up();
        pointer.Up();
        WaitUntil(() => felt.Count > 0 && felt[^1].Action == "touch_up", "touch");
        Assert.Equal("touch_down", felt[0].Action);
        Assert.Equal(1, felt.Count(f => f.Action == "touch_up"));
        Assert.Equal(0.9f, felt[^1].X, 3);
        // Not one message for each of the 200 movements.
        Assert.InRange(felt.Count, 2, 150);
        pointer.Wheel(0.5, 0.5, 1);
        pointer.Wheel(0.5, 0.5, 1);
        WaitUntil(() => felt[^1].Action == "scroll", "wheel");
        Assert.Equal(0.9f, felt[^1].ToY, 3);
    }
}
