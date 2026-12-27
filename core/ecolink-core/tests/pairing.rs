//! Two real nodes talking QUIC over loopback.

use std::sync::{Arc, Mutex, mpsc};
use std::time::{Duration, Instant};

use ecolink_core::*;

const MAC: [u8; 6] = [2, 0, 0, 0, 0, 9];

struct Events(Mutex<mpsc::Sender<NodeEvent>>);

impl NodeListener for Events {
    fn on_event(&self, event: NodeEvent) {
        let _ = self.0.lock().unwrap().send(event);
    }
}

struct Device {
    node: Arc<Node>,
    events: mpsc::Receiver<NodeEvent>,
}

impl Device {
    fn start(name: &str, kind: DeviceKind, identity: &[u8], port: u16, peers: Vec<PeerRecord>) -> Self {
        let (sender, events) = mpsc::channel();
        let config = NodeConfig {
            device: DeviceInfo {
                name: name.into(),
                kind,
                model: "Test".into(),
                app_version: "1".into(),
            },
            listen_port: port,
            bind_address: "127.0.0.1".into(),
            discovery: false,
            wake_macs: if kind == DeviceKind::Pc { vec![MAC.to_vec()] } else { vec![] },
            features: vec!["files".into()],
            receive_folder: None,
        };
        let node = Node::start(config, identity.to_vec(), peers, Arc::new(Events(Mutex::new(sender))));
        let node = node.unwrap();
        // Falling back to another port would make reconnect tests meaningless.
        assert!(port == 0 || node.listen_port() == port, "port {port} is still in use");
        Self { node, events }
    }

    fn new(name: &str, kind: DeviceKind) -> Self {
        Self::start(name, kind, &generate_identity(), 0, vec![])
    }

    fn code(&self) -> String {
        self.node.show_code(60_000).unwrap().text
    }

    /// Skips events until one matches.
    fn wait<T>(&self, what: &str, pick: impl Fn(NodeEvent) -> Option<T>) -> T {
        let deadline = Instant::now() + Duration::from_secs(20);
        while let Ok(event) = self.events.recv_timeout(deadline - Instant::now()) {
            if let Some(found) = pick(event) {
                return found;
            }
        }
        panic!("no {what} event");
    }

    fn wait_up(&self) -> String {
        self.wait("SessionUp", |e| match e {
            NodeEvent::SessionUp { device_id, .. } => Some(device_id),
            _ => None,
        })
    }

    fn wait_paired(&self) -> PeerRecord {
        self.wait("Paired", |e| match e {
            NodeEvent::Paired { peer } => Some(peer),
            _ => None,
        })
    }

    /// The other device's record as the app would have saved it after the first session.
    fn wait_secret(&self) -> PeerRecord {
        self.wait("shared secret", |e| match e {
            NodeEvent::PeerUpdated { peer } if !peer.wake_secret.is_empty() => Some(peer),
            _ => None,
        })
    }

    fn wait_removed(&self) -> String {
        self.wait("PeerRemoved", |e| match e {
            NodeEvent::PeerRemoved { device_id } => Some(device_id),
            _ => None,
        })
    }
}

fn port_of(peer: &PeerRecord) -> u16 {
    peer.endpoints[0].rsplit(':').next().unwrap().parse().unwrap()
}

#[test]
fn scanning_a_code_pairs_and_connects() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::new("Pocket", DeviceKind::Phone);

    let pc_seen = phone.node.pair(pc.code()).unwrap();
    assert_eq!((pc_seen.name.as_str(), pc_seen.kind), ("Desk", DeviceKind::Pc));
    assert_eq!(pc_seen.device_id, pc.node.device_id());

    let phone_seen = pc.wait_paired();
    assert_eq!((phone_seen.name.as_str(), phone_seen.kind), ("Pocket", DeviceKind::Phone));
    assert_eq!(phone_seen.device_id, phone.node.device_id());
    assert_ne!(phone_seen.kx_public_key, pc_seen.kx_public_key);

    assert_eq!(pc.wait_up(), phone.node.device_id());
    assert_eq!(phone.wait_up(), pc.node.device_id());
}

