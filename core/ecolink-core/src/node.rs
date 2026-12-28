//! One running EcoLink device: accepts and opens sessions, pairs, reconnects.

use std::collections::{HashMap, HashSet, VecDeque};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, mpsc};
use std::thread::ThreadId;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use quinn::{Connection, ConnectionError, Endpoint, EndpointConfig, Incoming, RecvStream, SendStream, VarInt};
use tokio::runtime::{Handle, Runtime};
use tokio::sync::{Mutex as AsyncMutex, Notify, OwnedMutexGuard, mpsc as queue, oneshot, watch};
use tokio::task::{AbortHandle, JoinSet};
use tokio::time::{sleep, timeout};

use crate::identity::{Identity, device_id, random_bytes};
use crate::model::clean_text;
use crate::pairing::{ActiveOffer, OfferCheck, ProofBinding, ScannedOffer, make_proof};
use crate::proto::{self, envelope::Body, pair_response};
use crate::browse::{self, FileProvider};
use crate::media::{self, IncomingStreams, MediaReceiver, MediaSender, StreamKind};
use crate::proto::app_message::FeatureMessage;
use crate::proto::browse_request::Request;
use crate::proto::browse_response::Response;
use crate::proto::stream_control::StreamAction;
use crate::proto::stream_header::Content;
use crate::proto::{DeviceStatus, FolderPage, StreamInfo};
use crate::radio::{self, Radio, RadioChannel, RadioLink, is_bluetooth, is_radio, is_relay, is_virtual, without_live};
use crate::transfer::{self, FileSource, Transfer, Transfers, Wish};
use crate::{
    CoreError, DeviceInfo, DeviceKind, PairingCode, PeerRecord, WakeCall, discovery, net, relay, tls, wake, wire,
};

const PROTOCOL_VERSION: u32 = 1;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(6);
const GREETING_TIMEOUT: Duration = Duration::from_secs(8);
/// How long the direct way is tried alone, before another device helps out.
const HEAD_START: Duration = Duration::from_secs(1);
/// How long the messages of a new session wait for those of the old one. A way that
/// still works needs only a few round trips.
const ORDER_TIMEOUT: Duration = Duration::from_millis(500);
/// How long an old session may take to deliver its last messages.
const HANDOVER: Duration = Duration::from_secs(2);
/// For a greeting, while others have to wait for it.
const GATE_TIMEOUT: Duration = Duration::from_secs(5);
const MIN_BACKOFF: Duration = Duration::from_secs(1);
const MAX_BACKOFF: Duration = Duration::from_secs(60);
/// While the way leads through another device.
const MAX_DETOUR_BACKOFF: Duration = Duration::from_secs(10);
/// Between two comparisons of ways.
const COMPARE_INTERVAL: Duration = Duration::from_secs(20);
/// Round trips per way. The shortest one counts.
const PROBES: usize = 5;
/// How often to ask a device whose user has disconnected this one.
const PAUSED_RETRY: Duration = Duration::from_secs(15);
/// A session shorter than this does not reset the reconnect delay.
pub(crate) const STABLE_SESSION: Duration = Duration::from_secs(10);
/// Reading a large folder or a video thumbnail can take a while.
const ANSWER_TIMEOUT: Duration = Duration::from_secs(20);
/// How long the side that is usually called waits before it calls itself.
const PATIENCE: Duration = Duration::from_secs(4);
const LATENCY_INTERVAL: Duration = Duration::from_secs(3);
/// Without an answer a session ends, also if the device can still be heard.
const MAX_SILENCE: Duration = Duration::from_secs(30);
/// Longer than two keep-alives: a session without any sign of life since then may be dead.
const SILENCE: Duration = Duration::from_secs(10);
/// Connections that have not yet proved they belong to a paired device. Many devices may
/// come back at the same time, each over all addresses it knows.
const MAX_GREETINGS: usize = 64;
/// All devices behind the hotspot of another one can have the same address.
const MAX_GREETINGS_OF_ONE: usize = 24;
pub(crate) const MAX_ENDPOINTS: usize = 4;
/// A woken device needs some time to connect; later calls would only surprise.
const WAKE_CALL_LIFETIME: Duration = Duration::from_secs(90);

