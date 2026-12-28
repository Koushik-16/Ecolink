//! Sessions over a simulated Bluetooth stream.

mod air;

use std::net::{SocketAddr, UdpSocket};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, Sender, channel};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use ecolink_core::{
    CallInfo, CallInput, CallsInfo, ClipboardItem, ContactInfo, CoreError, DeviceInfo, DeviceKind, DeviceStatus, FeatureMessage, FileHandle, FileSource, Node,
    MediaFrame, MediaReceiver, MediaSender, NodeConfig, NodeEvent, NodeListener, PeerRecord, PhoneBookInfo, RadioChannel, SendOutcome, SmsThread, SmsThreads,
    StreamAction, StreamInfo, StreamKind,
    TransferState, generate_identity,
};
use tempfile::TempDir;

use air::Air;

/// Longer than the 30 s after which a silent session ends.
const PATIENCE: Duration = Duration::from_secs(45);

struct Forward(Mutex<Sender<NodeEvent>>);

impl NodeListener for Forward {
    fn on_event(&self, event: NodeEvent) {
        let _ = self.0.lock().unwrap().send(event);
    }
}

struct Device {
    node: Arc<Node>,
    events: Receiver<NodeEvent>,
    folder: TempDir,
}

impl Device {
    fn start(kind: DeviceKind, keys: Vec<u8>, peers: Vec<PeerRecord>) -> Self {
        let folder = tempfile::tempdir().unwrap();
        let (sender, events) = channel();
        let config = NodeConfig {
            device: DeviceInfo {
                name: format!("{kind:?}"),
                kind,
                model: String::new(),
                app_version: "1".into(),
            },
            listen_port: 0,
            // Different addresses, so that devices reach each other only where a test lets them.
            bind_address: if kind == DeviceKind::Pc { "127.0.0.2" } else { "127.0.0.1" }.into(),
            discovery: false,
            wake_macs: vec![],
            features: vec!["files".into(), "screen".into(), "calls".into()],
            receive_folder: Some(folder.path().join("received").to_string_lossy().into_owned()),
        };
        let node = Node::start(config, keys, peers, Arc::new(Forward(Mutex::new(sender)))).unwrap();
        Self { node, events, folder }
    }

    fn wait<T>(&self, what: &str, pick: impl Fn(NodeEvent) -> Option<T>) -> T {
        let end = Instant::now() + PATIENCE;
        loop {
            let left = end.saturating_duration_since(Instant::now());
            let event = self.events.recv_timeout(left).unwrap_or_else(|_| panic!("no {what}"));
            if let Some(found) = pick(event) {
                return found;
            }
        }
    }

    /// Address and features of the next session.
    fn wait_up(&self) -> (String, Vec<String>) {
        self.wait("session", |e| match e {
            NodeEvent::SessionUp { address, features, .. } => Some((address, features)),
            _ => None,
        })
    }

    fn wait_down(&self) {
        self.wait("end of the session", |e| matches!(e, NodeEvent::SessionDown { .. }).then_some(()));
    }
}

/// A phone and a PC that know each other, but not where the other one is.
fn paired(endpoint: Option<SocketAddr>) -> (Device, Device) {
    let (phone_keys, pc_keys) = (generate_identity(), generate_identity());
    let phone = Device::start(DeviceKind::Phone, phone_keys.clone(), vec![]);
    let pc = Device::start(DeviceKind::Pc, pc_keys.clone(), vec![]);
    let code = pc.node.show_code(60_000).unwrap();
    let mut pc_record = phone.node.pair(code.text).unwrap();
    let mut phone_record = pc.wait("pairing", |e| match e {
        NodeEvent::Paired { peer } => Some(peer),
        _ => None,
    });
    phone.node.stop();
    pc.node.stop();
    pc_record.endpoints = endpoint.iter().map(ToString::to_string).collect();
    phone_record.endpoints.clear();
    let phone = Device::start(DeviceKind::Phone, phone_keys, vec![pc_record]);
    let pc = Device::start(DeviceKind::Pc, pc_keys, vec![phone_record]);
    (phone, pc)
}

