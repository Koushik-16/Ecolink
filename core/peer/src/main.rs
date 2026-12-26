//! Test peer: stands in for a PC, phone or tablet when developing the other side.
//! Development tool only: unlike the real apps it stores its keys unencrypted.

use std::error::Error;
use std::path::PathBuf;
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::{env, fs, io};

use ecolink_core::*;
use qrcode::{QrCode, render::unicode::Dense1x2};

const USAGE: &str = "EcoLink test peer

  ecolink-peer pair          show a QR code, pair one device and stay connected
  ecolink-peer run           stay connected to paired devices
  ecolink-peer join <code>   pair using the code text of another device
  ecolink-peer wake <id>     call a paired device so that it rings (no Bluetooth)
  ecolink-peer list          show paired devices
  ecolink-peer unpair <id>   forget a device (start of its id is enough)

Options, before the command:
  --name NAME                device name (default: name of this PC)
  --phone, --tablet          act as a phone or tablet instead of a PC
  --battery N                battery percentage to report (default: no battery)
  --data DIR                 data folder, one per simulated device";

const CODE_VALID_MS: u64 = 5 * 60 * 1000;

struct Events(Mutex<Sender<NodeEvent>>);

impl NodeListener for Events {
    fn on_event(&self, event: NodeEvent) {
        let _ = self.0.lock().unwrap().send(event);
    }
}

struct Options {
    name: String,
    kind: DeviceKind,
    battery: Option<u8>,
    data: Option<String>,
}

struct Files(PathBuf);

impl Files {
    fn open(data: Option<String>) -> io::Result<Self> {
        let dir = match data {
            Some(dir) => PathBuf::from(dir),
            None => {
                let base = env::var_os("LOCALAPPDATA").or_else(|| env::var_os("HOME"));
                PathBuf::from(base.unwrap_or_else(|| ".".into())).join("EcoLinkPeer")
            }
        };
        fs::create_dir_all(&dir)?;
        Ok(Self(dir))
    }

    fn identity(&self) -> io::Result<Vec<u8>> {
        let path = self.0.join("identity.bin");
        match fs::read(&path) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => {
                let identity = generate_identity();
                fs::write(path, &identity)?;
                Ok(identity)
            }
            other => other,
        }
    }

    fn peers(&self) -> Result<Vec<PeerRecord>, Box<dyn Error>> {
        match fs::read(self.0.join("peers.bin")) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(vec![]),
            bytes => Ok(decode_peers(bytes?)?),
        }
    }

    fn save(&self, peers: &[PeerRecord]) -> io::Result<()> {
        fs::write(self.0.join("peers.bin"), encode_peers(peers.to_vec()))
    }
}

fn main() -> Result<(), Box<dyn Error>> {
    let mut options = Options {
        name: env::var("COMPUTERNAME").unwrap_or_else(|_| "EcoLink test peer".into()),
        kind: DeviceKind::Pc,
        battery: None,
        data: None,
    };
    let mut command = Vec::new();
    let mut args = env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--name" => options.name = args.next().ok_or(USAGE)?,
            "--phone" => options.kind = DeviceKind::Phone,
            "--tablet" => options.kind = DeviceKind::Tablet,
            "--battery" => options.battery = Some(args.next().ok_or(USAGE)?.parse()?),
            "--data" => options.data = Some(args.next().ok_or(USAGE)?),
            _ => command.push(arg),
        }
    }
    let store = Files::open(options.data.take())?;
    let mut peers = store.peers()?;
    match command.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["list"] => {
            for p in &peers {
                println!("{}  {} ({:?}, {})  {}", p.device_id, p.name, p.kind, p.model, p.endpoints.join(", "));
            }
            Ok(())
        }
        ["unpair", id] if !id.is_empty() => {
            peers.retain(|p| !p.device_id.starts_with(id));
            store.save(&peers)?;
            println!("Done. The other device notices the next time it connects.");
            Ok(())
        }
        ["pair"] => run(&store, options, peers, |node| {
            let code = node.show_code(CODE_VALID_MS)?;
            let image = QrCode::new(&code.text).map_err(|e| e.to_string())?.render::<Dense1x2>().quiet_zone(true).build();
            println!("{image}\n\nScan this with EcoLink on your phone (valid for 5 minutes), or paste:\n{}\n", code.text);
            Ok(())
        }),
        ["run"] => run(&store, options, peers, |_| Ok(())),
        ["wake", id] if !id.is_empty() => {
            let target = peers.iter().find(|p| p.device_id.starts_with(id));
            let target = target.ok_or("no paired device has this id")?.device_id.clone();
            run(&store, options, peers, |node| {
                node.wake(target)?;
                Ok(())
            })
        }
        ["join", code] => run(&store, options, peers, |node| {
            node.pair(code.to_owned())?;
            Ok(())
        }),
        _ => {
            println!("{USAGE}");
            Ok(())
        }
    }
}

fn run(
    store: &Files,
    options: Options,
    mut peers: Vec<PeerRecord>,
    begin: impl FnOnce(&Node) -> Result<(), Box<dyn Error>>,
) -> Result<(), Box<dyn Error>> {
    let (sender, events) = mpsc::channel();
    let config = NodeConfig {
        device: DeviceInfo {
            name: options.name,
            kind: options.kind,
            model: "Test peer".into(),
            app_version: env!("CARGO_PKG_VERSION").into(),
        },
        listen_port: 47800,
        bind_address: "0.0.0.0".into(),
        discovery: true,
        wake_macs: vec![],
    };
    let node = Node::start(config, store.identity()?, peers.clone(), Arc::new(Events(Mutex::new(sender))))?;
    node.set_status(DeviceStatus { battery_percent: options.battery, charging: false });
    begin(&node)?;
    println!("Running. Press Ctrl+C to stop.");

    for event in events {
        let name = |id: &str| peers.iter().find(|p| p.device_id == id).map_or(id.to_owned(), |p| p.name.clone());
        match event {
            NodeEvent::Paired { peer } | NodeEvent::PeerUpdated { peer } => {
                println!("Saved     {} ({:?}, {})", peer.name, peer.kind, peer.model);
                peers.retain(|p| p.device_id != peer.device_id);
                peers.push(peer);
                store.save(&peers)?;
            }
            NodeEvent::PeerRemoved { device_id } => {
                println!("Unpaired  {}", name(&device_id));
                peers.retain(|p| p.device_id != device_id);
                store.save(&peers)?;
            }
            NodeEvent::CodeClosed => println!("Too many wrong attempts. Run `pair` again for a new code."),
            NodeEvent::SessionUp { device_id, address } => println!("Connected {} at {address}", name(&device_id)),
            NodeEvent::SessionDown { device_id, reason } => println!("Offline   {} ({reason:?})", name(&device_id)),
            NodeEvent::WakeUp { device_id } => println!("WAKE-UP CALL from {}", name(&device_id)),
            NodeEvent::Status { device_id, status } => {
                let battery = status.battery_percent.map_or("no battery".into(), |p| format!("battery {p}%"));
                let charging = if status.charging { ", charging" } else { "" };
                println!("          {} {battery}{charging}", name(&device_id));
            }
            NodeEvent::Latency { device_id, rtt_ms } => println!("          {} {rtt_ms} ms", name(&device_id)),
        }
    }
    Ok(())
}
