//! One running EcoLink device: accepts and opens sessions, pairs, reconnects.

use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, mpsc};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use quinn::{Connection, ConnectionError, Endpoint, EndpointConfig, Incoming, RecvStream, SendStream, VarInt};
use tokio::runtime::{Handle, Runtime};
use tokio::sync::{Notify, Semaphore, watch};
use tokio::task::{AbortHandle, JoinSet};
use tokio::time::{sleep, timeout};

use crate::identity::{Identity, device_id};
use crate::model::clean_text;
use crate::pairing::{ActiveOffer, OfferCheck, ProofBinding, ScannedOffer, make_proof};
use crate::proto::{self, envelope::Body, pair_response};
use crate::{
    CoreError, DeviceInfo, DeviceKind, DeviceStatus, PairingCode, PeerRecord, WakeCall, discovery, net, tls, wake, wire,
};

const PROTOCOL_VERSION: u32 = 1;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(6);
const GREETING_TIMEOUT: Duration = Duration::from_secs(8);
const MIN_BACKOFF: Duration = Duration::from_secs(1);
const MAX_BACKOFF: Duration = Duration::from_secs(60);
/// A session shorter than this does not reset the reconnect delay.
const STABLE_SESSION: Duration = Duration::from_secs(10);
const LATENCY_INTERVAL: Duration = Duration::from_secs(3);
/// Connections that have not yet proved they belong to a paired device.
const MAX_GREETINGS: usize = 16;
const MAX_ENDPOINTS: usize = 4;
/// A woken device needs some time to connect; later calls would only surprise.
const WAKE_CALL_LIFETIME: Duration = Duration::from_secs(90);

/// QUIC application close codes. Part of the protocol: never renumber.
const CLOSE_SHUTDOWN: VarInt = VarInt::from_u32(0);
const CLOSE_NOT_PAIRED: VarInt = VarInt::from_u32(1);
const CLOSE_REPLACED: VarInt = VarInt::from_u32(2);
const CLOSE_PROTOCOL: VarInt = VarInt::from_u32(3);

