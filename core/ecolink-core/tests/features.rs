//! Files, folders, messages and live streams between two real nodes over loopback.

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, mpsc};
use std::time::{Duration, Instant};

use ecolink_core::*;
use tempfile::TempDir;

struct Events(Mutex<mpsc::Sender<NodeEvent>>);

impl NodeListener for Events {
    fn on_event(&self, event: NodeEvent) {
        let _ = self.0.lock().unwrap().send(event);
    }
}

struct Device {
    node: Arc<Node>,
    events: mpsc::Receiver<NodeEvent>,
    keys: Vec<u8>,
    folder: Arc<TempDir>,
}

impl Device {
    fn start(kind: DeviceKind, keys: Vec<u8>, port: u16, peers: Vec<PeerRecord>, folder: Arc<TempDir>) -> Self {
        let (sender, events) = mpsc::channel();
        let config = NodeConfig {
            device: DeviceInfo {
                name: format!("{kind:?}"),
                kind,
                model: "Test".into(),
                app_version: "1".into(),
            },
            listen_port: port,
            bind_address: "127.0.0.1".into(),
            discovery: false,
            wake_macs: vec![],
            features: vec![format!("{kind:?}")],
            receive_folder: Some(folder.path().to_string_lossy().into_owned()),
        };
        let node = Node::start(config, keys.clone(), peers, Arc::new(Events(Mutex::new(sender)))).unwrap();
        assert!(port == 0 || node.listen_port() == port, "port {port} is still in use");
        Self { node, events, keys, folder }
    }

    fn new(kind: DeviceKind) -> Self {
        Self::start(kind, generate_identity(), 0, vec![], Arc::new(tempfile::tempdir().unwrap()))
    }

    fn id(&self) -> String {
        self.node.device_id()
    }

    fn wait<T>(&self, what: &str, pick: impl Fn(NodeEvent) -> Option<T>) -> T {
        let deadline = Instant::now() + Duration::from_secs(20);
        while let Ok(event) = self.events.recv_timeout(deadline.saturating_duration_since(Instant::now())) {
            if let Some(found) = pick(event) {
                return found;
            }
        }
        panic!("no {what} event");
    }

    fn wait_transfer(&self, state: TransferState) -> Transfer {
        self.wait(&format!("{state:?} transfer"), |e| match e {
            NodeEvent::Transfer { transfer } if transfer.state == state => Some(transfer),
            _ => None,
        })
    }

    fn wait_message(&self) -> FeatureMessage {
        self.wait("Message", |e| match e {
            NodeEvent::Message { message, .. } => Some(message),
            _ => None,
        })
    }

    fn received(&self) -> Vec<PathBuf> {
        let visible = |p: &PathBuf| p.is_file();
        fs::read_dir(self.folder.path()).unwrap().map(|e| e.unwrap().path()).filter(visible).collect()
    }

    fn partial_size(&self) -> u64 {
        let Ok(entries) = fs::read_dir(self.folder.path().join(".incoming")) else { return 0 };
        // Asking the folder would give an outdated size while the file is open.
        entries.filter_map(|e| fs::metadata(e.unwrap().path()).ok()).map(|m| m.len()).sum()
    }
}

/// A connected phone and PC, and what each of them stored about the other.
fn connected() -> (Device, Device, PeerRecord, PeerRecord) {
    let (pc, phone) = (Device::new(DeviceKind::Pc), Device::new(DeviceKind::Phone));
    let pc_record = phone.node.pair(pc.node.show_code(60_000).unwrap().text).unwrap();
    let phone_record = pc.wait("Paired", |e| match e {
        NodeEvent::Paired { peer } => Some(peer),
        _ => None,
    });
    for (device, other) in [(&pc, "Phone"), (&phone, "Pc")] {
        let features = device.wait("SessionUp", |e| match e {
            NodeEvent::SessionUp { features, .. } => Some(features),
            _ => None,
        });
        assert_eq!(features, [other]);
    }
    (pc, phone, pc_record, phone_record)
}

/// Data that does not repeat, so misplaced blocks are noticed.
fn sample(size: usize) -> Vec<u8> {
    let mut data = vec![0; size];
    let mut state = 0x9E37_79B9_7F4A_7C15u64;
    for chunk in data.chunks_mut(8) {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        chunk.copy_from_slice(&state.to_le_bytes()[..chunk.len()]);
    }
    data
}

