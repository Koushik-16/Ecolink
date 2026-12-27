//! Finds the best way to a device, also in another network.
//!
//! A device on the Wi-Fi and one on the hotspot of a PC do not reach each other,
//! but both reach the PC. Every device tells its connected devices which others it
//! reaches directly, and how fast. The normal QUIC session of the two then runs
//! through the connections with that device, as it does through Bluetooth. It only
//! passes on packets that it cannot read: the keys are those of the two ends. The
//! device in between may be reached through another one itself.
//!
//! One step of the way may be Bluetooth. Then the session has the same limits as one
//! over Bluetooth, and gives way to every better one.
//!
//! Packets travel as datagrams: what does not fit through at once is dropped
//! instead of waiting, so that the latency stays low.

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use quinn::{Connection, RecvStream, SendDatagramError, SendStream};
use tokio::sync::{mpsc, oneshot};
use tokio::time::{Instant, timeout};

use crate::node::{DialError, Inner, STABLE_SESSION, Session, lock, millis};
use crate::proto::stream_header::Content;
use crate::proto::{self, relay::End};
use crate::radio::{SESSION_DEADLINE, Unpacker, is_radio, is_relay, pack};
use crate::{DeviceKind, PeerRecord, tls, wire};

/// Shown instead of a network address, followed by the id of the device in between.
pub(crate) const ADDRESS: &str = "relay:";
/// The same if a step of the way is Bluetooth.
pub(crate) const SLOW_ADDRESS: &str = "bluetooth:";
/// For one step of a try through another device.
const STEP_TIMEOUT: Duration = Duration::from_secs(5);
/// Devices in between, one after the other. More would only add delay.
const MAX_HOPS: u8 = 2;
/// Every QUIC packet up to this size has to arrive, larger ones are only tries.
const MIN_MTU: usize = 1200;
/// Packets that wait for a stream, see [`Leg::send`].
const MAX_WAITING: usize = 64;
/// Bytes that wait for a connection over Bluetooth, about a tenth of a second. Its own
/// messages come after them.
const MAX_WAITING_SLOW: usize = 12 * 1024;
const READ_SIZE: usize = 64 * 1024;
/// A phone in between uses its battery for others, so a PC may be a bit slower.
const PC_BONUS: Duration = Duration::from_millis(15);

/// Takes one packet to the next device, or to the session here. Never waits.
pub(crate) type Exit = Arc<dyn Fn(&[u8]) + Send + Sync>;

/// The device through which another one can be reached.
struct Hub {
    id: String,
    connection: Connection,
    /// Estimated for the whole way.
    rtt: Duration,
    /// A step of the way is Bluetooth.
    is_slow: bool,
}

/// One direction of a relay on one connection. The number of its stream marks the datagrams.
struct Leg {
    connection: Connection,
    channel: u32,
    stream: mpsc::Sender<Vec<u8>>,
    is_slow: bool,
}

impl Leg {
    /// Also writes to `send` what does not fit into a datagram. The stream ends with the leg.
    fn new(inner: &Inner, connection: Connection, mut send: SendStream) -> Option<Self> {
        let channel = u32::try_from(quinn::VarInt::from(send.id()).into_inner()).ok()?;
        let (stream, mut waiting) = mpsc::channel::<Vec<u8>>(MAX_WAITING);
        inner.tasks.spawn(async move {
            while let Some(data) = waiting.recv().await {
                if send.write_all(&data).await.is_err() {
                    return;
                }
            }
        });
        let is_slow = is_radio(connection.remote_address().ip());
        Some(Self { connection, channel, stream, is_slow })
    }

    /// Goes ahead of every packet.
    fn ready(&self, over_bluetooth: bool) {
        let _ = self.stream.try_send(wire::frame(&header(None, over_bluetooth)));
    }

