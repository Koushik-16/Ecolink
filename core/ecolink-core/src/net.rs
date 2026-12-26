use std::net::{Ipv4Addr, UdpSocket};

const MAX_ADDRESSES: usize = 4;
/// Mobile-data and VPN interfaces: other devices cannot reach us through them.
const SKIPPED_INTERFACES: [&str; 6] = ["rmnet", "ccmni", "v4-", "tun", "ppp", "dummy"];

/// Addresses other devices on the same network can use, best one first.
pub(crate) fn local_addresses() -> Vec<Ipv4Addr> {
    let default_route = default_route_address();
    let mut found: Vec<Ipv4Addr> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !SKIPPED_INTERFACES.iter().any(|skip| i.name.starts_with(skip)))
        .filter_map(|i| match i.addr.ip() {
            std::net::IpAddr::V4(ip) if ip.is_private() => Some(ip),
            _ => None,
        })
        .collect();
    found.sort_by_key(|ip| Some(*ip) != default_route);
    found.dedup();
    found.truncate(MAX_ADDRESSES);
    found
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
        std::net::IpAddr::V4(ip) => Some(ip),
        _ => None,
    }
}
