using Avalonia.Threading;
using EcoLink.Core;
using SkiaSharp;
using Tmds.DBus;

namespace EcoLink.Linux.Services;

[DBusInterface("org.mpris.MediaPlayer2")]
public interface IPlayerProgram : IDBusObject
{
    Task<T> GetAsync<T>(string property);
}

[DBusInterface("org.mpris.MediaPlayer2.Player")]
public interface IPlayer : IDBusObject
{
    Task PlayAsync();
    Task PauseAsync();
    Task NextAsync();
    Task PreviousAsync();
    Task SetPositionAsync(ObjectPath track, long microseconds);
    Task<T> GetAsync<T>(string property);
    Task<IDictionary<string, object>> GetAllAsync();
    Task<IDisposable> WatchPropertiesAsync(Action<PropertyChanges> handler);
    Task<IDisposable> WatchSeekedAsync(Action<long> handler, Action<Exception>? onError = null);
}

/// <summary>
/// Shows the other devices what this PC plays, and lets them control it. Works with every player that follows MPRIS,
/// the standard of all Linux desktops, also with web pages in Firefox and Chromium.
/// </summary>
internal sealed class PcPlayer
{
    private const string Prefix = "org.mpris.MediaPlayer2.";
    private const int ArtworkSize = 320;
    /// <summary>Others count on by themselves until the position differs by more.</summary>
    private static readonly TimeSpan Drift = TimeSpan.FromSeconds(2);

    private readonly DeviceHub _hub;
    private readonly DispatcherTimer _soon = new() { Interval = TimeSpan.FromMilliseconds(250) };
    private readonly Dictionary<string, Found> _players = [];
    private string _chosen = "", _last = "";
    private NowPlayingInfo _sent = Nothing;
    private DateTime _sentAt;
    private (string Key, byte[] Jpeg) _artwork = ("", []);
    private bool _busy;

    private static NowPlayingInfo Nothing => new("", "", "", false, 0, 0, [], [], "");

    private sealed record Found(string Name, IPlayer Player, List<IDisposable> Watches);

    public PcPlayer(DeviceHub hub)
    {
        _hub = hub;
        _soon.Tick += async (_, _) =>
        {
            _soon.Stop();
            await UpdateAsync();
        };
        Start();
    }

    private async void Start()
    {
        try
        {
            await Connection.Session.ResolveServiceOwnerAsync(Prefix + ".*", e => Dispatcher.UIThread.Post(() => OnOwner(e)), _ => { });
            foreach (var service in (await Connection.Session.ListServicesAsync()).Where(s => s.StartsWith(Prefix))) await AddAsync(service);
        }
        catch (Exception e) when (IsBusError(e))
        {
            // Without it there is just no player.
        }
    }

    internal static bool IsBusError(Exception e) => e is DBusException or ConnectException or DisconnectedException or InvalidCastException;

    private async void OnOwner(ServiceOwnerChangedEventArgs e)
    {
        if (!e.ServiceName.StartsWith(Prefix)) return;
        if (e.OldOwner is not null && _players.Remove(e.ServiceName, out var gone)) gone.Watches.ForEach(w => w.Dispose());
        if (e.NewOwner is not null) await AddAsync(e.ServiceName);
        Soon();
    }

    private async Task AddAsync(string service)
    {
        // playerctld only repeats the others.
        if (_players.ContainsKey(service) || service == Prefix + "playerctld") return;
        var found = _players[service] = new Found(service, Connection.Session.CreateProxy<IPlayer>(service, "/org/mpris/MediaPlayer2"), []);
        try
        {
            var name = await Connection.Session.CreateProxy<IPlayerProgram>(service, "/org/mpris/MediaPlayer2").GetAsync<string>("Identity");
            found.Watches.Add(await found.Player.WatchPropertiesAsync(_ => Dispatcher.UIThread.Post(Soon)));
            found.Watches.Add(await found.Player.WatchSeekedAsync(_ => Dispatcher.UIThread.Post(Soon)));
            if (name.Length > 0 && _players.ContainsKey(service)) _players[service] = found with { Name = name };
        }
        catch (Exception e) when (IsBusError(e))
        {
            // It ended just now, or it has no name.
        }
        Soon();
    }

    private void Soon() => _soon.Start();

    private async Task UpdateAsync()
    {
        if (_busy)
        {
            Soon();
            return;
        }
        _busy = true;
        try
        {
            var now = await ReadAsync();
            if (!IsNews(now)) return;
            (_sent, _sentAt) = (now, DateTime.UtcNow);
            _hub.SetPlaying(now);
        }
        catch (Exception e) when (IsBusError(e))
        {
            // The player was closed just now, which is reported too.
        }
        finally
        {
            _busy = false;
        }
    }