fn connect(phone: &Device, pc: &Device) -> Arc<Air> {
    air::connect(&phone.node, &pc.node)
}

fn file(folder: &Path, name: &str, size: usize) -> FileSource {
    let path = folder.join(name);
    std::fs::write(&path, vec![7; size]).unwrap();
    FileSource {
        handle: FileHandle::Path { path: path.to_string_lossy().into_owned() },
        name: name.into(),
        modified_ms: 0,
    }
}

#[test]
fn bluetooth_carries_messages_and_small_files_only() {
    let (phone, pc) = paired(None);
    let air = connect(&phone, &pc);
    for device in [&phone, &pc] {
        let (address, features) = device.wait_up();
        assert_eq!(address, "bluetooth");
        assert_eq!(features, ["files", "calls"]);
    }

    pc.node.set_status(DeviceStatus { features: vec!["files".into(), "calls".into(), "screen".into()], ..Default::default() });
    phone.wait("filtered status", |e| match e {
        NodeEvent::Status { status, .. } if !status.features.is_empty() => {
            assert_eq!(status.features, ["files", "calls"]);
            Some(())
        }
        _ => None,
    });

    let text = "x".repeat(200_000); // Larger than a message on the control stream.
    let item = ClipboardItem { text: text.clone(), ..Default::default() };
    phone.node.send(pc.node.device_id(), FeatureMessage::Clipboard(item)).unwrap();
    let arrived = pc.wait("message", |e| match e {
        NodeEvent::Message { message: FeatureMessage::Clipboard(item), .. } => Some(item.text),
        _ => None,
    });
    assert!(arrived == text);

    // Contacts, calls and texts of a phone, as many as a real one has.
    let contact = |i: u32| ContactInfo { name: format!("Contact {i}"), numbers: vec![format!("+91 98765 {i:05}")], ..Default::default() };
    let book = PhoneBookInfo { contacts: (0..2000).map(contact).collect(), ..Default::default() };
    let call = CallInfo { id: "1".into(), number: "+91 98765 00001".into(), state: "ringing".into(), ..Default::default() };
    let calls = CallsInfo { calls: vec![call], ..Default::default() };
    let thread = |i: u32| SmsThread { id: i.to_string(), last_text: "See you at six".into(), ..Default::default() };
    let threads = SmsThreads { threads: (0..200).map(thread).collect(), ..Default::default() };
    for message in [
        FeatureMessage::PhoneBook(book),
        FeatureMessage::Calls(calls),
        FeatureMessage::SmsThreads(threads),
    ] {
        phone.node.send(pc.node.device_id(), message.clone()).unwrap();
        pc.wait("the same message", |e| match e {
            NodeEvent::Message { message: arrived, .. } => (arrived == message).then_some(()),
            _ => None,
        });
    }
    let dial = CallInput { action: "dial".into(), value: "+91 98765 00001".into(), ..Default::default() };
    pc.node.send(phone.node.device_id(), FeatureMessage::CallInput(dial.clone())).unwrap();
    phone.wait("the number to call", |e| match e {
        NodeEvent::Message { message: FeatureMessage::CallInput(input), .. } => (input == dial).then_some(()),
        _ => None,
    });

    let stop = StreamAction::Stop(String::new());
    let refused = phone.node.control_stream(pc.node.device_id(), StreamKind::Screen, stop);
    assert!(matches!(refused, Err(CoreError::NotConnected)));

    let large = file(phone.folder.path(), "large.bin", 21 * 1024 * 1024);
    let large = phone.node.send_file(pc.node.device_id(), large).unwrap();
    let small = file(phone.folder.path(), "small.bin", 100_000);
    let small = phone.node.send_file(pc.node.device_id(), small).unwrap();
    phone.wait("small file", |e| match e {
        NodeEvent::Transfer { transfer } => {
            assert!(transfer.id != large || transfer.state == TransferState::Waiting, "too large for Bluetooth");
            (transfer.id == small && transfer.state == TransferState::Done).then_some(())
        }
        _ => None,
    });

    air.disconnect();
    phone.wait_down();
    pc.wait_down();
    // The next stream works like the first one.
    connect(&phone, &pc);
    assert_eq!(phone.wait_up().0, "bluetooth");
}

