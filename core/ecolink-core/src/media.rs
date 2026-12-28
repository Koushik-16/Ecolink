//! Live audio and video. Each stream has its own QUIC stream. When the network is
//! too slow, frames are dropped before sending, so the picture stays current.

use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use quinn::{Connection, RecvStream, SendStream};
use tokio::sync::mpsc;
use tokio::time::timeout;

use crate::identity::random_bytes;
use crate::node::{Inner, NodeEvent, lock};
use crate::proto::stream_header::Content;
use crate::proto::{self, MediaHeader, StreamHeader, StreamInfo};
use crate::radio::is_radio;
use crate::wire;

/// New frames are dropped while an older one is on its way for this long ...
const MAX_DELAY: Duration = Duration::from_millis(400);
/// ... or while this many are: 0.4 s of 60 fps video or of 10 ms audio.
const MAX_BACKLOG: usize = 40;
/// Files and video have 0. The highest goes first, always.
const SOUND_PRIORITY: i32 = 10;
/// Touches, calls and everything else that the user waits for.
pub(crate) const MESSAGE_PRIORITY: i32 = 20;
/// How long a stream may take to go on over another way.
const CHANGE_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_FRAME: usize = 8 * 1024 * 1024;
const FRAME_HEADER: usize = 9;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum StreamKind {
    Screen,
    Camera,
    SystemAudio,
    Microphone,
}

impl StreamKind {
    pub(crate) fn to_proto(self) -> i32 {
        let kind = match self {
            Self::Screen => proto::StreamKind::Screen,
            Self::Camera => proto::StreamKind::Camera,
            Self::SystemAudio => proto::StreamKind::SystemAudio,
            Self::Microphone => proto::StreamKind::Microphone,
        };
        kind as i32
    }

    pub(crate) fn from_proto(kind: i32) -> Option<Self> {
        match proto::StreamKind::try_from(kind).ok()? {
            proto::StreamKind::Screen => Some(Self::Screen),
            proto::StreamKind::Camera => Some(Self::Camera),
            proto::StreamKind::SystemAudio => Some(Self::SystemAudio),
            proto::StreamKind::Microphone => Some(Self::Microphone),
            proto::StreamKind::Unspecified => None,
        }
    }

    fn is_video(self) -> bool {
        matches!(self, Self::Screen | Self::Camera)
    }

