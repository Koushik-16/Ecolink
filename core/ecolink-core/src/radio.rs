//! Bluetooth as a backup when there is no common network.
//!
//! The platform opens a Bluetooth stream (RFCOMM) and passes its bytes on. The
//! normal QUIC session runs through it, so encryption, trust and messages are
//! the same as over Wi-Fi. Bluetooth is slow: live pictures and large files have
//! to wait for the network, and sound has to be compressed.
//!
//! On the stream, every packet follows its length (two bytes, big endian). The
//! first packet of each side names the device, so the other one knows which key
//! to expect. QUIC then proves it.

use std::collections::{HashMap, VecDeque};
use std::io::{self, IoSliceMut};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::pin::Pin;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc::{Receiver, sync_channel};
use std::sync::{Arc, Mutex, Weak};
use std::task::{Context, Poll, Waker};
use std::time::Duration;

use quinn::udp::{RecvMeta, Transmit};
use quinn::{AsyncUdpSocket, UdpPoller};
use tokio::sync::oneshot;

use crate::node::{Inner, lock};
use crate::relay::Exit;

const GREETING: &[u8] = b"ecolink-radio/1 ";
const MAX_PACKET: usize = 1500;
/// About a quarter of a second at Bluetooth speed. Further packets are dropped,
/// which tells QUIC to slow down.
const MAX_WAITING: usize = 32;
const MAX_WRITE: usize = 8 * 1024;
/// Packets that QUIC has not read yet, about 6 MB.
const MAX_ARRIVED: usize = 4096;
/// A link without a session after this time is of no use.
pub(crate) const SESSION_DEADLINE: Duration = Duration::from_secs(15);
/// Lets the last packets leave, which say why a session has ended.
const LINGER: Duration = Duration::from_millis(500);

/// Shown instead of a network address.
pub(crate) const ADDRESS: &str = "bluetooth";
/// Larger files wait for the network.
pub(crate) const MAX_FILE: u64 = 20 * 1024 * 1024;
const TOO_SLOW_FOR: [&str; 6] = ["screen", "camera", "camera_control", "input", "viewer", "apps"];
/// Works only compressed, which versions before 0.4 cannot do.
const SOUND: [&str; 3] = ["system_audio", "microphone", "speaker"];
const COMPRESSED_SOUND: &str = "opus";

/// The sending half of an open Bluetooth stream.
#[uniffi::export(with_foreign)]
pub trait RadioChannel: Send + Sync {
    /// Sends everything and may block meanwhile. False if the stream is closed.
    fn write(&self, data: Vec<u8>) -> bool;
    /// Closes the stream. Can be called more than once.
    fn disconnect(&self);
}

/// The receiving half: the platform passes on what arrives.
#[derive(uniffi::Object)]
pub struct RadioLink {
    address: SocketAddr,
    inner: Weak<Inner>,
    state: Mutex<Unpacker>,
}

#[derive(Default)]
pub(crate) struct Unpacker {
    greeted: bool,
    buffer: Vec<u8>,
}

impl Unpacker {
    /// Adds received bytes and returns the complete packets. `None` if this is
    /// not an EcoLink stream.
    pub(crate) fn add(&mut self, data: &[u8]) -> Option<Vec<Vec<u8>>> {
        self.buffer.extend_from_slice(data);
        let mut packets = Vec::new();
        let mut start = 0;
        while let Some(length) = self.buffer.get(start..start + 2) {
            let length = usize::from(u16::from_be_bytes([length[0], length[1]]));
            if length == 0 || length > MAX_PACKET {
                return None;
            }
            let Some(packet) = self.buffer.get(start + 2..start + 2 + length) else { break };
            packets.push(packet.to_vec());
            start += 2 + length;
        }
        self.buffer.drain(..start);
        Some(packets)
    }
}

#[uniffi::export]
impl RadioLink {
    /// Bytes that arrived, in order. Call from one thread only.
    pub fn received(&self, data: Vec<u8>) {
        let Some(inner) = self.inner.upgrade() else { return };
        if self.accept(&inner, &data).is_none() {
            inner.close_virtual(self.address);
        }
    }

    /// The stream was closed.
    pub fn closed(&self) {
        if let Some(inner) = self.inner.upgrade() {
            inner.close_virtual(self.address);
        }
    }
}

impl RadioLink {
    fn accept(&self, inner: &Arc<Inner>, data: &[u8]) -> Option<()> {
        let mut state = lock(&self.state);
        for packet in state.add(data)? {
            if state.greeted {
                inner.radio.deliver(self.address, packet);
            } else {
                let id = std::str::from_utf8(packet.strip_prefix(GREETING)?).ok()?;
                inner.radio_greeting(id, self.address)?;
                state.greeted = true;
            }
        }
        Some(())
    }
}

/// Looks like a UDP socket to QUIC. Every open stream has its own made-up address.
#[derive(Default)]
pub(crate) struct Radio {
    links: Mutex<HashMap<SocketAddr, Outlet>>,
    arrived: Mutex<Arrived>,
    count: AtomicU32,
}