#[test]
fn a_code_works_only_once() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let code = pc.code();
    Device::new("First", DeviceKind::Phone).node.pair(code.clone()).unwrap();
    let second = Device::new("Second", DeviceKind::Phone).node.pair(code);
    assert_eq!(second, Err(CoreError::CodeExpired));
}

#[test]
fn a_group_can_have_several_pcs() {
    let (pc, laptop) = (Device::new("Desk", DeviceKind::Pc), Device::new("Laptop", DeviceKind::Pc));
    let (phone, tablet) = (Device::new("Pocket", DeviceKind::Phone), Device::new("Sofa", DeviceKind::Tablet));
    phone.node.pair(pc.code()).unwrap();
    tablet.node.pair(pc.code()).unwrap();
    // One code is enough: the first PC introduces the new one to everybody.
    laptop.node.pair(pc.code()).unwrap();
    let all = [&pc, &laptop, &phone, &tablet];
    for device in all {
        let mut missing: Vec<_> = all.iter().map(|d| d.node.device_id()).collect();
        missing.retain(|id| *id != device.node.device_id());
        while !missing.is_empty() {
            let up = device.wait_up();
            missing.retain(|id| *id != up);
        }
    }

    // Without the first PC the others stay together, and the second one introduces new devices.
    pc.node.stop();
    let watch = Device::new("Spare", DeviceKind::Phone);
    watch.node.pair(laptop.code()).unwrap();
    let mut missing = vec![laptop.node.device_id(), phone.node.device_id(), tablet.node.device_id()];
    while !missing.is_empty() {
        let up = watch.wait_up();
        missing.retain(|id| *id != up);
    }
}

#[test]
fn a_phone_can_pair_with_each_pc_itself() {
    let (pc, laptop) = (Device::new("Desk", DeviceKind::Pc), Device::new("Laptop", DeviceKind::Pc));
    let phone = Device::new("Pocket", DeviceKind::Phone);
    phone.node.pair(pc.code()).unwrap();
    // Whichever side scans.
    laptop.node.pair(phone.code()).unwrap();
    let mut both = vec![phone.wait_up(), phone.wait_up()];
    both.sort();
    let mut wanted = vec![pc.node.device_id(), laptop.node.device_id()];
    wanted.sort();
    assert_eq!(both, wanted);
    // A phone does not introduce anyone, so the PCs do not know each other.
    std::thread::sleep(Duration::from_secs(2));
    assert!(!pc.events.try_iter().any(|e| matches!(e, NodeEvent::Paired { peer } if peer.kind == DeviceKind::Pc)));
}

#[test]
fn a_paired_phone_cannot_turn_into_a_pc() {
    let phone_keys = generate_identity();
    let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, vec![]);
    // Of two mobile devices the one with the lower id connects.
    let tablet = std::iter::repeat_with(|| Device::new("Pad", DeviceKind::Tablet))
        .find(|t| t.node.device_id() < phone.node.device_id())
        .unwrap();
    let tablet_record = {
        tablet.node.pair(phone.code()).unwrap();
        phone.wait_paired()
    };
    tablet.wait_up();
    let port = phone.node.listen_port();
    phone.node.stop();
    let _changed = Device::start("Desk", DeviceKind::Pc, &phone_keys, port, vec![tablet_record]);
    let peer = tablet.wait("PeerUpdated", |e| match e {
        NodeEvent::PeerUpdated { peer } if peer.name == "Desk" => Some(peer),
        _ => None,
    });
    assert_eq!(peer.kind, DeviceKind::Phone);
}

#[test]
fn hidden_replaced_and_expired_codes_are_refused() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::new("Pocket", DeviceKind::Phone);

    let hidden = pc.code();
    pc.node.hide_code();
    assert_eq!(phone.node.pair(hidden), Err(CoreError::CodeExpired));

    let replaced = pc.code();
    let current = pc.code();
    assert_eq!(phone.node.pair(replaced), Err(CoreError::Rejected));

    let expired = pc.node.show_code(0).unwrap().text;
    assert_eq!(phone.node.pair(expired), Err(CoreError::CodeExpired));
    assert_eq!(phone.node.pair(current), Err(CoreError::CodeExpired));
}