#[test]
fn an_unknown_device_cannot_use_bluetooth() {
    let (phone, _pc) = paired(None);
    let stranger = Device::start(DeviceKind::Pc, generate_identity(), vec![]);
    let air = connect(&phone, &stranger);
    let end = Instant::now() + PATIENCE;
    while !air.closed.load(Ordering::Relaxed) {
        assert!(Instant::now() < end, "the stream stays open");
        std::thread::sleep(Duration::from_millis(20));
    }
    let up = |e: NodeEvent| matches!(e, NodeEvent::SessionUp { .. });
    assert!(!phone.events.try_iter().any(up) && !stranger.events.try_iter().any(up));
}

/// Passes packets between the phone and the PC while the "network" is on. Of
/// `lose` packets it loses the first one.
fn relay(on: Arc<AtomicBool>, target: Arc<OnceLock<SocketAddr>>, lose: Option<usize>) -> SocketAddr {
    uneven_relay(on.clone(), on, target, lose)
}

/// The two directions can be switched off on their own.
fn uneven_relay(
    to_pc: Arc<AtomicBool>,
    to_phone: Arc<AtomicBool>,
    target: Arc<OnceLock<SocketAddr>>,
    lose: Option<usize>,
) -> SocketAddr {
    // An address of its own: what a device learns from it does not lead to the other one.
    let socket = UdpSocket::bind("127.0.0.3:0").unwrap();
    let address = socket.local_addr().unwrap();
    std::thread::spawn(move || {
        let mut phone = None;
        let mut buffer = [0; 2048];
        let mut count = 0;
        loop {
            // Windows reports closed ports as errors here.
            let Ok((length, from)) = socket.recv_from(&mut buffer) else { continue };
            let Some(pc) = target.get().copied() else { continue };
            if from != pc {
                phone = Some(from);
            }
            let to = if from == pc { phone } else { Some(pc) };
            count += 1;
            if lose.is_some_and(|n| count % n == 1) {
                continue;
            }
            if let Some(to) = to
                && if from == pc { &to_phone } else { &to_pc }.load(Ordering::Relaxed)
            {
                let _ = socket.send_to(&buffer[..length], to);
            }
        }
    });
    address
}

#[test]
fn the_network_replaces_bluetooth_and_is_replaced_when_it_is_gone() {
    let (network, pc_address) = (Arc::new(AtomicBool::new(false)), Arc::new(OnceLock::new()));
    let address = relay(network.clone(), pc_address.clone(), None);
    let (phone, pc) = paired(Some(address));
    pc_address.set(SocketAddr::from(([127, 0, 0, 2], pc.node.listen_port()))).unwrap();

    connect(&phone, &pc);
    assert_eq!(phone.wait_up().0, "bluetooth");
    assert_eq!(pc.wait_up().0, "bluetooth");

    network.store(true, Ordering::Relaxed);
    phone.node.network_changed();
    assert_eq!(phone.wait_up().0, address.to_string());
    assert_ne!(pc.wait_up().0, "bluetooth");

    // Not needed now, so nothing changes.
    let air = connect(&phone, &pc);
    let end = Instant::now() + PATIENCE;
    while !air.closed.load(Ordering::Relaxed) {
        assert!(Instant::now() < end, "an unused stream stays open");
        std::thread::sleep(Duration::from_millis(20));
    }

    network.store(false, Ordering::Relaxed);
    phone.wait_down();
    connect(&phone, &pc);
    assert_eq!(phone.wait_up().0, "bluetooth");
    phone.node.stop();
    pc.wait_down();
}

