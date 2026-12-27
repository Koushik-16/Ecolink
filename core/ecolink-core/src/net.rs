use std::net::{IpAddr, Ipv4Addr, UdpSocket};

const MAX_ADDRESSES: usize = 4;
/// Mobile-data and VPN interfaces: other devices cannot reach us through them.
const SKIPPED_INTERFACES: [&str; 6] = ["rmnet", "ccmni", "v4-", "tun", "ppp", "dummy"];

/// Adapters of virtual machines. They come last, so that they never push the address
/// of a PC's hotspot out of the list.
const VIRTUAL_INTERFACES: [&str; 6] = ["vethernet", "wsl", "vmware", "virtualbox", "docker", "virbr"];

fn is_virtual(name: &str) -> bool {
    let name = name.to_lowercase();
    VIRTUAL_INTERFACES.iter().any(|v| name.contains(v))
}

/// All own addresses, sorted. `None` if the system does not tell.
pub(crate) fn own_addresses() -> Option<Vec<IpAddr>> {
    let mut all: Vec<IpAddr> = if_addrs::get_if_addrs().ok()?.into_iter().map(|i| i.addr.ip()).collect();
    all.sort_unstable();
    all.dedup();
    Some(all)
}

/// Addresses other devices on the same network can use, best one first. That includes
/// the hotspot of this device.
pub(crate) fn local_addresses() -> Vec<Ipv4Addr> {
    let default_route = default_route_address();
    let mut found: Vec<(bool, Ipv4Addr)> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !SKIPPED_INTERFACES.iter().any(|skip| i.name.starts_with(skip)))
        .filter_map(|i| match i.addr.ip() {
            IpAddr::V4(ip) if ip.is_private() => Some((is_virtual(&i.name), ip)),
            _ => None,
        })
        .collect();
    best_first(&mut found, default_route);
    found.into_iter().map(|(_, ip)| ip).collect()
}

fn best_first(found: &mut Vec<(bool, Ipv4Addr)>, default_route: Option<Ipv4Addr>) {
    found.sort_by_key(|(is_virtual, ip)| (Some(*ip) != default_route, *is_virtual));
    found.dedup();
    found.truncate(MAX_ADDRESSES);
}

/// Sends and receives through one network from now on, or `None` for the choice of the
/// system. Android otherwise prefers mobile data to a Wi-Fi without internet, such as
/// the hotspot of a tablet, and then nothing arrives.
#[cfg(target_os = "android")]
pub(crate) fn use_network(socket: &UdpSocket, network: Option<u64>) -> std::io::Result<()> {
    use std::os::fd::AsRawFd;

    #[link(name = "android")]
    unsafe extern "C" {
        fn android_setsocknetwork(network: u64, fd: std::ffi::c_int) -> std::ffi::c_int;
    }
    // 0 is NETWORK_UNSPECIFIED and ends an earlier choice.
    // SAFETY: the descriptor is open as long as `socket` is borrowed.
    match unsafe { android_setsocknetwork(network.unwrap_or(0), socket.as_raw_fd()) } {
        0 => Ok(()),
        _ => Err(std::io::Error::last_os_error()),
    }
}

/// Other systems find the way by themselves.
#[cfg(not(target_os = "android"))]
pub(crate) fn use_network(_socket: &UdpSocket, _network: Option<u64>) -> std::io::Result<()> {
    Ok(())
}

/// Broadcast addresses of all local networks. A datagram to 255.255.255.255
/// leaves through one adapter only, so each network is addressed by itself.
pub(crate) fn broadcast_addresses() -> Vec<Ipv4Addr> {
    if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter_map(|interface| match interface.addr {
            if_addrs::IfAddr::V4(v4) if !v4.ip.is_loopback() => v4.broadcast,
            _ => None,
        })
        .collect()
}

/// Connecting a UDP socket sends nothing; it only makes the system pick the
/// address it would use.
fn default_route_address() -> Option<Ipv4Addr> {
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).ok()?;
    socket.connect((Ipv4Addr::new(192, 0, 2, 1), 9)).ok()?;
    match socket.local_addr().ok()?.ip() {
        IpAddr::V4(ip) => Some(ip),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_address_of_a_hotspot_is_never_left_out() {
        let ip = |last| Ipv4Addr::new(192, 168, last, 1);
        let mut found: Vec<(bool, Ipv4Addr)> = (1..=4).map(|n| (true, ip(n))).collect();
        found.extend([(false, ip(137)), (false, ip(50))]);
        best_first(&mut found, Some(ip(50)));
        assert_eq!(found[..2], [(false, ip(50)), (false, ip(137))]);
        assert_eq!(found.len(), MAX_ADDRESSES);
        assert!(is_virtual("vEthernet (WSL (Hyper-V firewall))"));
        assert!(!is_virtual("Local Area Connection* 2") && !is_virtual("ap0") && !is_virtual("wlan0"));
    }
}