#[test]
fn own_and_unreachable_codes_are_explained() {
    let phone = Device::new("Pocket", DeviceKind::Phone);
    assert_eq!(phone.node.pair(phone.code()), Err(CoreError::OwnCode));

    let gone = Device::new("Gone", DeviceKind::Pc);
    let code = gone.code();
    gone.node.stop();
    assert_eq!(phone.node.pair(code), Err(CoreError::Unreachable));
    assert_eq!(gone.node.pair(phone.code()), Err(CoreError::Stopped));
}

#[test]
fn an_impostor_at_the_same_address_is_not_trusted() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    let code = pc.code();
    let port = port_of(&phone.node.pair(code).unwrap());
    phone.wait_up();
    pc.node.stop();

    let impostor = Device::start("Desk", DeviceKind::Pc, &generate_identity(), port, vec![]);
    phone.wait("SessionDown", |e| matches!(e, NodeEvent::SessionDown { .. }).then_some(()));
    phone.node.network_changed();
    // Several reconnect attempts fit in this time; none may succeed.
    let deadline = Instant::now() + Duration::from_secs(5);
    while let Ok(event) = phone.events.recv_timeout(deadline - Instant::now()) {
        assert!(!matches!(event, NodeEvent::SessionUp { .. } | NodeEvent::PeerRemoved { .. }));
    }
    drop(impostor);
}

#[test]
fn paired_devices_reconnect_after_a_restart() {
    let (pc_keys, phone_keys) = (generate_identity(), generate_identity());
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, 0, vec![]);
    let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, vec![]);
    let pc_record = phone.node.pair(pc.code()).unwrap();
    let phone_record = pc.wait_paired();
    phone.wait_up();

    // The PC restarts: the phone finds it again by itself.
    pc.node.stop();
    let reason = phone.wait("SessionDown", |e| match e {
        NodeEvent::SessionDown { reason, .. } => Some(reason),
        _ => None,
    });
    assert_eq!(reason, DisconnectReason::ClosedByPeer);
    let port = port_of(&pc_record);
    let pc = Device::start("Desk 2", DeviceKind::Pc, &pc_keys, port, vec![phone_record]);
    assert_eq!(phone.wait_up(), pc.node.device_id());

    // The phone restarts from its stored device list, which has the new name.
    phone.node.stop();
    let stored = decode_peers(encode_peers(vec![pc_record])).unwrap();
    let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, stored);
    let updated = phone.wait("PeerUpdated", |e| match e {
        NodeEvent::PeerUpdated { peer } => Some(peer.name),
        _ => None,
    });
    assert_eq!(updated, "Desk 2");
    phone.wait_up();
}

#[test]
fn equal_devices_reconnect_whichever_side_scanned() {
    let (a_keys, b_keys) = (generate_identity(), generate_identity());
    let a = Device::start("A", DeviceKind::Phone, &a_keys, 0, vec![]);
    let b = Device::start("B", DeviceKind::Tablet, &b_keys, 0, vec![]);
    let a_record = b.node.pair(a.code()).unwrap();
    let b_record = a.wait_paired();
    b.wait_up();

    a.node.stop();
    let a = Device::start("A", DeviceKind::Phone, &a_keys, port_of(&a_record), vec![b_record]);
    assert_eq!(a.wait_up(), b.node.device_id());
    assert_eq!(b.wait_up(), a.node.device_id());
}