    fn send(&self, packet: &[u8]) {
        let waiting = tls::DATAGRAM_BUFFER.saturating_sub(self.connection.datagram_send_buffer_space());
        if self.is_slow && waiting > MAX_WAITING_SLOW {
            return;
        }
        let datagram = [&self.channel.to_be_bytes(), packet].concat();
        // Until a connection has found out that larger packets fit, the smallest
        // ones that QUIC needs do not. A larger one is dropped: the session then
        // learns the right size.
        if let Err(SendDatagramError::TooLarge) = self.connection.send_datagram(datagram.into())
            && packet.len() <= MIN_MTU
            && let Some(packet) = pack(packet)
        {
            let _ = self.stream.try_send(packet);
        }
    }
}

/// Registers the way of incoming datagrams as long as it exists.
struct Channel {
    inner: Arc<Inner>,
    key: (usize, u32),
    /// Its id could be given to another one if it were gone earlier.
    _connection: Connection,
}

impl Channel {
    fn new(inner: &Arc<Inner>, leg: &Leg, exit: Exit) -> Self {
        let key = (leg.connection.stable_id(), leg.channel);
        let old = lock(&inner.channels).insert(key, exit);
        drop(old);
        Self { inner: inner.clone(), key, _connection: leg.connection.clone() }
    }
}

impl Drop for Channel {
    fn drop(&mut self) {
        // Dropped after the lock is released: it may be the last handle of a connection.
        let exit = lock(&self.inner.channels).remove(&self.key);
        drop(exit);
    }
}

/// Only one try per device at a time.
struct Helped {
    inner: Arc<Inner>,
    id: String,
}

impl Helped {
    fn new(inner: &Arc<Inner>, id: &str) -> Option<Self> {
        let is_first = lock(&inner.helped).insert(id.to_owned());
        is_first.then(|| Self { inner: inner.clone(), id: id.to_owned() })
    }
}

impl Drop for Helped {
    fn drop(&mut self) {
        lock(&self.inner.helped).remove(&self.id);
    }
}

fn header(end: Option<End>, over_bluetooth: bool) -> proto::StreamHeader {
    proto::StreamHeader { content: Some(Content::Relay(proto::Relay { end, over_bluetooth })) }
}

/// The other side is ready for datagrams. True if the way leads over Bluetooth.
async fn receive_ready(receive: &mut RecvStream) -> Option<bool> {
    let ready = wire::receive_frame::<proto::StreamHeader>(receive, wire::MAX_CONTROL_FRAME);
    match timeout(STEP_TIMEOUT, ready).await {
        Ok(Ok(proto::StreamHeader { content: Some(Content::Relay(relay)) })) => Some(relay.over_bluetooth),
        _ => None,
    }
}

async fn read_packets(mut receive: RecvStream, exit: Exit) {
    let mut unpacker = Unpacker::default();
    while let Ok(Some(chunk)) = receive.read_chunk(READ_SIZE, true).await {
        let Some(packets) = unpacker.add(&chunk.bytes) else { return };
        packets.iter().for_each(|packet| exit(packet));
    }
}

/// Only a clear difference is worth a change, or two similar ways would alternate.
pub(crate) fn is_faster(new: Duration, old: Duration) -> bool {
    new * 10 < old * 7 && new + Duration::from_millis(2) <= old
}

/// Whether to tell the others again.
pub(crate) fn has_changed(old: &[proto::Reach], new: &[proto::Reach]) -> bool {
    old.len() != new.len()
        || old.iter().zip(new).any(|(old, new)| {
            old.device_id != new.device_id
                || old.over_bluetooth != new.over_bluetooth
                || old.rtt_ms.abs_diff(new.rtt_ms) > 5 + old.rtt_ms.min(new.rtt_ms) / 2
        })
}

