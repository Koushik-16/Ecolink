using System.Runtime.InteropServices;
using Windows.Media.Control;

namespace EcoLink.App.Services;

/// <summary>Pauses music and videos on this PC during a phone call, and lets them go on afterwards.</summary>
internal static class MusicPause
{
    private const string Setting = "pause_during_calls";
    private static readonly SemaphoreSlim Gate = new(1);
    private static readonly List<GlobalSystemMediaTransportControlsSession> Paused = [];

    public static bool IsEnabled
    {
        get => App.Hub.GetSetting(Setting) != "off";
        set => App.Hub.SetSetting(Setting, value ? "on" : "off");
    }

    public static async void Update(bool hasCall)
    {
        var pause = hasCall && IsEnabled;
        await Gate.WaitAsync();
        try
        {
            if (pause && Paused.Count == 0)
            {
                var manager = await GlobalSystemMediaTransportControlsSessionManager.RequestAsync();
                foreach (var session in manager.GetSessions().Where(s => IsPlaying(s)))
                {
                    if (await session.TryPauseAsync()) Paused.Add(session);
                }
            }
            else if (!pause)
            {
                foreach (var session in Paused.Where(s => !IsPlaying(s))) await session.TryPlayAsync();
                Paused.Clear();
            }
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException)
        {
            // The player was closed.
            Paused.Clear();
        }
        finally
        {
            Gate.Release();
        }
    }

    private static bool IsPlaying(GlobalSystemMediaTransportControlsSession session) =>
        session.GetPlaybackInfo()?.PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing;
}