#[test]
fn wake_up_calls_reach_connected_and_returning_devices() {
    let (pc_keys, phone_keys) = (generate_identity(), generate_identity());
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, 0, vec![]);
    let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, vec![]);
    let wait_call = |device: &Device| {
        device.wait("WakeUp", |e| match e {
            NodeEvent::WakeUp { device_id } => Some(device_id),
            _ => None,
        })
    };
    let pc_record = phone.node.pair(pc.code()).unwrap();
    assert_eq!(pc_record.wake_macs, [MAC.to_vec()]);
    let phone_record = pc.wait_paired();
    assert!(phone_record.wake_macs.is_empty());
    pc.wait_up();
    phone.wait_up();
    pc.wait_secret();
    let saved = phone.wait_secret();

    // Both directions while connected.
    assert!(pc.node.wake(phone.node.device_id()).unwrap().connected);
    assert_eq!(wait_call(&phone), pc.node.device_id());
    assert!(phone.node.wake(pc.node.device_id()).unwrap().connected);
    assert_eq!(wait_call(&pc), phone.node.device_id());

    // The phone's app is gone. The PC calls it over Bluetooth, which only this
    // phone understands, and the call arrives once the phone is back.
    phone.node.stop();
    pc.wait("SessionDown", |e| matches!(e, NodeEvent::SessionDown { .. }).then_some(()));
    let call = pc.node.wake(phone.node.device_id()).unwrap();
    assert!(!call.connected);
    let known = vec![saved];
    let caller = check_wake_call(phone_keys.clone(), known.clone(), call.advertisement.clone());
    assert_eq!(caller, Ok(Some(pc.node.device_id())));
    let stranger = check_wake_call(generate_identity(), known.clone(), call.advertisement.clone());
    assert_eq!(stranger, Ok(None));
    // The long-term keys alone are not enough.
    let without_secret = check_wake_call(phone_keys.clone(), vec![pc_record], call.advertisement);
    assert_eq!(without_secret, Ok(None));
    let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, known);
    assert_eq!(wait_call(&phone), pc.node.device_id());

    assert_eq!(pc.node.wake("unknown".into()), Err(CoreError::NotPaired));
}

#[test]
fn both_devices_get_the_same_secret_and_a_new_one_when_pairing_again() {
    // Either side can be the one that chooses it.
    for _ in 0..4 {
        let (pc_keys, phone_keys) = (generate_identity(), generate_identity());
        let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, 0, vec![]);
        let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, vec![]);
        phone.node.pair(pc.code()).unwrap();
        let (at_phone, at_pc) = (phone.wait_secret(), pc.wait_secret());
        assert_eq!(at_phone.wake_secret.len(), 32);
        assert_eq!(at_phone.wake_secret, at_pc.wake_secret);
        assert!(!format!("{at_phone:?}").contains("wake_secret"));

        phone.node.pair(pc.code()).unwrap();
        let new_at_phone = phone.wait("new secret", |e| match e {
            NodeEvent::PeerUpdated { peer } => {
                (peer.wake_secret.len() == 32 && peer.wake_secret != at_phone.wake_secret).then_some(peer)
            }
            _ => None,
        });
        // The PC also reports other changes, with the secret it has until then.
        let wait_same = |secret: &[u8]| {
            pc.wait("same secret", |e| {
                matches!(e, NodeEvent::PeerUpdated { peer } if peer.wake_secret == secret).then_some(())
            });
        };
        wait_same(&new_at_phone.wake_secret);
        let secret = new_at_phone.wake_secret.clone();

        // The phone has lost it, for example because it could not save it. The PC
        // still has it. One session later they agree again.
        phone.node.stop();
        let lost = PeerRecord { wake_secret: vec![], ..new_at_phone };
        let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, vec![lost]);
        let at_phone = phone.wait_secret().wake_secret;
        if phone.node.device_id() < pc.node.device_id() {
            wait_same(&at_phone);
        } else {
            assert_eq!(at_phone, secret);
        }
    }
}

#[test]
fn battery_status_is_shared() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    let wait_for = |wanted: DeviceStatus| {
        pc.wait("Status", |e| {
            matches!(e, NodeEvent::Status { status, .. } if status == wanted).then_some(())
        });
    };
    let before = DeviceStatus { battery_percent: Some(42), charging: true, ..Default::default() };
    phone.node.set_status(before.clone());
    phone.node.pair(pc.code()).unwrap();
    wait_for(before);
    let after = DeviceStatus { battery_percent: Some(41), features: vec!["calls".into()], ..Default::default() };
    phone.node.set_status(after.clone());
    wait_for(after);
}

#[test]
fn unpairing_reaches_the_other_device() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    phone.node.pair(pc.code()).unwrap();
    pc.wait_up();

    pc.node.unpair(phone.node.device_id());
    assert_eq!(phone.wait_removed(), pc.node.device_id());
}

#[test]
fn unpairing_while_offline_is_noticed_later() {
    let pc_keys = generate_identity();
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, 0, vec![]);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    let pc_record = phone.node.pair(pc.code()).unwrap();
    phone.wait_up();
    pc.node.stop();

    // The PC comes back without the phone in its list.
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, port_of(&pc_record), vec![]);
    assert_eq!(phone.wait_removed(), pc.node.device_id());
}

