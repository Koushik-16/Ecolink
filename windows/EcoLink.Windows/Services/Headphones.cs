using System.Runtime.InteropServices;
using EcoLink.Core;
using NAudio.CoreAudioApi;
using NAudio.CoreAudioApi.Interfaces;

namespace EcoLink.App.Services;

/// <summary>
/// The Bluetooth headphones and speakers that are paired with this PC. Windows can connect them and let go of them,
/// so that another device can use them. Android does not let apps do that.
/// </summary>
internal sealed partial class Headphones : IMMNotificationClient, IDisposable
{
    private const string LastSetting = "last_headphones";
    private const int ActiveState = 1;

    /// <param name="Controls">Ids of its drivers: stereo sound, and calls.</param>
    public sealed record Item(string Name, bool IsConnected, IReadOnlyList<string> Controls);

    /// <summary>As they were found last. For the UI thread.</summary>
    public static IReadOnlyList<Item> Known { get; private set; } = [];

    /// <summary>Whether this PC has a speaker or headphones, as it was found last.</summary>
    public static bool HasOutput { get; private set; }

    /// <summary>They were connected, removed or paired.</summary>
    public static event Action? Changed;

    public static async Task RefreshAsync()
    {
        Known = await Task.Run(Find);
        if (App.Hub is null) return;
        Remember(Known);
        App.Hub.SetHeadphones(Known.FirstOrDefault(i => i.IsConnected)?.Name ?? "");
        Changed?.Invoke();
    }

    /// <summary>Takes the headphones to this PC, or lets go of them. Returns what the user can do if it did not work.</summary>
    public static async Task<string?> SwitchAsync(Item item, bool connect)
    {
        // Most headphones play for one device only, so the other one has to let go first.
        var owner = connect ? App.Hub.Devices.FirstOrDefault(d => d.IsConnected && d.Status?.Headphones == item.Name) : null;
        if (owner is not null) App.Hub.Change(owner, "headphones", "release");
        await Task.Run(() => Switch(item, connect));
        for (var waited = 0; waited < 10; waited++)
        {
            await Task.Delay(1000);
            await RefreshAsync();
            if (Known.FirstOrDefault(i => i.Name == item.Name)?.IsConnected == connect) return null;
        }
        return !connect ? $"{item.Name} did not disconnect."
            : owner is not null ? $"{item.Name} are still used by {owner.Name}. Disconnect them there; Android does not let EcoLink do it."
            : $"{item.Name} did not connect. Switch them on and bring them near this PC.";
    }

    private readonly MMDeviceEnumerator _devices = new();
    private readonly Action _changed;

    /// <param name="changed">Sound outputs were connected, removed or chosen. Comes on any thread.</param>
    public Headphones(Action changed)
    {
        _changed = changed;
        _devices.RegisterEndpointNotificationCallback(this);
    }

    public void Dispose()
    {
        _devices.UnregisterEndpointNotificationCallback(this);
        _devices.Dispose();
    }

    public void OnDeviceStateChanged(string deviceId, DeviceState newState) => _changed();
    public void OnDeviceAdded(string deviceId) => _changed();
    public void OnDeviceRemoved(string deviceId) => _changed();
    public void OnDefaultDeviceChanged(DataFlow flow, Role role, string defaultDeviceId) => _changed();
    public void OnPropertyValueChanged(string deviceId, PropertyKey key) { }

    /// <summary>Can take a moment, so not for the UI thread.</summary>
    private static IReadOnlyList<Item> Find()
    {
        var found = new Dictionary<string, (bool Connected, HashSet<string> Controls)>();
        try
        {
            var devices = CreateEnumerator();
            using var list = new MMDeviceEnumerator();
            HasOutput = list.HasDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
            foreach (var endpoint in list.EnumerateAudioEndPoints(DataFlow.All, DeviceState.Active | DeviceState.Unplugged))
            {
                using (endpoint)
                {
                    if (ControlOf(devices, endpoint.ID) is not { } control) continue;
                    var name = NameOf(endpoint);
                    var known = found.GetValueOrDefault(name, (false, []));
                    known.Item2.Add(control);
                    found[name] = (known.Item1 || (int)endpoint.State == ActiveState, known.Item2);
                }
            }
        }
        catch (Exception e) when (e is COMException or InvalidCastException)
        {
            // The sound service of Windows is being restarted.
        }
        return [.. found.Select(f => new Item(f.Key, f.Value.Connected, [.. f.Value.Controls])).OrderByDescending(i => i.IsConnected).ThenBy(i => i.Name)];
    }

    /// <summary>Connects headphones to this PC, or lets go of them. The result shows a few seconds later in <see cref="Find"/>.</summary>
    private static void Switch(Item item, bool connect)
    {
        try
        {
            var devices = CreateEnumerator();
            foreach (var id in item.Controls)
            {
                if (Activate<IKsControl>(devices, id) is not { } control) continue;
                var property = new KsProperty { Set = BluetoothAudio, Id = connect ? Reconnect : Disconnect, Flags = Get };
                control.Property(ref property, Marshal.SizeOf<KsProperty>(), IntPtr.Zero, 0, out _);
            }
        }
        catch (COMException)
        {
            // They were just unpaired.
        }
    }