/// QUIC application close codes. Part of the protocol: never renumber.
const CLOSE_SHUTDOWN: VarInt = VarInt::from_u32(0);
const CLOSE_NOT_PAIRED: VarInt = VarInt::from_u32(1);
const CLOSE_REPLACED: VarInt = VarInt::from_u32(2);
const CLOSE_PROTOCOL: VarInt = VarInt::from_u32(3);
/// The user has disconnected the two devices for now.
const CLOSE_PAUSED: VarInt = VarInt::from_u32(4);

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
    /// What this device can do for others, so they can hide the rest: `files`,
    /// `browse`, `clipboard`, `notifications`, `player`, `calls`, `dialer`, `sms`,
    /// `calls_off` (a phone whose user has not allowed calls yet),
    /// `screen`, `camera`, `system_audio`, `microphone`, `speaker`, `input`,
    /// `viewer` (shows screens and cameras), `apps` (can list and open its apps),
    /// `links`, `sound_settings`, `do_not_disturb`, `ping`, `capture` (takes photos for
    /// others), and on a PC `commands` and `touchpad`.
    pub features: Vec<String>,
    /// Received files are saved here. `None`: files are refused.
    pub receive_folder: Option<String>,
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
    /// The address is "bluetooth" without a network, "relay:<id>" through another device,
    /// and "bluetooth:<id>" if that way includes Bluetooth. Comes again for a new way.
    SessionUp { device_id: String, address: String, features: Vec<String> },
    SessionDown { device_id: String, reason: DisconnectReason },
    Latency { device_id: String, rtt_ms: u32 },
    Status { device_id: String, status: DeviceStatus },
    /// The user calls this device from another one: ring.
    WakeUp { device_id: String },
    Message { device_id: String, message: FeatureMessage },
    /// Progress or a new state of a file transfer in either direction.
    Transfer { transfer: Transfer },
    /// Another device asks to start, stop or change a live stream.
    StreamControl { device_id: String, kind: StreamKind, action: StreamAction },
    /// A live stream arrives. Get it with `Node::take_stream`.
    StreamStarted { device_id: String, stream_id: u64, kind: StreamKind, info: StreamInfo },
    StreamEnded { device_id: String, stream_id: u64, kind: StreamKind },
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

        let (endpoint, socket) = {
            let _context = runtime.enter();
            let socket = UdpSocket::bind((bind_address, config.listen_port))
                .or_else(|_| UdpSocket::bind((bind_address, 0)))
                .map_err(network_error)?;
            let handle = socket.try_clone().map_err(network_error)?;
            let endpoint = Endpoint::new(
                EndpointConfig::default(),
                Some(tls::server_config(&identity)?),
                socket,
                Arc::new(quinn::TokioRuntime),
            )
            .map_err(network_error)?;
            (endpoint, handle)
        };
        // Outgoing sessions have a port of their own. Behind the hotspot of another device,
        // that one would otherwise lend its own EcoLink port to this device, and the packets
        // for it would arrive here.
        let (dialing_endpoint, dialing_socket) = {
            let _context = runtime.enter();
            let socket = UdpSocket::bind((bind_address, 0)).map_err(network_error)?;
            let handle = socket.try_clone().map_err(network_error)?;
            let endpoint = Endpoint::new(EndpointConfig::default(), None, socket, Arc::new(quinn::TokioRuntime))
                .map_err(network_error)?;
            (endpoint, handle)
        };

        let radio = Arc::new(Radio::default());
        let radio_endpoint = {
            let _context = runtime.enter();
            Endpoint::new_with_abstract_socket(
                EndpointConfig::default(),
                Some(tls::server_config(&identity)?),
                radio.clone(),
                Arc::new(quinn::TokioRuntime),
            )
            .map_err(network_error)?
        };

        let (events, event_thread) = deliver_events(listener).map_err(network_error)?;
        let accepting = [endpoint.clone(), radio_endpoint.clone()];
        let inner = Arc::new(Inner {
            id: device_id(&identity.sign_public),
            port: endpoint.local_addr().map_err(network_error)?.port(),
            identity,
            device: config.device,
            wake_macs: wake::clean_macs(&config.wake_macs),
            features: config.features,
            receive_folder: config.receive_folder.map(PathBuf::from),
            transfers: Transfers::default(),
            file_provider: Mutex::default(),
            incoming_streams: IncomingStreams::default(),
            bind_address,
            started: SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |t| t.as_millis() as u64),
            endpoint: Mutex::new(Some(endpoint)),
            dialing_endpoint: Mutex::new(Some(dialing_endpoint)),
            sockets: Mutex::new((None, vec![socket, dialing_socket])),
            radio,
            channels: Mutex::default(),
            radio_endpoint: Mutex::new(Some(radio_endpoint)),
            events,
            event_thread,
            attempts: AtomicU64::new(1),
            gates: Mutex::default(),
            helped: Mutex::default(),
            tasks: runtime.handle().clone(),
            peers: Mutex::new(peers.into_iter().map(|p| (p.device_id.clone(), p)).collect()),
            sessions: Mutex::default(),
            links: Mutex::default(),
            offer: Mutex::default(),
            session_change: watch::Sender::new(()),
            network_change: watch::Sender::new(()),
            status: watch::Sender::default(),
            wake_calls: Mutex::default(),
            introductions: Mutex::default(),
            paused: Mutex::default(),
            introduces: AtomicBool::new(true),
            wake_change: watch::Sender::new(()),
        });
        for endpoint in accepting {
            runtime.spawn(inner.clone().accept_loop(endpoint));
        }
        if let Some(folder) = &inner.receive_folder {
            runtime.spawn(transfer::clean_staging(folder.clone()));
        }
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

    /// Shares the battery state with connected devices. Its features replace those of the
    /// configuration. Without `files` this device also refuses incoming files.
    pub fn set_status(&self, status: DeviceStatus) {
        self.inner.status.send_if_modified(|current| {
            let changed = *current != status;
            *current = status;
            changed
        });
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
        let inner = self.inner.clone();
        self.run(inner.pair(offer))?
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

    /// Only for a PC: whether it introduces its devices to each other, so that
    /// they connect directly. On by default. Devices that already know each other
    /// stay connected when it is turned off.
    pub fn set_introductions(&self, enabled: bool) {
        let was_enabled = self.inner.introduces.swap(enabled, Ordering::Relaxed);
        if enabled && !was_enabled {
            let connected: Vec<String> = lock(&self.inner.sessions).keys().cloned().collect();
            for id in connected {
                self.inner.introduce(&id);
            }
        }
    }

    /// Forgets a device here and, if it is connected, on the other side.
    pub fn unpair(&self, device_id: String) {
        self.inner.forget(&device_id);
    }

    /// Ends the connection to a paired device and keeps it off until this is called
    /// with false. The app remembers it: call it again after every start.
    pub fn set_paused(&self, device_id: String, paused: bool) {
        self.inner.set_paused(&device_id, paused);
    }

    /// Call after joining a network: retries all missing devices at once.
    /// Sessions through a network that is gone end at once instead of timing out, so
    /// that the new network or Bluetooth can take over.
    pub fn network_changed(&self) {
        self.inner.network_changed();
    }

    /// Only for Android: the handle of the network to use (`Network.getNetworkHandle`).
    /// Needed for a Wi-Fi that is not the default network, such as the hotspot of
    /// another device without internet. `None` leaves the choice to the system, which
    /// is necessary while this device itself is the hotspot.
    pub fn use_network(&self, handle: Option<u64>) -> Result<(), CoreError> {
        let mut sockets = lock(&self.inner.sockets);
        if sockets.0 == handle {
            return Ok(());
        }
        for socket in &sockets.1 {
            net::use_network(socket, handle).map_err(network_error)?;
        }
        sockets.0 = handle;
        drop(sockets);
        self.inner.network_changed();
        Ok(())
    }

    /// Uses an open Bluetooth stream to a paired device, with the platform as the
    /// carrier. The session shows the address `bluetooth`, offers no live streams,
    /// and large files wait for the network. One over the network always wins.
    pub fn open_radio(&self, channel: Arc<dyn RadioChannel>) -> Result<Arc<RadioLink>, CoreError> {
        self.require_running()?;
        self.inner.open_radio(channel).map_err(network_error)
    }

    /// Sends a message to a connected device. Messages arrive in order, except
    /// large ones with pictures.
    pub fn send(&self, device_id: String, message: FeatureMessage) -> Result<(), CoreError> {
        let message = proto::AppMessage { feature_message: Some(message) };
        if prost::Message::encoded_len(&message) + 64 <= wire::MAX_CONTROL_FRAME {
            return self.inner.send_control(&device_id, Body::App(message));
        }
        if prost::Message::encoded_len(&message) + 64 > wire::MAX_LARGE_FRAME {
            return Err(CoreError::TooLarge);
        }
        let mut connection = self.inner.connection(&device_id)?;
        let inner = self.inner.clone();
        self.spawn(async move {
            let header = proto::StreamHeader { content: Some(Content::Message(message)) };
            while send_large(&connection, &header).await.is_none() && inner.was_replaced(&device_id, &connection) {
                // Once more over the new way.
                let next = timeout(HANDOVER, inner.next_connection(&device_id, &connection, false)).await;
                let Ok(Some(next)) = next else { return };
                connection = next;
            }
        })
    }

    /// Queues a file for a paired device and returns the transfer id. If the
    /// device is not connected, the transfer waits for it.
    pub fn send_file(&self, device_id: String, source: FileSource) -> Result<String, CoreError> {
        self.require_running()?;
        if !lock(&self.inner.peers).contains_key(&device_id) {
            return Err(CoreError::NotPaired);
        }
        transfer::send_file(&self.inner, device_id, source)
    }

    /// Stops a transfer in either direction for good.
    pub fn cancel_transfer(&self, transfer_id: String) {
        transfer::cancel(&self.inner, &transfer_id);
    }

    /// Pauses an outgoing transfer.
    pub fn pause_transfer(&self, transfer_id: String) {
        self.inner.transfers.wish(&transfer_id, Wish::Pause);
    }

    pub fn resume_transfer(&self, transfer_id: String) {
        self.inner.transfers.wish(&transfer_id, Wish::Run);
    }

    /// Lets paired devices look through files of this device.
    pub fn set_file_provider(&self, provider: Option<Arc<dyn FileProvider>>) {
        *lock(&self.inner.file_provider) = provider;
    }

    /// Lists a folder of another device; "" is the top level. Blocks.
    pub fn browse_folder(
        &self,
        device_id: String,
        folder: String,
        offset: u32,
        limit: u32,
    ) -> Result<FolderPage, CoreError> {
        let request = Request::List(proto::ListFolder { folder, offset, limit });
        match self.ask(&device_id, request)? {
            Response::Page(page) => Ok(page),
            _ => Err(CoreError::File { reason: "unsupported".into() }),
        }
    }

    /// A small JPEG or PNG of a file on another device. Blocks.
    pub fn thumbnail(&self, device_id: String, file_id: String, size: u32) -> Result<Vec<u8>, CoreError> {
        let request = Request::Thumbnail(proto::ThumbnailRequest { id: file_id, size });
        match self.ask(&device_id, request)? {
            Response::Data(data) => Ok(data),
            _ => Err(CoreError::File { reason: "unsupported".into() }),
        }
    }

    /// Asks another device to send a file, which arrives as a normal transfer. Blocks.
    pub fn fetch_file(&self, device_id: String, file_id: String) -> Result<(), CoreError> {
        self.ask(&device_id, Request::Fetch(file_id)).map(|_| ())
    }

    /// Reads a part of a file on another device, at most 1 MB. It is shorter only at the end of the file. Blocks.
    pub fn read_file(
        &self,
        device_id: String,
        file_id: String,
        offset: u64,
        length: u32,
    ) -> Result<Vec<u8>, CoreError> {
        match self.ask(&device_id, Request::Read(proto::ReadRange { id: file_id, offset, length }))? {
            Response::Data(data) => Ok(data),
            _ => Err(CoreError::File { reason: "unsupported".into() }),
        }
    }

    /// Deletes a file on another device. Blocks.
    pub fn delete_file(&self, device_id: String, file_id: String) -> Result<(), CoreError> {
        self.ask(&device_id, Request::Delete(file_id)).map(|_| ())
    }

    /// Asks another device to start, stop or change a live stream.
    pub fn control_stream(
        &self,
        device_id: String,
        kind: StreamKind,
        action: StreamAction,
    ) -> Result<(), CoreError> {
        self.inner.network_connection(&device_id)?;
        let control = proto::StreamControl { kind: kind.to_proto(), stream_action: Some(action) };
        self.inner.send_control(&device_id, Body::Stream(control))
    }

    /// Starts sending a live stream. Blocks shortly. Over Bluetooth only sound as `audio/opus`
    /// works; for everything else the device is then not connected.
    pub fn open_stream(
        &self,
        device_id: String,
        kind: StreamKind,
        info: StreamInfo,
    ) -> Result<Arc<MediaSender>, CoreError> {
        let connection = if kind.fits_bluetooth(&info) {
            self.inner.connection(&device_id)?
        } else {
            self.inner.network_connection(&device_id)?
        };
        let inner = self.inner.clone();
        self.run(async move { media::open(inner, device_id, connection, kind, info).await })?
            .ok_or(CoreError::ConnectionLost)
    }

    /// The stream announced by `NodeEvent::StreamStarted`. Works once per stream.
    pub fn take_stream(&self, stream_id: u64) -> Option<Arc<MediaReceiver>> {
        self.inner.incoming_streams.take(stream_id)
    }

    /// Tells connected devices that this one is leaving and frees the network.
    pub fn stop(&self) {
        let Some(runtime) = lock(&self.runtime).take() else { return };
        *lock(&self.inner.offer) = None;
        // Taken out first: a lock in the condition of `if let` is held through its
        // body, and reconnecting tasks that wait for it would block the runtime.
        let mdns = lock(&self.mdns).take();
        if let Some(mdns) = mdns {
            let _ = mdns.shutdown();
        }
        let endpoints = [
            lock(&self.inner.endpoint).take(),
            lock(&self.inner.dialing_endpoint).take(),
            lock(&self.inner.radio_endpoint).take(),
        ];
        for endpoint in endpoints.iter().flatten() {
            endpoint.close(CLOSE_SHUTDOWN, b"");
        }
        runtime.block_on(async {
            let idle = async {
                for endpoint in endpoints.iter().flatten() {
                    endpoint.wait_idle().await;
                }
            };
            let _ = timeout(Duration::from_millis(500), idle).await;
        });
        drop(endpoints);
        lock(&self.inner.sockets).1.clear();
        self.inner.radio.remove_all();
        // The port is free only when every handle to the socket is gone. Wait
        // for that, so a node started right after this one gets the same port.
        runtime.shutdown_timeout(Duration::from_secs(2));
        let ended = (std::mem::take(&mut *lock(&self.inner.sessions)), std::mem::take(&mut *lock(&self.inner.channels)));
        drop(ended);
        // The app gets all events before this returns, except when it stops the node
        // from within one.
        if std::thread::current().id() != self.inner.event_thread {
            let (done, delivered) = mpsc::channel();
            let _ = self.inner.events.send(Notice::Flush(done));
            let _ = delivered.recv_timeout(Duration::from_secs(2));
        }
    }
}

