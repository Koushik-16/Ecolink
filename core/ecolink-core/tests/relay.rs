//! Devices that do not reach each other directly, and changes between ways.

mod air;

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, Sender, channel};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use ecolink_core::{
    ClipboardItem, DeviceInfo, DeviceKind, FeatureMessage, FileHandle, FileSource, MediaFrame, Node,
    NodeConfig, NodeEvent, NodeListener, PeerRecord, SendOutcome, StreamInfo, StreamKind, TransferState,
    generate_identity,
};
use tempfile::TempDir;

const PATIENCE: Duration = Duration::from_secs(20);

struct Forward {
    events: Mutex<Sender<NodeEvent>>,
    /// The way to each connected device, only from the events.
    ways: Arc<Mutex<HashMap<String, String>>>,
    features: Arc<Mutex<HashMap<String, Vec<String>>>>,
    latencies: Arc<Mutex<HashMap<String, u32>>>,
}

impl NodeListener for Forward {
    fn on_event(&self, event: NodeEvent) {
        match &event {
            NodeEvent::Latency { device_id, rtt_ms } => {
                self.latencies.lock().unwrap().insert(device_id.clone(), *rtt_ms);
            }
            NodeEvent::SessionUp { device_id, address, features } => {
                self.features.lock().unwrap().insert(device_id.clone(), features.clone());
                self.ways.lock().unwrap().insert(device_id.clone(), address.clone());
            }
            NodeEvent::SessionDown { device_id, .. } => {
                self.ways.lock().unwrap().remove(device_id);
            }
            _ => {}
        }
        let _ = self.events.lock().unwrap().send(event);
    }
}

struct Device {
    node: Arc<Node>,
    events: Receiver<NodeEvent>,
    ways: Arc<Mutex<HashMap<String, String>>>,
    features: Arc<Mutex<HashMap<String, Vec<String>>>>,
    latencies: Arc<Mutex<HashMap<String, u32>>>,
    folder: TempDir,
}

impl Device {
    fn start(kind: DeviceKind, keys: Vec<u8>, port: u16, peers: Vec<PeerRecord>) -> Self {
        let folder = tempfile::tempdir().unwrap();
        let (sender, events) = channel();
        let config = NodeConfig {
            device: DeviceInfo { name: format!("{kind:?}"), kind, model: String::new(), app_version: "1".into() },
            listen_port: port,
            bind_address: "127.0.0.1".into(),
            discovery: false,
            wake_macs: vec![],
            features: vec!["files".into(), "screen".into()],
            receive_folder: Some(folder.path().join("received").to_string_lossy().into_owned()),
        };
        let ways = Arc::<Mutex<HashMap<String, String>>>::default();
        let features = Arc::<Mutex<HashMap<String, Vec<String>>>>::default();
        let latencies = Arc::<Mutex<HashMap<String, u32>>>::default();
        let listener = Forward {
            events: Mutex::new(sender),
            ways: ways.clone(),
            features: features.clone(),
            latencies: latencies.clone(),
        };
        let node = Node::start(config, keys, peers, Arc::new(listener)).unwrap();
        assert!(port == 0 || node.listen_port() == port, "port {port} is still in use");
        Self { node, events, ways, features, latencies, folder }
    }

