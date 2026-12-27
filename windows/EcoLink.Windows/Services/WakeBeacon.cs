using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Radios;

namespace EcoLink.App.Services;

/// <summary>Calls a sleeping phone over Bluetooth LE until it is disposed.</summary>
public sealed partial class WakeBeacon : IDisposable
{
    /// <summary>The id for products without an assigned one. Part of the protocol.</summary>
    private const ushort CompanyId = 0xFFFF;

    private readonly BluetoothLEAdvertisementPublisher _publisher = new();

    private WakeBeacon(byte[] data) =>
        _publisher.Advertisement.ManufacturerData.Add(new BluetoothLEManufacturerData(CompanyId, data.AsBuffer()));

    /// <summary>Returns null if this PC cannot use Bluetooth; connected devices are still called.</summary>
    public static IDisposable? Start(byte[] data)
    {
        var beacon = new WakeBeacon(data);
        try
        {
            beacon._publisher.Start();
            return beacon;
        }
        catch (COMException)
        {
            return null;
        }
    }

    public static async Task<bool> IsBluetoothOnAsync()
    {
        try
        {
            return await BluetoothAdapter.GetDefaultAsync() is { IsPeripheralRoleSupported: true } adapter
                && await adapter.GetRadioAsync() is { State: RadioState.On };
        }
        catch (COMException)
        {
            return false;
        }
    }

    public void Dispose() => _publisher.Stop();
}