    private static void Remember(IReadOnlyList<Item> items)
    {
        if (items.FirstOrDefault(i => i.IsConnected) is { } current && App.Hub.GetSetting(LastSetting) != current.Name) App.Hub.SetSetting(LastSetting, current.Name);
    }

    /// <summary>The ones used last, for a device that wants this PC to take them.</summary>
    public static Item? Last => Known.FirstOrDefault(i => i.Name == App.Hub.GetSetting(LastSetting)) ?? (Known.Count == 1 ? Known[0] : null);

    /// <summary>"Headset (Boult Audio Q Hands-Free)" and "Headphones (Boult Audio Q)" are the same.</summary>
    private static string NameOf(MMDevice endpoint)
    {
        var name = endpoint.DeviceFriendlyName;
        foreach (var end in new[] { " Hands-Free AG Audio", " Hands-Free", " Stereo" })
        {
            if (name.EndsWith(end, StringComparison.OrdinalIgnoreCase)) name = name[..^end.Length];
        }
        return name.Trim();
    }

    /// <summary>The Bluetooth driver behind a sound output or microphone. Null if it is something else.</summary>
    private static string? ControlOf(IDeviceEnumerator devices, string endpoint)
    {
        if (Activate<IDeviceTopology>(devices, endpoint) is not { } topology) return null;
        if (topology.GetConnector(0, out var connector) != 0) return null;
        if (connector.GetDeviceIdConnectedTo(out var id) != 0 || id is null) return null;
        return id.Contains(@"\\?\bth", StringComparison.OrdinalIgnoreCase) ? id : null;
    }

    private static T? Activate<T>(IDeviceEnumerator devices, string id) where T : class
    {
        const int inEveryContext = 23;
        if (devices.GetDevice(id, out var device) != 0) return null;
        var type = typeof(T).GUID;
        return device.Activate(ref type, inEveryContext, IntPtr.Zero, out var result) == 0 ? (T)result : null;
    }

    // ---- KSPROPSETID_BtAudio of ksmedia.h, and the interfaces to reach it ----

    private static readonly Guid BluetoothAudio = new("7FA06C40-B8F6-4C7E-8556-E8C33A12E54D");
    private const uint Reconnect = 0;
    private const uint Disconnect = 1;
    private const uint Get = 1;

    [StructLayout(LayoutKind.Sequential)]
    private struct KsProperty
    {
        public Guid Set;
        public uint Id;
        public uint Flags;
    }

    /// <summary>
    /// NAudio has its own type for this object. .NET keeps one wrapper for each COM object, so without a separate one,
    /// whichever comes second could not use it.
    /// </summary>
    private static IDeviceEnumerator CreateEnumerator()
    {
        const int inEveryContext = 23;
        var type = new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E");
        var wanted = typeof(IDeviceEnumerator).GUID;
        Marshal.ThrowExceptionForHR(CoCreateInstance(ref type, IntPtr.Zero, inEveryContext, ref wanted, out var pointer));
        try
        {
            return (IDeviceEnumerator)Marshal.GetUniqueObjectForIUnknown(pointer);
        }
        finally
        {
            Marshal.Release(pointer);
        }
    }

    [DllImport("ole32.dll")]
    private static extern int CoCreateInstance(ref Guid type, IntPtr outer, int context, ref Guid wanted, out IntPtr result);

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDeviceEnumerator
    {
        void EnumAudioEndpoints();
        void GetDefaultAudioEndpoint();
        [PreserveSig] int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string id, out IDevice device);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDevice
    {
        [PreserveSig] int Activate(ref Guid type, int context, IntPtr parameters, [MarshalAs(UnmanagedType.IUnknown)] out object result);
    }

    [ComImport, Guid("2A07407E-6497-4A18-9787-32F79BD0D98F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDeviceTopology
    {
        void GetConnectorCount();
        [PreserveSig] int GetConnector(int index, out IConnector connector);
    }

    [ComImport, Guid("9C2C4058-23F5-41DE-877A-DF3AF236A09E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IConnector
    {
        void GetConnectorType();
        void GetDataFlow();
        void ConnectTo();
        void Disconnect();
        void IsConnected();
        void GetConnectedTo();
        void GetConnectorIdConnectedTo();
        [PreserveSig] int GetDeviceIdConnectedTo([MarshalAs(UnmanagedType.LPWStr)] out string? id);
    }

    [ComImport, Guid("28F54685-06FD-11D2-B27A-00A0C9223196"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IKsControl
    {
        [PreserveSig] int Property(ref KsProperty property, int length, IntPtr data, int dataLength, out int returned);
    }
}
