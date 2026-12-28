using EcoLink.Core;
using Windows.Devices.Enumeration;
using Windows.Media.Audio;

namespace EcoLink.App.Services;

/// <summary>
/// Makes this PC a Bluetooth speaker for a phone that is paired with it in Windows. Everything the phone plays is heard
/// here, also videos in step with their picture, and without any network. It is a part of Windows, so it does not
/// even need EcoLink on the phone.
/// </summary>
internal static class BluetoothSpeaker
{
    public sealed record Source(string Id, string Name);

    private static readonly Dictionary<string, AudioPlaybackConnection> Open = [];

    /// <summary>The paired devices that can play here.</summary>
    public static IReadOnlyList<Source> Sources { get; private set; } = [];

    /// <summary>Comes on any thread.</summary>
    public static event Action? Changed;

    public static async Task RefreshAsync()
    {
        try
        {
            var found = await DeviceInformation.FindAllAsync(AudioPlaybackConnection.GetDeviceSelector());
            Sources = [.. found.Select(d => new Source(d.Id, d.Name))];
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // A PC without Bluetooth.
            Sources = [];
        }
        Changed?.Invoke();
    }

    /// <summary>The same device, as far as the names tell. Windows only knows the Bluetooth name.</summary>
    public static Source? Of(Device device) =>
        Sources.FirstOrDefault(s => s.Name.Equals(device.Name, StringComparison.OrdinalIgnoreCase))
        ?? (Sources.Where(s => IsPart(s.Name, device.Name) || IsPart(s.Name, device.Model)).ToList() is [var only] ? only : null);

    private static bool IsPart(string one, string other) => one.Length > 2 && other.Length > 2
        && (one.Contains(other, StringComparison.OrdinalIgnoreCase) || other.Contains(one, StringComparison.OrdinalIgnoreCase));

    public static bool IsOn(Source source)
    {
        lock (Open) return Open.ContainsKey(source.Id);
    }

    /// <summary>Returns what is wrong, or null.</summary>
    public static async Task<string?> SetAsync(Source source, bool on)
    {
        if (!on)
        {
            Close(source.Id);
            return null;
        }
        if (IsOn(source)) return null;
        try
        {
            if (AudioPlaybackConnection.TryCreateFromId(source.Id) is not { } connection) return "This PC cannot be a Bluetooth speaker.";
            // It must stay alive, otherwise Windows ends the sound after some seconds.
            lock (Open) Open[source.Id] = connection;
            connection.StateChanged += (_, _) =>
            {
                if (connection.State == AudioPlaybackConnectionState.Closed) Close(source.Id, connection);
            };
            await connection.StartAsync();
            var result = await connection.OpenAsync();
            if (result.Status == AudioPlaybackConnectionOpenResultStatus.Success)
            {
                Changed?.Invoke();
                return null;
            }
            Close(source.Id, connection);
            return result.Status switch
            {
                AudioPlaybackConnectionOpenResultStatus.RequestTimedOut => $"{source.Name} did not answer. Turn on Bluetooth there, and bring it closer.",
                AudioPlaybackConnectionOpenResultStatus.DeniedBySystem => "Windows does not allow it now.",
                _ => $"{source.Name} could not be connected. In its Bluetooth settings, turn on sound for this PC.",
            };
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or ObjectDisposedException or InvalidOperationException)
        {
            Close(source.Id);
            return $"Bluetooth did not work. {e.Message}";
        }
    }

    private static void Close(string id, AudioPlaybackConnection? only = null)
    {
        AudioPlaybackConnection? connection;
        lock (Open)
        {
            if (!Open.TryGetValue(id, out connection) || (only is not null && only != connection)) return;
            Open.Remove(id);
        }
        connection.Dispose();
        Changed?.Invoke();
    }

    public static void CloseAll()
    {
        lock (Open)
        {
            foreach (var connection in Open.Values) connection.Dispose();
            Open.Clear();
        }
    }
}