impl Node {
    fn spawn(&self, task: impl Future<Output = ()> + Send + 'static) -> Result<(), CoreError> {
        lock(&self.runtime).as_ref().ok_or(CoreError::Stopped)?.spawn(task);
        Ok(())
    }

    fn require_running(&self) -> Result<(), CoreError> {
        lock(&self.runtime).as_ref().map(|_| ()).ok_or(CoreError::Stopped)
    }

    /// Runs a task on the core's threads and waits for it.
    fn run<T: Send + 'static>(
        &self,
        task: impl Future<Output = T> + Send + 'static,
    ) -> Result<T, CoreError> {
        let (done, result) = mpsc::channel();
        self.spawn(async move {
            let _ = done.send(task.await);
        })?;
        // The sender is dropped without a result when the node stops.
        result.recv().map_err(|_| CoreError::Stopped)
    }

    fn ask(&self, device_id: &str, request: Request) -> Result<Response, CoreError> {
        let connection = self.inner.connection(device_id)?;
        let (inner, id) = (self.inner.clone(), device_id.to_owned());
        // Everything else only reads, so it can be asked again.
        let is_final = matches!(request, Request::Delete(_) | Request::Fetch(_));
        self.run(async move {
            let answer = async {
                let answer = browse::ask(connection.clone(), request.clone()).await;
                if answer != Err(CoreError::ConnectionLost) || is_final || !inner.was_replaced(&id, &connection) {
                    return answer;
                }
                let next = inner.next_connection(&id, &connection, false).await.ok_or(CoreError::ConnectionLost)?;
                browse::ask(next, request).await
            };
            timeout(ANSWER_TIMEOUT, answer).await.unwrap_or(Err(CoreError::ConnectionLost))
        })?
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
    pub(crate) device: DeviceInfo,
    wake_macs: Vec<Vec<u8>>,
    features: Vec<String>,
    pub(crate) receive_folder: Option<PathBuf>,
    pub(crate) transfers: Transfers,
    pub(crate) file_provider: Mutex<Option<Arc<dyn FileProvider>>>,
    pub(crate) incoming_streams: IncomingStreams,
    bind_address: Ipv4Addr,
    pub(crate) port: u16,
    /// Milliseconds since 1970.
    pub(crate) started: u64,
    /// Taken when the node stops.
    endpoint: Mutex<Option<Endpoint>>,
    /// For sessions that this device opens.
    dialing_endpoint: Mutex<Option<Endpoint>>,
    /// The network chosen by the app, and handles to all sockets that have to use it.
    sockets: Mutex<(Option<u64>, Vec<UdpSocket>)>,
    pub(crate) radio: Arc<Radio>,
    /// Where datagrams go, by connection and number.
    pub(crate) channels: Mutex<HashMap<(usize, u32), relay::Exit>>,
    /// The same for sessions over Bluetooth.
    radio_endpoint: Mutex<Option<Endpoint>>,
    events: mpsc::Sender<Notice>,
    event_thread: ThreadId,
    attempts: AtomicU64,
    gates: Mutex<HashMap<String, Arc<AsyncMutex<()>>>>,
    /// Devices for which a way through others is being tried.
    pub(crate) helped: Mutex<HashSet<String>>,
    pub(crate) tasks: Handle,
    // Lock order: peers, then sessions, then links or paused. Events are sent unlocked.
    pub(crate) peers: Mutex<HashMap<String, PeerRecord>>,
    pub(crate) sessions: Mutex<HashMap<String, Session>>,
    links: Mutex<HashMap<String, Link>>,
    offer: Mutex<Option<ActiveOffer>>,
    session_change: watch::Sender<()>,
    network_change: watch::Sender<()>,
    status: watch::Sender<DeviceStatus>,
    /// Wake-up calls that have not been delivered yet.
    wake_calls: Mutex<HashMap<String, Instant>>,
    wake_change: watch::Sender<()>,
    /// Devices the PC has just introduced.
    pub(crate) introductions: Mutex<HashMap<String, Instant>>,
    /// Devices the user has disconnected without unpairing them.
    paused: Mutex<HashSet<String>>,
    pub(crate) introduces: AtomicBool,
}

pub(crate) struct Session {
    pub(crate) connection: Connection,
    /// Messages for the control stream.
    outbox: queue::UnboundedSender<Body>,
    /// When something arrived last, or shortly after.
    heard: Instant,
    /// When the app at the other end started, in its own time. 0 if it did not say.
    started: u64,
    /// It may meet further PCs; versions before 0.3 allow one.
    pub(crate) several_pcs: bool,
    attempt: Attempt,
    /// Other devices it is directly connected with.
    pub(crate) reaches: Vec<proto::Reach>,
    /// The last few round trips.
    rtts: VecDeque<Duration>,
    /// What the other side measures, in milliseconds.
    other_rtt: Option<u32>,
    /// Numbers of the latency messages: the last one sent, received, and answered.
    sent: u64,
    received: u64,
    answered: u64,
    /// Another address at which the device was seen, and when the ways were compared.
    other_address: Option<SocketAddr>,
    compared: Instant,
    /// Tells the task of the session that a newer one has taken over.
    retire: oneshot::Sender<()>,
    /// Ends when everything the device sent on this session was read.
    all_read: oneshot::Receiver<()>,
    /// The same of older sessions: their messages come first.
    before: Arc<Mutex<Vec<oneshot::Receiver<()>>>>,
}

impl Session {
    /// The shortest one of late: a sleeping Wi-Fi makes single ones much longer.
    pub(crate) fn rtt(&self) -> Duration {
        self.rtts.iter().min().copied().unwrap_or_else(|| self.connection.rtt())
    }
}

/// The task that keeps one device connected.
struct Link {
    task: AbortHandle,
    /// Discovery has seen the device: try again now.
    found: Arc<Notify>,
}

/// An authenticated connection to a paired device.
pub(crate) struct Established {
    device_id: String,
    connection: Connection,
    // Closing it ends the session.
    send: SendStream,
    receive: RecvStream,
    features: Vec<String>,
    /// When the app at the other end started.
    started: u64,
    /// It may meet further PCs; versions before 0.3 allow one.
    pub(crate) several_pcs: bool,
    attempt: Attempt,
    /// Held until the session is registered.
    gate: Option<OwnedMutexGuard<()>>,
}

/// See `Hello.attempt`. Sorted by age.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
struct Attempt {
    number: u64,
    /// Decides between equal numbers, on both sides in the same way.
    by_higher_id: bool,
}

impl Attempt {
    /// Version 0.2.0 does not number its sessions. Then the later one counts.
    fn is_older_than(self, other: Self) -> bool {
        self.number != 0 && other.number != 0 && self < other
    }
}

/// Connections that have not yet shown who they are, by address. One machine must not
/// be able to keep all others out.
#[derive(Clone, Default)]
struct Greetings(Arc<Mutex<HashMap<IpAddr, usize>>>);

struct Greeting(Greetings, IpAddr);

impl Greetings {
    fn begin(&self, address: IpAddr) -> Option<Greeting> {
        let mut running = lock(&self.0);
        let all: usize = running.values().sum();
        let same = running.get(&address).copied().unwrap_or(0);
        if all >= MAX_GREETINGS || same >= MAX_GREETINGS_OF_ONE {
            return None;
        }
        running.insert(address, same + 1);
        Some(Greeting(self.clone(), address))
    }

    fn is_busy(&self) -> bool {
        lock(&self.0).values().sum::<usize>() >= MAX_GREETINGS / 2
    }
}

impl Drop for Greeting {
    fn drop(&mut self) {
        let mut running = lock(&self.0.0);
        if let Some(count) = running.get_mut(&self.1) {
            *count -= 1;
            if *count == 0 {
                running.remove(&self.1);
            }
        }
    }
}

enum Notice {
    Event(Box<NodeEvent>),
    /// Answered when all earlier events were delivered.
    Flush(mpsc::Sender<()>),
}

/// One thread for all events: the app gets them in order, and may call the node
/// or take its time without holding anything up.
fn deliver_events(listener: Arc<dyn NodeListener>) -> std::io::Result<(mpsc::Sender<Notice>, ThreadId)> {
    let (events, waiting) = mpsc::channel();
    // Ends with the node.
    let thread = std::thread::Builder::new().name("ecolink-events".into()).spawn(move || {
        for notice in waiting {
            match notice {
                Notice::Event(event) => listener.on_event(*event),
                Notice::Flush(done) => drop(done.send(())),
            }
        }
    })?;
    Ok((events, thread.thread().id()))
}

/// Ends the session also when its task is replaced. A session that stayed
/// behind would keep the device from ever connecting again.
struct Registered<'a> {
    inner: &'a Inner,
    id: &'a str,
    connection: &'a Connection,
    reason: DisconnectReason,
}

impl Drop for Registered<'_> {
    fn drop(&mut self) {
        self.connection.close(CLOSE_PROTOCOL, b"");
        self.inner.unregister(self.id, self.connection, self.reason);
    }
}

/// What became of a new session.
enum Registration {
    Done,
    NotPaired,
    /// There is a newer session already. The other side may still send on this one,
    /// until it has the newer one too.
    Late,
    /// The user has just disconnected the device.
    Paused,
}

pub(crate) fn millis(duration: Duration) -> u32 {
    duration.as_millis().try_into().unwrap_or(u32::MAX)
}

pub(crate) enum DialError {
    /// The user of the other device has disconnected this one.
    Paused,
    NotPaired,
    Failed,
}