fn source(folder: &Path, name: &str, data: &[u8]) -> FileSource {
    let path = folder.join("source.bin");
    fs::write(&path, data).unwrap();
    FileSource {
        handle: FileHandle::Path { path: path.to_string_lossy().into_owned() },
        name: name.into(),
        modified_ms: 1_700_000_000_000,
    }
}

#[test]
fn files_arrive_complete_and_never_overwrite() {
    let (pc, phone, ..) = connected();
    let outside = tempfile::tempdir().unwrap();
    // Empty, one byte, exactly one buffer, and larger than all windows.
    for size in [0, 1, 1 << 20, (40 << 20) + 7] {
        let data = sample(size);
        phone.node.send_file(pc.id(), source(outside.path(), "a.bin", &data)).unwrap();
        let done = pc.wait_transfer(TransferState::Done);
        assert_eq!((done.size, done.transferred, done.outgoing), (size as u64, size as u64, false));
        let path = PathBuf::from(done.path.unwrap());
        assert!(fs::read(&path).unwrap() == data, "{size} bytes differ");
        let modified = fs::metadata(&path).unwrap().modified().unwrap();
        assert_eq!(modified.duration_since(std::time::UNIX_EPOCH).unwrap().as_millis(), 1_700_000_000_000);
        assert!(phone.wait_transfer(TransferState::Done).outgoing);
    }
    assert_eq!(pc.received().len(), 4);
    assert_eq!(pc.partial_size(), 0);
}

#[test]
fn files_from_other_devices_stay_in_the_receive_folder() {
    let (pc, phone, ..) = connected();
    let outside = tempfile::tempdir().unwrap();
    phone.node.send_file(pc.id(), source(outside.path(), "../../x/evil.txt", b"hi")).unwrap();
    let path = pc.wait_transfer(TransferState::Done).path.unwrap();
    assert_eq!(PathBuf::from(path), pc.folder.path().join("x").join("evil.txt"));
}

#[test]
fn what_is_turned_off_is_neither_announced_nor_accepted() {
    let (pc, phone, pc_record, phone_record) = connected();
    let outside = tempfile::tempdir().unwrap();
    pc.node.set_status(DeviceStatus { features: vec!["clipboard".into()], ..Default::default() });
    phone.wait("Status", |e| {
        matches!(e, NodeEvent::Status { status, .. } if status.features == ["clipboard"]).then_some(())
    });
    phone.node.send_file(pc.id(), source(outside.path(), "a.txt", b"hi")).unwrap();
    phone.wait_transfer(TransferState::Cancelled);
    assert!(!pc.folder.path().join("a.txt").exists());

    // A device that connects later never hears of what was turned off.
    phone.node.stop();
    let phone = Device::start(DeviceKind::Phone, phone.keys.clone(), phone.node.listen_port(), vec![pc_record], phone.folder.clone());
    let features = phone.wait("SessionUp", |e| match e {
        NodeEvent::SessionUp { features, .. } => Some(features),
        _ => None,
    });
    assert_eq!(features, ["clipboard"]);
    assert_eq!(phone_record.device_id, phone.id());

    pc.node.set_status(DeviceStatus { features: vec!["files".into()], ..Default::default() });
    phone.node.send_file(pc.id(), source(outside.path(), "b.txt", b"hi")).unwrap();
    phone.wait_transfer(TransferState::Done);
}

#[test]
fn a_paused_transfer_continues_and_a_cancelled_one_leaves_nothing() {
    let (pc, phone, ..) = connected();
    let outside = tempfile::tempdir().unwrap();
    let data = sample(300 << 20);
    let file = source(outside.path(), "big.bin", &data);

    let id = phone.node.send_file(pc.id(), file.clone()).unwrap();
    phone.wait_transfer(TransferState::Running);
    phone.node.pause_transfer(id.clone());
    phone.wait_transfer(TransferState::Paused);
    pc.wait_transfer(TransferState::Waiting);
    assert!(pc.received().is_empty());
    let kept = pc.partial_size();
    phone.node.resume_transfer(id);
    let resumed = phone.wait_transfer(TransferState::Running);
    assert_eq!(resumed.transferred, kept, "starts again at the kept part");
    let path = pc.wait_transfer(TransferState::Done).path.unwrap();
    assert!(fs::read(&path).unwrap() == data);
    fs::remove_file(path).unwrap();

    // Cancelled by the receiver.
    phone.node.send_file(pc.id(), file).unwrap();
    let id = pc.wait_transfer(TransferState::Running).id;
    pc.node.cancel_transfer(id);
    pc.wait_transfer(TransferState::Cancelled);
    phone.wait_transfer(TransferState::Cancelled);
    assert_eq!((pc.received().len(), pc.partial_size()), (0, 0));
}