fn take_sound(device: &Device) -> Arc<MediaReceiver> {
    let id = device.wait("sound", |e| match e {
        NodeEvent::StreamStarted { kind: StreamKind::SystemAudio, stream_id, .. } => Some(stream_id),
        _ => None,
    });
    device.node.take_stream(id).unwrap()
}

/// Sends until the stream ends, as an app does.
fn end_of(sender: &MediaSender) -> SendOutcome {
    let end = Instant::now() + PATIENCE;
    loop {
        match sender.send(MediaFrame { data: vec![5; 300], time_us: 0, key: true }) {
            SendOutcome::Sent | SendOutcome::Dropped => {}
            ended => return ended,
        }
        assert!(Instant::now() < end, "the stream goes on");
        std::thread::sleep(Duration::from_millis(20));
    }
}

#[test]
fn only_compressed_sound_goes_over_bluetooth_and_a_new_way_needs_a_new_stream() {
    let (network, pc_address) = (Arc::new(AtomicBool::new(false)), Arc::new(OnceLock::new()));
    let address = relay(network.clone(), pc_address.clone(), None);
    let (phone, pc) = paired(Some(address));
    pc_address.set(SocketAddr::from(([127, 0, 0, 2], pc.node.listen_port()))).unwrap();
    connect(&phone, &pc);
    assert_eq!(phone.wait_up().0, "bluetooth");
    assert_eq!(pc.wait_up().0, "bluetooth");

    // Without the feature `opus`, the other device could not play it.
    for (codec, left) in [("other", vec!["files"]), ("opus", vec!["files", "speaker", "opus"])] {
        let features = ["files", "speaker", "camera", codec].map(String::from).to_vec();
        pc.node.set_status(DeviceStatus { features, ..Default::default() });
        phone.wait("features", |e| match e {
            NodeEvent::Status { status, .. } if status.features.contains(&codec.to_string()) => {
                let known: Vec<_> = status.features.iter().filter(|f| *f != "other").collect();
                assert_eq!(known, left);
                Some(())
            }
            _ => None,
        });
    }

    let sound = |codec: &str| StreamInfo { codec: codec.into(), sample_rate: 48_000, channels: 2, ..Default::default() };
    let open = |kind, codec| phone.node.open_stream(pc.node.device_id(), kind, sound(codec));
    assert!(matches!(open(StreamKind::SystemAudio, "audio/raw"), Err(CoreError::NotConnected)));
    assert!(matches!(open(StreamKind::Camera, "audio/opus"), Err(CoreError::NotConnected)));

    let sender = open(StreamKind::SystemAudio, "audio/opus").unwrap();
    let stream = take_sound(&pc);
    assert_eq!(sender.send(MediaFrame { data: vec![1, 2], time_us: 7, key: true }), SendOutcome::Sent);
    assert_eq!(stream.next().unwrap().data, [1, 2]);

    // The network is back, where the sound can be better.
    let reader = std::thread::spawn(move || while stream.next().is_some() {});
    network.store(true, Ordering::Relaxed);
    phone.node.network_changed();
    assert_eq!(end_of(&sender), SendOutcome::WayChanged);
    let sender = open(StreamKind::SystemAudio, "audio/raw").unwrap();
    let stream = take_sound(&pc);
    assert_eq!(sender.send(MediaFrame { data: vec![3], time_us: 8, key: true }), SendOutcome::Sent);
    assert_eq!(stream.next().unwrap().data, [3]);

    stream.stop();
    assert_eq!(end_of(&sender), SendOutcome::Closed);
    reader.join().unwrap();
}