    private async Task<NowPlayingInfo> ReadAsync()
    {
        var states = new Dictionary<string, IDictionary<string, object>>();
        foreach (var (id, found) in _players.ToList())
        {
            try
            {
                states[id] = await found.Player.GetAllAsync();
            }
            catch (Exception e) when (IsBusError(e))
            {
                // One that does not answer must not hide the others.
            }
        }
        if (Current(states) is not { } current) return Nothing;
        var state = states[current];
        var media = Value<IDictionary<string, object>>(state, "Metadata") ?? new Dictionary<string, object>();
        var title = Value<string>(media, "xesam:title") ?? "";
        var artist = string.Join(", ", Value<string[]>(media, "xesam:artist") ?? []);
        var length = Number(media, "mpris:length") / 1000;
        var position = Math.Max(0, Number(state, "Position") / 1000);
        if (length > 0) position = Math.Min(position, length);
        var isPlaying = Value<string>(state, "PlaybackStatus") == "Playing";
        // A player that is open, but plays nothing.
        if (title.Length == 0 && !isPlaying) return Nothing;
        var players = states.Count > 1 ? states.Keys.Select(k => new PlayerInfo(k, _players.GetValueOrDefault(k)?.Name ?? k)).ToArray() : [];
        return new NowPlayingInfo(NameOf(current), title, artist, isPlaying, position, Math.Max(0, length),
            Artwork(Value<string>(media, "mpris:artUrl") ?? ""), players, current);
    }

    private string NameOf(string id)
    {
        var name = _players.GetValueOrDefault(id)?.Name ?? id;
        return name.StartsWith(Prefix) ? name[Prefix.Length..] : name;
    }

    private static T? Value<T>(IDictionary<string, object> values, string name) => values.TryGetValue(name, out var value) && value is T wanted ? wanted : default;

    /// <summary>Some players use another kind of number than the standard says.</summary>
    private static long Number(IDictionary<string, object> values, string name) => values.TryGetValue(name, out var value) ? value switch
    {
        long n => n,
        ulong n => (long)n,
        int n => n,
        uint n => n,
        double n => (long)n,
        _ => 0,
    } : 0;

    /// <summary>The one a device has chosen, or else the one that plays, or else the one that played last.</summary>
    private string? Current(Dictionary<string, IDictionary<string, object>> states)
    {
        if (states.ContainsKey(_chosen)) return _chosen;
        _chosen = "";
        if (states.Count == 0) return null;
        bool Plays(string id) => Value<string>(states[id], "PlaybackStatus") == "Playing";
        return _last = states.ContainsKey(_last) && Plays(_last) ? _last : states.Keys.FirstOrDefault(Plays) ?? (states.ContainsKey(_last) ? _last : states.Keys.First());
    }

    private bool IsNews(NowPlayingInfo now)
    {
        var expected = _sent.PositionMs + (_sent.Playing ? (DateTime.UtcNow - _sentAt).TotalMilliseconds : 0);
        return Math.Abs(now.PositionMs - expected) > Drift.TotalMilliseconds
            || (now.AppName, now.Title, now.Artist, now.Playing, now.DurationMs, now.PlayerId) != (_sent.AppName, _sent.Title, _sent.Artist, _sent.Playing, _sent.DurationMs, _sent.PlayerId)
            || !now.ArtworkJpeg.AsSpan().SequenceEqual(_sent.ArtworkJpeg)
            || !now.Players.SequenceEqual(_sent.Players);
    }

    /// <summary>Only pictures on this PC: EcoLink itself never loads anything from the internet.</summary>
    private byte[] Artwork(string address)
    {
        if (_artwork.Key == address) return _artwork.Jpeg;
        _artwork = (address, []);
        try
        {
            if (!Uri.TryCreate(address, UriKind.Absolute, out var uri) || !uri.IsFile) return [];
            using var picture = SKBitmap.Decode(uri.LocalPath);
            if (picture is null) return [];
            _artwork = (address, ToJpeg(picture, ArtworkSize));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // The player has removed it already.
        }
        return _artwork.Jpeg;
    }

    internal static byte[] ToJpeg(SKBitmap picture, int size)
    {
        var scale = Math.Min(1f, (float)size / Math.Max(picture.Width, picture.Height));
        using var small = picture.Resize(new SKSizeI(Math.Max(1, (int)(picture.Width * scale)), Math.Max(1, (int)(picture.Height * scale))), new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear));
        using var data = (small ?? picture).Encode(SKEncodedImageFormat.Jpeg, 85);
        return data.ToArray();
    }

    public async void Control(PlayerCommand command)
    {
        if (command.Action == "select") _chosen = command.PlayerId;
        try
        {
            if ((_players.GetValueOrDefault(command.PlayerId) ?? _players.GetValueOrDefault(_sent.PlayerId)) is not { Player: var player }) return;
            switch (command.Action)
            {
                case "play":
                    await player.PlayAsync();
                    break;
                case "pause":
                    await player.PauseAsync();
                    break;
                case "next":
                    await player.NextAsync();
                    break;
                case "previous":
                    await player.PreviousAsync();
                    break;
                case "seek":
                    var media = await player.GetAsync<IDictionary<string, object>>("Metadata");
                    if (media.TryGetValue("mpris:trackid", out var id)) await player.SetPositionAsync(id as ObjectPath? ?? new ObjectPath((string)id), Math.Max(0, command.PositionMs) * 1000);
                    break;
            }
        }
        catch (Exception e) when (IsBusError(e) || e is ArgumentException)
        {
            // The player was closed.
        }
        Soon();
    }
}