    /// Whether Bluetooth is fast enough for it.
    pub(crate) fn fits_bluetooth(self, info: &StreamInfo) -> bool {
        !self.is_video() && info.codec == "audio/opus"
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MediaFrame {
    /// One encoded frame. Key frames must start with the codec configuration
    /// (SPS and PPS for H.264, plus VPS for HEVC), so a decoder can start there.
    pub data: Vec<u8>,
    pub time_us: i64,
    pub key: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SendOutcome {
    Sent,
    /// The network is too slow. For video, ask the encoder for a key frame:
    /// everything until then is dropped.
    Dropped,
    /// The receiver is gone. Stop capturing.
    Closed,
    /// Only for sound: the session has moved from the network to Bluetooth or back. This
    /// stream is over. Open another one in the format that fits.
    WayChanged,
}

/// Sends one live stream. Dropping it ends the stream.
#[derive(uniffi::Object)]
pub struct MediaSender {
    frames: Mutex<Option<mpsc::UnboundedSender<MediaFrame>>>,
    /// When each frame that is still on its way was sent.
    backlog: Arc<Mutex<VecDeque<Instant>>>,
    needs_key: Arc<AtomicBool>,
    way_changed: Arc<AtomicBool>,
    video: bool,
}

#[uniffi::export]
impl MediaSender {
    /// Never blocks.
    pub fn send(&self, frame: MediaFrame) -> SendOutcome {
        let frames = lock(&self.frames);
        let Some(queue) = frames.as_ref().filter(|q| !q.is_closed()) else {
            return self.ended();
        };
        let mut backlog = lock(&self.backlog);
        if backlog.len() >= MAX_BACKLOG || backlog.front().is_some_and(|t| t.elapsed() > MAX_DELAY) {
            self.needs_key.store(self.video, Ordering::Release);
            return SendOutcome::Dropped;
        }
        if self.needs_key.load(Ordering::Acquire) {
            if !frame.key {
                return SendOutcome::Dropped;
            }
            self.needs_key.store(false, Ordering::Release);
        }
        backlog.push_back(Instant::now());
        match queue.send(frame) {
            Ok(()) => SendOutcome::Sent,
            Err(_) => self.ended(),
        }
    }

    /// Ends the stream after the frames already sent. Not called `close`, which
    /// Kotlin and C# reserve for freeing objects.
    pub fn stop(&self) {
        lock(&self.frames).take();
    }
}

impl MediaSender {
    fn ended(&self) -> SendOutcome {
        if self.way_changed.load(Ordering::Acquire) { SendOutcome::WayChanged } else { SendOutcome::Closed }
    }
}

pub(crate) async fn open(
    inner: Arc<Inner>,
    device_id: String,
    connection: Connection,
    kind: StreamKind,
    info: StreamInfo,
) -> Option<Arc<MediaSender>> {
    let stream_key = u64::from_be_bytes(random_bytes());
    let mut header = MediaHeader { kind: kind.to_proto(), info: Some(info), stream_key, continued: false };
    let mut streams = open_on(&connection, &header).await?;
    header.continued = true;

    let (sender, mut queue) = mpsc::unbounded_channel::<MediaFrame>();
    let backlog = Arc::new(Mutex::new(VecDeque::new()));
    let needs_key = Arc::new(AtomicBool::new(false));
    let way_changed = Arc::new(AtomicBool::new(false));
    let (waiting, wants_key, moved) = (backlog.clone(), needs_key.clone(), way_changed.clone());
    let tasks = inner.tasks.clone();
    tasks.spawn(async move {
        let mut connection = connection;
        while send_frames(&mut streams, &mut queue, &waiting).await.is_none()
            && inner.was_replaced(&device_id, &connection)
        {
            // There is a faster way to the device: go on there with a key frame.
            let next = inner.next_connection(&device_id, &connection, !kind.is_video());
            let Ok(Some(next)) = timeout(CHANGE_TIMEOUT, next).await else { return };
            if is_radio(next.remote_address().ip()) != is_radio(connection.remote_address().ip()) {
                moved.store(true, Ordering::Release);
                return;
            }
            let Ok(Some(new_streams)) = timeout(CHANGE_TIMEOUT, open_on(&next, &header)).await else { return };
            {
                // `MediaSender::send` holds this lock too, so no frame slips through.
                let mut waiting = lock(&waiting);
                while queue.try_recv().is_ok() {}
                waiting.clear();
                wants_key.store(kind.is_video(), Ordering::Release);
            }
            (streams, connection) = (new_streams, next);
        }
        // Dropping the queue tells `MediaSender` that the stream is closed.
    });
    Some(Arc::new(MediaSender {
        frames: Mutex::new(Some(sender)),
        backlog,
        needs_key,
        way_changed,
        video: kind.is_video(),
    }))
}

async fn open_on(connection: &Connection, header: &MediaHeader) -> Option<(SendStream, RecvStream)> {
    let (mut send, receive) = connection.open_bi().await.ok()?;
    // Sound needs little and must not wait. Video would leave nothing for files, so both
    // share what there is, and the encoder adapts to it. See also `MESSAGE_PRIORITY`.
    if !StreamKind::from_proto(header.kind).is_some_and(StreamKind::is_video) {
        let _ = send.set_priority(SOUND_PRIORITY);
    }
    let header = StreamHeader { content: Some(Content::Media(header.clone())) };
    wire::send_frame(&mut send, &header).await.ok()?;
    Some((send, receive))
}

/// `None` if the stream broke, otherwise the app has ended it.
async fn send_frames(
    (send, receive): &mut (SendStream, RecvStream),
    queue: &mut mpsc::UnboundedReceiver<MediaFrame>,
    backlog: &Mutex<VecDeque<Instant>>,
) -> Option<()> {
    let received = async {
        let mut confirmations = [0; 64];
        while let Ok(Some(count)) = receive.read(&mut confirmations).await {
            let mut waiting = lock(backlog);
            let count = count.min(waiting.len());
            waiting.drain(..count);
        }
        None
    };
    let write = async {
        while let Some(frame) = queue.recv().await {
            write_frame(send, &frame).await?;
        }
        let _ = send.finish();
        // Lets the last frames arrive; the receiver closes afterwards.
        let _ = timeout(Duration::from_secs(2), send.stopped()).await;
        Some(())
    };
    tokio::select! {
        ended = received => ended,
        ended = write => ended,
    }
}

async fn write_frame(send: &mut SendStream, frame: &MediaFrame) -> Option<()> {
    let mut header = [0; 4 + FRAME_HEADER];
    let length = u32::try_from(FRAME_HEADER + frame.data.len()).ok()?;
    header[..4].copy_from_slice(&length.to_be_bytes());
    header[4] = frame.key.into();
    header[5..].copy_from_slice(&frame.time_us.to_be_bytes());
    send.write_all(&header).await.ok()?;
    send.write_all(&frame.data).await.ok()
}

async fn read_frame(receive: &mut RecvStream) -> Option<MediaFrame> {
    let mut header = [0; 4 + FRAME_HEADER];
    receive.read_exact(&mut header).await.ok()?;
    let length = u32::from_be_bytes(header[..4].try_into().ok()?) as usize;
    if !(FRAME_HEADER..=MAX_FRAME).contains(&length) {
        return None;
    }
    let mut data = vec![0; length - FRAME_HEADER];
    receive.read_exact(&mut data).await.ok()?;
    Some(MediaFrame {
        data,
        time_us: i64::from_be_bytes(header[5..].try_into().ok()?),
        key: header[4] & 1 != 0,
    })
}

/// Receives one live stream. Read it on its own thread.
#[derive(uniffi::Object)]
pub struct MediaReceiver {
    frames: Mutex<mpsc::Receiver<MediaFrame>>,
    closed: tokio::sync::watch::Sender<bool>,
}

#[uniffi::export]
impl MediaReceiver {
    /// Waits for the next frame. `None` when the stream has ended.
    pub fn next(&self) -> Option<MediaFrame> {
        lock(&self.frames).blocking_recv()
    }

    /// Ends the stream; the sender notices. Unblocks `next`.
    pub fn stop(&self) {
        self.closed.send_replace(true);
    }
}

type Streams = (Connection, SendStream, RecvStream);

#[derive(Default)]
pub(crate) struct IncomingStreams {
    next_id: AtomicU64,
    waiting: Mutex<HashMap<u64, Arc<MediaReceiver>>>,
    /// Takes the streams that go on over a faster way, by device and `stream_key`.
    live: Mutex<HashMap<(String, u64), mpsc::Sender<Streams>>>,
}

impl IncomingStreams {
    pub fn take(&self, id: u64) -> Option<Arc<MediaReceiver>> {
        lock(&self.waiting).remove(&id)
    }
}

pub(crate) async fn receive_media(
    inner: Arc<Inner>,
    device_id: String,
    mut connection: Connection,
    header: MediaHeader,
    mut send: SendStream,
    mut receive: RecvStream,
) {
    let (Some(kind), Some(info)) = (StreamKind::from_proto(header.kind), header.info) else { return };
    let key = (device_id.clone(), header.stream_key);
    if header.continued {
        let live = lock(&inner.incoming_streams.live).get(&key).cloned();
        // Without one, the app has already ended the stream here.
        if let Some(live) = live {
            let _ = live.send((connection, send, receive)).await;
        }
        return;
    }
    let (continued, mut next) = mpsc::channel(1);
    lock(&inner.incoming_streams.live).insert(key.clone(), continued);
    let (sender, frames) = mpsc::channel(4);
    let (closed, mut close) = tokio::sync::watch::channel(false);
    let id = inner.incoming_streams.next_id.fetch_add(1, Ordering::Relaxed);
    let receiver = Arc::new(MediaReceiver { frames: Mutex::new(frames), closed });
    lock(&inner.incoming_streams.waiting).insert(id, receiver);
    inner.emit(NodeEvent::StreamStarted { device_id: device_id.clone(), stream_id: id, kind, info });

    let forward = async {
        loop {
            let read = async {
                while let Some(frame) = read_frame(&mut receive).await {
                    // Waits while the app is behind, so the sender starts to drop frames.
                    if sender.send(frame).await.is_err() || send.write_all(&[1]).await.is_err() {
                        break;
                    }
                }
                // Ended by the sender, or it goes on over another way in a moment.
                if !inner.was_replaced(&device_id, &connection) {
                    return;
                }
                tokio::time::sleep(CHANGE_TIMEOUT).await;
            };
            let new = tokio::select! {
                biased;
                Some(new) = next.recv() => new,
                () = read => return,
            };
            (connection, send, receive) = new;
        }
    };
    tokio::select! {
        () = forward => {}
        _ = close.wait_for(|c| *c) => {}
    }
    lock(&inner.incoming_streams.live).remove(&key);
    inner.incoming_streams.take(id);
    inner.emit(NodeEvent::StreamEnded { device_id, stream_id: id, kind });
}