impl Inner {
    fn connection(&self, id: &str) -> Result<Connection, CoreError> {
        lock(&self.sessions).get(id).map(|s| s.connection.clone()).ok_or(CoreError::NotConnected)
    }

    /// For what is too much for Bluetooth.
    pub(crate) fn network_connection(&self, id: &str) -> Result<Connection, CoreError> {
        self.connection(id).and_then(|c| {
            if is_radio(c.remote_address().ip()) { Err(CoreError::NotConnected) } else { Ok(c) }
        })
    }

    pub(crate) fn has_session(&self, id: &str) -> bool {
        lock(&self.sessions).contains_key(id)
    }

    /// The last step of a way through this device. Of the whole way, only one step may be
    /// Bluetooth.
    pub(crate) fn next_step(&self, id: &str, comes_over_bluetooth: bool) -> Option<Connection> {
        self.connection(id).ok().filter(|c| {
            let address = c.remote_address().ip();
            !is_relay(address) && !(comes_over_bluetooth && is_radio(address))
        })
    }

    pub(crate) fn has_network_session(&self, id: &str) -> bool {
        self.network_connection(id).is_ok()
    }

    /// Whether this device helps others to reach each other.
    pub(crate) fn passes_on(&self) -> bool {
        self.device.kind != DeviceKind::Pc || self.introduces.load(Ordering::Relaxed)
    }

    /// Without Bluetooth and without another device in between.
    pub(crate) fn direct_connection(&self, id: &str) -> Option<Connection> {
        self.connection(id).ok().filter(|c| !is_virtual(c.remote_address().ip()))
    }

    /// Nothing has come from the device for a while, although the session is still there.
    pub(crate) fn is_silent(&self, id: &str) -> bool {
        lock(&self.sessions).get(id).is_some_and(|s| s.heard.elapsed() > SILENCE)
    }

    /// A direct session that works. With a silent one it is time to look for another way.
    pub(crate) fn is_well_connected(&self, id: &str) -> bool {
        self.direct_connection(id).is_some() && !self.is_silent(id)
    }

    async fn falls_silent(&self, id: &str) {
        while !self.is_silent(id) {
            sleep(LATENCY_INTERVAL).await;
        }
    }

    /// Looks for a missing device now instead of after the current pause.
    pub(crate) fn try_again(&self, id: &str) {
        if let Some(link) = lock(&self.links).get(id) {
            link.found.notify_one();
        }
    }

    pub(crate) fn has_session_at(&self, address: SocketAddr) -> bool {
        lock(&self.sessions).values().any(|s| s.connection.remote_address() == address)
    }

    /// The session's own task notices it and cleans up.
    pub(crate) fn close_session_at(&self, address: SocketAddr) {
        for session in lock(&self.sessions).values() {
            if session.connection.remote_address() == address {
                session.connection.close(CLOSE_SHUTDOWN, b"");
            }
        }
    }

    /// Keeps a handle to a socket that has to follow [`Node::use_network`].
    pub(crate) fn keep_socket(&self, socket: UdpSocket) {
        lock(&self.sockets).1.push(socket);
    }

    pub(crate) fn network_changed(&self) {
        let has_none = self.bind_address.is_unspecified() && net::local_addresses().is_empty();
        self.close_lost_sessions(has_none, net::own_addresses().as_deref());
        self.network_change.send_replace(());
    }

    /// Ends the sessions that used an address this device no longer has, for example
    /// after it moved from a router to a hotspot.
    fn close_lost_sessions(&self, all: bool, own: Option<&[IpAddr]>) {
        for session in lock(&self.sessions).values() {
            let connection = &session.connection;
            if is_virtual(connection.remote_address().ip()) {
                continue;
            }
            if all || own.is_some_and(|own| is_lost(connection.local_ip(), own)) {
                connection.close(CLOSE_SHUTDOWN, b"");
            }
        }
    }

    /// The device moved to another network if it calls from there and has been silent
    /// here. Then its old session only stands in the way.
    fn close_if_moved(&self, id: &str, address: SocketAddr) {
        if let Some(session) = lock(&self.sessions).get(id)
            && has_moved(session.connection.remote_address().ip(), address.ip(), session.heard.elapsed())
        {
            session.connection.close(CLOSE_SHUTDOWN, b"");
        }
    }

    /// The app of the device started at `started`. Without this, a session with an app
    /// that was stopped by force would only end when it times out.
    pub(crate) fn close_if_restarted(&self, id: &str, started: u64) {
        if let Some(session) = lock(&self.sessions).get(id)
            && !is_bluetooth(session.connection.remote_address().ip())
            && has_restarted(session.started, started)
        {
            session.connection.close(CLOSE_SHUTDOWN, b"");
        }
    }

    pub(crate) fn send_control(&self, id: &str, body: Body) -> Result<(), CoreError> {
        let sessions = lock(&self.sessions);
        let session = sessions.get(id).ok_or(CoreError::NotConnected)?;
        session.outbox.send(body).map_err(|_| CoreError::NotConnected)
    }

    /// Whether `connection` ended because there is a newer session with the device.
    pub(crate) fn was_replaced(&self, id: &str, connection: &Connection) -> bool {
        match connection.close_reason() {
            // By this side: the newer one was registered before.
            Some(ConnectionError::LocallyClosed) => {
                self.connection(id).is_ok_and(|c| c.stable_id() != connection.stable_id())
            }
            _ => closed_with(connection, CLOSE_REPLACED),
        }
    }

    /// The session that replaced `old`, which was closed because of it.
    /// Leaves Bluetooth out, unless `any_way` is set.
    pub(crate) async fn next_connection(&self, id: &str, old: &Connection, any_way: bool) -> Option<Connection> {
        let mut change = self.session_change.subscribe();
        loop {
            let new = if any_way { self.connection(id) } else { self.network_connection(id) };
            if let Some(new) = new.ok().filter(|c| c.stable_id() != old.stable_id()) {
                return Some(new);
            }
            change.changed().await.ok()?;
        }
    }

    /// Waits until a device is connected, if necessary over the network. `None` if
    /// it is no longer paired.
    pub(crate) async fn wait_for_session(&self, id: &str, network: bool) -> Option<Connection> {
        let mut change = self.session_change.subscribe();
        loop {
            let found = if network { self.network_connection(id) } else { self.connection(id) };
            if let Ok(connection) = found {
                return Some(connection);
            }
            if !lock(&self.peers).contains_key(id) {
                return None;
            }
            change.changed().await.ok()?;
        }
    }

    /// Never waits, so it may be called under a lock. That keeps events in the order
    /// of what happened.
    pub(crate) fn emit(&self, event: NodeEvent) {
        let _ = self.events.send(Notice::Event(Box::new(event)));
    }

    /// Of one device only one greeting runs at a time.
    fn gate(&self, id: &str) -> Arc<AsyncMutex<()>> {
        lock(&self.gates).entry(id.to_owned()).or_default().clone()
    }

    fn next_attempt(&self, id: &str) -> Attempt {
        let number = self.attempts.fetch_add(1, Ordering::SeqCst) + 1;
        Attempt { number, by_higher_id: self.id.as_str() > id }
    }

    /// The device `id` has opened a session.
    fn attempt_of(&self, id: &str, number: u64) -> Attempt {
        // A mistake or bad will must not use up the numbers.
        let number = number.min(u64::MAX / 2);
        self.attempts.fetch_max(number, Ordering::SeqCst);
        Attempt { number, by_higher_id: id > self.id.as_str() }
    }

    /// What this device can do now. The user may have turned something off since the start.
    fn offered(&self) -> Vec<String> {
        let status = self.status.borrow();
        if status.features.is_empty() { self.features.clone() } else { status.features.clone() }
    }

    /// False once the app has told that the user does not want files any more.
    pub(crate) fn accepts_files(&self) -> bool {
        let status = self.status.borrow();
        status.features.is_empty() || status.features.iter().any(|f| f == "files")
    }

    fn hello(&self, attempt: u64) -> proto::Hello {
        proto::Hello {
            protocol_version: PROTOCOL_VERSION,
            device_name: clean_text(&self.device.name),
            kind: self.device.kind.to_proto(),
            model: clean_text(&self.device.model),
            app_version: clean_text(&self.device.app_version),
            listen_port: self.port.into(),
            wake_macs: self.wake_macs.clone(),
            features: self.offered(),
            started: self.started,
            attempt,
            several_pcs: true,
        }
    }

    /// One side of each pair calls first, so that two sessions rarely race: mobile devices
    /// call the PC, and between equals the lower id calls. The other side calls only when
    /// that has not worked for [`PATIENCE`], for example because a firewall or the hotspot
    /// of a PC lets nothing in.
    fn is_dialer(&self, peer: &PeerRecord) -> bool {
        match (self.device.kind == DeviceKind::Pc, peer.kind == DeviceKind::Pc) {
            (false, true) => true,
            (true, false) => false,
            _ => self.id < peer.device_id,
        }
    }

    // ---- Accepting -------------------------------------------------------

    async fn accept_loop(self: Arc<Self>, endpoint: Endpoint) {
        let greetings = Greetings::default();
        while let Some(incoming) = endpoint.accept().await {
            let address = incoming.remote_address();
            // With many at once, some may come from made-up addresses. Only a real one
            // can answer this, and tries again by itself.
            if greetings.is_busy() && !incoming.remote_address_validated() && incoming.may_retry() {
                let _ = incoming.retry();
                continue;
            }
            let Some(greeting) = greetings.begin(address.ip()) else {
                incoming.refuse();
                continue;
            };
            let inner = self.clone();
            self.tasks.spawn(async move {
                let greeted = timeout(GREETING_TIMEOUT, inner.greet(incoming)).await;
                drop(greeting);
                if let Ok(Some(session)) = greeted {
                    inner.run_session(session).await;
                }
                inner.end_virtual(address).await;
            });
        }
    }

