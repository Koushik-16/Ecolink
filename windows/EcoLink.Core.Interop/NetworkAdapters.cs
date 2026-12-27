using System.Net.NetworkInformation;

namespace EcoLink.Core;

internal static class NetworkAdapters
{
    /// <summary>MAC addresses other devices can send Wake-on-LAN packets to, connected adapters first.</summary>
    public static byte[][] WakeAddresses() =>
    [
        .. NetworkInterface.GetAllNetworkInterfaces()
            .Where(a => a.NetworkInterfaceType is NetworkInterfaceType.Ethernet or NetworkInterfaceType.Wireless80211
                && !a.Description.Contains("Virtual", StringComparison.OrdinalIgnoreCase))
            .OrderByDescending(a => a.OperationalStatus == OperationalStatus.Up)
            .Select(a => a.GetPhysicalAddress())
            .Where(mac => mac.GetAddressBytes().Length == 6)
            .Distinct()
            .Select(mac => mac.GetAddressBytes()),
    ];
}
