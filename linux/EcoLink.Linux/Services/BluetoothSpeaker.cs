using EcoLink.Core;
using Tmds.DBus;

namespace EcoLink.Linux.Services;

[DBusInterface("org.freedesktop.DBus.ObjectManager")]
public interface IBluetoothObjects : IDBusObject
{
    Task<IDictionary<ObjectPath, IDictionary<string, IDictionary<string, object>>>> GetManagedObjectsAsync();
}

[DBusInterface("org.bluez.Device1")]
public interface IBluetoothDevice : IDBusObject
{
    Task ConnectProfileAsync(string id);
    Task DisconnectProfileAsync(string id);
}

/// <summary>
/// Makes this PC a Bluetooth speaker, or the headset for a call, of a phone that is paired with it in the Bluetooth
/// settings. BlueZ and the sound server do the work. It also works without any network.
/// </summary>
internal static class BluetoothSpeaker
{
    private const string Service = "org.bluez";
    /// <summary>What a phone offers, and what this PC needs for it.</summary>
    private const string PhoneMusic = "0000110a-0000-1000-8000-00805f9b34fb", PhoneCalls = "0000111f-0000-1000-8000-00805f9b34fb",
        PcSpeaker = "0000110b-0000-1000-8000-00805f9b34fb", PcHeadset = "0000111e-0000-1000-8000-00805f9b34fb";

    /// <param name="IsOn">Its music comes to this PC now.</param>
    public sealed record Source(ObjectPath Path, string Name, bool HasCalls, bool IsOn);

    /// <summary>The paired phones that can play here.</summary>
    public static IReadOnlyList<Source> Sources { get; private set; } = [];

    /// <summary>Whether this PC can be the headset of a paired phone.</summary>
    public static bool CanTakeCalls { get; private set; }

    /// <summary>Comes on the UI thread.</summary>
    public static event Action? Changed;

    /// <summary>Whether something is different from the last time.</summary>
    public static async Task<bool> RefreshAsync()
    {
        IDictionary<ObjectPath, IDictionary<string, IDictionary<string, object>>> objects;
        try
        {
            objects = await Connection.System.CreateProxy<IBluetoothObjects>(Service, "/").GetManagedObjectsAsync();
        }
        catch (Exception e) when (e is DBusException or ConnectException or DisconnectedException)
        {
            // A PC without Bluetooth.
            objects = new Dictionary<ObjectPath, IDictionary<string, IDictionary<string, object>>>();
        }
        var (sources, canTakeCalls) = Read(objects);
        if (sources.SequenceEqual(Sources) && canTakeCalls == CanTakeCalls) return false;
        (Sources, CanTakeCalls) = (sources, canTakeCalls);
        Changed?.Invoke();
        return true;
    }

    internal static (List<Source> Sources, bool CanTakeCalls) Read(IDictionary<ObjectPath, IDictionary<string, IDictionary<string, object>>> objects)
    {
        static bool Has(IDictionary<string, object> of, string id) => of.TryGetValue("UUIDs", out var ids) && ids is string[] all && all.Contains(id, StringComparer.OrdinalIgnoreCase);
        var adapters = objects.Values.Select(o => o.TryGetValue("org.bluez.Adapter1", out var adapter) ? adapter : null).OfType<IDictionary<string, object>>().ToList();
        if (!adapters.Any(a => Has(a, PcSpeaker))) return ([], false);
        var playing = objects.Values.Select(o => o.TryGetValue("org.bluez.MediaTransport1", out var way) && way.TryGetValue("Device", out var device) && device is ObjectPath path ? path : (ObjectPath?)null)
            .OfType<ObjectPath>().ToHashSet();
        List<Source> sources = [];
        foreach (var (path, parts) in objects)
        {
            if (!parts.TryGetValue("org.bluez.Device1", out var device) || !Has(device, PhoneMusic) || !(device.TryGetValue("Paired", out var paired) && paired is true)) continue;
            var name = device.TryGetValue("Alias", out var alias) && alias is string { Length: > 0 } text ? text : "Bluetooth device";
            sources.Add(new Source(path, name, Has(device, PhoneCalls), playing.Contains(path)));
        }
        return ([.. sources.OrderBy(s => s.Name)], adapters.Any(a => Has(a, PcHeadset)) && sources.Any(s => s.HasCalls));
    }

    /// <summary>The same device, as far as the names tell.</summary>
    public static Source? Of(Device device) =>
        Sources.FirstOrDefault(s => s.Name.Equals(device.Name, StringComparison.OrdinalIgnoreCase))
        ?? (Sources.Where(s => IsPart(s.Name, device.Name) || IsPart(s.Name, device.Model)).ToList() is [var only] ? only : null);

    private static bool IsPart(string one, string other) => one.Length > 2 && other.Length > 2
        && (one.Contains(other, StringComparison.OrdinalIgnoreCase) || other.Contains(one, StringComparison.OrdinalIgnoreCase));

    /// <summary>Returns what is wrong, or null.</summary>
    public static Task<string?> SetAsync(Source source, bool on) => ChangeAsync(source, PhoneMusic, on);

    /// <summary>This PC becomes the headset of the phone, which then sends the sound of the call.</summary>
    public static async Task<string?> TakeCallAsync(Device phone)
    {
        await RefreshAsync();
        return Of(phone) is { HasCalls: true } source ? await ChangeAsync(source, PhoneCalls, true)
            : $"Pair {phone.Name} with this PC in the Bluetooth settings first. Then its calls can be taken here.";
    }

    private static async Task<string?> ChangeAsync(Source source, string profile, bool on)
    {
        try
        {
            var device = Connection.System.CreateProxy<IBluetoothDevice>(Service, source.Path);
            await (on ? device.ConnectProfileAsync(profile) : device.DisconnectProfileAsync(profile));
            return null;
        }
        catch (DBusException e) when (e.ErrorName.EndsWith("AlreadyConnected") || (!on && e.ErrorName.EndsWith("NotConnected")))
        {
            return null;
        }
        catch (Exception e) when (e is DBusException or ConnectException or DisconnectedException)
        {
            return $"{source.Name} could not be connected. Turn on Bluetooth there, and bring it closer. {(e as DBusException)?.ErrorMessage}".TrimEnd();
        }
        finally
        {
            await RefreshAsync();
        }
    }
}