    async fn greet(self: &Arc<Self>, incoming: Incoming) -> Option<Established> {
        let connection = incoming.await.ok()?;
        let key = tls::peer_key(&connection)?;
        let id = device_id(&key);
        let (mut send, mut receive) = connection.accept_bi().await.ok()?;
        let (features, started, several_pcs, number);
        let mut first = wire::receive(&mut receive).await.ok()?;
        for _ in 0..PROBES {
            if let Some(Body::Probe(_)) = first {
                wire::send(&mut send, Body::Probe(proto::Probe {})).await.ok()?;
                first = wire::receive(&mut receive).await.ok()?;
            }
        }
        match first {
            Some(Body::Hello(hello)) => {
                if !self.update_peer(&id, &hello, connection.remote_address().ip()) {
                    connection.close(CLOSE_NOT_PAIRED, b"");
                    return None;
                }
                if self.is_paused(&id) {
                    connection.close(CLOSE_PAUSED, b"");
                    return None;
                }
                (features, started, several_pcs, number) =
                    (hello.features, hello.started, hello.several_pcs, hello.attempt);
                wire::send(&mut send, Body::Hello(self.hello(0))).await.ok()?;
            }
            Some(Body::PairRequest(request)) => {
                (started, several_pcs, number) =
                    request.hello.as_ref().map_or((0, false, 0), |h| (h.started, h.several_pcs, h.attempt));
                features = request.hello.as_ref().map(|h| h.features.clone()).unwrap_or_default();
                match self.accept_pairing(&connection, key, request) {
                    Ok(_) => {
                        let accepted = proto::PairAccepted {
                            hello: Some(self.hello(0)),
                            kx_public_key: self.identity.kx_public.to_vec(),
                        };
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
        tls::trust(&connection);
        let attempt = self.attempt_of(&id, number);
        Some(Established {
            device_id: id,
            connection,
            send,
            receive,
            features,
            started,
            several_pcs,
            attempt,
            gate: None,
        })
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
        let peer = new_peer(scanner_public, &hello, request.kx_public_key, address);
        self.save_paired(&peer);
        Ok(peer)
    }

    // ---- Pairing by scanning ---------------------------------------------

    async fn pair(self: Arc<Self>, offer: ScannedOffer) -> Result<PeerRecord, CoreError> {
        let connection =
            self.connect_any(&offer.endpoints, offer.sign_public).await.ok_or(CoreError::Unreachable)?;
        let greeting = self.request_pairing(&connection, &offer);
        let (peer, session) = match timeout(GREETING_TIMEOUT, greeting).await {
            Ok(Ok(paired)) => paired,
            failed => {
                // The PC introduced this very device at the same moment.
                let replaced = closed_with(&connection, CLOSE_REPLACED);
                connection.close(CLOSE_SHUTDOWN, b"");
                let id = device_id(&offer.sign_public);
                if (replaced || self.is_just_introduced(&id))
                    && let Some(peer) = lock(&self.peers).get(&id)
                {
                    return Ok(peer.clone());
                }
                return Err(failed.map_or(CoreError::ConnectionLost, |r| r.err().unwrap()));
            }
        };
        self.save_paired(&peer);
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
        let id = device_id(&offer.sign_public);
        let gate = self.gate(&id).lock_owned().await;
        let attempt = self.next_attempt(&id);
        let request = proto::PairRequest {
            hello: Some(self.hello(attempt.number)),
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
                    Ok(proto::PairRejection::SecondPc) => CoreError::SecondPc,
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
            features: hello.features,
            started: hello.started,
            several_pcs: hello.several_pcs,
            attempt,
            gate: Some(gate),
        };
        Ok((peer, session))
    }

    // ---- Connecting and staying connected ----------------------------------

    /// Tries all addresses at once; only the device owning `key` can answer.
    async fn connect_any(&self, endpoints: &[SocketAddr], key: [u8; 32]) -> Option<Connection> {
        let endpoint = lock(&self.dialing_endpoint).clone()?;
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
    pub(crate) fn spawn_link(self: &Arc<Self>, id: String, first: Option<Established>) {
        let found = Arc::new(Notify::new());
        let task = self.tasks.spawn(self.clone().keep_linked(id.clone(), first, found.clone()));
        let old = lock(&self.links).insert(id, Link { task: task.abort_handle(), found });
        if let Some(old) = old {
            old.task.abort();
        }
    }

    async fn keep_linked(self: Arc<Self>, id: String, first: Option<Established>, found: Arc<Notify>) {
        if let Some(session) = first {
            self.run_apart(session).await;
        }
        let mut session_change = self.session_change.subscribe();
        let mut network_change = self.network_change.subscribe();
        let mut backoff = MIN_BACKOFF;
        loop {
            // Meanwhile Bluetooth or another device may help out, but the direct way is better.
            while self.is_well_connected(&id) || self.is_paused(&id) {
                tokio::select! {
                    changed = session_change.changed() => if changed.is_err() {
                        return;
                    },
                    () = self.look_for_faster(&id, &found) => {}
                    () = self.falls_silent(&id), if !self.is_paused(&id) => {}
                }
            }
            let Some(peer) = lock(&self.peers).get(&id).cloned() else { return };
            let is_dialer = self.is_dialer(&peer);
            // The user may disconnect the device while this side waits. A call would then
            // show up at the other end for a moment.
            if !is_dialer
                && (self.is_called_within(&id, PATIENCE, &mut session_change).await || self.is_paused(&id))
            {
                continue;
            }
            let help = async {
                sleep(HEAD_START).await;
                if is_dialer {
                    self.dial_through_others(&peer).await;
                }
                std::future::pending::<()>().await;
            };
            let dialled = tokio::select! {
                dialled = timeout(CONNECT_TIMEOUT + GREETING_TIMEOUT, self.dial(&peer)) => dialled,
                () = help => return,
            };
            match dialled {
                Ok(Ok(session)) => {
                    let started = Instant::now();
                    tokio::select! {
                        () = self.run_apart(session) => {}
                        () = self.look_for_faster(&id, &found) => {}
                        () = self.falls_silent(&id) => {}
                    }
                    if started.elapsed() >= STABLE_SESSION {
                        backoff = MIN_BACKOFF;
                    }
                }
                Ok(Err(DialError::NotPaired)) if !self.is_just_introduced(&id) => {
                    self.forget(&id);
                    return;
                }
                Ok(Err(DialError::Paused)) => {
                    // Discovery still sees the device, but that changes nothing.
                    tokio::select! {
                        () = sleep(PAUSED_RETRY) => {}
                        _ = network_change.changed() => {}
                    }
                    backoff = MIN_BACKOFF;
                    continue;
                }
                Ok(Err(_)) | Err(_) if is_dialer => self.dial_through_others(&peer).await,
                Ok(Err(_)) | Err(_) => {}
            }
            if self.has_network_session(&id) {
                backoff = backoff.min(MAX_DETOUR_BACKOFF);
            }
            tokio::select! {
                () = sleep(backoff) => backoff = (backoff * 2).min(MAX_BACKOFF),
                _ = network_change.changed() => backoff = MIN_BACKOFF,
                () = found.notified() => backoff = MIN_BACKOFF,
            }
        }
    }

    /// Whether a direct session with a device works after at most `patience`.
    async fn is_called_within(
        &self,
        id: &str,
        patience: Duration,
        session_change: &mut watch::Receiver<()>,
    ) -> bool {
        let called = async {
            while !self.is_well_connected(id) {
                if session_change.changed().await.is_err() {
                    return;
                }
            }
        };
        timeout(patience, called).await.is_ok()
    }

    async fn dial(&self, peer: &PeerRecord) -> Result<Established, DialError> {
        let endpoints: Vec<SocketAddr> = peer.endpoints.iter().filter_map(|e| e.parse().ok()).collect();
        let key = peer.sign_key().map_err(|_| DialError::Failed)?;
        let connection = self.connect_any(&endpoints, key).await.ok_or(DialError::Failed)?;
        self.greet_as_dialer(peer, connection).await
    }

    async fn greet_as_dialer(&self, peer: &PeerRecord, connection: Connection) -> Result<Established, DialError> {
        let (send, receive) = connection.open_bi().await.map_err(|_| DialError::Failed)?;
        self.greet_on(peer, connection, send, receive).await
    }

    async fn greet_on(
        &self,
        peer: &PeerRecord,
        connection: Connection,
        mut send: SendStream,
        mut receive: RecvStream,
    ) -> Result<Established, DialError> {
        // Two ways may be ready at the same time. One after the other, and only if it
        // is still of use.
        let gate = self.gate(&peer.device_id).lock_owned().await;
        let address = connection.remote_address().ip();
        let is_silent = self.is_silent(&peer.device_id);
        if (is_virtual(address) || !self.is_dialer(peer)) && self.is_well_connected(&peer.device_id)
            || is_radio(address) && self.has_network_session(&peer.device_id) && !is_silent
            || is_radio(address) && is_relay(address) && self.has_session(&peer.device_id) && !is_silent
        {
            connection.close(CLOSE_SHUTDOWN, b"");
            return Err(DialError::Failed);
        }
        let attempt = self.next_attempt(&peer.device_id);
        let greeting = async {
            wire::send(&mut send, Body::Hello(self.hello(attempt.number))).await.ok()?;
            match wire::receive(&mut receive).await.ok()? {
                Some(Body::Hello(hello)) => Some(hello),
                _ => None,
            }
        };
        let Some(hello) = timeout(GATE_TIMEOUT, greeting).await.ok().flatten() else {
            let error = if closed_with(&connection, CLOSE_NOT_PAIRED) {
                DialError::NotPaired
            } else if closed_with(&connection, CLOSE_PAUSED) {
                DialError::Paused
            } else {
                DialError::Failed
            };
            connection.close(CLOSE_PROTOCOL, b"");
            return Err(error);
        };
        self.update_peer(&peer.device_id, &hello, connection.remote_address().ip());
        Ok(Established {
            device_id: peer.device_id.clone(),
            connection,
            send,
            receive,
            features: hello.features,
            started: hello.started,
            several_pcs: hello.several_pcs,
            attempt,
            gate: Some(gate),
        })
    }

    /// Opens a session through a stream that is known to [`Radio`].
    pub(crate) async fn dial_virtual(
        &self,
        peer: &PeerRecord,
        address: SocketAddr,
    ) -> Result<Established, DialError> {
        let connecting = {
            let key = peer.sign_key().map_err(|_| DialError::Failed)?;
            let config = tls::client_config(&self.identity, key).map_err(|_| DialError::Failed)?;
            let endpoint = lock(&self.radio_endpoint).clone().ok_or(DialError::Failed)?;
            endpoint.connect_with(config, address, tls::SERVER_NAME).map_err(|_| DialError::Failed)?
        };
        let connection = connecting.await.map_err(|_| DialError::Failed)?;
        self.greet_as_dialer(peer, connection).await
    }

    /// A connected device may have several networks, for example a cable and Wi-Fi.
    fn seen_elsewhere(&self, id: &str, address: SocketAddr) {
        let is_due = lock(&self.sessions).get_mut(id).is_some_and(|session| {
            let is_other = session.connection.remote_address().ip() != address.ip();
            if is_other {
                session.other_address = Some(address);
            }
            is_other && session.compared.elapsed() >= COMPARE_INTERVAL
        });
        if is_due {
            self.try_again(id);
        }
    }

    /// Changes to another address of a directly connected device if it is clearly
    /// faster. Never ends by itself, except when it has changed.
    async fn look_for_faster(self: &Arc<Self>, id: &str, found: &Notify) {
        loop {
            found.notified().await;
            let Some(peer) = lock(&self.peers).get(id).cloned().filter(|p| self.is_dialer(p)) else { continue };
            let (address, connection) = {
                let mut sessions = lock(&self.sessions);
                let Some(session) = sessions.get_mut(id) else { continue };
                if session.compared.elapsed() < COMPARE_INTERVAL {
                    continue;
                }
                let Some(address) = session.other_address.take() else { continue };
                session.compared = Instant::now();
                (address, session.connection.clone())
            };
            let mut change = self.session_change.subscribe();
            let (inner, current) = (self.clone(), connection.clone());
            // Of its own, because a greeting must not stop half way: the other side may
            // already use the new session.
            let mut trial = self.tasks.spawn(async move {
                if let Some(session) = inner.faster(&peer, address, &current).await {
                    inner.run_session(session).await;
                }
            });
            let is_same = || self.direct_connection(id).is_some_and(|c| c.stable_id() == connection.stable_id());
            while is_same() {
                tokio::select! {
                    // It was not faster.
                    _ = &mut trial => break,
                    changed = change.changed() => if changed.is_err() {
                        return;
                    },
                }
            }
            if !is_same() {
                return;
            }
        }
    }

    /// A new session over `address` if its round trips are clearly shorter.
    async fn faster(&self, peer: &PeerRecord, address: SocketAddr, current: &Connection) -> Option<Established> {
        let key = peer.sign_key().ok()?;
        let connection = self.connect_any(&[address], key).await?;
        let measured = timeout(GATE_TIMEOUT, async {
            let (mut send, mut receive) = connection.open_bi().await.ok()?;
            let (mut new, mut old) = (Duration::MAX, Duration::MAX);
            for _ in 0..PROBES {
                // In turns, so that both see the same traffic.
                let started = Instant::now();
                wire::send(&mut send, Body::Probe(proto::Probe {})).await.ok()?;
                // Version 0.2.0 closes the connection instead.
                let Ok(Some(Body::Probe(_))) = wire::receive(&mut receive).await else { return None };
                new = new.min(started.elapsed());
                old = old.min(round_trip(current).await?);
            }
            relay::is_faster(new, old).then_some((send, receive))
        });
        let Some((send, receive)) = measured.await.ok().flatten() else {
            connection.close(CLOSE_SHUTDOWN, b"");
            return None;
        };
        self.greet_on(peer, connection, send, receive).await.ok()
    }

    /// The device at the other end of a Bluetooth stream has said who it is.
    /// `None` if the stream is of no use.
    pub(crate) fn radio_greeting(self: &Arc<Self>, id: &str, address: SocketAddr) -> Option<()> {
        let peer = lock(&self.peers).get(id).cloned()?;
        if self.is_paused(id) {
            return None;
        }
        if !self.is_dialer(&peer) {
            return Some(()); // The other side opens the session.
        }
        if self.connection(id).is_ok() {
            return None;
        }
        let inner = self.clone();
        // The caller's thread is not one of the runtime.
        self.tasks.spawn(async move {
            match timeout(CONNECT_TIMEOUT + GREETING_TIMEOUT, inner.dial_virtual(&peer, address)).await {
                Ok(Ok(session)) => inner.run_session(session).await,
                Ok(Err(DialError::NotPaired)) if !inner.is_just_introduced(&peer.device_id) => {
                    inner.forget(&peer.device_id);
                }
                Ok(Err(_)) | Err(_) => {}
            }
            inner.end_virtual(address).await;
        });
        Some(())
    }

    /// Runs a session in a task of its own. When the caller gives up, for example because
    /// the user pairs again, the session goes on until a newer one takes over.
    async fn run_apart(self: &Arc<Self>, session: Established) {
        let inner = self.clone();
        let _ = self.tasks.spawn(async move { inner.run_session(session).await }).await;
    }

    pub(crate) async fn run_session(self: &Arc<Self>, session: Established) {
        let Established {
            device_id: id,
            connection,
            mut send,
            mut receive,
            mut features,
            started,
            several_pcs,
            attempt,
            gate,
        } = session;
        let _ = send.set_priority(media::MESSAGE_PRIORITY);
        let remote = connection.remote_address();
        let on_radio = is_radio(remote.ip());
        let (outbox, mut outgoing) = queue::unbounded_channel();
        if on_radio {
            without_live(&mut features);
        }
        let up = NodeEvent::SessionUp {
            device_id: id.clone(),
            address: match self.radio.hub(remote) {
                Some(hub) if on_radio => [relay::SLOW_ADDRESS, &hub].concat(),
                Some(hub) => [relay::ADDRESS, &hub].concat(),
                None if on_radio => radio::ADDRESS.into(),
                None => remote.to_string(),
            },
            features,
        };
        let (retire, mut retired) = oneshot::channel();
        let (reading, all_read) = oneshot::channel::<()>();
        let mut reading = Some(reading);
        let before = Arc::<Mutex<Vec<oneshot::Receiver<()>>>>::default();
        let session = Session {
            connection: connection.clone(),
            outbox,
            heard: Instant::now(),
            started,
            several_pcs,
            attempt,
            reaches: vec![],
            rtts: VecDeque::new(),
            other_rtt: None,
            sent: 0,
            received: 0,
            answered: 0,
            other_address: None,
            compared: Instant::now(),
            retire,
            all_read,
            before: before.clone(),
        };
        match self.register(&id, session, up) {
            Registration::Done => {}
            Registration::NotPaired => return connection.close(CLOSE_NOT_PAIRED, b""),
            Registration::Paused => return connection.close(CLOSE_PAUSED, b""),
            Registration::Late => {
                drop(gate);
                let read = async {
                    while let Ok(message) = wire::receive(&mut receive).await {
                        self.handle(&id, &connection, message);
                    }
                };
                let _ = timeout(HANDOVER, read).await;
                drop(reading);
                return connection.close(CLOSE_REPLACED, b"");
            }
        }
        let mut registered = Registered {
            inner: self,
            id: &id,
            connection: &connection,
            reason: DisconnectReason::Lost,
        };
        drop(gate);
        self.tasks.spawn(self.clone().accept_streams(id.clone(), connection.clone()));
        self.share_wake_secret(&id);
        self.introduce(&id);

        // Messages from newer versions are read and ignored.
        let ended = async {
            while let Ok(message) = wire::receive(&mut receive).await {
                let older = std::mem::take(&mut *lock(&before));
                for all_read in older {
                    let _ = timeout(ORDER_TIMEOUT, all_read).await;
                }
                self.handle(&id, &connection, message);
            }
        };
        tokio::pin!(ended);
        let mut is_finished = false;
        let deadline = sleep(HANDOVER);
        tokio::pin!(deadline);
        let mut latency = tokio::time::interval(LATENCY_INTERVAL);
        let mut heard = 0;
        let mut status = self.status.subscribe();
        status.mark_changed();
        let mut wake_change = self.wake_change.subscribe();
        wake_change.mark_changed();
        let mut session_change = self.session_change.subscribe();
        session_change.mark_changed();
        let mut reaches = vec![];
        self.tasks.spawn(self.clone().accept_datagrams(connection.clone()));
        loop {
            tokio::select! {
                () = &mut ended, if !is_finished => {
                    drop(reading.take());
                    if connection.close_reason().is_some() {
                        break;
                    }
                    // The other side already uses a newer session, which is on its way here.
                    is_finished = true;
                    deadline.as_mut().reset(tokio::time::Instant::now() + HANDOVER);
                }
                () = &mut deadline, if is_finished => break,
                _ = connection.closed(), if is_finished => break,
                _ = &mut retired => {
                    // The other side does the same. Nothing that was sent gets lost.
                    let write = async {
                        while let Some(message) = outgoing.recv().await {
                            if wire::send(&mut send, message).await.is_err() {
                                return;
                            }
                        }
                        let _ = send.finish();
                        let _ = send.stopped().await;
                    };
                    let read = async {
                        if !is_finished {
                            ended.await;
                        }
                        drop(reading.take());
                    };
                    let _ = timeout(HANDOVER, async { tokio::join!(write, read) }).await;
                    return connection.close(CLOSE_REPLACED, b"");
                }
                Some(message) = outgoing.recv() => {
                    if wire::send(&mut send, message).await.is_err() {
                        break;
                    }
                }
                Ok(()) = wake_change.changed() => {
                    if self.take_wake_call(&id)
                        && wire::send(&mut send, Body::WakeUp(proto::WakeUp {})).await.is_err()
                    {
                        break;
                    }
                }
                Ok(()) = status.changed() => {
                    let message = Body::Status(status.borrow_and_update().clone());
                    if wire::send(&mut send, message).await.is_err() {
                        break;
                    }
                }
                Ok(()) = session_change.changed() => {
                    let now = self.reaches(&id);
                    if relay::has_changed(&reaches, &now) {
                        reaches.clone_from(&now);
                        let message = Body::Reaches(proto::Reaches { devices: now });
                        if wire::send(&mut send, message).await.is_err() {
                            break;
                        }
                    }
                }
                _ = latency.tick() => {
                    // Their latency may have changed.
                    session_change.mark_changed();
                    // Nothing is reported about a silent device, so that apps can tell long
                    // before the connection counts as lost.
                    let received = connection.stats().udp_rx.datagrams;
                    let has_received = received != heard;
                    heard = received;
                    let (message, is_silent) = {
                        let mut sessions = lock(&self.sessions);
                        // Otherwise there is a newer session, and this one ends soon.
                        let Some(session) = sessions.get_mut(&id).filter(|s| {
                            s.connection.stable_id() == connection.stable_id()
                        }) else { continue };
                        if session.rtts.len() == PROBES {
                            session.rtts.pop_front();
                        }
                        session.rtts.push_back(connection.rtt());
                        // Version 0.2.0 does not answer.
                        if has_received && session.received == 0 {
                            session.heard = Instant::now();
                        }
                        session.sent += 1;
                        let message = proto::Latency {
                            rtt_ms: millis(session.rtt()),
                            number: session.sent,
                            answer: session.received,
                        };
                        (message, session.heard.elapsed() >= MAX_SILENCE)
                    };
                    if is_silent {
                        break;
                    }
                    if has_received {
                        self.tell_latency(&id, &connection);
                    }
                    if wire::send(&mut send, Body::Latency(message)).await.is_err() {
                        break;
                    }
                }
            }
        }

        if closed_with(&connection, CLOSE_NOT_PAIRED) {
            self.forget(&id);
            return;
        }
        if let Some(ConnectionError::ApplicationClosed(_)) = connection.close_reason() {
            registered.reason = DisconnectReason::ClosedByPeer;
        }
    }

    /// Reports the lower one of the measurements of both sides, so that both show the same.
    /// Reports nothing if the device does not answer any more.
    fn tell_latency(&self, id: &str, connection: &Connection) {
        let sessions = lock(&self.sessions);
        if let Some(session) = sessions.get(id)
            && session.connection.stable_id() == connection.stable_id()
            && session.heard.elapsed() < LATENCY_INTERVAL * 5 / 2
        {
            let own = millis(session.rtt());
            let rtt_ms = session.other_rtt.map_or(own, |other| own.min(other));
            self.emit(NodeEvent::Latency { device_id: id.to_owned(), rtt_ms });
        }
    }

    /// A message on the control stream. Those from newer versions are ignored.
    fn handle(self: &Arc<Self>, id: &str, connection: &Connection, message: Option<Body>) {
        // An older session may still be read shortly after the user has disconnected the device.
        if !self.is_welcome(id) {
            return;
        }
        let device_id = id.to_owned();
        match message {
            Some(Body::Status(mut status)) => {
                status.battery_percent = status.battery_percent.map(|p| p.min(100));
                status.headphones = clean_text(&status.headphones);
                if is_radio(connection.remote_address().ip()) {
                    without_live(&mut status.features);
                }
                self.emit(NodeEvent::Status { device_id, status });
            }
            Some(Body::App(proto::AppMessage { feature_message: Some(message) })) => {
                self.emit(NodeEvent::Message { device_id, message });
            }
            Some(Body::Stream(proto::StreamControl { kind, stream_action: Some(action) })) => {
                if let Some(kind) = StreamKind::from_proto(kind) {
                    self.emit(NodeEvent::StreamControl { device_id, kind, action });
                }
            }
            Some(Body::Introduction(other)) => self.meet(id, other),
            Some(Body::PeerAddress(seen)) => self.seen_at(id, &seen),
            Some(Body::Latency(other)) => {
                if let Some(session) = lock(&self.sessions).get_mut(id)
                    && session.connection.stable_id() == connection.stable_id()
                {
                    session.other_rtt = Some(other.rtt_ms);
                    session.received = other.number;
                    // Shows that both directions work.
                    if other.answer > session.answered {
                        session.answered = other.answer;
                        session.heard = Instant::now();
                    }
                }
                self.tell_latency(id, connection);
            }
            Some(Body::Reaches(list)) => self.keep_reaches(id, connection, list.devices),
            Some(Body::Introduced(done)) => self.introduced(id, done.device_id),
            Some(Body::WakeSecret(shared)) => self.keep_wake_secret(id, shared.secret),
            Some(Body::WakeUp(_)) => self.emit(NodeEvent::WakeUp { device_id }),
            _ => {}
        }
    }

    /// Serves the streams another device opens for files, folders and live media.
    async fn accept_streams(self: Arc<Self>, id: String, connection: Connection) {
        while let Ok((send, mut receive)) = connection.accept_bi().await {
            let (inner, id, connection) = (self.clone(), id.clone(), connection.clone());
            self.tasks.spawn(async move {
                let header = wire::receive_frame::<proto::StreamHeader>(&mut receive, wire::MAX_LARGE_FRAME);
                let Ok(header) = header.await else { return };
                if !inner.is_welcome(&id) {
                    return;
                }
                match header.content {
                    Some(Content::File(offer)) => {
                        transfer::receive_file(inner, id, offer, send, receive).await;
                    }
                    Some(Content::Browse(request)) => {
                        browse::answer(inner, id, request, send, receive).await;
                    }
                    Some(Content::Media(header)) => {
                        media::receive_media(inner, id, connection, header, send, receive).await;
                    }
                    Some(Content::Message(message)) => {
                        if let Some(message) = message.feature_message {
                            inner.emit(NodeEvent::Message { device_id: id, message });
                        }
                    }
                    Some(Content::Relay(relay)) => inner.relay(id, connection, relay, send, receive).await,
                    None => {}
                }
            });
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
            if self.is_well_connected(id) {
                self.seen_elsewhere(id, address);
                return;
            }
            self.close_if_moved(id, address);
            add_endpoint(peer, address).then(|| peer.clone())
        };
        if let Some(peer) = updated {
            self.emit(NodeEvent::PeerUpdated { peer });
        }
        self.try_again(id);
    }

    /// Makes this the only session of a device, and tells the app with `up`. Fails if
    /// the device was just unpaired.
    fn register(&self, id: &str, session: Session, up: NodeEvent) -> Registration {
        let old = {
            let peers = lock(&self.peers);
            if !peers.contains_key(id) {
                return Registration::NotPaired;
            }
            let started = session.started;
            let mut sessions = lock(&self.sessions);
            // Under this lock, so that `set_paused` cannot miss the new session.
            if self.is_paused(id) {
                return Registration::Paused;
            }
            // Both sides have to decide in the same way, or both sessions would end.
            // Whether a way is needed was judged before the greeting.
            if let Some(current) = sessions.get(id)
                && current.started == started
                && session.attempt.is_older_than(current.attempt)
            {
                lock(&current.before).push(session.all_read);
                return Registration::Late;
            }
            let before = session.before.clone();
            match sessions.insert(id.to_owned(), session) {
                Some(old) if old.started != 0 && started != 0 && old.started != started => {
                    // Not only another way: the app at the other end knows nothing any more.
                    let reason = DisconnectReason::Lost;
                    self.emit(NodeEvent::SessionDown { device_id: id.to_owned(), reason });
                    self.emit(up);
                    Some(Err(old))
                }
                Some(old) => {
                    self.emit(up);
                    lock(&before).push(old.all_read);
                    // The task of the old session sends the rest of the outbox.
                    Some(Ok(old.retire))
                }
                None => {
                    self.emit(up);
                    None
                }
            }
        };
        match old {
            Some(Ok(retire)) => drop(retire.send(())),
            Some(Err(restarted)) => restarted.connection.close(CLOSE_SHUTDOWN, b""),
            None => {}
        }
        self.session_change.send_replace(());
        Registration::Done
    }

    /// Does nothing when a newer session has already taken over.
    fn unregister(&self, id: &str, connection: &Connection, reason: DisconnectReason) {
        let old = {
            let mut sessions = lock(&self.sessions);
            let is_current =
                sessions.get(id).is_some_and(|s| s.connection.stable_id() == connection.stable_id());
            if is_current {
                self.emit(NodeEvent::SessionDown { device_id: id.to_owned(), reason });
                sessions.remove(id)
            } else {
                None
            }
        };
        drop(old);
        self.session_change.send_replace(());
    }

    pub(crate) fn save_paired(&self, peer: &PeerRecord) {
        lock(&self.peers).insert(peer.device_id.clone(), peer.clone());
        // Pairing again means that the user wants the connection.
        self.resume(&peer.device_id);
        self.emit(NodeEvent::Paired { peer: peer.clone() });
    }

    /// Refreshes what we know about a paired device. False if it is not paired.
    fn update_peer(&self, id: &str, hello: &proto::Hello, address: IpAddr) -> bool {
        let updated = {
            let mut peers = lock(&self.peers);
            let is_shared = self.is_address_of_another(&peers, id, hello, address);
            let Some(peer) = peers.get_mut(id) else { return false };
            let before = peer.clone();
            describe(peer, hello, address);
            if is_shared {
                peer.endpoints.clone_from(&before.endpoints);
            }
            // Otherwise a paired phone could turn itself into a PC and introduce others.
            if (peer.kind == DeviceKind::Pc) != (before.kind == DeviceKind::Pc) {
                peer.kind = before.kind;
            }
            (*peer != before).then(|| peer.clone())
        };
        if let Some(peer) = updated {
            self.emit(NodeEvent::PeerUpdated { peer });
        }
        true
    }

    /// A device behind the hotspot of another one seems to have the address of that one,
    /// but cannot be called there.
    fn is_address_of_another(
        &self,
        peers: &HashMap<String, PeerRecord>,
        id: &str,
        hello: &proto::Hello,
        address: IpAddr,
    ) -> bool {
        let seen = format!("{address}:{}", hello.listen_port);
        lock(&self.sessions).iter().any(|(other, session)| {
            other != id
                && session.connection.remote_address().ip() == address
                && peers.get(other).is_some_and(|p| p.endpoints.first() == Some(&seen))
        })
    }

    /// Of two devices the one with the lower id chooses the secret. It is sent in
    /// every session, so that both have the same one even if saving it failed.
    fn share_wake_secret(&self, id: &str) {
        if self.id.as_str() > id {
            return;
        }
        let (peer, is_new) = {
            let mut peers = lock(&self.peers);
            let Some(peer) = peers.get_mut(id) else { return };
            let is_new = peer.wake_secret.len() != wake::SECRET_LEN;
            if is_new {
                peer.wake_secret = random_bytes::<{ wake::SECRET_LEN }>().to_vec();
            }
            (peer.clone(), is_new)
        };
        let secret = peer.wake_secret.clone();
        if is_new {
            self.emit(NodeEvent::PeerUpdated { peer });
        }
        let _ = self.send_control(id, Body::WakeSecret(proto::WakeSecret { secret }));
    }

    fn keep_wake_secret(&self, id: &str, secret: Vec<u8>) {
        if self.id.as_str() < id || secret.len() != wake::SECRET_LEN {
            return;
        }
        let updated = {
            let mut peers = lock(&self.peers);
            let Some(peer) = peers.get_mut(id) else { return };
            if peer.wake_secret == secret {
                return;
            }
            peer.wake_secret = secret;
            peer.clone()
        };
        self.emit(NodeEvent::PeerUpdated { peer: updated });
    }

    /// Paired, and not disconnected by the user.
    fn is_welcome(&self, id: &str) -> bool {
        lock(&self.peers).contains_key(id) && !self.is_paused(id)
    }

    pub(crate) fn is_paused(&self, id: &str) -> bool {
        lock(&self.paused).contains(id)
    }

    fn set_paused(self: &Arc<Self>, id: &str, paused: bool) {
        if paused {
            lock(&self.paused).insert(id.to_owned());
            // The session's own task notices it and cleans up.
            if let Some(session) = lock(&self.sessions).get(id) {
                session.connection.close(CLOSE_PAUSED, b"");
            }
            return;
        }
        if !self.resume(id) {
            return;
        }
        // The other side was refused and waits before it tries again, so this side
        // connects once, even if that is not its task.
        let Some(peer) = lock(&self.peers).get(id).cloned() else { return };
        if !self.is_dialer(&peer) {
            let inner = self.clone();
            self.tasks.spawn(async move {
                if let Ok(Ok(session)) = timeout(CONNECT_TIMEOUT + GREETING_TIMEOUT, inner.dial(&peer)).await {
                    inner.run_session(session).await;
                }
            });
        }
    }

    /// False if the device was not paused.
    fn resume(&self, id: &str) -> bool {
        let changed = lock(&self.paused).remove(id);
        if changed {
            self.session_change.send_replace(());
            // The link may still be waiting after an earlier refusal.
            self.network_change.send_replace(());
        }
        changed
    }

    pub(crate) fn forget(&self, id: &str) {
        lock(&self.paused).remove(id);
        let removed = lock(&self.peers).remove(id).is_some();
        let session = lock(&self.sessions).remove(id);
        if let Some(session) = session {
            session.connection.close(CLOSE_NOT_PAIRED, b"");
        }
        self.session_change.send_replace(());
        if removed {
            self.emit(NodeEvent::PeerRemoved { device_id: id.to_owned() });
        }
        // Last, because the link task itself may be running this function.
        let link = lock(&self.links).remove(id);
        if let Some(link) = link {
            link.task.abort();
        }
    }
}

pub(crate) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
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
        introduced: Vec::new(),
        wake_secret: Vec::new(),
    };
    describe(&mut peer, hello, address);
    peer
}

/// `None` if it may not have arrived.
async fn send_large(connection: &Connection, header: &proto::StreamHeader) -> Option<()> {
    let (mut send, _receive) = connection.open_bi().await.ok()?;
    wire::send_frame(&mut send, header).await.ok()?;
    send.finish().ok()?;
    send.stopped().await.ok()?;
    Some(())
}

/// Every version ends a stream without content at once.
async fn round_trip(connection: &Connection) -> Option<Duration> {
    let started = Instant::now();
    let (mut send, mut receive) = connection.open_bi().await.ok()?;
    wire::send_frame(&mut send, &proto::StreamHeader { content: None }).await.ok()?;
    let _ = receive.read_to_end(1).await;
    connection.close_reason().is_none().then(|| started.elapsed())
}

/// `local` is the own address a connection uses, as far as the system tells it.
fn is_lost(local: Option<IpAddr>, own: &[IpAddr]) -> bool {
    local.is_some_and(|ip| !ip.is_unspecified() && !own.contains(&ip.to_canonical()))
}

/// Only a later start counts, so that a repeated old beacon does no harm.
fn has_restarted(known: u64, seen: u64) -> bool {
    known != 0 && seen > known
}

/// A device with several networks calls from all of them, so only silence counts.
fn has_moved(known: IpAddr, seen: IpAddr, silent_for: Duration) -> bool {
    known != seen && silent_for > SILENCE
}

fn describe(peer: &mut PeerRecord, hello: &proto::Hello, address: IpAddr) {
    peer.name = clean_text(&hello.device_name);
    peer.kind = DeviceKind::from_proto(hello.kind);
    peer.model = clean_text(&hello.model);
    peer.wake_macs = wake::clean_macs(&hello.wake_macs);
    let port = u16::try_from(hello.listen_port).ok().filter(|p| *p != 0);
    if let Some(port) = port.filter(|_| !is_virtual(address)) {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_connection_through_a_network_that_is_gone_is_lost() {
        let router: IpAddr = "192.168.1.7".parse().unwrap();
        let hotspot: IpAddr = "192.168.137.20".parse().unwrap();
        assert!(!is_lost(Some(router), &[router, hotspot]));
        assert!(is_lost(Some(router), &[hotspot]));
        assert!(!is_lost(Some("::ffff:192.168.137.20".parse().unwrap()), &[hotspot]));
        // Not every system tells the address.
        assert!(!is_lost(None, &[hotspot]));
        assert!(!is_lost(Some(Ipv4Addr::UNSPECIFIED.into()), &[hotspot]));
    }

    #[test]
    fn one_address_cannot_take_all_greetings() {
        let (one, other): (IpAddr, IpAddr) = ("10.0.0.1".parse().unwrap(), "10.0.0.2".parse().unwrap());
        let greetings = Greetings::default();
        let taken: Vec<_> = std::iter::from_fn(|| greetings.begin(one)).collect();
        assert_eq!(taken.len(), MAX_GREETINGS_OF_ONE);
        assert!(greetings.begin(other).is_some());
        drop(taken);
        assert!(greetings.begin(one).is_some() && lock(&greetings.0).is_empty());
    }

    #[test]
    fn only_a_later_start_ends_a_session() {
        assert!(has_restarted(1_000, 2_000));
        assert!(!has_restarted(2_000, 2_000));
        assert!(!has_restarted(2_000, 1_000));
        // Version 0.2.0 does not tell.
        assert!(!has_restarted(0, 2_000));
        assert!(!has_restarted(2_000, 0));
    }

    #[test]
    fn both_sides_keep_the_same_of_two_sessions() {
        let attempt = |number, by_higher_id| Attempt { number, by_higher_id };
        assert!(attempt(1, true).is_older_than(attempt(2, false)));
        assert!(!attempt(2, false).is_older_than(attempt(1, true)));
        // Opened by both at the same time: one of them is older, never both or none.
        assert!(attempt(5, false).is_older_than(attempt(5, true)));
        assert!(!attempt(5, true).is_older_than(attempt(5, false)));
        // Version 0.2.0 does not number them.
        assert!(!attempt(0, false).is_older_than(attempt(2, true)));
        assert!(!attempt(2, true).is_older_than(attempt(0, false)));
    }

    #[test]
    fn a_device_has_moved_if_it_calls_from_elsewhere_and_is_silent_here() {
        let (old, new) = ("192.168.1.7".parse().unwrap(), "192.168.137.20".parse().unwrap());
        assert!(has_moved(old, new, SILENCE * 2));
        assert!(!has_moved(old, new, SILENCE / 2));
        assert!(!has_moved(old, old, SILENCE * 2));
    }
}