#[test]
fn a_transfer_survives_a_restart_of_the_receiver() {
    let (pc, phone, pc_record, phone_record) = connected();
    let outside = tempfile::tempdir().unwrap();
    let data = sample(300 << 20);
    phone.node.send_file(pc.id(), source(outside.path(), "big.bin", &data)).unwrap();
    let started = Instant::now();
    while pc.partial_size() < 8 << 20 {
        assert!(started.elapsed() < Duration::from_secs(20), "nothing arrives");
        std::thread::sleep(Duration::from_millis(1));
    }
    phone.wait_transfer(TransferState::Running);
    pc.node.stop();
    phone.wait_transfer(TransferState::Waiting);
    let kept = pc.partial_size();
    assert!(kept >= 8 << 20 && kept < data.len() as u64, "stopped at {kept}");

    let port = pc_record.endpoints[0].rsplit(':').next().unwrap().parse().unwrap();
    let pc = Device::start(DeviceKind::Pc, pc.keys.clone(), port, vec![phone_record], pc.folder.clone());
    let resumed = phone.wait_transfer(TransferState::Running);
    assert_eq!(resumed.transferred, kept);
    let path = pc.wait_transfer(TransferState::Done).path.unwrap();
    assert!(fs::read(path).unwrap() == data);
}

#[test]
fn cancelling_a_waiting_transfer_leaves_nothing() {
    let (pc, phone, ..) = connected();
    let outside = tempfile::tempdir().unwrap();
    let file = source(outside.path(), "big.bin", &sample(300 << 20));
    let pause = || {
        let id = phone.node.send_file(pc.id(), file.clone()).unwrap();
        pc.wait_transfer(TransferState::Running);
        while pc.partial_size() == 0 {
            std::thread::sleep(Duration::from_millis(1));
        }
        phone.node.pause_transfer(id.clone());
        phone.wait_transfer(TransferState::Paused);
        pc.wait_transfer(TransferState::Waiting);
        id
    };

    let id = pause();
    phone.node.cancel_transfer(id);
    phone.wait_transfer(TransferState::Cancelled);
    pc.wait_transfer(TransferState::Cancelled);
    assert_eq!(pc.partial_size(), 0);

    let id = pause();
    pc.node.cancel_transfer(id.clone());
    pc.wait_transfer(TransferState::Cancelled);
    assert_eq!(pc.partial_size(), 0);
    phone.node.resume_transfer(id);
    phone.wait_transfer(TransferState::Cancelled);
    assert_eq!((pc.received().len(), pc.partial_size()), (0, 0));
}

#[test]
fn paused_and_waiting_files_do_not_hold_up_others() {
    let (pc, phone, pc_record, phone_record) = connected();
    let outside = tempfile::tempdir().unwrap();
    let big = source(outside.path(), "big.bin", &sample(300 << 20));
    for number in 0..3 {
        let file = FileSource { name: format!("{number}.bin"), ..big.clone() };
        let id = phone.node.send_file(pc.id(), file).unwrap();
        phone.node.pause_transfer(id);
        phone.wait_transfer(TransferState::Paused);
    }
    let small = tempfile::tempdir().unwrap();
    phone.node.send_file(pc.id(), source(small.path(), "small", b"1")).unwrap();
    assert_eq!(pc.wait_transfer(TransferState::Done).name, "small");

    // A file for a device that is away waits for it.
    pc.node.stop();
    phone.wait("SessionDown", |e| matches!(e, NodeEvent::SessionDown { .. }).then_some(()));
    phone.node.send_file(pc.id(), source(small.path(), "later", b"2")).unwrap();
    let port = pc_record.endpoints[0].rsplit(':').next().unwrap().parse().unwrap();
    let pc = Device::start(DeviceKind::Pc, pc.keys.clone(), port, vec![phone_record], pc.folder.clone());
    assert_eq!(pc.wait_transfer(TransferState::Done).name, "later");
}

