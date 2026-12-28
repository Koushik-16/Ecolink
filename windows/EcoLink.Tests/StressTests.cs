using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>Everything at the same time, while the connections break again and again.</summary>
public sealed class StressTests : HubTest
{
    /// <summary>Longer with ECOLINK_STRESS_SECONDS, before a release.</summary>
    private static readonly TimeSpan Length = TimeSpan.FromSeconds(int.TryParse(Environment.GetEnvironmentVariable("ECOLINK_STRESS_SECONDS"), out var seconds) ? seconds : 12);

    private sealed class Tone : ISoundSource
    {
        public int Recording;
        public int BestRate(StreamKind kind) => 96_000;
        public int Channels(StreamKind kind) => 2;

        public Task<IDisposable> RecordAsync(StreamKind kind, int rate, int channels, SoundReceived received, Action ended)
        {
            var end = new CancellationTokenSource();
            Interlocked.Increment(ref Recording);
            new Thread(() =>
            {
                var block = new float[rate / 100 * channels];
                while (!end.IsCancellationRequested && received(block)) Thread.Sleep(10);
                Interlocked.Decrement(ref Recording);
                ended();
            }) { IsBackground = true }.Start();
            return Task.FromResult<IDisposable>(new End(end));
        }

        private sealed class End(CancellationTokenSource source) : IDisposable
        {
            public void Dispose() => source.Cancel();
        }
    }