#[test]
fn a_disconnected_device_stays_away_until_it_is_wanted_again() {
    let (network, pc_address) = (Arc::new(AtomicBool::new(true)), Arc::new(OnceLock::new()));
    let (phone, pc) = paired(Some(relay(network, pc_address.clone(), None)));
    pc_address.set(SocketAddr::from(([127, 0, 0, 2], pc.node.listen_port()))).unwrap();
    phone.node.network_changed();
    phone.wait_up();
    pc.wait_up();

    let up = |e: NodeEvent| matches!(e, NodeEvent::SessionUp { .. });
    // The phone is the one that calls, but either side can disconnect.
    for (here, there) in [(&phone, &pc), (&pc, &phone)] {
        here.node.set_paused(there.node.device_id(), true);
        here.wait_down();
        there.wait_down();
        phone.node.network_changed();
        // Nor over Bluetooth.
        let air = connect(&phone, &pc);
        std::thread::sleep(Duration::from_secs(2));
        assert!(!here.events.try_iter().any(up) && !there.events.try_iter().any(up));
        air.disconnect();

        here.node.set_paused(there.node.device_id(), false);
        phone.node.network_changed();
        here.wait_up();
        there.wait_up();
    }
}

/// The first message of the hybrid key exchange needs two packets.
#[test]
fn devices_connect_although_packets_are_lost() {
    let (network, pc_address) = (Arc::new(AtomicBool::new(true)), Arc::new(OnceLock::new()));
    let address = relay(network, pc_address.clone(), Some(3));
    let (phone, pc) = paired(Some(address));
    pc_address.set(SocketAddr::from(([127, 0, 0, 2], pc.node.listen_port()))).unwrap();
    phone.node.network_changed();
    assert_eq!(phone.wait_up().0, address.to_string());
    pc.wait_up();
}

/// Behind another hotspot, answers can go to the wrong device.
#[test]
fn a_device_that_gets_no_answers_does_not_count_as_connected() {
    let (to_pc, to_phone) = (Arc::new(AtomicBool::new(true)), Arc::new(AtomicBool::new(true)));
    let pc_address = Arc::new(OnceLock::new());
    let (phone, pc) = paired(Some(uneven_relay(to_pc.clone(), to_phone, pc_address.clone(), None)));
    pc_address.set(SocketAddr::from(([127, 0, 0, 2], pc.node.listen_port()))).unwrap();
    phone.node.network_changed();
    phone.wait_up();
    let latency = |e: &NodeEvent| matches!(e, NodeEvent::Latency { .. });
    // Usually there is one every 3 seconds.
    std::thread::sleep(Duration::from_secs(10));
    let events: Vec<_> = phone.events.try_iter().collect();
    assert!(events.iter().filter(|e| latency(e)).count() >= 2, "{events:?}");
    to_pc.store(false, Ordering::Relaxed);
    std::thread::sleep(Duration::from_secs(12));
    while phone.events.try_recv().is_ok() {}
    std::thread::sleep(Duration::from_secs(12));
    assert_eq!(phone.events.try_iter().filter(latency).count(), 0);
    // It also ends in time, although the PC can still be heard.
    let started = Instant::now();
    phone.wait_down();
    assert!(started.elapsed() < Duration::from_secs(12));
}

/// Apps say after 12 seconds that they check the connection.
#[test]
fn an_idle_connection_does_not_look_silent() {
    let (phone, pc) = paired(None);
    connect(&phone, &pc);
    phone.wait_up();
    pc.wait_up();
    let start = Instant::now();
    let mut last = [start; 2];
    while start.elapsed() < Duration::from_secs(25) {
        std::thread::sleep(Duration::from_millis(50));
        for (device, last) in [&phone, &pc].into_iter().zip(&mut last) {
            if device.events.try_iter().any(|e| matches!(e, NodeEvent::Latency { .. })) {
                *last = Instant::now();
            }
            assert!(last.elapsed() < Duration::from_secs(8), "silent");
        }
    }
}

