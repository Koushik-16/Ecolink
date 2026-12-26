//! Test peer: stands in for a PC, phone or tablet when developing the other side.
//! Development tool only: unlike the real apps it stores its keys unencrypted.

use std::error::Error;
use std::io::Write;
use std::path::PathBuf;
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use std::{env, fs, io, thread};

use ecolink_core::*;
use qrcode::{QrCode, render::unicode::Dense1x2};

const USAGE: &str = "EcoLink test peer

  ecolink-peer pair          show a QR code, pair one device and stay connected
  ecolink-peer run           stay connected to paired devices
  ecolink-peer join <code>   pair using the code text of another device
  ecolink-peer wake <id>     call a paired device so that it rings (no Bluetooth)
  ecolink-peer send <id> <file>...   send files
  ecolink-peer copy <id> <text>      copy a text to the device's clipboard
  ecolink-peer files <id> [folder]   list files of the device
  ecolink-peer get <id> <file id>    download a file from the device
  ecolink-peer stream <id> <kind>    save screen, camera, system_audio or microphone to a file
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
        ["send", id, ref files @ ..] if !files.is_empty() => {
            let target = find(&peers, id)?;
            let files: Vec<_> = files.iter().map(fs::canonicalize).collect::<Result<_, _>>()?;
            run(&store, options, peers, |node| {
                for file in files {
                    let name = file.file_name().unwrap_or_default().to_string_lossy().into_owned();
                    let handle = FileHandle::Path { path: file.to_string_lossy().into_owned() };
                    node.send_file(target.clone(), FileSource { handle, name, modified_ms: 0 })?;
                }
                Ok(())
            })
        }
        ["copy", id, text] => {
            let target = find(&peers, id)?;
            let item = ClipboardItem { text: text.to_owned(), ..Default::default() };
            run(&store, options, peers, |node| {
                retry(|| node.send(target.clone(), FeatureMessage::Clipboard(item.clone())))
            })
        }
        ["files", id] | ["files", id, _] => {
            let target = find(&peers, id)?;
            let folder = command.get(2).cloned().unwrap_or_default();
            run(&store, options, peers, |node| {
                retry(|| {
                    let page = node.browse_folder(target.clone(), folder.clone(), 0, 50)?;
                    for e in page.entries {
                        let kind = if e.is_folder { "folder" } else { &e.mime_type };
                        println!("  {:<34} {:>11}  {kind:<12} {}", e.id, e.size, e.name);
                    }
                    Ok(())
                })
            })
        }
        ["get", id, file] => {
            let target = find(&peers, id)?;
            run(&store, options, peers, |node| retry(|| node.fetch_file(target.clone(), file.to_owned())))
        }
        ["stream", id, kind] => {
            let target = find(&peers, id)?;
            let kind = match kind {
                "screen" => StreamKind::Screen,
                "camera" => StreamKind::Camera,
                "system_audio" => StreamKind::SystemAudio,
                "microphone" => StreamKind::Microphone,
                _ => return Err(USAGE.into()),
            };
            let video = matches!(kind, StreamKind::Screen | StreamKind::Camera);
            let codec = if video { "video/avc" } else { "audio/raw" };
            let request = StreamOptions {
                codecs: vec![codec.into()],
                max_size: 1920,
                max_fps: 60,
                ..Default::default()
            };
            run(&store, options, peers, |node| {
                retry(|| node.control_stream(target.clone(), kind, StreamAction::Request(request.clone())))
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

fn find(peers: &[PeerRecord], id: &str) -> Result<String, Box<dyn Error>> {
    let found = peers.iter().find(|p| !id.is_empty() && p.device_id.starts_with(id));
    Ok(found.ok_or("no paired device has this id")?.device_id.clone())
}

/// Waits up to 20 seconds for the device to connect.
fn retry<T>(mut action: impl FnMut() -> Result<T, CoreError>) -> Result<T, Box<dyn Error>> {
    let mut attempts = 0;
    loop {
        match action() {
            Err(CoreError::NotConnected) if attempts < 100 => attempts += 1,
            result => return Ok(result?),
        }
        thread::sleep(Duration::from_millis(200));
    }
}

/// Saves a live stream and reports its speed once per second.
fn record(stream: Arc<MediaReceiver>, path: PathBuf) -> io::Result<()> {
    let mut file = fs::File::create(&path)?;
    println!("Recording {}", path.display());
    let (mut frames, mut bytes, mut keys) = (0, 0, 0);
    let mut since = Instant::now();
    while let Some(frame) = stream.next() {
        file.write_all(&frame.data)?;
        frames += 1;
        keys += u32::from(frame.key);
        bytes += frame.data.len();
        if since.elapsed() >= Duration::from_secs(1) {
            println!("          {frames} frames, {keys} key frames, {} kB", bytes / 1000);
            (frames, bytes, keys, since) = (0, 0, 0, Instant::now());
        }
    }
    println!("Saved     {}", path.display());
    Ok(())
}

fn run(
    store: &Files,
    options: Options,
    mut peers: Vec<PeerRecord>,
    begin: impl FnOnce(&Node) -> Result<(), Box<dyn Error>>,
) -> Result<(), Box<dyn Error>> {
    let (sender, events) = mpsc::channel();
    let received = store.0.join("received");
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
        features: ["files", "clipboard", "speaker"].map(String::from).to_vec(),
        receive_folder: Some(received.to_string_lossy().into_owned()),
    };
    let node = Node::start(config, store.identity()?, peers.clone(), Arc::new(Events(Mutex::new(sender))))?;
    node.set_status(DeviceStatus { battery_percent: options.battery.map(u32::from), ..Default::default() });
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
            NodeEvent::SessionUp { device_id, address, features } => {
                println!("Connected {} at {address}, can do: {}", name(&device_id), features.join(" "));
            },
            NodeEvent::SessionDown { device_id, reason } => println!("Offline   {} ({reason:?})", name(&device_id)),
            NodeEvent::WakeUp { device_id } => println!("WAKE-UP CALL from {}", name(&device_id)),
            NodeEvent::Status { device_id, status } => {
                let battery = status.battery_percent.map_or("no battery".into(), |p| format!("battery {p}%"));
                let charging = if status.charging { ", charging" } else { "" };
                let free = status.storage_free / 1_000_000_000;
                println!("          {} {battery}{charging}, {free} GB free {}", name(&device_id), status.headphones);
            }
            NodeEvent::Latency { device_id, rtt_ms } => println!("          {} {rtt_ms} ms", name(&device_id)),
            NodeEvent::Message { device_id, message } => {
                let mut text = format!("{message:?}");
                if let Some((end, _)) = text.char_indices().nth(600) {
                    text.truncate(end);
                }
                println!("Message   {}: {text}", name(&device_id));
            }
            NodeEvent::Transfer { transfer: t } => {
                let end = t.path.or(t.error).unwrap_or_default();
                println!("File      {} {:?} {}/{} {end}", t.name, t.state, t.transferred, t.size);
            }
            NodeEvent::StreamControl { device_id, kind, action } => {
                println!("Stream    {} {kind:?}: {action:?}", name(&device_id));
            }
            NodeEvent::StreamStarted { stream_id, kind, info, .. } => {
                println!("Stream    {kind:?} started: {info:?}");
                if let Some(stream) = node.take_stream(stream_id) {
                    let extension = match info.codec.as_str() {
                        "video/avc" => "h264",
                        "video/hevc" => "h265",
                        _ => "pcm",
                    };
                    let path = store.0.join(format!("{kind:?}-{stream_id}.{extension}"));
                    thread::spawn(move || record(stream, path));
                }
            }
            NodeEvent::StreamEnded { kind, .. } => println!("Stream    {kind:?} ended"),
        }
    }
    Ok(())
}