    private sealed class NoCamera : ICameraSource
    {
        public Task<CameraLens[]> FindAsync() => Task.FromResult<CameraLens[]>([]);
        public Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed) => throw new IOException("None");
    }

    private sealed class OneCamera : ICameraSource, ICamera
    {
        private Action<MediaFrame> _received = _ => { };
        public int Pictures;
        public volatile bool IsOn;
        public Task<CameraLens[]> FindAsync() => Task.FromResult<CameraLens[]>([new("a", "Camera", "front", 1, 1, false)]);

        public Task<ICamera> OpenAsync(CameraLens lens, StreamOptions wanted, Action<MediaFrame> received, Action<string> failed)
        {
            (_received, IsOn) = (received, true);
            new Thread(() => { while (IsOn) { _received(new MediaFrame(new byte[2000], Pictures++ * 33_000L, true)); Thread.Sleep(33); } }) { IsBackground = true }.Start();
            return Task.FromResult<ICamera>(this);
        }

        public StreamInfo Info => new("video/avc", 640, 480, 0, 0, 0);
        public CameraState Abilities => new([], "", 0, 0, 0, ["auto"], true, null, null, "");
        public void WantKeyFrame() { }
        public void SetRate(float share) { }
        public Task<CameraOptions> ApplyAsync(CameraOptions options) => Task.FromResult(options);
        public Task TakePhotoAsync(string file, CameraOptions options) => File.WriteAllTextAsync(file, "photo");
        public Task StartVideoAsync(string file, bool withSound) => Task.CompletedTask;
        public Task StopVideoAsync() => Task.CompletedTask;
        public ValueTask DisposeAsync()
        {
            IsOn = false;
            return ValueTask.CompletedTask;
        }
    }

    /// <summary>
    /// Two phones and a PC. Both phones show screen and camera here and send sound and microphone, both hear and see
    /// the PC, both send and get files, touch and messages, and one has a call. Then one thing after the other ends.
    /// </summary>
    [Fact]
    public void EverythingWorksAtTheSameTime()
    {
        string[] features = [.. DeviceHub.BasicFeatures, "screen", "camera", "camera_control", "microphone", "system_audio", "speaker", "input", "live_touch", "touchpad", "calls", .. SoundFormat.Features];
        var pc = Open("Desk", DeviceKind.Pc, FreePort(), features);
        var phones = new[] { "One", "Two" }.Select(name => Open(name, DeviceKind.Phone, FreePort(), features)).ToArray();
        foreach (var phone in phones)
        {
            var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
            WaitUntil(() => pairing.IsCompleted, "pairing");
        }
        Device Desk(DeviceHub phone) => phone.Devices.First(d => d.Name == "Desk");
        Device On(int i) => pc.Devices.First(d => d.Name == (i == 0 ? "One" : "Two"));
        WaitUntil(() => pc.Devices.Count == 2 && pc.Devices.All(d => d.IsConnected && d.Features.Contains("camera")) && phones.All(p => p.Devices.Any(d => d is { Name: "Desk", IsConnected: true })), "connected");
        var (tone, camera) = (new Tone(), new OneCamera());
        var live = new LiveShare(pc, tone, camera);
        foreach (var device in pc.Devices) pc.SetAllowed(device, DevicePermission.Camera, true);

        // Counts what arrives, for each stream on its own.
        var seen = new System.Collections.Concurrent.ConcurrentDictionary<(string From, string To, StreamKind Kind), int>();
        void Listen(DeviceHub hub, string name) => hub.StreamStarted += (device, _, kind, id) =>
        {
            if (hub.TakeStream(id) is not { } stream) return;
            var key = (device.Name, name, kind);
            new Thread(() => { while (stream.Next() is not null) seen.AddOrUpdate(key, 1, (_, n) => n + 1); stream.Dispose(); }) { IsBackground = true }.Start();
        };
        Listen(pc, "Desk");
        Listen(phones[0], "One");
        Listen(phones[1], "Two");

        StreamKind[] kinds = [StreamKind.Screen, StreamKind.Camera, StreamKind.SystemAudio, StreamKind.Microphone];
        var stops = new Dictionary<(int, StreamKind), CancellationTokenSource>();
        for (var i = 0; i < 2; i++)
        {
            var phone = phones[i];
            foreach (var kind in kinds)
            {
                var isVideo = kind is StreamKind.Screen or StreamKind.Camera;
                var opening = phone.OpenStreamAsync(Desk(phone), kind, isVideo ? new StreamInfo("video/avc", 720, 1280, 0, 0, 0) : new StreamInfo("audio/raw", 0, 0, 48000, 2, 0));
                WaitUntil(() => opening.IsCompleted, $"{kind} open");
                var (sender, stop) = (opening.Result, new CancellationTokenSource());
                stops[(i, kind)] = stop;
                new Thread(() =>
                {
                    for (var n = 0L; !stop.IsCancellationRequested; n++)
                    {
                        sender.Send(new MediaFrame(new byte[isVideo ? 20_000 : 1920], n * 10_000, true));
                        Thread.Sleep(isVideo ? 16 : 10);
                    }
                    sender.Stop();
                    sender.Dispose();
                }) { IsBackground = true }.Start();
            }
            phone.ControlStream(Desk(phone), StreamKind.Camera, new StreamAction.Request(new StreamOptions(["video/avc"], 0, 0, 0, null, 0)));
            live.Sound.Start(On(i), StreamKind.SystemAudio, null);
        }
        var file = Path.Combine(_root, "big.bin");
        File.WriteAllBytes(file, new byte[30_000_000]);
        var sending = phones.Select(p => p.Transfers.SendAsync(Desk(p), [file])).Append(pc.Transfers.SendAsync(On(0), [file])).ToArray();
        phones[1].Send(Desk(phones[1]), new FeatureMessage.Calls(new CallsInfo([new CallInfo("a", "5550100", "Anna", "ringing", 0, true, false, [])], true, [], true, "")));
        var pointer = new RemotePointer(pc, On(0));
        var touches = 0;
        phones[0].SetAllowed(Desk(phones[0]), DevicePermission.Control, true);
        phones[0].Pointed += _ => touches++;
        pointer.Down(0.5, 0.5);

        var all = Enumerable.Range(0, 2).SelectMany(i => kinds.Select(k => (i == 0 ? "One" : "Two", "Desk", k))
            .Concat([("Desk", i == 0 ? "One" : "Two", StreamKind.Camera), ("Desk", i == 0 ? "One" : "Two", StreamKind.SystemAudio)])).ToList();
        // What does not end must go on. Returns when each one had 15 new frames.
        void Go(string when)
        {
            var before = all.ToDictionary(k => k, k => seen.GetValueOrDefault(k));
            pointer.Move(Random.Shared.NextDouble(), Random.Shared.NextDouble());
            WaitUntil(() => all.All(k => seen.GetValueOrDefault(k) >= before[k] + 15), $"{when}: {string.Join(", ", all.Where(k => seen.GetValueOrDefault(k) < before[k] + 15))}");
        }
        WaitUntil(() => touches > 0, "first touch");
        Go("all at once");
        // A finger must not wait behind pictures and files.
        var slowest = TimeSpan.Zero;
        for (var i = 0; i < 10; i++)
        {
            var (count, start) = (touches, DateTime.UtcNow);
            pointer.Move(i / 10.0, 0.5);
            WaitUntil(() => touches > count, "touch");
            if (DateTime.UtcNow - start is var time && time > slowest) slowest = time;
            Pump(TimeSpan.FromMilliseconds(30));
        }
        Assert.InRange(slowest.TotalMilliseconds, 0, 400);
        WaitUntil(() => sending.All(s => s.IsCompleted) && pc.Transfers.Items.Count == 3 && pc.Transfers.Items.All(i => i.State == TransferState.Done), "files", 60);
        Assert.Single(On(1).Calls!.Calls);

        foreach (var (i, kind) in new[] { (0, StreamKind.Camera), (1, StreamKind.SystemAudio), (0, StreamKind.Screen), (1, StreamKind.Microphone) })
        {
            stops[(i, kind)].Cancel();
            all.Remove((i == 0 ? "One" : "Two", "Desk", kind));
            Go($"without {kind} of {i}");
        }
        // One phone closes the camera of the PC: the other one still sees it.
        phones[0].ControlStream(Desk(phones[0]), StreamKind.Camera, new StreamAction.Stop(""));
        all.Remove(("Desk", "One", StreamKind.Camera));
        WaitUntil(() => live.Camera.Viewers.Count == 1, "one viewer");
        Go("without the camera for one");
        live.Sound.Stop(On(1), StreamKind.SystemAudio);
        all.Remove(("Desk", "Two", StreamKind.SystemAudio));
        Go("without the sound for two");
        Assert.True(camera.IsOn);
        foreach (var stop in stops.Values) stop.Cancel();
        live.StopAll();
        WaitUntil(() => !camera.IsOn && tone.Recording == 0, "everything off");
    }

    [Fact]
    public void NothingBreaksWhenEverythingDoes()
    {
        string[] features = [.. DeviceHub.BasicFeatures, "system_audio", "speaker", "input", "live_touch", "touchpad", "calls", .. SoundFormat.Features];
        var pc = Open("Desk", DeviceKind.Pc, FreePort(), features, TimeSpan.FromSeconds(4));
        var phones = Enumerable.Range(1, 4).Select(i => Open($"Phone {i}", DeviceKind.Phone, FreePort(), features, TimeSpan.FromSeconds(4))).ToList();
        foreach (var phone in phones)
        {
            var pairing = phone.PairAsync(pc.ShowCode(TimeSpan.FromMinutes(1)).Text);
            WaitUntil(() => pairing.IsCompleted, "pairing");
        }
        Device Desk(DeviceHub phone) => phone.Devices.First(d => d.Name == "Desk");
        WaitUntil(() => pc.Devices.Count == 4 && pc.Devices.All(d => d.IsConnected && d.Features.Contains("opus")) && phones.All(p => p.Devices.Any(d => d is { Name: "Desk", IsConnected: true })), "connected");

        var tone = new Tone();
        var live = new LiveShare(pc, tone, new NoCamera());
        foreach (var phone in phones)
        {
            phone.StreamStarted += (_, _, _, id) =>
            {
                if (phone.TakeStream(id) is not { } stream) return;
                new Thread(() => { while (stream.Next() is not null) { } stream.Dispose(); }) { IsBackground = true }.Start();
            };
        }
        var files = Enumerable.Range(0, 20).Select(i => Path.Combine(_root, $"stress {i}.bin")).ToArray();
        var random = new Random(7);
        foreach (var file in files)
        {
            var data = new byte[random.Next(1, 3_000_000)];
            random.NextBytes(data);
            File.WriteAllBytes(file, data);
        }
        foreach (var phone in phones) _ = phone.Transfers.SendAsync(Desk(phone), files);

        var pointers = pc.Devices.Select(d => new RemotePointer(pc, d)).ToList();
        var end = DateTime.UtcNow + Length;
        var step = 0;
        while (DateTime.UtcNow < end)
        {
            var device = pc.Devices[random.Next(4)];
            var phone = phones[random.Next(4)];
            switch (random.Next(9))
            {
                case 0 when step % 4 == 0: phone.Restart(); break;
                case 1: live.Sound.Start(device, StreamKind.SystemAudio, null); break;
                case 2: live.Sound.Stop(device, StreamKind.SystemAudio); break;
                case 3: phone.ControlStream(Desk(phone), StreamKind.SystemAudio, new StreamAction.Request(SoundFormat.Wanted)); break;
                case 4: phone.Send(Desk(phone), new FeatureMessage.Calls(new CallsInfo(random.Next(2) == 0 ? [] : [new CallInfo("a", "5550100", "", "active", 0, false, false, [])], false, [], true, ""))); break;
                case 5: pc.Transfers.PauseAll(); phone.Transfers.PauseAll(); break;
                case 6: pc.Transfers.ResumeAll(); phone.Transfers.ResumeAll(); break;
                case 7: phone.Send(Desk(phone), new FeatureMessage.Clipboard(new ClipboardItem($"Text {step}", "", [], false))); break;
                default:
                    var pointer = pointers[random.Next(4)];
                    pointer.Down(random.NextDouble(), random.NextDouble());
                    for (var i = 0; i < 20; i++) pointer.Move(random.NextDouble(), random.NextDouble());
                    pointer.Up();
                    break;
            }
            step++;
            Pump(TimeSpan.FromMilliseconds(random.Next(5, 60)));
        }

        foreach (var phone in phones)
        {
            phone.Send(Desk(phone), new FeatureMessage.Calls(new CallsInfo([], false, [], true, "")));
            phone.Transfers.ResumeAll();
        }
        WaitUntil(() => pc.Devices.All(d => d.IsConnected && !d.IsLost) && phones.All(p => Desk(p) is { IsConnected: true, IsLost: false }), "all are back", 40);
        foreach (var phone in phones) phone.Transfers.ResumeAll();
        WaitUntil(() => phones.All(p => p.Transfers.Items.Count == files.Length && p.Transfers.Items.All(i => i.State == TransferState.Done)), "all files arrived", 90);
        // Complete, and none twice under the same name.
        var arrived = Directory.GetFiles(pc.DownloadFolder, "stress*", SearchOption.AllDirectories).Select(f => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(File.ReadAllBytes(f)))).ToList();
        foreach (var file in files) Assert.Equal(4, arrived.Count(h => h == Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(File.ReadAllBytes(file)))));
        // The sound works again, and nothing records that nobody hears.
        foreach (var device in pc.Devices) live.Sound.Start(device, StreamKind.SystemAudio, null);
        WaitUntil(() => pc.Devices.All(d => live.Sound.FormatOf(d, StreamKind.SystemAudio) is not null) && tone.Recording == 4, "sound", 30);
        live.StopAll();
        WaitUntil(() => tone.Recording == 0, "silence");
    }
}
