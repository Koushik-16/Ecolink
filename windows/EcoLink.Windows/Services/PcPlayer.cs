using System.Runtime.InteropServices;
using EcoLink.Core;
using Microsoft.UI.Dispatching;
using Windows.Graphics.Imaging;
using Windows.Media.Control;
using Windows.Storage.Streams;

namespace EcoLink.App.Services;

/// <summary>
/// Shows the other devices what this PC plays, and lets them control it. Works with every player that has buttons
/// in the volume flyout of Windows, also with web pages.
/// </summary>
internal sealed class PcPlayer
{
    private const uint ArtworkSize = 320;
    /// <summary>Players report their position all the time; others count on by themselves until it differs by more.</summary>
    private static readonly TimeSpan Drift = TimeSpan.FromSeconds(2);

    private readonly DispatcherQueue _dispatcher;
    private readonly DispatcherQueueTimer _soon;
    private readonly HashSet<GlobalSystemMediaTransportControlsSession> _followed = [];
    private GlobalSystemMediaTransportControlsSessionManager? _manager;
    private string _chosen = "";
    private NowPlayingInfo _sent = Nothing;
    private DateTime _sentAt;
    private (string Key, byte[] Jpeg) _artwork = ("", []);
    private bool _busy;

    private static NowPlayingInfo Nothing => new("", "", "", false, 0, 0, [], [], "");

    public PcPlayer(DispatcherQueue dispatcher)
    {
        _dispatcher = dispatcher;
        _soon = dispatcher.CreateTimer();
        _soon.Interval = TimeSpan.FromMilliseconds(250);
        _soon.IsRepeating = false;
        _soon.Tick += (_, _) => Update();
        Start();
    }

    private async void Start()
    {
        try
        {
            _manager = await GlobalSystemMediaTransportControlsSessionManager.RequestAsync();
            _manager.SessionsChanged += (_, _) => Soon();
            _manager.CurrentSessionChanged += (_, _) => Soon();
            Soon();
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException)
        {
            // Without it there is just no player.
        }
    }

    private void Soon() => _dispatcher.TryEnqueue(() =>
    {
        if (!_soon.IsRunning) _soon.Start();
    });

    /// <summary>One program can have several players, for example two windows of a browser.</summary>
    private Dictionary<string, GlobalSystemMediaTransportControlsSession> Sessions()
    {
        var found = new Dictionary<string, GlobalSystemMediaTransportControlsSession>();
        foreach (var session in _manager?.GetSessions() ?? [])
        {
            var id = session.SourceAppUserModelId;
            for (var i = 2; !found.TryAdd(id, session); i++) id = $"{session.SourceAppUserModelId}#{i}";
        }
        return found;
    }

    private async void Update()
    {
        if (_busy)
        {
            _soon.Start();
            return;
        }
        _busy = true;
        try
        {
            var sessions = Sessions();
            Follow(sessions.Values);
            var playing = await ReadAsync(sessions);
            if (IsNews(playing))
            {
                (_sent, _sentAt) = (playing, DateTime.UtcNow);
                App.Hub.SetPlaying(playing);
            }
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException or InvalidOperationException)
        {
            // The player was closed just now; Windows reports that too.
        }
        finally
        {
            _busy = false;
        }
    }

    private void Follow(IEnumerable<GlobalSystemMediaTransportControlsSession> sessions)
    {
        var now = sessions.ToHashSet();
        _followed.RemoveWhere(s => !now.Contains(s));
        foreach (var session in now.Where(_followed.Add))
        {
            session.MediaPropertiesChanged += (_, _) => Soon();
            session.PlaybackInfoChanged += (_, _) => Soon();
            session.TimelinePropertiesChanged += (_, _) => Soon();
        }
    }

    private async Task<NowPlayingInfo> ReadAsync(Dictionary<string, GlobalSystemMediaTransportControlsSession> sessions)
    {
        if (Current(sessions) is not var (id, session)) return Nothing;
        var media = await session.TryGetMediaPropertiesAsync();
        var timeline = session.GetTimelineProperties();
        var isPlaying = session.GetPlaybackInfo()?.PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing;
        var position = timeline.Position - timeline.StartTime;
        // The position was right at that time.
        if (isPlaying && timeline.LastUpdatedTime.Year > 2000) position += DateTimeOffset.Now - timeline.LastUpdatedTime;
        var length = timeline.EndTime - timeline.StartTime;
        if (length > TimeSpan.Zero && position > length) position = length;
        var players = sessions.Count > 1 ? sessions.Keys.Select(k => new PlayerInfo(k, NameOf(k))).ToArray() : [];
        return new NowPlayingInfo(NameOf(id), media?.Title ?? "", media?.Artist ?? "", isPlaying,
            Math.Max(0, (long)position.TotalMilliseconds), Math.Max(0, (long)length.TotalMilliseconds),
            await ArtworkAsync($"{id}|{media?.Title}|{media?.Artist}", media?.Thumbnail), players, id);
    }