    fn id(&self) -> String {
        self.node.device_id()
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

    fn way(&self, to: &Device) -> Option<String> {
        self.ways.lock().unwrap().get(&to.id()).cloned()
    }

    fn offers_live(&self, to: &Device) -> bool {
        self.features.lock().unwrap()[&to.id()].contains(&"screen".into())
    }

    /// Waits until both agree on a way that fits.
    fn wait_way(&self, to: &Device, fits: impl Fn(&str) -> bool) {
        let end = Instant::now() + PATIENCE;
        loop {
            let ways = (self.way(to), to.way(self));
            if let (Some(here), Some(there)) = &ways
                && fits(here)
                && fits(there)
            {
                return;
            }
            assert!(Instant::now() < end, "wrong way: {ways:?}");
            std::thread::sleep(Duration::from_millis(20));
        }
    }

    /// A text arrives at the other side, in this moment.
    fn reaches(&self, to: &Device, text: &str) -> bool {
        let message = FeatureMessage::Clipboard(ClipboardItem { text: text.into(), ..Default::default() });
        if self.node.send(to.id(), message.clone()).is_err() {
            return false;
        }
        let end = Instant::now() + Duration::from_secs(3);
        while let Ok(event) = to.events.recv_timeout(end.saturating_duration_since(Instant::now())) {
            if matches!(event, NodeEvent::Message { message: received, .. } if received == message) {
                return true;
            }
        }
        false
    }
}

/// Paired devices, but only the pairs in `direct` reach each other.
fn network(kinds: &[DeviceKind], direct: &[(usize, usize)]) -> Vec<Device> {
    network_where(kinds, |one, other| direct.contains(&(one, other)) || direct.contains(&(other, one)))
}

/// Paired devices, where `reaches` tells whether the first one can call the second one.
fn network_where(kinds: &[DeviceKind], reaches: impl Fn(usize, usize) -> bool) -> Vec<Device> {
    // Nobody listens on the discard port.
    network_with(kinds, |from, to, port| if reaches(from, to) { port } else { 9 })
}

/// Paired devices, where `port` tells how the first one reaches the port of the second one.
fn network_with(kinds: &[DeviceKind], port: impl Fn(usize, usize, u16) -> u16) -> Vec<Device> {
    let keys: Vec<_> = kinds.iter().map(|_| generate_identity()).collect();
    let devices: Vec<_> = kinds.iter().zip(&keys).map(|(kind, k)| Device::start(*kind, k.clone(), 0, vec![])).collect();
    let mut records = vec![vec![]; kinds.len()];
    for one in 0..kinds.len() {
        for other in one + 1..kinds.len() {
            let code = devices[other].node.show_code(60_000).unwrap();
            records[one].push((other, devices[one].node.pair(code.text).unwrap()));
            let peer = devices[other].wait("pairing", |e| match e {
                NodeEvent::Paired { peer } if peer.device_id == devices[one].id() => Some(peer),
                _ => None,
            });
            records[other].push((one, peer));
        }
    }
    let ports: Vec<_> = devices.iter().map(|d| d.node.listen_port()).collect();
    devices.iter().for_each(|d| d.node.stop());
    drop(devices);
    let start = |index: usize| {
        let peers = records[index].iter().map(|(other, record)| {
            let port = port(index, *other, ports[*other]);
            PeerRecord { endpoints: vec![format!("127.0.0.1:{port}")], ..record.clone() }
        });
        Device::start(kinds[index], keys[index].clone(), ports[index], peers.collect())
    };
    (0..kinds.len()).map(start).collect()
}

use DeviceKind::{Pc, Phone, Tablet};

fn send_file(from: &Device, to: &Device, size: usize) {
    let data: Vec<u8> = (0..size).map(|i| (i / 7 + i % 251) as u8).collect();
    let path = from.folder.path().join("source.bin");
    std::fs::write(&path, &data).unwrap();
    let source = FileSource {
        handle: FileHandle::Path { path: path.to_string_lossy().into_owned() },
        name: "a.bin".into(),
        modified_ms: 1_700_000_000_000,
    };
    from.node.send_file(to.id(), source).unwrap();
    let path = to.wait("file", |e| match e {
        NodeEvent::Transfer { transfer } if transfer.state == TransferState::Done && !transfer.outgoing => transfer.path,
        _ => None,
    });
    assert!(std::fs::read(path).unwrap() == data, "the file differs");
}

#[test]
fn devices_in_different_networks_connect_through_a_common_one() {
    // One phone is on the hotspot of the tablet, the other one on the Wi-Fi.
    let all = network(&[Tablet, Phone, Phone], &[(0, 1), (0, 2)]);
    let (hub, one, other) = (&all[0], &all[1], &all[2]);
    let through_hub = format!("relay:{}", hub.id());
    one.wait_way(other, |way| way == through_hub);
    assert!(one.reaches(other, "one way") && other.reaches(one, "and back"));
    send_file(one, other, 20_000_000);
    send_file(other, one, 1_000);

    // Without the device in between they are apart, and with it they come back.
    hub.node.set_paused(one.id(), true);
    let end = Instant::now() + PATIENCE;
    while one.way(other).is_some() || other.way(one).is_some() {
        assert!(Instant::now() < end, "still connected");
        std::thread::sleep(Duration::from_millis(20));
    }
    hub.node.set_paused(one.id(), false);
    one.wait_way(other, |way| way == through_hub);
}

#[test]
fn a_pc_in_between_helps_until_the_direct_way_works() {
    // The two do not know the address of each other, but the PC does.
    let all = network(&[Pc, Phone, Tablet], &[(0, 1), (0, 2)]);
    all[1].wait_way(&all[2], |way| way.starts_with("127.0.0.1:"));
    assert!(all[1].reaches(&all[2], "direct"));
}

#[test]
fn a_second_device_in_between_is_possible() {
    // Phones on the hotspots of two tablets, which are both on the Wi-Fi.
    let all = network(&[Tablet, Tablet, Phone, Phone], &[(0, 1), (0, 2), (1, 3)]);
    for one in 0..all.len() {
        for other in one + 1..all.len() {
            let is_direct = [(0, 1), (0, 2), (1, 3)].contains(&(one, other));
            all[one].wait_way(&all[other], |way| way.starts_with("relay:") != is_direct);
        }
    }
    assert!(all[2].reaches(&all[3], "two in between") && all[3].reaches(&all[2], "and back"));
    send_file(&all[2], &all[3], 3_000_000);
}

#[test]
fn a_live_stream_goes_on_when_the_way_changes() {
    let all = network(&[Tablet, Phone, Phone], &[(0, 1), (0, 2)]);
    let (from, to) = (&all[1], &all[2]);
    from.wait_way(to, |way| way.starts_with("relay:"));
    let sender = from.node.open_stream(to.id(), StreamKind::Screen, StreamInfo::default()).unwrap();
    let id = to.wait("stream", |e| match e {
        NodeEvent::StreamStarted { stream_id, .. } => Some(stream_id),
        _ => None,
    });
    let stream = to.node.take_stream(id).unwrap();
    let frame = |number: i64, key| MediaFrame { data: vec![number as u8; 9_000], time_us: number, key };
    let stopped = AtomicBool::new(false);
    std::thread::scope(|scope| {
        let received = scope.spawn(|| {
            let (mut numbers, mut last) = (vec![], -1);
            while let Some(frame) = stream.next() {
                // After a gap, only a key frame can be shown.
                assert!(frame.time_us == last + 1 || frame.key && frame.time_us > last);
                assert!(frame.data.iter().all(|b| *b == frame.time_us as u8));
                last = frame.time_us;
                numbers.push(last);
            }
            numbers
        });
        scope.spawn(|| {
            let mut needs_key = true;
            for number in 0.. {
                if stopped.load(Ordering::Relaxed) {
                    break;
                }
                match sender.send(frame(number, needs_key)) {
                    SendOutcome::Sent => needs_key = false,
                    SendOutcome::Dropped => needs_key = true,
                    SendOutcome::Closed | SendOutcome::WayChanged => panic!("the stream ended"),
                }
                std::thread::sleep(Duration::from_millis(5));
            }
            sender.stop();
        });
        std::thread::sleep(Duration::from_secs(1));
        // From now on they reach each other directly.
        from.node.pair(to.node.show_code(60_000).unwrap().text).unwrap();
        from.wait_way(to, |way| way.starts_with("127.0.0.1:"));
        std::thread::sleep(Duration::from_secs(2));
        stopped.store(true, Ordering::Relaxed);
        let started = Instant::now();
        let numbers = received.join().unwrap();
        assert!(started.elapsed() < Duration::from_secs(1), "the end came late");
        assert!(numbers.len() > 200, "only {} frames", numbers.len());
        assert!(numbers.last().unwrap() - numbers[0] > 300, "the picture stopped");
    });
    while let Ok(event) = to.events.try_recv() {
        assert!(!matches!(event, NodeEvent::StreamStarted { .. }), "a second stream");
    }
}

#[test]
fn a_device_with_bluetooth_connects_two_networks() {
    // A phone on the hotspot of another one, which has Bluetooth to a PC elsewhere.
    let all = network(&[Tablet, Phone, Pc, Tablet], &[(0, 1), (1, 3), (2, 3)]);
    let (bridge, phone, pc, better) = (&all[0], &all[1], &all[2], &all[3]);
    phone.node.set_paused(better.id(), true);
    let _air = air::connect(&bridge.node, &pc.node);
    bridge.wait_way(pc, |way| way == "bluetooth");
    let through = |hub: &Device| format!("relay:{}", hub.id());
    phone.wait_way(pc, |way| way == format!("bluetooth:{}", bridge.id()));
    // Both know that it is too slow for live streams.
    assert!(!phone.offers_live(pc) && !pc.offers_live(phone));
    assert!(phone.reaches(pc, "there") && pc.reaches(phone, "back"));
    // Both show the same latency.
    let end = Instant::now() + PATIENCE;
    loop {
        let shown = |at: &Device, of: &Device| at.latencies.lock().unwrap().get(&of.id()).copied();
        let (here, there) = (shown(phone, pc), shown(pc, phone));
        if here.is_some() && here == there {
            break;
        }
        assert!(Instant::now() < end, "different latencies: {here:?} {there:?}");
        std::thread::sleep(Duration::from_millis(50));
    }
    // A way without Bluetooth takes over.
    phone.node.set_paused(better.id(), false);
    phone.wait_way(pc, |way| way == through(better));
    assert!(phone.offers_live(pc) && pc.offers_live(phone));
    assert!(phone.reaches(pc, "there") && pc.reaches(phone, "back"));
}

#[test]
fn a_way_leads_over_bluetooth_only_once() {
    let all = network(&[Tablet, Phone, Phone], &[]);
    let (bridge, one, other) = (&all[0], &all[1], &all[2]);
    let _air = (air::connect(&bridge.node, &one.node), air::connect(&bridge.node, &other.node));
    bridge.wait_way(one, |way| way == "bluetooth");
    bridge.wait_way(other, |way| way == "bluetooth");
    std::thread::sleep(Duration::from_secs(7));
    assert_eq!((one.way(other), other.way(one)), (None, None));
}

/// A hotspot may give its guest the same port outside. The packets for its own EcoLink
/// would then arrive at the guest.
#[test]
fn outgoing_sessions_have_a_port_of_their_own() {
    let all = network(&[Pc, Phone], &[(0, 1)]);
    all[0].wait_way(&all[1], |_| true);
    let seen: std::net::SocketAddr = all[0].way(&all[1]).unwrap().parse().unwrap();
    assert_ne!(seen.port(), all[1].node.listen_port());
}

/// Passes packets on between one device and `target`, until it swallows them all.
fn forwarder(target: u16, is_broken: Arc<AtomicBool>) -> u16 {
    let inside = Arc::new(std::net::UdpSocket::bind("127.0.0.1:0").unwrap());
    let outside = Arc::new(std::net::UdpSocket::bind("127.0.0.1:0").unwrap());
    outside.connect(("127.0.0.1", target)).unwrap();
    let port = inside.local_addr().unwrap().port();
    let caller = Arc::new(Mutex::new(None));
    let (from, to, last, broken) = (inside.clone(), outside.clone(), caller.clone(), is_broken.clone());
    std::thread::spawn(move || {
        let mut packet = [0; 65_536];
        loop {
            let Ok((size, address)) = from.recv_from(&mut packet) else { continue };
            *last.lock().unwrap() = Some(address);
            if !broken.load(Ordering::Relaxed) {
                let _ = to.send(&packet[..size]);
            }
        }
    });
    std::thread::spawn(move || {
        let mut packet = [0; 65_536];
        loop {
            let Ok(size) = outside.recv(&mut packet) else { continue };
            if let Some(address) = *caller.lock().unwrap()
                && !is_broken.load(Ordering::Relaxed)
            {
                let _ = inside.send_to(&packet[..size], address);
            }
        }
    });
    port
}

/// A way that suddenly swallows everything is replaced long before its session times out.
#[test]
fn a_silent_connection_is_replaced_soon() {
    let is_broken = Arc::new(AtomicBool::new(false));
    let way = Mutex::new(0);
    let all = network_with(&[Pc, Phone], |from, _, port| {
        if from == 0 {
            return 9;
        }
        *way.lock().unwrap() = forwarder(port, is_broken.clone());
        *way.lock().unwrap()
    });
    let (pc, phone) = (&all[0], &all[1]);
    let through = format!("127.0.0.1:{}", way.lock().unwrap());
    phone.wait_way(pc, |_| true);
    assert_eq!(phone.way(pc), Some(through.clone()));
    is_broken.store(true, Ordering::Relaxed);
    let start = Instant::now();
    while phone.way(pc).is_none_or(|way| way == through) {
        assert!(start.elapsed() < Duration::from_secs(20), "still silent");
        std::thread::sleep(Duration::from_millis(50));
    }
    assert!(phone.reaches(pc, "again") && pc.reaches(phone, "and back"));
}

/// The hotspot or the firewall of a PC may let nothing in. Then the PC has to call.
#[test]
fn one_direction_is_enough_to_connect() {
    for kinds in [[Pc, Phone], [Phone, Tablet]] {
        for caller in [0, 1] {
            let all = network_where(&kinds, |from, _| from == caller);
            all[0].wait_way(&all[1], |way| way.starts_with("127.0.0.1:"));
            assert!(all[0].reaches(&all[1], "there") && all[1].reaches(&all[0], "and back"));
        }
    }
}

fn text(text: String) -> FeatureMessage {
    FeatureMessage::Clipboard(ClipboardItem { text, ..Default::default() })
}

#[test]
fn no_message_is_lost_or_overtaken_when_the_way_changes() {
    let all = network(&[Tablet, Phone, Phone], &[(0, 1), (0, 2)]);
    let (from, to) = (&all[1], &all[2]);
    from.wait_way(to, |way| way.starts_with("relay:"));
    const COUNT: usize = 1500;
    let (sender, scanner, shower) = (&from.node, &from.node, &to.node);
    let id = to.id();
    std::thread::scope(|scope| {
        scope.spawn(move || {
            for number in 0..COUNT {
                sender.send(id.clone(), text(number.to_string())).expect("connected all the time");
                std::thread::sleep(Duration::from_millis(1));
            }
        });
        scope.spawn(move || {
            for _ in 0..5 {
                std::thread::sleep(Duration::from_millis(250));
                scanner.pair(shower.show_code(60_000).unwrap().text).unwrap();
            }
        });
        for number in 0..COUNT {
            let received = to.wait("message", |e| match e {
                NodeEvent::SessionDown { device_id, .. } if device_id == from.id() => panic!("disconnected"),
                NodeEvent::Message { message, .. } => Some(message),
                _ => None,
            });
            assert!(received == text(number.to_string()), "message {number} is missing");
        }
    });
}

#[test]
fn a_disconnected_device_is_not_heard_while_the_way_changes() {
    let all = network(&[Tablet, Phone, Phone], &[(0, 1), (0, 2)]);
    let (from, to) = (&all[1], &all[2]);
    from.wait_way(to, |way| way.starts_with("relay:"));
    let (id, stopped, sender) = (to.id(), AtomicBool::new(false), &from.node);
    std::thread::scope(|scope| {
        let stopped = &stopped;
        scope.spawn(move || {
            while !stopped.load(Ordering::Relaxed) {
                std::thread::sleep(Duration::from_micros(200));
                let _ = sender.send(id.clone(), text("move".into()));
            }
        });
        from.node.pair(to.node.show_code(60_000).unwrap().text).unwrap();
        to.node.set_paused(from.id(), true);
        // What had arrived before may still be on its way to the app.
        std::thread::sleep(Duration::from_millis(100));
        while to.events.try_recv().is_ok() {}
        std::thread::sleep(Duration::from_secs(2));
        stopped.store(true, Ordering::Relaxed);
    });
    let late = to.events.try_iter().filter(|e| matches!(e, NodeEvent::Message { .. })).count();
    assert_eq!(late, 0);
}

#[test]
fn a_large_message_survives_a_change_of_the_way() {
    let all = network(&[Tablet, Phone, Phone], &[(0, 1), (0, 2)]);
    let (from, to) = (&all[1], &all[2]);
    from.wait_way(to, |way| way.starts_with("relay:"));
    let large = text("x".repeat(20_000_000));
    from.node.send(to.id(), large.clone()).unwrap();
    from.node.pair(to.node.show_code(60_000).unwrap().text).unwrap();
    let received = to.wait("message", |e| match e {
        NodeEvent::Message { message, .. } => Some(message),
        _ => None,
    });
    assert!(received == large);
}

#[test]
fn an_app_that_was_started_again_is_reported_as_new() {
    let (hub_keys, phone_keys) = (generate_identity(), generate_identity());
    let pc = Device::start(Pc, hub_keys, 0, vec![]);
    let phone = Device::start(Phone, phone_keys.clone(), 0, vec![]);
    let peer = phone.node.pair(pc.node.show_code(60_000).unwrap().text).unwrap();
    phone.wait_way(&pc, |_| true);
    while pc.events.try_recv().is_ok() {}
    // The first one says no goodbye.
    let again = Device::start(Phone, phone_keys, 0, vec![peer]);
    let events: Vec<bool> = (0..2)
        .map(|_| {
            pc.wait("session", |e| match e {
                NodeEvent::SessionDown { .. } => Some(false),
                NodeEvent::SessionUp { .. } => Some(true),
                _ => None,
            })
        })
        .collect();
    assert_eq!(events, [false, true]);
    drop(again);
}

/// Everything at the same time, from many threads. Afterwards all are connected, both
/// sides of each pair agree, and all of them can stop.
#[test]
fn nothing_locks_up_or_stays_apart_under_stress() {
    let all = network(&[Pc, Tablet, Phone, Phone], &[(0, 1), (0, 2), (1, 3), (1, 2)]);
    let end = Instant::now() + Duration::from_secs(8);
    std::thread::scope(|scope| {
        for (index, device) in all.iter().enumerate() {
            let others: Vec<_> = all.iter().map(Device::id).filter(|id| *id != device.id()).collect();
            let node = &device.node;
            let change = others.clone();
            scope.spawn(move || {
                for round in index.. {
                    if Instant::now() > end {
                        break;
                    }
                    let other = change[round % change.len()].clone();
                    node.set_paused(other.clone(), true);
                    std::thread::sleep(Duration::from_millis(7 * (round as u64 % 9)));
                    node.set_paused(other, false);
                    std::thread::sleep(Duration::from_millis(150));
                }
            });
            scope.spawn(move || {
                while Instant::now() < end {
                    node.network_changed();
                    for other in &others {
                        let item = ClipboardItem { text: "x".repeat(2_000), ..Default::default() };
                        let _ = node.send(other.clone(), FeatureMessage::Clipboard(item));
                        let opened = node.open_stream(other.clone(), StreamKind::Screen, StreamInfo::default());
                        if let Ok(stream) = opened {
                            stream.send(MediaFrame { data: vec![1; 50_000], time_us: 0, key: true });
                        }
                    }
                    std::thread::sleep(Duration::from_millis(30));
                }
            });
        }
        // Direct and relayed sessions of the same pair race each other.
        let (shower, scanner) = (&all[3].node, &all[2].node);
        scope.spawn(move || {
            while Instant::now() < end {
                if let Ok(code) = shower.show_code(60_000) {
                    let _ = scanner.pair(code.text);
                }
                std::thread::sleep(Duration::from_millis(400));
            }
        });
    });
    for one in 0..all.len() {
        for other in one + 1..all.len() {
            let (one, other) = (&all[one], &all[other]);
            let end = Instant::now() + Duration::from_secs(40);
            let mut round = 0;
            // The way may still change once or twice.
            while !(one.reaches(other, &format!("there {round}")) && other.reaches(one, &format!("back {round}"))) {
                assert!(Instant::now() < end, "apart: {:?} {:?}", one.way(other), other.way(one));
                round += 1;
                std::thread::sleep(Duration::from_millis(200));
            }
            assert!(one.way(other).is_some() && other.way(one).is_some(), "an event is missing");
        }
    }
    let started = Instant::now();
    let nodes: Vec<_> = all.iter().map(|d| d.node.clone()).collect();
    std::thread::scope(|scope| nodes.iter().for_each(|node| drop(scope.spawn(|| node.stop()))));
    assert!(started.elapsed() < Duration::from_secs(8), "stopping took {:?}", started.elapsed());
}

/// All devices of a large group come back at the same time, for example after a power cut.
#[test]
fn fifteen_devices_find_each_other_and_come_back_together() {
    let keys: Vec<_> = (0..15).map(|_| generate_identity()).collect();
    let kind = |index: usize| if index == 0 { Pc } else { Phone };
    let start = |index: usize, port: u16, peers: Vec<PeerRecord>| {
        Device::start(kind(index), keys[index].clone(), port, peers)
    };
    let wait_all = |all: &[Device]| {
        let started = Instant::now();
        let is_complete = |d: &Device| d.ways.lock().unwrap().len() == all.len() - 1;
        while !all.iter().all(is_complete) {
            let counts: Vec<_> = all.iter().map(|d| d.ways.lock().unwrap().len()).collect();
            assert!(started.elapsed() < Duration::from_secs(60), "apart: {counts:?}");
            std::thread::sleep(Duration::from_millis(20));
        }
        started.elapsed()
    };
    let all: Vec<_> = (0..15).map(|index| start(index, 0, vec![])).collect();
    for phone in &all[1..] {
        phone.node.pair(all[0].node.show_code(60_000).unwrap().text).unwrap();
    }
    println!("introduced after {:?}", wait_all(&all));

    let ports: Vec<_> = all.iter().map(|d| d.node.listen_port()).collect();
    let mut saved = vec![];
    for device in &all {
        let mut peers = HashMap::new();
        for event in device.events.try_iter() {
            if let NodeEvent::Paired { peer } | NodeEvent::PeerUpdated { peer } = event {
                peers.insert(peer.device_id.clone(), peer);
            }
        }
        assert_eq!(peers.len(), 14);
        saved.push(peers.into_values().collect::<Vec<_>>());
    }
    let nodes: Vec<_> = all.iter().map(|d| d.node.clone()).collect();
    std::thread::scope(|scope| nodes.iter().for_each(|node| drop(scope.spawn(|| node.stop()))));
    drop(nodes);
    drop(all);
    let all: Vec<_> = saved.into_iter().enumerate().map(|(index, peers)| start(index, ports[index], peers)).collect();
    let back = wait_all(&all);
    println!("back after {back:?}");
    assert!(back < Duration::from_secs(20), "{back:?}");

    // Everyone hears everyone, and nothing drops out while all are busy.
    for device in &all {
        while device.events.try_recv().is_ok() {}
    }
    for one in &all {
        for other in all.iter().filter(|other| other.id() != one.id()) {
            one.node.send(other.id(), text(one.id())).unwrap();
        }
    }
    for device in &all {
        let mut missing: Vec<_> = all.iter().map(Device::id).filter(|id| *id != device.id()).collect();
        while !missing.is_empty() {
            let from = device.wait("text", |e| match e {
                NodeEvent::Message { device_id, message: FeatureMessage::Clipboard(item) } => {
                    assert_eq!(item.text, device_id);
                    Some(device_id)
                }
                NodeEvent::SessionDown { device_id, .. } => panic!("lost {device_id}"),
                _ => None,
            });
            missing.retain(|id| *id != from);
        }
    }
}