struct Outlet {
    /// Dropping it ends the writer.
    send: Exit,
    /// The device in between and how many there are, see `relay`.
    hub: Option<(String, u8)>,
    /// Tells the relay that it is no longer used.
    _used: Option<oneshot::Sender<()>>,
}

#[derive(Default)]
struct Arrived {
    packets: VecDeque<(SocketAddr, Vec<u8>)>,
    waker: Option<Waker>,
}

// All are reserved, so no real network uses them.
const RADIO_NETWORK: u8 = 240;
const RELAY_NETWORK: u8 = 241;
const SLOW_RELAY_NETWORK: u8 = 242;

/// The session runs over Bluetooth, at least in one step.
pub(crate) fn is_radio(address: IpAddr) -> bool {
    matches!(address, IpAddr::V4(ip) if [RADIO_NETWORK, SLOW_RELAY_NETWORK].contains(&ip.octets()[0]))
}

/// The session runs directly over Bluetooth.
pub(crate) fn is_bluetooth(address: IpAddr) -> bool {
    is_radio(address) && !is_relay(address)
}

/// The session runs through another device.
pub(crate) fn is_relay(address: IpAddr) -> bool {
    matches!(address, IpAddr::V4(ip) if [RELAY_NETWORK, SLOW_RELAY_NETWORK].contains(&ip.octets()[0]))
}

/// The session runs over Bluetooth or through another device.
pub(crate) fn is_virtual(address: IpAddr) -> bool {
    is_radio(address) || is_relay(address)
}

/// What a device can do for others over Bluetooth.
pub(crate) fn without_live(features: &mut Vec<String>) {
    let has_sound = features.iter().any(|f| f == COMPRESSED_SOUND);
    features.retain(|f| {
        let feature = f.as_str();
        !TOO_SLOW_FOR.contains(&feature) && (has_sound || !SOUND.contains(&feature))
    });
}

pub(crate) fn pack(packet: &[u8]) -> Option<Vec<u8>> {
    let length = u16::try_from(packet.len()).ok().filter(|l| usize::from(*l) <= MAX_PACKET)?;
    Some([&length.to_be_bytes(), packet].concat())
}

impl Radio {
    fn add(&self) -> (SocketAddr, Receiver<Vec<u8>>) {
        let (sender, waiting) = sync_channel(MAX_WAITING);
        let send: Exit = Arc::new(move |packet| {
            if let Some(packet) = pack(packet) {
                let _ = sender.try_send(packet);
            }
        });
        (self.insert(RADIO_NETWORK, Outlet { send, hub: None, _used: None }), waiting)
    }

    /// A way through the device `hub`. The second result ends when it is removed.
    pub(crate) fn add_relay(
        &self,
        hub: String,
        hops: u8,
        over_bluetooth: bool,
        send: Exit,
    ) -> (SocketAddr, oneshot::Receiver<()>) {
        let (used, given_up) = oneshot::channel();
        let outlet = Outlet { send, hub: Some((hub, hops)), _used: Some(used) };
        let network = if over_bluetooth { SLOW_RELAY_NETWORK } else { RELAY_NETWORK };
        (self.insert(network, outlet), given_up)
    }

    fn insert(&self, network: u8, outlet: Outlet) -> SocketAddr {
        let [_, b, c, d] = self.count.fetch_add(1, Ordering::Relaxed).to_be_bytes();
        let address = SocketAddr::from((Ipv4Addr::new(network, b, c, d), 1));
        lock(&self.links).insert(address, outlet);
        address
    }

    /// The device between this one and `address`.
    pub(crate) fn hub(&self, address: SocketAddr) -> Option<String> {
        Some(lock(&self.links).get(&address)?.hub.as_ref()?.0.clone())
    }

    /// How many devices are in between.
    pub(crate) fn hops(&self, address: SocketAddr) -> u8 {
        lock(&self.links).get(&address).and_then(|l| l.hub.as_ref()).map_or(0, |(_, hops)| *hops)
    }

    fn send(&self, address: SocketAddr, packet: &[u8]) {
        // Not called under the lock: a relay may lead through another one.
        let send = lock(&self.links).get(&address).map(|l| l.send.clone());
        if let Some(send) = send {
            send(packet);
        }
    }

    pub(crate) fn deliver(&self, address: SocketAddr, packet: Vec<u8>) {
        let waker = {
            let mut arrived = lock(&self.arrived);
            // QUIC sends again what is lost, more slowly.
            if arrived.packets.len() >= MAX_ARRIVED {
                return;
            }
            arrived.packets.push_back((address, packet));
            arrived.waker.take()
        };
        if let Some(waker) = waker {
            waker.wake();
        }
    }

    /// The writer sends what is still waiting and then closes the stream.
    pub(crate) fn remove(&self, address: SocketAddr) {
        // Dropped after the lock is released: it may be the last handle of a connection,
        // which has locks of its own.
        let link = lock(&self.links).remove(&address);
        drop(link);
    }

    pub(crate) fn remove_all(&self) {
        let links = std::mem::take(&mut *lock(&self.links));
        drop(links);
    }
}

impl std::fmt::Debug for Radio {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Radio").finish_non_exhaustive()
    }
}