    /// <summary>The one a device has chosen, or else the one Windows shows.</summary>
    private (string, GlobalSystemMediaTransportControlsSession)? Current(Dictionary<string, GlobalSystemMediaTransportControlsSession> sessions)
    {
        if (sessions.TryGetValue(_chosen, out var chosen)) return (_chosen, chosen);
        _chosen = "";
        if (sessions.Count == 0) return null;
        var usual = _manager!.GetCurrentSession()?.SourceAppUserModelId;
        var id = usual is not null && sessions.ContainsKey(usual) ? usual : sessions.Keys.First();
        return (id, sessions[id]);
    }

    private bool IsNews(NowPlayingInfo now)
    {
        var expected = _sent.PositionMs + (_sent.Playing ? (DateTime.UtcNow - _sentAt).TotalMilliseconds : 0);
        return Math.Abs(now.PositionMs - expected) > Drift.TotalMilliseconds
            || !Same(now, _sent)
            || !now.ArtworkJpeg.AsSpan().SequenceEqual(_sent.ArtworkJpeg)
            || !now.Players.SequenceEqual(_sent.Players);
    }

    private static bool Same(NowPlayingInfo a, NowPlayingInfo b) =>
        (a.AppName, a.Title, a.Artist, a.Playing, a.DurationMs, a.PlayerId) == (b.AppName, b.Title, b.Artist, b.Playing, b.DurationMs, b.PlayerId);

    private async Task<byte[]> ArtworkAsync(string key, IRandomAccessStreamReference? picture)
    {
        if (picture is null) return [];
        // The picture often comes a moment after the title, so an empty one is asked for again.
        if (_artwork.Key == key && _artwork.Jpeg.Length > 0) return _artwork.Jpeg;
        try
        {
            using var source = await picture.OpenReadAsync();
            var decoder = await BitmapDecoder.CreateAsync(source);
            var scale = Math.Min(1.0, (double)ArtworkSize / Math.Max(decoder.PixelWidth, decoder.PixelHeight));
            var size = new BitmapTransform
            {
                ScaledWidth = Math.Max(1, (uint)(decoder.PixelWidth * scale)),
                ScaledHeight = Math.Max(1, (uint)(decoder.PixelHeight * scale)),
                InterpolationMode = BitmapInterpolationMode.Fant,
            };
            var pixels = await decoder.GetPixelDataAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, size,
                ExifOrientationMode.IgnoreExifOrientation, ColorManagementMode.DoNotColorManage);
            using var target = new InMemoryRandomAccessStream();
            var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId, target);
            encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, size.ScaledWidth, size.ScaledHeight, 96, 96, pixels.DetachPixelData());
            await encoder.FlushAsync();
            var jpeg = new byte[target.Size];
            target.Seek(0);
            await target.AsStreamForRead().ReadExactlyAsync(jpeg);
            _artwork = (key, jpeg);
            return jpeg;
        }
        catch (Exception e) when (e is COMException or IOException or ArgumentException or InvalidOperationException)
        {
            return [];
        }
    }

    private readonly Dictionary<string, string> _names = [];

    private string NameOf(string id)
    {
        id = id.Split('#')[0];
        if (_names.TryGetValue(id, out var known)) return known;
        string name;
        try
        {
            name = Windows.ApplicationModel.AppInfo.GetFromAppUserModelId(id).DisplayInfo.DisplayName;
        }
        catch (Exception e) when (e is COMException or ArgumentException or FileNotFoundException)
        {
            // A program without a package, such as "Spotify.exe" or "Company.Player".
            name = Path.GetFileNameWithoutExtension(id);
            name = name.Length == 0 ? id : char.ToUpperInvariant(name[0]) + name[1..];
        }
        return _names[id] = name;
    }

    public async void Control(PlayerCommand command)
    {
        try
        {
            var sessions = Sessions();
            if (command.Action == "select") _chosen = command.PlayerId;
            var session = sessions.GetValueOrDefault(command.PlayerId) ?? Current(sessions)?.Item2;
            if (session is null) return;
            _ = command.Action switch
            {
                "play" => await session.TryPlayAsync(),
                "pause" => await session.TryPauseAsync(),
                "next" => await session.TrySkipNextAsync(),
                "previous" => await session.TrySkipPreviousAsync(),
                "seek" => await session.TryChangePlaybackPositionAsync(
                    session.GetTimelineProperties().StartTime.Ticks + TimeSpan.FromMilliseconds(Math.Max(0, command.PositionMs)).Ticks),
                _ => false,
            };
            Soon();
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException or OverflowException)
        {
            // The player was closed.
        }
    }
}