impl Inner {
    /// The devices that `id` can reach through this one. Over Bluetooth it is only told
    /// about those that are not reached over Bluetooth as well.
    pub(crate) fn reaches(&self, id: &str) -> Vec<proto::Reach> {
        if !self.passes_on() {
            return vec![];
        }
        let is_radio = |s: &Session| is_radio(s.connection.remote_address().ip());
        let sessions = lock(&self.sessions);
        let is_slow = sessions.get(id).is_some_and(is_radio);
        let mut all: Vec<_> = sessions
            .iter()
            .filter(|(other, s)| *other != id && !is_relay(s.connection.remote_address().ip()))
            .filter(|(_, s)| !(is_slow && is_radio(s)))
            .map(|(other, s)| proto::Reach {
                device_id: other.clone(),
                rtt_ms: millis(s.rtt()),
                over_bluetooth: is_radio(s),
            })
            .collect();
        all.sort_unstable_by(|a, b| a.device_id.cmp(&b.device_id));
        all
    }

    /// `hub` has told which devices it reaches. Tries at once those that are missing here.
    pub(crate) fn keep_reaches(&self, hub: &str, connection: &Connection, reaches: Vec<proto::Reach>) {
        let new: Vec<String> = {
            let mut sessions = lock(&self.sessions);
            let Some(session) = sessions.get_mut(hub) else { return };
            if session.connection.stable_id() != connection.stable_id() {
                return;
            }
            let old = std::mem::replace(&mut session.reaches, reaches);
            let is_new = |r: &&proto::Reach| {
                old.iter().all(|o| o.device_id != r.device_id || o.over_bluetooth && !r.over_bluetooth)
            };
            session.reaches.iter().filter(is_new).map(|r| r.device_id.clone()).collect()
        };
        for id in new {
            if !self.has_network_session(&id) || self.is_silent(&id) {
                self.try_again(&id);
            }
        }
    }

    /// Connected devices that reach `id`, the fastest one first. Bluetooth comes last.
    fn hubs(&self, id: &str) -> Vec<Hub> {
        let pcs: Vec<String> =
            lock(&self.peers).values().filter(|p| p.kind == DeviceKind::Pc).map(|p| p.device_id.clone()).collect();
        let mut hubs = vec![];
        for (hub, session) in lock(&self.sessions).iter() {
            let address = session.connection.remote_address();
            if hub == id || self.radio.hops(address) >= MAX_HOPS {
                continue;
            }
            let on_radio = is_radio(address.ip());
            if let Some(reach) = session.reaches.iter().find(|r| r.device_id == id)
                && !(on_radio && reach.over_bluetooth)
            {
                let rtt = session.rtt() + Duration::from_millis(reach.rtt_ms.min(10_000).into());
                let rtt = if pcs.contains(hub) { rtt } else { rtt + PC_BONUS };
                let is_slow = on_radio || reach.over_bluetooth;
                hubs.push(Hub { id: hub.clone(), connection: session.connection.clone(), rtt, is_slow });
            }
        }
        hubs.sort_by_key(|hub| (hub.is_slow, hub.rtt));
        hubs
    }

    /// Opens a session with `peer` through another device, if one reaches it. If there
    /// is one already, only through a clearly faster device. Goes on when the caller
    /// gives up: the other side may already use the new session.
    pub(crate) async fn dial_through_others(self: &Arc<Self>, peer: &PeerRecord) {
        let Some(helped) = Helped::new(self, &peer.device_id) else { return };
        let (inner, peer) = (self.clone(), peer.clone());
        let _ = self
            .tasks
            .spawn(async move {
                inner.try_hubs(&peer).await;
                drop(helped);
            })
            .await;
    }