impl AsyncUdpSocket for Radio {
    fn create_io_poller(self: Arc<Self>) -> Pin<Box<dyn UdpPoller>> {
        Box::pin(AlwaysReady)
    }

    fn try_send(&self, transmit: &Transmit) -> io::Result<()> {
        self.send(transmit.destination, transmit.contents);
        Ok(())
    }

    fn poll_recv(
        &self,
        cx: &mut Context,
        buffers: &mut [IoSliceMut<'_>],
        meta: &mut [RecvMeta],
    ) -> Poll<io::Result<usize>> {
        let mut arrived = lock(&self.arrived);
        let mut count = 0;
        for (buffer, meta) in buffers.iter_mut().zip(meta) {
            let Some((address, packet)) = arrived.packets.pop_front() else { break };
            let length = packet.len().min(buffer.len());
            buffer[..length].copy_from_slice(&packet[..length]);
            *meta = RecvMeta::default();
            meta.addr = address;
            meta.len = length;
            meta.stride = length;
            count += 1;
        }
        if count == 0 {
            arrived.waker = Some(cx.waker().clone());
            return Poll::Pending;
        }
        Poll::Ready(Ok(count))
    }

    /// Lets QUIC find the largest packets that fit.
    fn may_fragment(&self) -> bool {
        false
    }

    fn local_addr(&self) -> io::Result<SocketAddr> {
        Ok(SocketAddr::from((Ipv4Addr::new(240, 0, 0, 0), 1)))
    }
}

/// Nothing ever waits for the radio: what does not fit is dropped.
#[derive(Debug)]
struct AlwaysReady;

impl UdpPoller for AlwaysReady {
    fn poll_writable(self: Pin<&mut Self>, _: &mut Context) -> Poll<io::Result<()>> {
        Poll::Ready(Ok(()))
    }
}

fn write_all(channel: &dyn RadioChannel, waiting: &Receiver<Vec<u8>>) {
    while let Ok(mut data) = waiting.recv() {
        while data.len() < MAX_WRITE
            && let Ok(next) = waiting.try_recv()
        {
            data.extend(next);
        }
        if !channel.write(data) {
            return;
        }
    }
}

impl Inner {
    /// Starts to use an open Bluetooth stream.
    pub(crate) fn open_radio(self: &Arc<Self>, channel: Arc<dyn RadioChannel>) -> io::Result<Arc<RadioLink>> {
        let (address, waiting) = self.radio.add();
        self.radio.send(address, &[GREETING, self.id.as_bytes()].concat());
        let inner = Arc::downgrade(self);
        // Writing blocks, so it must not happen on the threads of the runtime.
        let writer = std::thread::Builder::new().name("ecolink-radio".into()).spawn(move || {
            write_all(&*channel, &waiting);
            channel.disconnect();
            if let Some(inner) = inner.upgrade() {
                inner.close_virtual(address);
            }
        });
        if let Err(error) = writer {
            self.radio.remove(address);
            return Err(error);
        }
        let inner = self.clone();
        self.tasks.spawn(async move {
            tokio::time::sleep(SESSION_DEADLINE).await;
            if !inner.has_session_at(address) {
                inner.radio.remove(address);
            }
        });
        Ok(Arc::new(RadioLink { address, inner: Arc::downgrade(self), state: Mutex::default() }))
    }

    /// The stream is gone, and with it the session that used it.
    pub(crate) fn close_virtual(&self, address: SocketAddr) {
        self.radio.remove(address);
        self.close_session_at(address);
    }

    /// Call when a session has ended. Does nothing for one over the network.
    pub(crate) async fn end_virtual(&self, address: SocketAddr) {
        if is_virtual(address.ip()) {
            tokio::time::sleep(LINGER).await;
            self.radio.remove(address);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packets_survive_any_split() {
        let (first, second) = (vec![1; MAX_PACKET], vec![2; 3]);
        let stream = [pack(&first).unwrap(), pack(&second).unwrap()].concat();
        for size in [1, 2, 7, 1000, stream.len()] {
            let mut unpacker = Unpacker::default();
            let packets: Vec<_> = stream.chunks(size).flat_map(|c| unpacker.add(c).unwrap()).collect();
            assert_eq!(packets, [first.clone(), second.clone()]);
            assert!(unpacker.buffer.is_empty());
        }
    }

    #[test]
    fn other_data_is_refused() {
        assert_eq!(Unpacker::default().add(b"GET / HTTP/1.1"), None);
        assert_eq!(Unpacker::default().add(&[0, 0]), None);
        assert_eq!(pack(&[0; MAX_PACKET + 1]), None);
    }

    #[test]
    fn a_full_link_drops_packets_instead_of_waiting() {
        let radio = Radio::default();
        let (address, waiting) = radio.add();
        assert!(is_radio(address.ip()) && !is_radio("192.168.1.2".parse().unwrap()));
        for _ in 0..MAX_WAITING * 2 {
            radio.send(address, b"x");
        }
        radio.remove(address);
        assert_eq!(waiting.iter().count(), MAX_WAITING);
    }
}