#[test]
fn files_with_the_same_name_can_arrive_together() {
    let (pc, phone, ..) = connected();
    let outside: Vec<_> = (0..20u8).map(|_| tempfile::tempdir().unwrap()).collect();
    for (number, folder) in outside.iter().enumerate() {
        phone.node.send_file(pc.id(), source(folder.path(), "same.txt", &vec![7; number + 1])).unwrap();
    }
    let mut sizes: Vec<_> = (0..20)
        .map(|_| fs::metadata(pc.wait_transfer(TransferState::Done).path.unwrap()).unwrap().len())
        .collect();
    sizes.sort_unstable();
    assert_eq!(sizes, (1..=20).collect::<Vec<u64>>());
    assert_eq!(pc.received().len(), 20);
}

/// One PC, seven phones and tablets, everyone paired with everyone.
#[test]
fn eight_devices_work_at_the_same_time() {
    let mut devices = vec![Device::new(DeviceKind::Pc)];
    for number in 0..7 {
        let new = Device::new(if number % 2 == 0 { DeviceKind::Phone } else { DeviceKind::Tablet });
        for known in &devices {
            new.node.pair(known.node.show_code(60_000).unwrap().text).unwrap();
        }
        devices.push(new);
    }
    for device in &devices {
        for _ in 1..devices.len() {
            device.wait("SessionUp", |e| matches!(e, NodeEvent::SessionUp { .. }).then_some(()));
        }
    }

    // Everyone sends a file to everyone while all mobile devices stream to the PC.
    let outside = tempfile::tempdir().unwrap();
    let file = source(outside.path(), "shared.bin", &sample(4 << 20));
    let (pc, mobile) = devices.split_first().unwrap();
    let senders: Vec<_> = mobile
        .iter()
        .map(|d| d.node.open_stream(pc.id(), StreamKind::Screen, StreamInfo::default()).unwrap())
        .collect();
    for from in &devices {
        for to in &devices {
            if from.id() != to.id() {
                from.node.send_file(to.id(), file.clone()).unwrap();
            }
        }
    }
    let streams: Vec<_> = mobile.iter().map(|_| wait_stream(pc).0).collect();
    for number in 0..30 {
        for sender in &senders {
            // Dropping is right on an overloaded computer; closing is not.
            let started = Instant::now();
            while sender.send(frame(number, true, 20_000)) != SendOutcome::Sent {
                assert!(started.elapsed() < Duration::from_secs(15), "the stream does not recover");
                std::thread::sleep(Duration::from_millis(5));
            }
        }
        for stream in &streams {
            assert_eq!(stream.next().unwrap().time_us, number);
        }
    }
    for device in &devices {
        for _ in 0..2 * (devices.len() - 1) {
            let done = device.wait_transfer(TransferState::Done);
            assert_eq!(done.size, 4 << 20);
        }
        assert_eq!(device.received().len(), devices.len() - 1);
    }
}

/// Devices that lose each other reconnect at once, also while a node shuts down.
#[test]
fn stopping_never_blocks_while_others_reconnect() {
    for round in 0..5 {
        let mut devices = vec![Device::new(DeviceKind::Pc)];
        for _ in 0..5 {
            let new = Device::new(DeviceKind::Phone);
            for known in &devices {
                new.node.pair(known.node.show_code(60_000).unwrap().text).unwrap();
            }
            devices.push(new);
        }
        let (done, stopped) = mpsc::channel();
        let count = devices.len();
        for (number, device) in devices.into_iter().enumerate() {
            let done = done.clone();
            std::thread::spawn(move || {
                // Some stop together, others while the rest is already looking for them.
                std::thread::sleep(Duration::from_millis(number as u64 / 2 * 20));
                device.node.stop();
                let _ = done.send(());
            });
        }
        for _ in 0..count {
            let result = stopped.recv_timeout(Duration::from_secs(10));
            assert!(result.is_ok(), "a node hangs in round {round}");
        }
    }
}

struct Shared(Mutex<HashMap<String, Vec<u8>>>, TempDir);

impl FileProvider for Shared {
    fn list(&self, folder: String, offset: u32, limit: u32) -> Result<FolderPage, FileProviderError> {
        if !folder.is_empty() {
            return Err(FileProviderError::NotFound);
        }
        let files = self.0.lock().unwrap();
        let mut names: Vec<_> = files.iter().collect();
        names.sort();
        let entry = |(name, data): (&String, &Vec<u8>)| FileEntry {
            id: name.clone(),
            name: name.clone(),
            size: data.len() as u64,
            ..Default::default()
        };
        let entries: Vec<_> =
            names.iter().copied().skip(offset as usize).take(limit as usize).map(entry).collect();
        let has_more = offset as usize + entries.len() < names.len();
        Ok(FolderPage { entries, has_more })
    }