#[derive(Debug, Clone, uniffi::Record)]
pub struct NodeConfig {
    pub device: DeviceInfo,
    /// Another free port is used when this one is taken.
    pub listen_port: u16,
    /// `0.0.0.0` for every network, or one local address.
    pub bind_address: String,
    /// Announce this device and look for paired ones with mDNS and UDP broadcasts.
    pub discovery: bool,
    /// MAC addresses for Wake-on-LAN. Only a PC has a use for this.
    pub wake_macs: Vec<Vec<u8>>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DisconnectReason {
    /// The network failed or the other device disappeared.
    Lost,
    /// The other device closed EcoLink.
    ClosedByPeer,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum NodeEvent {
    /// A new device was paired. Store it.
    Paired { peer: PeerRecord },
    /// The name or address of a paired device changed. Store it.
    PeerUpdated { peer: PeerRecord },
    /// A device was unpaired here or on the other side. Delete it.
    PeerRemoved { device_id: String },
    /// The shown code was closed after too many wrong attempts.
    CodeClosed,
    SessionUp { device_id: String, address: String },
    SessionDown { device_id: String, reason: DisconnectReason },
    Latency { device_id: String, rtt_ms: u32 },
    Status { device_id: String, status: DeviceStatus },
    /// The user calls this device from another one: ring.
    WakeUp { device_id: String },
}

/// Receives events on a background thread. Must return quickly and must not
/// call back into the node.
#[uniffi::export(with_foreign)]
pub trait NodeListener: Send + Sync {
    fn on_event(&self, event: NodeEvent);
}

#[derive(uniffi::Object)]
pub struct Node {
    inner: Arc<Inner>,
    runtime: Mutex<Option<Runtime>>,
    mdns: Mutex<Option<mdns_sd::ServiceDaemon>>,
}

#[uniffi::export]
impl Node {
    /// Opens the network and starts connecting to all paired devices.
    #[uniffi::constructor]
    pub fn start(
        config: NodeConfig,
        identity: Vec<u8>,
        peers: Vec<PeerRecord>,
        listener: Arc<dyn NodeListener>,
    ) -> Result<Arc<Self>, CoreError> {
        let identity = Identity::from_bytes(&identity)?;
        let bind_address: Ipv4Addr = config
            .bind_address
            .parse()
            .map_err(|_| CoreError::Network { reason: "invalid bind address".into() })?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("ecolink-core")
            .enable_all()
            .build()
            .map_err(network_error)?;

        let endpoint = {
            let _context = runtime.enter();
            let socket = UdpSocket::bind((bind_address, config.listen_port))
                .or_else(|_| UdpSocket::bind((bind_address, 0)))
                .map_err(network_error)?;
            Endpoint::new(
                EndpointConfig::default(),
                Some(tls::server_config(&identity)?),
                socket,
                Arc::new(quinn::TokioRuntime),
            )
            .map_err(network_error)?
        };

        let inner = Arc::new(Inner {
            id: device_id(&identity.sign_public),
            port: endpoint.local_addr().map_err(network_error)?.port(),
            identity,
            device: config.device,
            wake_macs: wake::clean_macs(&config.wake_macs),
            bind_address,
            endpoint: Mutex::new(Some(endpoint)),
            listener,
            tasks: runtime.handle().clone(),
            peers: Mutex::new(peers.into_iter().map(|p| (p.device_id.clone(), p)).collect()),
            sessions: Mutex::default(),
            links: Mutex::default(),
            offer: Mutex::default(),
            session_change: watch::Sender::new(()),
            network_change: watch::Sender::new(()),
            status: watch::Sender::default(),
            wake_calls: Mutex::default(),
            wake_change: watch::Sender::new(()),
        });
        runtime.spawn(inner.clone().accept_loop());
        let ids: Vec<String> = lock(&inner.peers).keys().cloned().collect();
        for id in ids {
            inner.spawn_link(id, None);
        }
        let mdns = config.discovery.then(|| {
            let _context = runtime.enter();
            discovery::start(&inner)
        });
        Ok(Arc::new(Self {
            inner,
            runtime: Mutex::new(Some(runtime)),
            mdns: Mutex::new(mdns.flatten()),
        }))
    }

    pub fn device_id(&self) -> String {
        self.inner.id.clone()
    }

    /// The UDP port this device accepts connections on.
    pub fn listen_port(&self) -> u16 {
        self.inner.port
    }

    /// Shares the battery state with connected devices.
    pub fn set_status(&self, status: DeviceStatus) {
        self.inner.status.send_if_modified(|s| std::mem::replace(s, status) != status);
    }

    /// Creates a fresh single-use pairing code and cancels the previous one.
    pub fn show_code(&self, valid_for_ms: u64) -> Result<PairingCode, CoreError> {
        let inner = &self.inner;
        let addresses = if inner.bind_address.is_unspecified() {
            net::local_addresses()
        } else {
            vec![inner.bind_address]
        };
        if addresses.is_empty() {
            return Err(CoreError::NoNetwork);
        }
        let endpoints: Vec<_> = addresses.into_iter().map(|ip| (ip, inner.port)).collect();
        let offer = ActiveOffer::new(Duration::from_millis(valid_for_ms));
        let text = offer.encode(&inner.device, &inner.identity.sign_public, &endpoints);
        *lock(&inner.offer) = Some(offer);
        Ok(PairingCode { text, valid_for_ms })
    }

    pub fn hide_code(&self) {
        *lock(&self.inner.offer) = None;
    }

    /// Pairs with the device that shows `code`. Blocks for up to 15 seconds.
    pub fn pair(&self, code: String) -> Result<PeerRecord, CoreError> {
        let offer = ScannedOffer::parse(&code)?;
        if offer.sign_public == self.inner.identity.sign_public {
            return Err(CoreError::OwnCode);
        }
        let (done, result) = mpsc::channel();
        {
            let runtime = lock(&self.runtime);
            let inner = self.inner.clone();
            runtime.as_ref().ok_or(CoreError::Stopped)?.spawn(async move {
                let _ = done.send(inner.pair(offer).await);
            });
        }
        // The sender is dropped without a result when the node stops.
        result.recv().unwrap_or(Err(CoreError::Stopped))
    }

    /// Calls a paired device so that it rings, even if it is asleep. The caller
    /// must also advertise the returned Bluetooth data. A device that connects
    /// within 90 seconds still gets the call.
    pub fn wake(&self, device_id: String) -> Result<WakeCall, CoreError> {
        let inner = &self.inner;
        let peer = lock(&inner.peers).get(&device_id).cloned().ok_or(CoreError::NotPaired)?;
        let advertisement =
            wake::advertisement(&inner.identity, &peer).ok_or(CoreError::InvalidPeers)?;
        let connected = lock(&inner.sessions).contains_key(&device_id);
        lock(&inner.wake_calls).insert(device_id.clone(), Instant::now());
        inner.wake_change.send_replace(());
        if !connected && !peer.wake_macs.is_empty() {
            let runtime = lock(&self.runtime);
            runtime.as_ref().ok_or(CoreError::Stopped)?.spawn(wake::wake_on_lan(peer.wake_macs));
        }
        // It may just have become reachable.
        if let Some(link) = lock(&inner.links).get(&device_id) {
            link.found.notify_one();
        }
        Ok(WakeCall { connected, advertisement })
    }

    /// Forgets a device here and, if it is connected, on the other side.
    pub fn unpair(&self, device_id: String) {
        self.inner.forget(&device_id);
    }

    /// Call after joining a network: retries all missing devices at once.
    pub fn network_changed(&self) {
        self.inner.network_change.send_replace(());
    }

    /// Tells connected devices that this one is leaving and frees the network.
    pub fn stop(&self) {
        let Some(runtime) = lock(&self.runtime).take() else { return };
        *lock(&self.inner.offer) = None;
        if let Some(mdns) = lock(&self.mdns).take() {
            let _ = mdns.shutdown();
        }
        if let Some(endpoint) = lock(&self.inner.endpoint).take() {
            endpoint.close(CLOSE_SHUTDOWN, b"");
            runtime.block_on(async {
                let _ = timeout(Duration::from_millis(500), endpoint.wait_idle()).await;
            });
        }
        // The port is free only when every handle to the socket is gone. Wait
        // for that, so a node started right after this one gets the same port.
        runtime.shutdown_timeout(Duration::from_secs(2));
        lock(&self.inner.sessions).clear();
    }
}

impl Drop for Node {
    fn drop(&mut self) {
        self.stop();
    }
}

pub(crate) struct Inner {
    pub(crate) id: String,
    pub(crate) identity: Identity,
    device: DeviceInfo,
    wake_macs: Vec<Vec<u8>>,
    bind_address: Ipv4Addr,
    pub(crate) port: u16,
    /// Taken when the node stops.
    endpoint: Mutex<Option<Endpoint>>,
    listener: Arc<dyn NodeListener>,
    pub(crate) tasks: Handle,
    // Lock order: peers, then sessions, then links. Events are sent unlocked.
    peers: Mutex<HashMap<String, PeerRecord>>,
    sessions: Mutex<HashMap<String, Connection>>,
    links: Mutex<HashMap<String, Link>>,
    offer: Mutex<Option<ActiveOffer>>,
    session_change: watch::Sender<()>,
    network_change: watch::Sender<()>,
    status: watch::Sender<DeviceStatus>,
    /// Wake-up calls that have not been delivered yet.
    wake_calls: Mutex<HashMap<String, Instant>>,
    wake_change: watch::Sender<()>,
}

/// The task that keeps one device connected.
struct Link {
    task: AbortHandle,
    /// Discovery has seen the device: try again now.
    found: Arc<Notify>,
}

/// An authenticated connection to a paired device.
struct Established {
    device_id: String,
    connection: Connection,
    // Closing it ends the session.
    send: SendStream,
    receive: RecvStream,
}

enum DialError {
    NotPaired,
    Failed,
}

impl Inner {
    fn emit(&self, event: NodeEvent) {
        self.listener.on_event(event);
    }

    fn hello(&self) -> proto::Hello {
        proto::Hello {
            protocol_version: PROTOCOL_VERSION,
            device_name: clean_text(&self.device.name),
            kind: self.device.kind.to_proto(),
            model: clean_text(&self.device.model),
            app_version: clean_text(&self.device.app_version),
            listen_port: self.port.into(),
            wake_macs: self.wake_macs.clone(),
        }
    }

    /// Exactly one side of each pair reconnects, so two sessions never race.
    /// Mobile devices call the PC; between equals the lower id calls.
    fn is_dialer(&self, peer: &PeerRecord) -> bool {
        match (self.device.kind == DeviceKind::Pc, peer.kind == DeviceKind::Pc) {
            (false, true) => true,
            (true, false) => false,
            _ => self.id < peer.device_id,
        }
    }

    // ---- Accepting -------------------------------------------------------

    async fn accept_loop(self: Arc<Self>) {
        let greetings = Arc::new(Semaphore::new(MAX_GREETINGS));
        let Some(endpoint) = lock(&self.endpoint).clone() else { return };
        while let Some(incoming) = endpoint.accept().await {
            let Ok(permit) = greetings.clone().try_acquire_owned() else {
                incoming.refuse();
                continue;
            };
            let inner = self.clone();
            self.tasks.spawn(async move {
                let greeted = timeout(GREETING_TIMEOUT, inner.greet(incoming)).await;
                drop(permit);
                if let Ok(Some(session)) = greeted {
                    inner.run_session(session).await;
                }
            });
        }
    }

    async fn greet(self: &Arc<Self>, incoming: Incoming) -> Option<Established> {
        let connection = incoming.await.ok()?;
        let key = tls::peer_key(&connection)?;
        let id = device_id(&key);
        let (mut send, mut receive) = connection.accept_bi().await.ok()?;
        match wire::receive(&mut receive).await.ok()? {
            Some(Body::Hello(hello)) => {
                if !self.update_peer(&id, &hello, connection.remote_address().ip()) {
                    connection.close(CLOSE_NOT_PAIRED, b"");
                    return None;
                }
                wire::send(&mut send, Body::Hello(self.hello())).await.ok()?;
            }
            Some(Body::PairRequest(request)) => {
                match self.accept_pairing(&connection, key, request) {
                    Ok(peer) => {
                        let accepted = proto::PairAccepted {
                            hello: Some(self.hello()),
                            kx_public_key: self.identity.kx_public.to_vec(),
                        };
                        self.save_paired(peer);
                        let sent = respond(&mut send, pair_response::Result::Accepted(accepted)).await;
                        self.spawn_link(id.clone(), None);
                        sent.ok()?;
                    }
                    Err(reason) => {
                        let rejected = pair_response::Result::Rejected(reason as i32);
                        respond(&mut send, rejected).await.ok()?;
                        // The other side closes once it has read the answer.
                        connection.closed().await;
                        return None;
                    }
                }
            }
            _ => {
                connection.close(CLOSE_PROTOCOL, b"");
                return None;
            }
        }
        Some(Established { device_id: id, connection, send, receive })
    }

    fn accept_pairing(
        &self,
        connection: &Connection,
        scanner_public: [u8; 32],
        request: proto::PairRequest,
    ) -> Result<PeerRecord, proto::PairRejection> {
        let bad_request = proto::PairRejection::BadProof;
        let hello = request.hello.ok_or(bad_request)?;
        if request.kx_public_key.len() != 32 {
            return Err(bad_request);
        }
        let binding = ProofBinding {
            channel: channel_binding(connection).ok_or(bad_request)?,
            scanner_public,
            shower_public: self.identity.sign_public,
        };
        let refused = {
            let mut slot = lock(&self.offer);
            let offer = slot.as_mut().ok_or(proto::PairRejection::NoOffer)?;
            match offer.check(&request.proof, &binding) {
                OfferCheck::Accepted => {
                    *slot = None;
                    None
                }
                OfferCheck::Refused { reason, close_offer } => {
                    if close_offer {
                        *slot = None;
                    }
                    Some((reason, close_offer))
                }
            }
        };
        if let Some((reason, closed)) = refused {
            if closed {
                self.emit(NodeEvent::CodeClosed);
            }
            return Err(reason);
        }
        let address = connection.remote_address().ip();
        Ok(new_peer(scanner_public, &hello, request.kx_public_key, address))
    }

    // ---- Pairing by scanning ---------------------------------------------

    async fn pair(self: Arc<Self>, offer: ScannedOffer) -> Result<PeerRecord, CoreError> {
        let connection =
            self.connect_any(&offer.endpoints, offer.sign_public).await.ok_or(CoreError::Unreachable)?;
        let greeting = self.request_pairing(&connection, &offer);
        let (peer, session) = match timeout(GREETING_TIMEOUT, greeting).await {
            Ok(Ok(paired)) => paired,
            failed => {
                connection.close(CLOSE_SHUTDOWN, b"");
                return Err(failed.map_or(CoreError::ConnectionLost, |r| r.err().unwrap()));
            }
        };
        self.save_paired(peer.clone());
        self.spawn_link(peer.device_id.clone(), Some(session));
        Ok(peer)
    }

    async fn request_pairing(
        &self,
        connection: &Connection,
        offer: &ScannedOffer,
    ) -> Result<(PeerRecord, Established), CoreError> {
        let lost = CoreError::ConnectionLost;
        let binding = ProofBinding {
            channel: channel_binding(connection).ok_or(lost.clone())?,
            scanner_public: self.identity.sign_public,
            shower_public: offer.sign_public,
        };
        let request = proto::PairRequest {
            hello: Some(self.hello()),
            kx_public_key: self.identity.kx_public.to_vec(),
            proof: make_proof(&offer.secret, &binding).as_bytes().to_vec(),
        };
        let (mut send, mut receive) = connection.open_bi().await.map_err(|_| lost.clone())?;
        wire::send(&mut send, Body::PairRequest(request)).await.map_err(|_| lost.clone())?;
        let response = wire::receive(&mut receive).await.map_err(|_| lost.clone())?;
        let Some(Body::PairResponse(proto::PairResponse { result: Some(result) })) = response else {
            return Err(lost);
        };
        let accepted = match result {
            pair_response::Result::Accepted(accepted) => accepted,
            pair_response::Result::Rejected(reason) => {
                return Err(match proto::PairRejection::try_from(reason) {
                    Ok(proto::PairRejection::Expired | proto::PairRejection::NoOffer) => {
                        CoreError::CodeExpired
                    }
                    _ => CoreError::Rejected,
                });
            }
        };
        let hello = accepted.hello.ok_or(lost.clone())?;
        if accepted.kx_public_key.len() != 32 {
            return Err(lost);
        }
        let address = connection.remote_address().ip();
        let peer = new_peer(offer.sign_public, &hello, accepted.kx_public_key, address);
        let session = Established {
            device_id: peer.device_id.clone(),
            connection: connection.clone(),
            send,
            receive,
        };
        Ok((peer, session))
    }

    // ---- Connecting and staying connected ----------------------------------

    /// Tries all addresses at once; only the device owning `key` can answer.
    async fn connect_any(&self, endpoints: &[SocketAddr], key: [u8; 32]) -> Option<Connection> {
        let endpoint = lock(&self.endpoint).clone()?;
        let config = tls::client_config(&self.identity, key).ok()?;
        let mut attempts = JoinSet::new();
        for address in endpoints {
            if let Ok(connecting) =
                endpoint.connect_with(config.clone(), *address, tls::SERVER_NAME)
            {
                attempts.spawn(connecting);
            }
        }
        timeout(CONNECT_TIMEOUT, async {
            while let Some(attempt) = attempts.join_next().await {
                if let Ok(Ok(connection)) = attempt {
                    return Some(connection);
                }
            }
            None
        })
        .await
        .ok()
        .flatten()
    }

    /// Replaces the task that keeps the link to one device alive.
    fn spawn_link(self: &Arc<Self>, id: String, first: Option<Established>) {
        let found = Arc::new(Notify::new());
        let task = self.tasks.spawn(self.clone().keep_linked(id.clone(), first, found.clone()));
        if let Some(old) = lock(&self.links).insert(id, Link { task: task.abort_handle(), found }) {
            old.task.abort();
        }
    }

    async fn keep_linked(self: Arc<Self>, id: String, first: Option<Established>, found: Arc<Notify>) {
        if let Some(session) = first {
            self.run_session(session).await;
        }
        let mut session_change = self.session_change.subscribe();
        let mut network_change = self.network_change.subscribe();
        let mut backoff = MIN_BACKOFF;
        loop {
            while lock(&self.sessions).contains_key(&id) {
                if session_change.changed().await.is_err() {
                    return;
                }
            }
            let Some(peer) = lock(&self.peers).get(&id).cloned() else { return };
            if !self.is_dialer(&peer) {
                return;
            }
            match timeout(CONNECT_TIMEOUT + GREETING_TIMEOUT, self.dial(&peer)).await {
                Ok(Ok(session)) => {
                    let started = Instant::now();
                    self.run_session(session).await;
                    if started.elapsed() >= STABLE_SESSION {
                        backoff = MIN_BACKOFF;
                    }
                }
                Ok(Err(DialError::NotPaired)) => {
                    self.forget(&id);
                    return;
                }
                Ok(Err(DialError::Failed)) | Err(_) => {}
            }
            tokio::select! {
                () = sleep(backoff) => backoff = (backoff * 2).min(MAX_BACKOFF),
                _ = network_change.changed() => backoff = MIN_BACKOFF,
                () = found.notified() => backoff = MIN_BACKOFF,
            }
        }
    }

    async fn dial(&self, peer: &PeerRecord) -> Result<Established, DialError> {
        let endpoints: Vec<SocketAddr> = peer.endpoints.iter().filter_map(|e| e.parse().ok()).collect();
        let key = peer.sign_key().map_err(|_| DialError::Failed)?;
        let connection = self.connect_any(&endpoints, key).await.ok_or(DialError::Failed)?;
        let greeting = async {
            let (mut send, mut receive) = connection.open_bi().await.ok()?;
            wire::send(&mut send, Body::Hello(self.hello())).await.ok()?;
            match wire::receive(&mut receive).await.ok()? {
                Some(Body::Hello(hello)) => Some((hello, send, receive)),
                _ => None,
            }
        };
        let Some((hello, send, receive)) = greeting.await else {
            let refused = closed_with(&connection, CLOSE_NOT_PAIRED);
            connection.close(CLOSE_PROTOCOL, b"");
            return Err(if refused { DialError::NotPaired } else { DialError::Failed });
        };
        self.update_peer(&peer.device_id, &hello, connection.remote_address().ip());
        Ok(Established { device_id: peer.device_id.clone(), connection, send, receive })
    }

    async fn run_session(self: &Arc<Self>, session: Established) {
        let Established { device_id: id, connection, mut send, mut receive } = session;
        if !self.register(&id, &connection) {
            connection.close(CLOSE_NOT_PAIRED, b"");
            return;
        }
        self.emit(NodeEvent::SessionUp {
            device_id: id.clone(),
            address: connection.remote_address().to_string(),
        });

        // Messages from newer versions are read and ignored.
        let ended = async {
            while let Ok(message) = wire::receive(&mut receive).await {
                match message {
                    Some(Body::Status(status)) => {
                        let battery_percent = status.battery_percent.map(|p| p.min(100) as u8);
                        let status = DeviceStatus { battery_percent, charging: status.charging };
                        self.emit(NodeEvent::Status { device_id: id.clone(), status });
                    }
                    Some(Body::WakeUp(_)) => self.emit(NodeEvent::WakeUp { device_id: id.clone() }),
                    _ => {}
                }
            }
        };
        tokio::pin!(ended);
        let mut latency = tokio::time::interval(LATENCY_INTERVAL);
        let mut status = self.status.subscribe();
        status.mark_changed();
        let mut wake_change = self.wake_change.subscribe();
        wake_change.mark_changed();
        loop {
            tokio::select! {
                () = &mut ended => break,
                Ok(()) = wake_change.changed() => {
                    if self.take_wake_call(&id)
                        && wire::send(&mut send, Body::WakeUp(proto::WakeUp {})).await.is_err()
                    {
                        break;
                    }
                }
                Ok(()) = status.changed() => {
                    let DeviceStatus { battery_percent, charging } = *status.borrow_and_update();
                    let battery_percent = battery_percent.map(Into::into);
                    let message = Body::Status(proto::DeviceStatus { battery_percent, charging });
                    if wire::send(&mut send, message).await.is_err() {
                        break;
                    }
                }
                _ = latency.tick() => self.emit(NodeEvent::Latency {
                    device_id: id.clone(),
                    rtt_ms: connection.rtt().as_millis().try_into().unwrap_or(u32::MAX),
                }),
            }
        }

        if closed_with(&connection, CLOSE_NOT_PAIRED) {
            self.forget(&id);
            return;
        }
        let reason = match connection.close_reason() {
            Some(ConnectionError::ApplicationClosed(_)) => DisconnectReason::ClosedByPeer,
            _ => DisconnectReason::Lost,
        };
        connection.close(CLOSE_PROTOCOL, b"");
        if self.unregister(&id, &connection) {
            self.emit(NodeEvent::SessionDown { device_id: id.clone(), reason });
        }
    }

    // ---- Registry ----------------------------------------------------------

    fn take_wake_call(&self, id: &str) -> bool {
        let called = lock(&self.wake_calls).remove(id);
        called.is_some_and(|at| at.elapsed() < WAKE_CALL_LIFETIME)
    }

    pub(crate) fn key_of(&self, id: &str) -> Option<[u8; 32]> {
        lock(&self.peers).get(id)?.sign_key().ok()
    }

    /// Discovery saw a device at `address`. Only a hint: connecting checks its key.
    pub(crate) fn peer_found(&self, id: &str, address: SocketAddr) {
        let updated = {
            let mut peers = lock(&self.peers);
            let Some(peer) = peers.get_mut(id) else { return };
            if lock(&self.sessions).contains_key(id) {
                return;
            }
            add_endpoint(peer, address).then(|| peer.clone())
        };
        if let Some(peer) = updated {
            self.emit(NodeEvent::PeerUpdated { peer });
        }
        if let Some(link) = lock(&self.links).get(id) {
            link.found.notify_one();
        }
    }

    /// Makes this the only session of a device. Fails if it was just unpaired.
    fn register(&self, id: &str, connection: &Connection) -> bool {
        let old = {
            let peers = lock(&self.peers);
            if !peers.contains_key(id) {
                return false;
            }
            lock(&self.sessions).insert(id.to_owned(), connection.clone())
        };
        if let Some(old) = old {
            old.close(CLOSE_REPLACED, b"");
        }
        self.session_change.send_replace(());
        true
    }

    /// Returns false when a newer session has already taken over.
    fn unregister(&self, id: &str, connection: &Connection) -> bool {
        let current = {
            let mut sessions = lock(&self.sessions);
            let current =
                sessions.get(id).is_some_and(|c| c.stable_id() == connection.stable_id());
            if current {
                sessions.remove(id);
            }
            current
        };
        self.session_change.send_replace(());
        current
    }

    fn save_paired(&self, peer: PeerRecord) {
        lock(&self.peers).insert(peer.device_id.clone(), peer.clone());
        self.emit(NodeEvent::Paired { peer });
    }

    /// Refreshes what we know about a paired device. False if it is not paired.
    fn update_peer(&self, id: &str, hello: &proto::Hello, address: IpAddr) -> bool {
        let updated = {
            let mut peers = lock(&self.peers);
            let Some(peer) = peers.get_mut(id) else { return false };
            let before = peer.clone();
            describe(peer, hello, address);
            (*peer != before).then(|| peer.clone())
        };
        if let Some(peer) = updated {
            self.emit(NodeEvent::PeerUpdated { peer });
        }
        true
    }

    fn forget(&self, id: &str) {
        let removed = lock(&self.peers).remove(id).is_some();
        let session = lock(&self.sessions).remove(id);
        if let Some(connection) = session {
            connection.close(CLOSE_NOT_PAIRED, b"");
        }
        self.session_change.send_replace(());
        if removed {
            self.emit(NodeEvent::PeerRemoved { device_id: id.to_owned() });
        }
        // Last, because the link task itself may be running this function.
        if let Some(link) = lock(&self.links).remove(id) {
            link.task.abort();
        }
    }
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

fn network_error(error: impl std::fmt::Display) -> CoreError {
    CoreError::Network { reason: error.to_string() }
}

async fn respond(send: &mut SendStream, result: pair_response::Result) -> Result<(), wire::WireError> {
    wire::send(send, Body::PairResponse(proto::PairResponse { result: Some(result) })).await
}

fn channel_binding(connection: &Connection) -> Option<[u8; 32]> {
    let mut binding = [0u8; 32];
    connection.export_keying_material(&mut binding, b"EcoLink v1 pairing", b"").ok()?;
    Some(binding)
}

fn closed_with(connection: &Connection, code: VarInt) -> bool {
    matches!(
        connection.close_reason(),
        Some(ConnectionError::ApplicationClosed(close)) if close.error_code == code
    )
}

fn new_peer(key: [u8; 32], hello: &proto::Hello, kx_public_key: Vec<u8>, address: IpAddr) -> PeerRecord {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
    let mut peer = PeerRecord {
        device_id: device_id(&key),
        name: String::new(),
        kind: DeviceKind::Phone,
        model: String::new(),
        sign_public_key: key.to_vec(),
        kx_public_key,
        endpoints: Vec::new(),
        paired_at_ms: now.as_millis().try_into().unwrap_or(0),
        wake_macs: Vec::new(),
    };
    describe(&mut peer, hello, address);
    peer
}

fn describe(peer: &mut PeerRecord, hello: &proto::Hello, address: IpAddr) {
    peer.name = clean_text(&hello.device_name);
    peer.kind = DeviceKind::from_proto(hello.kind);
    peer.model = clean_text(&hello.model);
    peer.wake_macs = wake::clean_macs(&hello.wake_macs);
    if let Some(port) = u16::try_from(hello.listen_port).ok().filter(|p| *p != 0) {
        add_endpoint(peer, SocketAddr::new(address, port));
    }
}

/// Puts an address first. Returns false if it already was.
fn add_endpoint(peer: &mut PeerRecord, address: SocketAddr) -> bool {
    let endpoint = address.to_string();
    if peer.endpoints.first() == Some(&endpoint) {
        return false;
    }
    peer.endpoints.retain(|e| *e != endpoint);
    peer.endpoints.insert(0, endpoint);
    peer.endpoints.truncate(MAX_ENDPOINTS);
    true
}