    async fn try_hubs(self: &Arc<Self>, peer: &PeerRecord) {
        let id = &peer.device_id;
        let is_silent = self.is_silent(id);
        let current = self.network_connection(id).ok().filter(|_| !is_silent).map(|c| self.radio.hub(c.remote_address()));
        let mut hubs = self.hubs(id);
        // Bluetooth in between is only better than nothing.
        let is_connected = self.has_session(id) && !is_silent;
        hubs.retain(|hub| !(hub.is_slow && is_connected));
        let limit = match &current {
            // A direct session needs no help.
            Some(None) => return,
            Some(Some(used)) => match hubs.iter().find(|hub| hub.id == *used) {
                Some(hub) => Some(hub.rtt),
                None => return,
            },
            None => None,
        };
        for hub in hubs {
            if limit.is_some_and(|limit| !is_faster(hub.rtt, limit)) {
                return;
            }
            match self.dial_through(hub, peer).await {
                Ok(()) => return,
                Err(DialError::NotPaired) if !self.is_just_introduced(id) => return self.forget(id),
                Err(_) => {}
            }
        }
    }

    async fn dial_through(self: &Arc<Self>, hub: Hub, peer: &PeerRecord) -> Result<(), DialError> {
        let opened = timeout(STEP_TIMEOUT, async {
            let (mut send, mut receive) = hub.connection.open_bi().await.ok()?;
            wire::send_frame(&mut send, &header(Some(End::To(peer.device_id.clone())), false)).await.ok()?;
            let is_slow = receive_ready(&mut receive).await?;
            Some((send, receive, is_slow))
        });
        let (send, receive, is_slow) = opened.await.ok().flatten().ok_or(DialError::Failed)?;
        let leg = Leg::new(self, hub.connection, send).ok_or(DialError::Failed)?;
        let (address, closed) = self.open_relay(hub.id, leg, receive, is_slow, false);
        let dialled = tokio::select! {
            dialled = timeout(STEP_TIMEOUT, self.dial_virtual(peer, address)) => dialled,
            _ = closed => Ok(Err(DialError::Failed)),
        };
        let session = match dialled {
            Ok(Ok(session)) => session,
            Ok(Err(error)) => {
                self.close_virtual(address);
                return Err(error);
            }
            Err(_) => {
                self.close_virtual(address);
                return Err(DialError::Failed);
            }
        };
        let (inner, id) = (self.clone(), peer.device_id.clone());
        // The caller goes on looking for a direct way.
        self.tasks.spawn(async move {
            let started = Instant::now();
            inner.run_session(session).await;
            inner.end_virtual(address).await;
            if started.elapsed() >= STABLE_SESSION && !inner.has_network_session(&id) {
                inner.try_again(&id);
            }
        });
        Ok(())
    }

    /// Makes the way through `hub` usable for a session. The second result ends when
    /// the way does.
    fn open_relay(
        self: &Arc<Self>,
        hub: String,
        leg: Leg,
        receive: RecvStream,
        is_slow: bool,
        is_called: bool,
    ) -> (SocketAddr, oneshot::Receiver<()>) {
        let first = leg.connection.remote_address();
        let hops = self.radio.hops(first) + 1;
        let is_slow = is_slow || is_radio(first.ip());
        let leg = Arc::new(leg);
        let sender = leg.clone();
        let (address, given_up) = self.radio.add_relay(hub, hops, is_slow, Arc::new(move |packet| sender.send(packet)));
        let radio = self.radio.clone();
        let exit: Exit = Arc::new(move |packet| radio.deliver(address, packet.to_vec()));
        let channel = Channel::new(self, &leg, exit.clone());
        if is_called {
            leg.ready(is_slow);
        }
        drop(leg);
        let (open, closed) = oneshot::channel();
        let inner = self.clone();
        self.tasks.spawn(async move {
            let (_open, _channel) = (open, channel);
            tokio::select! {
                () = read_packets(receive, exit) => {}
                _ = given_up => {}
            }
            inner.close_virtual(address);
        });
        let inner = self.clone();
        self.tasks.spawn(async move {
            tokio::time::sleep(SESSION_DEADLINE).await;
            if !inner.has_session_at(address) {
                inner.radio.remove(address);
            }
        });
        (address, closed)
    }