    fn thumbnail(&self, _id: String, size: u32) -> Result<Vec<u8>, FileProviderError> {
        // Larger than a control message.
        Ok(vec![7; size as usize * 1000])
    }

    fn open(&self, id: String) -> Result<FileSource, FileProviderError> {
        let data = self.0.lock().unwrap().get(&id).cloned().ok_or(FileProviderError::NotFound)?;
        Ok(source(self.1.path(), &id, &data))
    }

    fn delete(&self, id: String) -> Result<(), FileProviderError> {
        if id == "locked" {
            return Err(FileProviderError::NotAllowed);
        }
        self.0.lock().unwrap().remove(&id).map(|_| ()).ok_or(FileProviderError::NotFound)
    }

    fn read(&self, id: String, offset: u64, length: u32) -> Result<Vec<u8>, FileProviderError> {
        let data = self.0.lock().unwrap().get(&id).cloned().ok_or(FileProviderError::NotFound)?;
        Ok(data.into_iter().skip(offset as usize).take(length as usize).collect())
    }
}

#[test]
fn files_of_another_device_can_be_browsed() {
    let (pc, phone, ..) = connected();
    let failed = |reason: &str| CoreError::File { reason: reason.into() };
    let list = |offset, limit| pc.node.browse_folder(phone.id(), String::new(), offset, limit);
    assert_eq!(list(0, 10), Err(failed("unsupported")));

    let files = ["a", "b", "locked"].map(|n| (n.to_owned(), n.repeat(3).into_bytes()));
    let shared = Shared(Mutex::new(files.into()), tempfile::tempdir().unwrap());
    phone.node.set_file_provider(Some(Arc::new(shared)));

    let first = list(0, 2).unwrap();
    assert_eq!((first.entries.len(), first.has_more), (2, true));
    let rest = list(2, 2).unwrap();
    assert_eq!((rest.entries[0].name.as_str(), rest.has_more), ("locked", false));
    assert_eq!(pc.node.browse_folder(phone.id(), "x".into(), 0, 2), Err(failed("not_found")));
    assert_eq!(pc.node.thumbnail(phone.id(), "a".into(), 256).unwrap().len(), 256_000);

    pc.node.fetch_file(phone.id(), "b".into()).unwrap();
    let path = pc.wait_transfer(TransferState::Done).path.unwrap();
    assert_eq!(fs::read(path).unwrap(), b"bbb");

    let read = |id: &str, offset, length| pc.node.read_file(phone.id(), id.into(), offset, length);
    assert_eq!(read("locked", 6, 5).unwrap(), b"locke");
    assert_eq!(read("locked", 16, 9).unwrap(), b"ed");
    assert_eq!(read("locked", 99, 9).unwrap(), b"");
    assert_eq!(read("x", 0, 9), Err(failed("not_found")));

    pc.node.delete_file(phone.id(), "a".into()).unwrap();
    assert_eq!(pc.node.delete_file(phone.id(), "a".into()), Err(failed("not_found")));
    assert_eq!(pc.node.delete_file(phone.id(), "locked".into()), Err(failed("not_allowed")));
    assert_eq!(list(0, 10).unwrap().entries.len(), 2);
    assert_eq!(phone.node.browse_folder("unknown".into(), String::new(), 0, 1), Err(CoreError::NotConnected));
}

#[test]
fn messages_arrive_in_order_and_large_ones_too() {
    let (pc, phone, ..) = connected();
    for number in 0..200 {
        let command = PlayerCommand { action: "seek".into(), position_ms: number, ..Default::default() };
        pc.node.send(phone.id(), FeatureMessage::PlayerCommand(command)).unwrap();
    }
    for number in 0..200 {
        let FeatureMessage::PlayerCommand(command) = phone.wait_message() else { panic!("wrong message") };
        assert_eq!(command.position_ms, number);
    }
    // Around the limit of the control stream, and a large picture.
    for size in [65_400, 65_500, 65_600, 10 << 20] {
        let item = ClipboardItem { image_png: sample(size), sensitive: true, ..Default::default() };
        phone.node.send(pc.id(), FeatureMessage::Clipboard(item.clone())).unwrap();
        let received = pc.wait_message();
        assert!(received == FeatureMessage::Clipboard(item), "{size} bytes differ");
    }
    let item = ClipboardItem { image_png: vec![0; 33 << 20], ..Default::default() };
    assert_eq!(pc.node.send(phone.id(), FeatureMessage::Clipboard(item)), Err(CoreError::TooLarge));
    let unknown = FeatureMessage::NotificationRemoved("key".into());
    assert_eq!(pc.node.send("unknown".into(), unknown), Err(CoreError::NotConnected));
}

