//! Finds paired devices: mDNS, plus signed UDP broadcasts for networks that block multicast.
//! Both only suggest addresses; connecting still checks the device's key.

use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;

use mdns_sd::{ServiceDaemon, ServiceEvent, ServiceInfo};
use prost::Message;
use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::UdpSocket;

use crate::identity::{Identity, verify};
use crate::node::Inner;
use crate::proto::{Beacon, SignedBeacon};

const SERVICE: &str = "_ecolink._udp.local.";
const BEACON_PORT: u16 = 47801;
const BEACON_INTERVAL: Duration = Duration::from_secs(3);
const BEACON_CONTEXT: &[u8] = b"EcoLink v1 beacon";

/// Starts whatever this network allows. Either method alone is enough, and devices
/// can still connect through remembered addresses when both fail.
pub(crate) fn start(inner: &Arc<Inner>) -> Option<ServiceDaemon> {
    if let Ok(socket) = beacon_socket() {
        let socket = Arc::new(socket);
        inner.tasks.spawn(send_beacons(inner.clone(), socket.clone()));
        inner.tasks.spawn(receive_beacons(inner.clone(), socket));
    }
    let daemon = announce(&inner.id, inner.port).ok()?;
    let found = daemon.browse(SERVICE).ok()?;
    let inner = inner.clone();
    inner.tasks.clone().spawn(async move {
        while let Ok(event) = found.recv_async().await {
            let ServiceEvent::ServiceResolved(service) = event else { continue };
            let Some(id) = service.get_property_val_str("id") else { continue };
            // Devices also announce 127.0.0.1, which would point back at ourselves.
            for ip in service.get_addresses_v4().into_iter().filter(|ip| !ip.is_loopback()) {
                inner.peer_found(id, SocketAddr::from((ip, service.get_port())));
            }
        }
    });
    Some(daemon)
}

fn announce(id: &str, port: u16) -> mdns_sd::Result<ServiceDaemon> {
    let daemon = ServiceDaemon::new()?;
    let properties = HashMap::from([("id".to_owned(), id.to_owned())]);
    let host = format!("ecolink-{id}.local.");
    let service = ServiceInfo::new(SERVICE, id, &host, "", port, properties)?.enable_addr_auto();
    daemon.register(service)?;
    Ok(daemon)
}

fn beacon_socket() -> io::Result<UdpSocket> {
    let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    // Lets the test peer run next to the app on one PC.
    socket.set_reuse_address(true)?;
    socket.set_broadcast(true)?;
    socket.set_nonblocking(true)?;
    socket.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, BEACON_PORT)).into())?;
    UdpSocket::from_std(socket.into())
}

fn encode_beacon(identity: &Identity, id: &str, port: u16) -> Vec<u8> {
    let beacon = Beacon { device_id: id.to_owned(), port: port.into() }.encode_to_vec();
    let signature = identity.sign(&[BEACON_CONTEXT, &beacon].concat());
    SignedBeacon { beacon, signature }.encode_to_vec()
}

/// Returns the sender's id and port if `key_of` knows the sender and the signature fits.
fn decode_beacon(datagram: &[u8], key_of: impl Fn(&str) -> Option<[u8; 32]>) -> Option<(String, u16)> {
    let signed = SignedBeacon::decode(datagram).ok()?;
    let beacon = Beacon::decode(signed.beacon.as_slice()).ok()?;
    let key = key_of(&beacon.device_id)?;
    let port = u16::try_from(beacon.port).ok()?;
    verify(&key, &[BEACON_CONTEXT, &signed.beacon].concat(), &signed.signature)
        .then_some((beacon.device_id, port))
}

/// A datagram to 255.255.255.255 leaves through one adapter only, so address each network.
fn broadcast_targets() -> Vec<SocketAddr> {
    if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter_map(|interface| match interface.addr {
            if_addrs::IfAddr::V4(v4) if !v4.ip.is_loopback() => v4.broadcast,
            _ => None,
        })
        .map(|ip| SocketAddr::from((ip, BEACON_PORT)))
        .collect()
}

async fn send_beacons(inner: Arc<Inner>, socket: Arc<UdpSocket>) {
    let datagram = encode_beacon(&inner.identity, &inner.id, inner.port);
    let mut timer = tokio::time::interval(BEACON_INTERVAL);
    loop {
        timer.tick().await;
        for target in broadcast_targets() {
            // An adapter may be down; the next round tries again.
            let _ = socket.send_to(&datagram, target).await;
        }
    }
}

async fn receive_beacons(inner: Arc<Inner>, socket: Arc<UdpSocket>) {
    let mut buffer = [0; 1024];
    loop {
        match socket.recv_from(&mut buffer).await {
            Ok((length, from)) => {
                if let Some((id, port)) = decode_beacon(&buffer[..length], |id| inner.key_of(id))
                    && let IpAddr::V4(ip) = from.ip()
                {
                    inner.peer_found(&id, SocketAddr::from((ip, port)));
                }
            }
            // Windows reports "port unreachable" for earlier sends here; it is harmless.
            Err(_) => tokio::time::sleep(Duration::from_millis(200)).await,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::identity::{device_id, generate_identity};

    #[test]
    fn only_correctly_signed_beacons_from_known_devices_count() {
        let sender = Identity::from_bytes(&generate_identity()).unwrap();
        let id = device_id(&sender.sign_public);
        let datagram = encode_beacon(&sender, &id, 47800);
        assert_eq!(decode_beacon(&datagram, |_| Some(sender.sign_public)), Some((id, 47800)));
        assert_eq!(decode_beacon(&datagram, |_| None), None);
        assert_eq!(decode_beacon(&datagram, |_| Some([3; 32])), None);
        assert_eq!(decode_beacon(b"junk", |_| Some(sender.sign_public)), None);
    }
}