    /// `from` has opened a stream on `connection`, to reach another device or to pass
    /// such a stream on.
    pub(crate) async fn relay(
        self: Arc<Self>,
        from: String,
        connection: Connection,
        relay: proto::Relay,
        send: SendStream,
        receive: RecvStream,
    ) {
        match relay.end {
            // This device is in between. The last step has to be a direct one.
            Some(End::To(id)) if id != from && self.passes_on() => {
                let comes_slow = is_radio(connection.remote_address().ip());
                let Some(next) = self.next_step(&id, comes_slow) else { return };
                let is_slow = comes_slow || is_radio(next.remote_address().ip());
                let Ok(Ok((mut next_send, mut next_receive))) = timeout(STEP_TIMEOUT, next.open_bi()).await else {
                    return;
                };
                if wire::send_frame(&mut next_send, &header(Some(End::From(from)), is_slow)).await.is_err()
                    || receive_ready(&mut next_receive).await.is_none()
                {
                    return;
                }
                let Some(there) = Leg::new(&self, next, next_send).map(Arc::new) else { return };
                let to_there: Exit = {
                    let there = there.clone();
                    Arc::new(move |packet| there.send(packet))
                };
                let Some(back) = Leg::new(&self, connection, send).map(Arc::new) else { return };
                let _to_there = Channel::new(&self, &back, to_there.clone());
                let to_back: Exit = {
                    let back = back.clone();
                    Arc::new(move |packet| back.send(packet))
                };
                let _to_back = Channel::new(&self, &there, to_back.clone());
                // Not earlier: the first packet has to find its way.
                back.ready(is_slow);
                let forbidden = async {
                    while self.passes_on() {
                        tokio::time::sleep(Duration::from_secs(1)).await;
                    }
                };
                tokio::select! {
                    () = read_packets(receive, to_there) => {}
                    () = read_packets(next_receive, to_back) => {}
                    () = forbidden => {}
                }
            }
            // The session that follows proves that it really is this device.
            Some(End::From(id)) if self.key_of(&id).is_some() && !self.is_paused(&id) => {
                if let Some(leg) = Leg::new(&self, connection, send) {
                    self.open_relay(from, leg, receive, relay.over_bluetooth, true);
                }
            }
            _ => {}
        }
    }

    /// Hands the packets that arrive on a connection to their ways.
    pub(crate) async fn accept_datagrams(self: Arc<Self>, connection: Connection) {
        while let Ok(datagram) = connection.read_datagram().await {
            let Some((channel, packet)) = datagram.split_first_chunk::<4>() else { continue };
            let key = (connection.stable_id(), u32::from_be_bytes(*channel));
            // Not called under the lock: sending may lead through another way.
            let exit = lock(&self.channels).get(&key).cloned();
            if let Some(exit) = exit {
                exit(packet);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ms(ms: u64) -> Duration {
        Duration::from_millis(ms)
    }

    #[test]
    fn only_a_clearly_faster_way_is_worth_a_change() {
        assert!(is_faster(ms(2), ms(8)));
        assert!(is_faster(ms(60), ms(100)));
        assert!(!is_faster(ms(80), ms(100)));
        assert!(!is_faster(ms(100), ms(80)));
        assert!(!is_faster(ms(1), ms(2)));
    }

    #[test]
    fn small_changes_are_not_told() {
        let reach = |id: &str, rtt_ms| proto::Reach { device_id: id.into(), rtt_ms, over_bluetooth: false };
        assert!(!has_changed(&[reach("a", 10)], &[reach("a", 14)]));
        assert!(has_changed(&[reach("a", 10)], &[reach("a", 40)]));
        assert!(has_changed(&[reach("a", 10)], &[reach("b", 10)]));
        assert!(has_changed(&[], &[reach("a", 10)]));
        assert!(has_changed(&[reach("a", 10)], &[proto::Reach { over_bluetooth: true, ..reach("a", 10) }]));
    }
}
