//! Finds paired devices: mDNS, plus signed UDP broadcasts for networks that block multicast.
//! Both only suggest addresses; connecting still checks the device's key.

use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::Arc;
use std::time::{Duration, Instant};

use mdns_sd::{ServiceDaemon, ServiceEvent, ServiceInfo};
use prost::Message;
use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::UdpSocket;

use crate::identity::{Identity, verify};
use crate::net;
use crate::node::Inner;
use crate::proto::{Beacon, SignedBeacon};

const SERVICE: &str = "_ecolink._udp.local.";
const BEACON_PORT: u16 = 47801;
const BEACON_INTERVAL: Duration = Duration::from_secs(3);
const BEACON_CONTEXT: &[u8] = b"EcoLink v1 beacon";

/// Starts whatever this network allows. Either method alone is enough, and devices
/// can still connect through remembered addresses when both fail.
pub(crate) fn start(inner: &Arc<Inner>) -> Option<ServiceDaemon> {
    if let Ok((socket, handle)) = beacon_socket() {
        inner.keep_socket(handle);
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
            // And anybody can announce anything, so only the local network counts.
            for ip in service.get_addresses_v4().into_iter().filter(|ip| ip.is_private() || ip.is_link_local()) {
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

/// The socket, and a second handle to it for [`Inner::keep_socket`].
fn beacon_socket() -> io::Result<(UdpSocket, std::net::UdpSocket)> {
    let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    // Lets the test peer run next to the app on one PC.
    socket.set_reuse_address(true)?;
    socket.set_broadcast(true)?;
    socket.set_nonblocking(true)?;
    socket.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, BEACON_PORT)).into())?;
    let handle = socket.try_clone()?.into();
    Ok((UdpSocket::from_std(socket.into())?, handle))
}

fn encode_beacon(identity: &Identity, id: &str, port: u16, started: u64) -> Vec<u8> {
    let beacon = Beacon { device_id: id.to_owned(), port: port.into(), started }.encode_to_vec();
    let signature = identity.sign(&[BEACON_CONTEXT, &beacon].concat());
    SignedBeacon { beacon, signature }.encode_to_vec()
}

/// Returns the sender's id, port and start if `key_of` knows the sender and the signature fits.
fn decode_beacon(
    datagram: &[u8],
    key_of: impl Fn(&str) -> Option<[u8; 32]>,
) -> Option<(String, u16, u64)> {
    let signed = SignedBeacon::decode(datagram).ok()?;
    let beacon = Beacon::decode(signed.beacon.as_slice()).ok()?;
    let key = key_of(&beacon.device_id)?;
    let port = u16::try_from(beacon.port).ok()?;
    verify(&key, &[BEACON_CONTEXT, &signed.beacon].concat(), &signed.signature)
        .then_some((beacon.device_id, port, beacon.started))
}

async fn send_beacons(inner: Arc<Inner>, socket: Arc<UdpSocket>) {
    let datagram = encode_beacon(&inner.identity, &inner.id, inner.port, inner.started);
    let mut timer = tokio::time::interval(BEACON_INTERVAL);
    let mut addresses = net::own_addresses();
    loop {
        timer.tick().await;
        // No system reports it to apps when its own hotspot is turned on or off.
        let now = net::own_addresses();
        if now != addresses {
            addresses = now;
            inner.network_changed();
        }
        for target in net::broadcast_addresses() {
            // An adapter may be down; the next round tries again.
            let _ = socket.send_to(&datagram, (target, BEACON_PORT)).await;
        }
    }
}

async fn receive_beacons(inner: Arc<Inner>, socket: Arc<UdpSocket>) {
    let mut buffer = [0; 1024];
    let answer = encode_beacon(&inner.identity, &inner.id, inner.port, inner.started);
    let mut answered = HashMap::<String, Instant>::new();
    loop {
        match socket.recv_from(&mut buffer).await {
            Ok((length, from)) => {
                if let Some((id, port, started)) = decode_beacon(&buffer[..length], |id| inner.key_of(id))
                    && let IpAddr::V4(ip) = from.ip()
                {
                    inner.close_if_restarted(&id, started);
                    // Some hotspots and firewalls let broadcasts through in one direction only.
                    // The pause also ends an exchange of answers.
                    if !inner.is_well_connected(&id)
                        && answered.get(&id).is_none_or(|at| at.elapsed() >= BEACON_INTERVAL * 2 / 3)
                    {
                        answered.insert(id.clone(), Instant::now());
                        let _ = socket.send_to(&answer, from).await;
                    }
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
        let datagram = encode_beacon(&sender, &id, 47800, 5);
        assert_eq!(decode_beacon(&datagram, |_| Some(sender.sign_public)), Some((id, 47800, 5)));
        assert_eq!(decode_beacon(&datagram, |_| None), None);
        assert_eq!(decode_beacon(&datagram, |_| Some([3; 32])), None);
        assert_eq!(decode_beacon(b"junk", |_| Some(sender.sign_public)), None);
    }
}