fn frame(number: i64, key: bool, size: usize) -> MediaFrame {
    MediaFrame { data: vec![number as u8; size], time_us: number, key }
}

fn wait_stream(device: &Device) -> (Arc<MediaReceiver>, StreamKind, StreamInfo) {
    let (id, kind, info) = device.wait("StreamStarted", |e| match e {
        NodeEvent::StreamStarted { stream_id, kind, info, .. } => Some((stream_id, kind, info)),
        _ => None,
    });
    let stream = device.node.take_stream(id).unwrap();
    assert!(device.node.take_stream(id).is_none());
    (stream, kind, info)
}

#[test]
fn live_streams_are_requested_sent_and_ended() {
    let (pc, phone, ..) = connected();
    let options = StreamOptions { codecs: vec!["video/avc".into()], max_size: 1920, ..Default::default() };
    pc.node
        .control_stream(phone.id(), StreamKind::Screen, StreamAction::Request(options.clone()))
        .unwrap();
    let (kind, action) = phone.wait("StreamControl", |e| match e {
        NodeEvent::StreamControl { kind, action, .. } => Some((kind, action)),
        _ => None,
    });
    assert_eq!((kind, action), (StreamKind::Screen, StreamAction::Request(options)));

    let info = StreamInfo { codec: "video/avc".into(), width: 1080, height: 1920, ..Default::default() };
    let sender = phone.node.open_stream(pc.id(), kind, info.clone()).unwrap();
    let (stream, received_kind, received_info) = wait_stream(&pc);
    assert_eq!((received_kind, received_info), (kind, info));
    for number in 0..50 {
        let sent = frame(number, number == 0, 10_000);
        assert_eq!(sender.send(sent.clone()), SendOutcome::Sent);
        assert_eq!(stream.next(), Some(sent));
    }

    // The sender stops.
    sender.stop();
    assert_eq!(stream.next(), None);
    pc.wait("StreamEnded", |e| matches!(e, NodeEvent::StreamEnded { .. }).then_some(()));
    assert_eq!(sender.send(frame(0, true, 1)), SendOutcome::Closed);

    // The receiver stops.
    let sender = phone.node.open_stream(pc.id(), StreamKind::Camera, StreamInfo::default()).unwrap();
    let (stream, ..) = wait_stream(&pc);
    stream.stop();
    let started = Instant::now();
    while sender.send(frame(0, true, 1)) != SendOutcome::Closed {
        assert!(started.elapsed() < Duration::from_secs(5), "the sender does not notice");
        std::thread::sleep(Duration::from_millis(5));
    }
}

#[test]
fn a_slow_receiver_loses_frames_but_continues_at_a_key_frame() {
    let (pc, phone, ..) = connected();
    let sender = phone.node.open_stream(pc.id(), StreamKind::Screen, StreamInfo::default()).unwrap();
    let (stream, ..) = wait_stream(&pc);
    // Nobody reads yet.
    let mut number = 0;
    let mut sent = 0;
    while sender.send(frame(number, number == 0, 1000)) == SendOutcome::Sent {
        number += 1;
        sent += 1;
        assert!(sent < 1000, "frames pile up");
    }
    for _ in 0..sent {
        stream.next().unwrap();
    }
    std::thread::sleep(Duration::from_millis(200));
    assert_eq!(sender.send(frame(500, false, 1000)), SendOutcome::Dropped, "useless without a key frame");
    assert_eq!(sender.send(frame(501, true, 1000)), SendOutcome::Sent);
    assert_eq!(sender.send(frame(502, false, 1000)), SendOutcome::Sent);
    assert_eq!((stream.next().unwrap().time_us, stream.next().unwrap().time_us), (501, 502));
}