#[test]
fn a_paused_device_stays_away_until_it_is_wanted_again() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    phone.node.pair(pc.code()).unwrap();
    pc.wait_up();
    phone.wait_up();
    let down = |device: &Device| {
        device.wait("SessionDown", |e| matches!(e, NodeEvent::SessionDown { .. }).then_some(()));
    };

    // Either side can pause, whichever of them opens the connections.
    for (one, other) in [(&pc, &phone), (&phone, &pc)] {
        one.node.set_paused(other.node.device_id(), true);
        down(one);
        down(other);
        // Longer than the first attempts to reconnect take.
        other.node.network_changed();
        std::thread::sleep(Duration::from_secs(3));
        for device in [one, other] {
            let changes: Vec<_> = device.events.try_iter().collect();
            let quiet = |e: &NodeEvent| !matches!(e, NodeEvent::SessionUp { .. } | NodeEvent::PeerRemoved { .. });
            assert!(changes.iter().all(quiet), "{changes:?}");
        }

        let started = Instant::now();
        one.node.set_paused(other.node.device_id(), false);
        one.wait_up();
        other.wait_up();
        assert!(started.elapsed() < Duration::from_secs(5), "{:?}", started.elapsed());
    }
}

#[test]
fn a_device_that_is_paused_right_after_the_start_does_not_show_up() {
    let pc_keys = generate_identity();
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, 0, vec![]);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    let pc_record = phone.node.pair(pc.code()).unwrap();
    let phone_record = pc.wait_secret();
    phone.wait_up();
    drop(pc);
    phone.wait("SessionDown", |e| matches!(e, NodeEvent::SessionDown { .. }).then_some(()));

    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, port_of(&pc_record), vec![phone_record]);
    pc.node.set_paused(phone.node.device_id(), true);
    // Longer than the PC waits before it calls by itself.
    std::thread::sleep(Duration::from_secs(7));
    let changes: Vec<_> = phone.events.try_iter().collect();
    assert!(!changes.iter().any(|e| matches!(e, NodeEvent::SessionUp { .. })), "{changes:?}");

    pc.node.set_paused(phone.node.device_id(), false);
    phone.wait_up();
}

/// Follows a node's saved device list, as the apps do.
fn save(peers: &mut Vec<PeerRecord>, event: NodeEvent) {
    if let NodeEvent::Paired { peer } | NodeEvent::PeerUpdated { peer } = event {
        peers.retain(|p| p.device_id != peer.device_id);
        peers.push(peer);
    }
}

#[test]
fn a_pc_connects_its_devices_with_each_other_once() {
    let (pc_keys, tablet_keys) = (generate_identity(), generate_identity());
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, 0, vec![]);
    let phone = Device::new("Pocket", DeviceKind::Phone);
    let tablet = Device::start("Sofa", DeviceKind::Tablet, &tablet_keys, 0, vec![]);
    let (phone_id, tablet_id) = (phone.node.device_id(), tablet.node.device_id());
    let pc_record = phone.node.pair(pc.code()).unwrap();
    tablet.node.pair(pc.code()).unwrap();

    let met = |device: &Device, other: &str| {
        device.wait("introduced", |e| match e {
            NodeEvent::Paired { peer } if peer.device_id == other => Some(peer.name),
            _ => None,
        })
    };
    assert_eq!(met(&phone, &tablet_id), "Sofa");
    assert_eq!(met(&tablet, &phone_id), "Pocket");
    while phone.wait_up() != tablet_id {}
    while tablet.wait_up() != phone_id {}
    let (at_phone, at_tablet) = (phone.wait_secret(), tablet.wait_secret());
    assert_eq!((&at_phone.device_id, &at_tablet.device_id), (&tablet_id, &phone_id));
    assert_eq!(at_phone.wake_secret, at_tablet.wake_secret);

    // The PC remembers that both have confirmed.
    let mut saved = vec![];
    while saved.len() < 2 || saved.iter().any(|p: &PeerRecord| p.introduced.is_empty()) {
        save(&mut saved, pc.wait("saved", Some));
    }

    // Unpaired by the user, they stay apart when the PC comes back.
    phone.node.unpair(tablet_id.clone());
    assert_eq!(tablet.wait_removed(), phone_id);
    pc.node.stop();
    let pc = Device::start("Desk", DeviceKind::Pc, &pc_keys, port_of(&pc_record), saved);
    let mut back = vec![pc.wait_up(), pc.wait_up()];
    back.sort();
    let mut both = vec![phone_id, tablet_id];
    both.sort();
    assert_eq!(back, both);
    std::thread::sleep(Duration::from_secs(2));
    for device in [&phone, &tablet] {
        assert!(!device.events.try_iter().any(|e| matches!(e, NodeEvent::Paired { .. })));
    }
}

