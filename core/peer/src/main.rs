//! PC test peer: stands in for the EcoLink Windows app until it exists.
//! Development tool only: unlike the real apps it stores its keys unencrypted.

use std::error::Error;
use std::path::PathBuf;
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::{env, fs, io};

use ecolink_core::*;
use qrcode::{QrCode, render::unicode::Dense1x2};

const USAGE: &str = "EcoLink PC test peer

  ecolink-peer pair          show a QR code, pair one device and stay connected
  ecolink-peer run           stay connected to paired devices
  ecolink-peer join <code>   pair using the code text of another device
  ecolink-peer list          show paired devices
  ecolink-peer unpair <id>   forget a device (start of its id is enough)

Set ECOLINK_PEER_DIR to use another data folder.";

const CODE_VALID_MS: u64 = 5 * 60 * 1000;

struct Events(Mutex<Sender<NodeEvent>>);

impl NodeListener for Events {
    fn on_event(&self, event: NodeEvent) {
        let _ = self.0.lock().unwrap().send(event);
    }
}

struct Store(PathBuf);

impl Store {
    fn open() -> io::Result<Self> {
        let dir = match env::var_os("ECOLINK_PEER_DIR") {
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
    let args: Vec<String> = env::args().skip(1).collect();
    let store = Store::open()?;
    let mut peers = store.peers()?;
    match args.iter().map(String::as_str).collect::<Vec<_>>()[..] {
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
        ["pair"] => run(&store, peers, |node| {
            let code = node.show_code(CODE_VALID_MS)?;
            let image = QrCode::new(&code.text).map_err(|e| e.to_string())?.render::<Dense1x2>().quiet_zone(true).build();
            println!("{image}\n\nScan this with EcoLink on your phone (valid for 5 minutes), or paste:\n{}\n", code.text);
            Ok(())
        }),
        ["run"] => run(&store, peers, |_| Ok(())),
        ["join", code] => run(&store, peers, |node| {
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
    store: &Store,
    mut peers: Vec<PeerRecord>,
    begin: impl FnOnce(&Node) -> Result<(), Box<dyn Error>>,
) -> Result<(), Box<dyn Error>> {
    let (sender, events) = mpsc::channel();
    let config = NodeConfig {
        device: DeviceInfo {
            name: env::var("COMPUTERNAME").unwrap_or_else(|_| "EcoLink test PC".into()),
            kind: DeviceKind::Pc,
            model: "Test peer".into(),
            app_version: env!("CARGO_PKG_VERSION").into(),
        },
        listen_port: 47800,
        bind_address: "0.0.0.0".into(),
    };
    let node = Node::start(config, store.identity()?, peers.clone(), Arc::new(Events(Mutex::new(sender))))?;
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
            NodeEvent::Latency { device_id, rtt_ms } => println!("          {} {rtt_ms} ms", name(&device_id)),
        }
    }
    Ok(())
}