/// Passes everything to the phone at once, but only `rate` bytes per second to the PC.
fn slow_relay(target: Arc<OnceLock<SocketAddr>>, rate: usize) -> SocketAddr {
    let socket = UdpSocket::bind("127.0.0.3:0").unwrap();
    let address = socket.local_addr().unwrap();
    // As in a router, there is little room for packets that wait.
    let (queue, waiting) = std::sync::mpsc::sync_channel::<Vec<u8>>(60);
    let (out, pc) = (socket.try_clone().unwrap(), target.clone());
    std::thread::spawn(move || {
        let mut free = Instant::now();
        while let Ok(packet) = waiting.recv() {
            free = free.max(Instant::now()) + Duration::from_secs_f64(packet.len() as f64 / rate as f64);
            std::thread::sleep(free.saturating_duration_since(Instant::now()));
            let _ = out.send_to(&packet, pc.get().unwrap());
        }
    });
    std::thread::spawn(move || {
        let mut phone = None;
        let mut buffer = [0; 2048];
        loop {
            let Ok((length, from)) = socket.recv_from(&mut buffer) else { continue };
            if target.get() == Some(&from) {
                if let Some(phone) = phone {
                    let _ = socket.send_to(&buffer[..length], phone);
                }
            } else if target.get().is_some() {
                phone = Some(from);
                let _ = queue.try_send(buffer[..length].to_vec());
            }
        }
    });
    address
}

/// Everything works at the same time, also in slow Wi-Fi: a video leaves room for a file,
/// and neither of them holds up what the user does.
#[test]
fn video_files_and_messages_share_a_slow_network() {
    const RATE: usize = 600_000;
    let pc_address = Arc::new(OnceLock::new());
    let (phone, pc) = paired(Some(slow_relay(pc_address.clone(), RATE)));
    pc_address.set(SocketAddr::from(([127, 0, 0, 2], pc.node.listen_port()))).unwrap();
    phone.node.network_changed();
    phone.wait_up();
    pc.wait_up();

    let sender = phone.node.open_stream(pc.node.device_id(), StreamKind::Camera, StreamInfo::default()).unwrap();
    let id = pc.wait("stream", |e| match e {
        NodeEvent::StreamStarted { stream_id, .. } => Some(stream_id),
        _ => None,
    });
    let stream = pc.node.take_stream(id).unwrap();
    let shown = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let count = shown.clone();
    std::thread::spawn(move || {
        while let Some(frame) = stream.next() {
            count.fetch_add(frame.data.len(), Ordering::Relaxed);
        }
    });
    let folder = tempfile::tempdir().unwrap();
    phone.node.send_file(pc.node.device_id(), file(folder.path(), "photo.jpg", 20 << 20)).unwrap();

    // The video alone would need twice of what the network can carry.
    let started = Instant::now();
    let (mut arrived, mut waited) = (0, vec![]);
    let mut sent = Vec::<Instant>::new();
    while started.elapsed() < Duration::from_secs(8) {
        let _ = sender.send(MediaFrame { data: vec![1; 40_000], time_us: 0, key: true });
        if sent.len() < started.elapsed().as_millis() as usize / 200 {
            let message = FeatureMessage::NotificationRemoved(sent.len().to_string());
            phone.node.send(pc.node.device_id(), message).unwrap();
            sent.push(Instant::now());
        }
        let next = Instant::now() + Duration::from_millis(33);
        while let Ok(event) = pc.events.recv_timeout(next.saturating_duration_since(Instant::now())) {
            match event {
                NodeEvent::Message { message: FeatureMessage::NotificationRemoved(number), .. } => {
                    waited.push(sent[number.parse::<usize>().unwrap()].elapsed());
                }
                NodeEvent::Transfer { transfer } => arrived = transfer.transferred,
                _ => {}
            }
        }
    }
    waited.sort();
    let video = shown.load(Ordering::Relaxed);
    let typical = waited.get(waited.len() / 2).copied().unwrap_or(Duration::MAX);
    println!("file {arrived}, video {video}, {} of {} messages, typically {typical:?}", waited.len(), sent.len());
    assert!(arrived > RATE as u64, "the file starves: {arrived}");
    assert!(video > RATE, "the video starves: {video}");
    assert!(waited.len() + 3 >= sent.len(), "messages are held up");
    assert!(typical < Duration::from_millis(400), "messages wait for {typical:?}");
}