/// Not every hotspot passes broadcasts on between the devices in it, but all of them reach the PC.
#[test]
fn a_pc_tells_its_devices_where_the_others_are_now() {
    // The lower id connects, so the phone needs the new address of the tablet.
    let (phone_keys, tablet_keys) = loop {
        let (phone, tablet) = (generate_identity(), generate_identity());
        if device_id_of(&phone) < device_id_of(&tablet) {
            break (phone, tablet);
        }
    };
    let pc = Device::new("Desk", DeviceKind::Pc);
    let phone = Device::start("Pocket", DeviceKind::Phone, &phone_keys, 0, vec![]);
    let tablet = Device::start("Sofa", DeviceKind::Tablet, &tablet_keys, 0, vec![]);
    let tablet_id = tablet.node.device_id();
    phone.node.pair(pc.code()).unwrap();
    tablet.node.pair(pc.code()).unwrap();
    while phone.wait_up() != tablet_id {}
    let mut confirmed = vec![];
    while confirmed.len() < 2 || confirmed.iter().any(|p: &PeerRecord| p.introduced.is_empty()) {
        save(&mut confirmed, pc.wait("saved", Some));
    }

    let mut saved = vec![];
    tablet.node.stop();
    for event in tablet.events.try_iter() {
        save(&mut saved, event);
    }
    assert_eq!(saved.len(), 2);
    let blocker = std::net::UdpSocket::bind(("127.0.0.1", tablet.node.listen_port())).unwrap();
    let moved = Device::start("Sofa", DeviceKind::Tablet, &tablet_keys, 0, saved);
    assert_ne!(moved.node.listen_port(), tablet.node.listen_port());
    while phone.wait_up() != tablet_id {}
    drop(blocker);
}

fn device_id_of(identity: &[u8]) -> String {
    let device = Device::start("Id", DeviceKind::Phone, identity, 0, vec![]);
    let id = device.node.device_id();
    device.node.stop();
    id
}

#[test]
fn a_pc_can_keep_its_devices_apart() {
    let pc = Device::new("Desk", DeviceKind::Pc);
    pc.node.set_introductions(false);
    let (phone, tablet) = (Device::new("Pocket", DeviceKind::Phone), Device::new("Sofa", DeviceKind::Tablet));
    phone.node.pair(pc.code()).unwrap();
    tablet.node.pair(pc.code()).unwrap();
    assert_eq!((phone.wait_up(), tablet.wait_up()), (pc.node.device_id(), pc.node.device_id()));
    std::thread::sleep(Duration::from_secs(2));
    assert!(!phone.events.try_iter().any(|e| matches!(e, NodeEvent::Paired { .. })));

    // Turned on, it introduces the devices that are already connected.
    pc.node.set_introductions(true);
    assert_eq!(phone.wait_up(), tablet.node.device_id());
    assert_eq!(tablet.wait_up(), phone.node.device_id());
}

/// The introduction and the scanned code race for the connection.
#[test]
fn scanning_a_device_while_the_pc_introduces_it_works() {
    for _ in 0..5 {
        let pc = Device::new("Desk", DeviceKind::Pc);
        let (phone, tablet) = (Device::new("Pocket", DeviceKind::Phone), Device::new("Sofa", DeviceKind::Tablet));
        phone.node.pair(pc.code()).unwrap();
        let code = tablet.code();
        tablet.node.pair(pc.code()).unwrap();
        assert_eq!(phone.node.pair(code).unwrap().device_id, tablet.node.device_id());
        while phone.wait_up() != tablet.node.device_id() {}
        while tablet.wait_up() != phone.node.device_id() {}
    }
}
