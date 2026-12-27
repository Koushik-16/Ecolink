//! File transfer. Files travel inside the encrypted session, continue where they
//! stopped after a lost connection, and appear under their real name only after
//! their BLAKE3 hash was checked.

use std::collections::{HashMap, HashSet};
use std::io::{self, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use quinn::{Connection, ReadError, ReadExactError, RecvStream, SendStream, VarInt, WriteError};
use tokio::fs::{self, File};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::sync::{Semaphore, watch};

use crate::node::{Inner, NodeEvent, lock};
use crate::proto::{FileAnswer, FileOffer, FileResult, StreamHeader, stream_header::Content};
use crate::model::turns_text;
use crate::{CoreError, identity, radio, wire};

const BUFFER: usize = 1024 * 1024;
const REPORT_INTERVAL: Duration = Duration::from_millis(250);
const CONFIRM_TIMEOUT: Duration = Duration::from_secs(5);
const PARALLEL_FILES: usize = 3;
const MAX_FOLDERS: usize = 64;
const STAGING_FOLDER: &str = ".incoming";
const STAGING_LIFETIME: Duration = Duration::from_secs(14 * 24 * 60 * 60);
/// `FileAnswer::error` for a file that the receiver no longer wants.
const REFUSED: &str = "cancelled";
/// `FileAnswer::error` while the same file is still being received: try again.
const BUSY: &str = "busy";
/// QUIC stream error codes. Part of the protocol.
const CANCELLED: VarInt = VarInt::from_u32(1);
const PAUSED: VarInt = VarInt::from_u32(2);

/// Where to read a file from.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum FileHandle {
    Path { path: String },
    /// An open Unix file descriptor, for Android content. The core closes it.
    Descriptor { fd: i32 },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FileSource {
    pub handle: FileHandle,
    /// Shown name, or a relative path with `/` for a file inside a sent folder.
    pub name: String,
    pub modified_ms: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TransferState {
    /// Queued, or waiting for the device to come back.
    Waiting,
    Running,
    /// Paused by the user of the sending device.
    Paused,
    Done,
    Cancelled,
    Failed,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Transfer {
    pub id: String,
    pub device_id: String,
    pub name: String,
    pub outgoing: bool,
    pub state: TransferState,
    pub size: u64,
    pub transferred: u64,
    /// Where a received file was saved, once it is done.
    pub path: Option<String>,
    pub error: Option<String>,
}

/// What the user wants to happen with a transfer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Wish {
    Run,
    Pause,
    Cancel,
}

#[derive(Default)]
pub(crate) struct Transfers {
    active: Mutex<HashMap<String, watch::Sender<Wish>>>,
    /// Incoming files that wait for their sender, and where their part is.
    interrupted: Mutex<HashMap<String, (Transfer, PathBuf)>>,
    /// Saved here. The sender asks again if it missed the confirmation.
    saved: Mutex<HashSet<String>>,
    /// Cancelled here while the sender was away.
    refused: Mutex<HashSet<String>>,
    /// Limits parallel files per device, so that a slow one does not hold up others.
    queues: Mutex<HashMap<String, Arc<Semaphore>>>,
}

impl Transfers {
    pub fn wish(&self, id: &str, wish: Wish) {
        if let Some(sender) = lock(&self.active).get(id) {
            // Cancelling is final.
            sender.send_if_modified(|w| {
                *w != Wish::Cancel && *w != wish && {
                    *w = wish;
                    true
                }
            });
        }
    }

    fn queue(&self, device_id: &str) -> Arc<Semaphore> {
        let mut queues = lock(&self.queues);
        let queue = queues.entry(device_id.to_owned());
        queue.or_insert_with(|| Arc::new(Semaphore::new(PARALLEL_FILES))).clone()
    }

    /// `None` if this transfer is already running.
    fn begin(&self, id: &str) -> Option<watch::Receiver<Wish>> {
        let mut active = lock(&self.active);
        if active.contains_key(id) {
            return None;
        }
        let (sender, wish) = watch::channel(Wish::Run);
        active.insert(id.to_owned(), sender);
        Some(wish)
    }

    fn end(&self, id: &str) {
        lock(&self.active).remove(id);
    }
}

/// Cancels a transfer in either direction, whether it runs or waits.
pub(crate) fn cancel(inner: &Inner, id: &str) {
    inner.transfers.wish(id, Wish::Cancel);
    let waiting = lock(&inner.transfers.interrupted).remove(id);
    if let Some((mut transfer, staging)) = waiting {
        lock(&inner.transfers.refused).insert(id.to_owned());
        let _ = std::fs::remove_file(staging);
        transfer.state = TransferState::Cancelled;
        inner.emit(NodeEvent::Transfer { transfer });
    }
}

enum Stop {
    /// The connection failed: try again when the device is back.
    Lost,
    Cancelled,
    /// Cancelled earlier on the other device, which needs no notice.
    Refused,
    Paused,
    Failed(String),
}

impl From<io::Error> for Stop {
    fn from(error: io::Error) -> Self {
        Self::Failed(error.to_string())
    }
}

impl From<WriteError> for Stop {
    fn from(error: WriteError) -> Self {
        match error {
            WriteError::Stopped(code) if code == CANCELLED => Self::Cancelled,
            _ => Self::Lost,
        }
    }
}

impl From<ReadError> for Stop {
    fn from(error: ReadError) -> Self {
        match error {
            ReadError::Reset(code) if code == CANCELLED => Self::Cancelled,
            _ => Self::Lost,
        }
    }
}

impl From<ReadExactError> for Stop {
    fn from(error: ReadExactError) -> Self {
        match error {
            ReadExactError::ReadError(error) => error.into(),
            ReadExactError::FinishedEarly(_) => Self::Lost,
        }
    }
}

impl From<wire::WireError> for Stop {
    fn from(_: wire::WireError) -> Self {
        Self::Lost
    }
}

/// Sends progress to the app without flooding it.
struct Reporter<'a> {
    inner: &'a Inner,
    transfer: Transfer,
    last: Option<Instant>,
    /// The other side has accepted the file at least once and may keep a part.
    started: bool,
}

impl<'a> Reporter<'a> {
    fn new(inner: &'a Inner, transfer: Transfer) -> Self {
        Self { inner, transfer, last: None, started: false }
    }

    fn state(&mut self, state: TransferState) {
        self.transfer.state = state;
        self.started |= state == TransferState::Running;
        self.send();
    }

    fn progress(&mut self, transferred: u64) {
        self.transfer.transferred = transferred;
        if self.last.is_none_or(|last| last.elapsed() >= REPORT_INTERVAL) {
            self.send();
        }
    }

    fn stopped(&mut self, stop: Stop) {
        match stop {
            Stop::Lost => self.state(TransferState::Waiting),
            Stop::Cancelled | Stop::Refused => self.state(TransferState::Cancelled),
            Stop::Paused => self.state(TransferState::Paused),
            Stop::Failed(error) => {
                self.transfer.error = Some(error);
                self.state(TransferState::Failed);
            }
        }
    }

    fn send(&mut self) {
        self.last = Some(Instant::now());
        self.inner.emit(NodeEvent::Transfer { transfer: self.transfer.clone() });
    }
}

/// Returns when the user no longer wants the transfer to run.
async fn interrupted(wish: &mut watch::Receiver<Wish>) -> Stop {
    let wanted = wish.wait_for(|w| *w != Wish::Run).await.map(|w| *w);
    match wanted {
        Ok(Wish::Cancel) => Stop::Cancelled,
        Ok(_) => Stop::Paused,
        Err(_) => std::future::pending().await,
    }
}

async fn cancelled(wish: &mut watch::Receiver<Wish>) -> Stop {
    if wish.wait_for(|w| *w == Wish::Cancel).await.is_err() {
        std::future::pending::<()>().await;
    }
    Stop::Cancelled
}

// ---- Sending -------------------------------------------------------------------

fn open_source(handle: FileHandle) -> Result<std::fs::File, CoreError> {
    let result = match handle {
        FileHandle::Path { path } => std::fs::File::open(path),
        #[cfg(unix)]
        FileHandle::Descriptor { fd } => {
            use std::os::fd::FromRawFd;
            // The app passes ownership of the descriptor, as documented.
            Ok(unsafe { std::fs::File::from_raw_fd(fd) })
        }
        #[cfg(not(unix))]
        FileHandle::Descriptor { .. } => Err(io::ErrorKind::Unsupported.into()),
    };
    result.map_err(|e| CoreError::File { reason: e.to_string() })
}

/// Queues a file and returns its transfer id.
pub(crate) fn send_file(inner: &Arc<Inner>, device_id: String, source: FileSource) -> Result<String, CoreError> {
    let file = open_source(source.handle)?;
    let size = file.metadata().map_err(|e| CoreError::File { reason: e.to_string() })?.len();
    let id = identity::random_id();
    let offer =
        FileOffer { transfer_id: id.clone(), path: source.name, size, modified_ms: source.modified_ms };
    let wish = inner.transfers.begin(&id).expect("random ids do not repeat");
    let inner = inner.clone();
    inner.tasks.clone().spawn(async move {
        let transfer = Transfer {
            id: offer.transfer_id.clone(),
            device_id: device_id.clone(),
            name: offer.path.rsplit('/').next().unwrap_or_default().to_owned(),
            outgoing: true,
            state: TransferState::Waiting,
            size,
            transferred: 0,
            path: None,
            error: None,
        };
        let mut report = Reporter::new(&inner, transfer);
        report.state(TransferState::Waiting);
        send_until_done(&inner, &device_id, File::from_std(file), &offer, wish, &mut report).await;
        inner.transfers.end(&offer.transfer_id);
    });
    Ok(id)
}

async fn send_until_done(
    inner: &Arc<Inner>,
    device_id: &str,
    mut file: File,
    offer: &FileOffer,
    mut wish: watch::Receiver<Wish>,
    report: &mut Reporter<'_>,
) {
    let queue = inner.transfers.queue(device_id);
    loop {
        let current = wish.clone();
        let attempt = async {
            let Some(connection) = inner.wait_for_session(device_id, offer.size > radio::MAX_FILE).await else {
                return Err(Stop::Failed("the device was unpaired".into()));
            };
            let _slot = queue.acquire().await;
            send_once(&connection, &mut file, offer, current, report).await
        };
        let result = tokio::select! {
            // Nothing may be offered any more once the user has cancelled.
            biased;
            stop = interrupted(&mut wish) => Err(stop),
            result = attempt => result,
        };
        match result {
            Ok(()) => return report.state(TransferState::Done),
            Err(Stop::Paused) => {
                report.stopped(Stop::Paused);
                if wish.wait_for(|w| *w != Wish::Pause).await.is_err() {
                    return;
                }
                report.state(TransferState::Waiting);
            }
            Err(Stop::Lost) => {
                report.stopped(Stop::Lost);
                // Gives a dying connection the time to be noticed.
                tokio::time::sleep(Duration::from_secs(1)).await;
            }
            Err(stop) => {
                // While running, resetting the stream already tells the receiver.
                let away = report.started && report.transfer.state != TransferState::Running;
                let forget = matches!(stop, Stop::Cancelled) && away;
                report.stopped(stop);
                if forget {
                    withdraw(inner, device_id, offer).await;
                }
                return;
            }
        }
    }
}

/// A receiver that was away or paused still keeps its part of a cancelled file.
/// Offering the file once more and cancelling it at once removes that part.
async fn withdraw(inner: &Inner, device_id: &str, offer: &FileOffer) {
    let Some(connection) = inner.wait_for_session(device_id, false).await else { return };
    let Ok((mut send, mut receive)) = connection.open_bi().await else { return };
    let header = StreamHeader { content: Some(Content::File(offer.clone())) };
    if wire::send_frame(&mut send, &header).await.is_ok() {
        let _ = wire::receive_frame::<FileAnswer>(&mut receive, wire::MAX_CONTROL_FRAME).await;
        let _ = send.reset(CANCELLED);
    }
}

/// Tells the other side when a transfer is dropped half way.
struct ResetOnDrop(SendStream, watch::Receiver<Wish>);

impl Drop for ResetOnDrop {
    fn drop(&mut self) {
        let cancelled = *self.1.borrow() == Wish::Cancel;
        // Has no effect on a stream that was finished.
        let _ = self.0.reset(if cancelled { CANCELLED } else { PAUSED });
    }
}

async fn send_once(
    connection: &Connection,
    file: &mut File,
    offer: &FileOffer,
    wish: watch::Receiver<Wish>,
    report: &mut Reporter<'_>,
) -> Result<(), Stop> {
    let (send, mut receive) = connection.open_bi().await.map_err(|_| Stop::Lost)?;
    let mut send = ResetOnDrop(send, wish);
    let header = StreamHeader { content: Some(Content::File(offer.clone())) };
    wire::send_frame(&mut send.0, &header).await?;
    let answer: FileAnswer = wire::receive_frame(&mut receive, wire::MAX_CONTROL_FRAME).await?;
    if !answer.accepted && answer.error == REFUSED {
        return Err(Stop::Refused);
    }
    if !answer.accepted && answer.error == BUSY {
        return Err(Stop::Lost);
    }
    if !answer.accepted {
        return Err(Stop::Failed(answer.error));
    }
    report.transfer.transferred = answer.offset;
    report.state(TransferState::Running);

    file.seek(SeekFrom::Start(0)).await?;
    let mut hasher = blake3::Hasher::new();
    let mut buffer = vec![0; BUFFER];
    let mut position = 0;
    while position < offer.size {
        let wanted = BUFFER.min(usize::try_from(offer.size - position).unwrap_or(BUFFER));
        let read = file.read(&mut buffer[..wanted]).await?;
        if read == 0 {
            return Err(Stop::Failed("the file changed while it was sent".into()));
        }
        hasher.update(&buffer[..read]);
        let start = position;
        position += read as u64;
        // The receiver already has everything before the offset.
        if position > answer.offset {
            let skip = usize::try_from(answer.offset.saturating_sub(start)).unwrap_or(0);
            send.0.write_all(&buffer[skip..read]).await?;
            report.progress(position);
        }
    }
    send.0.write_all(hasher.finalize().as_bytes()).await?;
    let _ = send.0.finish();
    let result: FileResult = wire::receive_frame(&mut receive, wire::MAX_CONTROL_FRAME).await?;
    if result.saved { Ok(()) } else { Err(Stop::Failed(result.error)) }
}

// ---- Receiving -----------------------------------------------------------------

pub(crate) async fn receive_file(
    inner: Arc<Inner>,
    device_id: String,
    offer: FileOffer,
    mut send: SendStream,
    mut receive: RecvStream,
) {
    let refuse = |error: &str| FileAnswer { accepted: false, offset: 0, error: error.to_owned() };
    let Some(folder) = inner.receive_folder.clone() else {
        let _ = wire::send_frame(&mut send, &refuse("this device does not accept files")).await;
        return;
    };
    if lock(&inner.transfers.refused).remove(&offer.transfer_id) || !inner.accepts_files() {
        let _ = wire::send_frame(&mut send, &refuse(REFUSED)).await;
        let _ = send.finish();
        let _ = send.stopped().await;
        return;
    }
    if lock(&inner.transfers.saved).contains(&offer.transfer_id) {
        let answer = FileAnswer { accepted: true, offset: offer.size, error: String::new() };
        let _ = wire::send_frame(&mut send, &answer).await;
        let _ = receive.read_exact(&mut [0; 32]).await;
        confirm(&mut send).await;
        return;
    }
    // The same file sent again continues the old attempt, even after a restart.
    let key = staging_key(&device_id, &offer);
    let Some(mut wish) = inner.transfers.begin(&offer.transfer_id) else { return };
    if inner.transfers.begin(&key).is_none() {
        inner.transfers.end(&offer.transfer_id);
        let _ = wire::send_frame(&mut send, &refuse(BUSY)).await;
        return;
    }
    lock(&inner.transfers.interrupted).remove(&offer.transfer_id);
    let path = safe_path(&offer.path);
    let transfer = Transfer {
        id: offer.transfer_id.clone(),
        device_id,
        name: path.file_name().unwrap_or_default().to_string_lossy().into_owned(),
        outgoing: false,
        state: TransferState::Running,
        size: offer.size,
        transferred: 0,
        path: None,
        error: None,
    };
    let mut report = Reporter::new(&inner, transfer);
    let staging = folder.join(STAGING_FOLDER).join(format!("{key}.part"));
    let work = async {
        fill_staging(&staging, &offer, &mut send, &mut receive, &mut report).await?;
        let target = finish_file(&staging, &folder.join(&path), offer.modified_ms).await?;
        Ok::<_, Stop>(target)
    };
    let result = tokio::select! {
        result = work => result,
        // Only the sender can pause; it closes the stream itself.
        stop = cancelled(&mut wish) => Err(stop),
    };
    match result {
        Ok(target) => {
            lock(&inner.transfers.saved).insert(offer.transfer_id.clone());
            confirm(&mut send).await;
            report.transfer.path = Some(target.to_string_lossy().into_owned());
            report.transfer.transferred = offer.size;
            report.state(TransferState::Done);
        }
        Err(stop) => {
            match &stop {
                Stop::Lost | Stop::Paused => {}
                Stop::Cancelled | Stop::Refused => {
                    let _ = receive.stop(CANCELLED);
                    let _ = fs::remove_file(&staging).await;
                }
                Stop::Failed(error) => {
                    let result = FileResult { saved: false, error: error.clone() };
                    let _ = wire::send_frame(&mut send, &result).await;
                }
            }
            // First, because the app may cancel as soon as it hears of the stop.
            if matches!(stop, Stop::Lost | Stop::Paused) {
                let waiting = (report.transfer.clone(), staging);
                lock(&inner.transfers.interrupted).insert(offer.transfer_id.clone(), waiting);
            }
            inner.transfers.end(&key);
            inner.transfers.end(&offer.transfer_id);
            report.stopped(stop);
        }
    }
    let _ = send.finish();
    inner.transfers.end(&key);
    inner.transfers.end(&offer.transfer_id);
}

/// Returns once the sender knows that its file was saved, or cannot be told now.
async fn confirm(send: &mut SendStream) {
    let result = FileResult { saved: true, error: String::new() };
    if wire::send_frame(send, &result).await.is_ok() {
        let _ = send.finish();
        let _ = tokio::time::timeout(CONFIRM_TIMEOUT, send.stopped()).await;
    }
}

async fn fill_staging(
    staging: &Path,
    offer: &FileOffer,
    send: &mut SendStream,
    receive: &mut RecvStream,
    report: &mut Reporter<'_>,
) -> Result<(), Stop> {
    if let Some(parent) = staging.parent() {
        fs::create_dir_all(parent).await?;
    }
    let mut file =
        File::options().read(true).write(true).create(true).truncate(false).open(staging).await?;
    if file.metadata().await?.len() > offer.size {
        file.set_len(0).await?;
    }
    let mut hasher = blake3::Hasher::new();
    let mut buffer = vec![0; BUFFER];
    let mut position = 0u64;
    loop {
        let read = file.read(&mut buffer).await?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
        position += read as u64;
    }
    let answer = FileAnswer { accepted: true, offset: position, error: String::new() };
    wire::send_frame(send, &answer).await?;
    report.transfer.transferred = position;
    report.state(TransferState::Running);

    while position < offer.size {
        let wanted = BUFFER.min(usize::try_from(offer.size - position).unwrap_or(BUFFER));
        let received = receive.read(&mut buffer[..wanted]).await;
        let read = match received {
            Ok(Some(read)) => read,
            ended => {
                // Everything written so far counts for the next attempt.
                file.flush().await?;
                return Err(ended.err().map_or(Stop::Lost, Stop::from));
            }
        };
        hasher.update(&buffer[..read]);
        file.write_all(&buffer[..read]).await?;
        position += read as u64;
        report.progress(position);
    }
    file.flush().await?;
    file.sync_all().await?;
    let mut expected = [0; 32];
    receive.read_exact(&mut expected).await?;
    if hasher.finalize() != blake3::Hash::from_bytes(expected) {
        drop(file);
        fs::remove_file(staging).await?;
        return Err(Stop::Failed("the file arrived damaged; send it again".into()));
    }
    Ok(())
}

async fn finish_file(staging: &Path, wanted: &Path, modified_ms: i64) -> io::Result<PathBuf> {
    if let Some(parent) = wanted.parent() {
        fs::create_dir_all(parent).await?;
    }
    if let Ok(modified_ms) = u64::try_from(modified_ms)
        && modified_ms > 0
    {
        let modified = UNIX_EPOCH + Duration::from_millis(modified_ms);
        if let Ok(file) = std::fs::File::options().write(true).open(staging) {
            let _ = file.set_modified(modified);
        }
    }
    let target = reserve_name(wanted).await?;
    // Replaces the empty file that holds the name.
    if let Err(error) = fs::rename(staging, &target).await {
        let _ = fs::remove_file(&target).await;
        return Err(error);
    }
    Ok(target)
}

/// Creates `photo.jpg`, `photo (1).jpg`, ... as an empty file, so that no other
/// transfer can take the name. Never touches an existing file.
async fn reserve_name(wanted: &Path) -> io::Result<PathBuf> {
    let stem = wanted.file_stem().unwrap_or_default().to_string_lossy().into_owned();
    let extension =
        wanted.extension().map(|e| format!(".{}", e.to_string_lossy())).unwrap_or_default();
    let mut candidate = wanted.to_owned();
    let mut number = 1;
    loop {
        match File::options().write(true).create_new(true).open(&candidate).await {
            Ok(_) => return Ok(candidate),
            // Windows reports a folder with this name as "access denied".
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists || candidate.exists() => {
                candidate = wanted.with_file_name(format!("{stem} ({number}){extension}"));
                number += 1;
            }
            Err(e) => return Err(e),
        }
    }
}

fn staging_key(device_id: &str, offer: &FileOffer) -> String {
    let mut hasher = blake3::Hasher::new_derive_key("EcoLink v1 partial file");
    for part in [device_id, &offer.path] {
        hasher.update(&(part.len() as u64).to_be_bytes());
        hasher.update(part.as_bytes());
    }
    hasher.update(&offer.size.to_be_bytes());
    hasher.update(&offer.modified_ms.to_be_bytes());
    hasher.finalize().to_hex()[..32].to_owned()
}

/// Turns a name from another device into a relative path that stays inside the
/// receive folder and is valid on Windows and Android.
fn safe_path(name: &str) -> PathBuf {
    let mut parts = Vec::new();
    for part in name.split(['/', '\\']) {
        let clean: String = part
            .chars()
            .map(|c| if c.is_control() || turns_text(c) || "<>:\"|?*".contains(c) { '_' } else { c })
            .collect();
        // Windows drops dots and spaces at the end; leading dots would hide the file.
        let clean = clean.trim_end_matches(['.', ' ']).trim_start_matches(['.', ' ']);
        if clean.is_empty() {
            continue;
        }
        let stem = clean.split('.').next().unwrap_or_default().trim_end().to_ascii_uppercase();
        let reserved = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$")
            || (stem.chars().count() == 4
                && (stem.starts_with("COM") || stem.starts_with("LPT"))
                && stem.ends_with(|c: char| c.is_ascii_digit() || "¹²³".contains(c)));
        let short = shorten(clean);
        parts.push(if reserved { format!("_{short}") } else { short });
    }
    // Nobody has more folders in each other, and the system would fail with thousands.
    let path: PathBuf = parts.split_off(parts.len().saturating_sub(MAX_FOLDERS)).into_iter().collect();
    if path.as_os_str().is_empty() { PathBuf::from("file") } else { path }
}

/// File systems allow 255 bytes per name. Keeps the extension.
fn shorten(name: &str) -> String {
    const MAX: usize = 200;
    if name.len() <= MAX {
        return name.to_owned();
    }
    let (stem, extension) = match name.rsplit_once('.') {
        Some((stem, extension)) if extension.len() <= 16 => (stem, format!(".{extension}")),
        _ => (name, String::new()),
    };
    let mut end = (MAX - extension.len()).min(stem.len());
    while !stem.is_char_boundary(end) {
        end -= 1;
    }
    format!("{}{extension}", &stem[..end])
}

/// Deletes parts of files that were never completed.
pub(crate) async fn clean_staging(folder: PathBuf) {
    let Ok(mut entries) = fs::read_dir(folder.join(STAGING_FOLDER)).await else { return };
    while let Ok(Some(entry)) = entries.next_entry().await {
        let is_part = entry.path().extension().is_some_and(|e| e == "part");
        let modified = entry.metadata().await.and_then(|m| m.modified());
        let age = modified.ok().and_then(|m| SystemTime::now().duration_since(m).ok());
        if is_part && age.is_some_and(|age| age > STAGING_LIFETIME) {
            let _ = fs::remove_file(entry.path()).await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_cannot_leave_the_folder() {
        for (name, expected) in [
            ("photo.jpg", "photo.jpg"),
            ("../../etc/passwd", "etc/passwd"),
            ("..\\..\\Windows\\x.dll", "Windows/x.dll"),
            ("C:/a/b?.txt", "C_/a/b_.txt"),
            ("/absolute", "absolute"),
            (".hidden", "hidden"),
            ("con.txt", "_con.txt"),
            ("com1", "_com1"),
            ("COM²", "_COM²"),
            ("nul .txt", "_nul .txt"),
            ("photo\u{202E}gpj.exe", "photo_gpj.exe"),
            ("name. . ", "name"),
            ("..", "file"),
            ("", "file"),
        ] {
            assert_eq!(safe_path(name), expected.split('/').collect::<PathBuf>(), "{name}");
        }
    }

    #[test]
    fn too_many_folders_are_left_out() {
        let path = safe_path(&format!("{}b.txt", "a/".repeat(100_000)));
        assert_eq!(path.components().count(), MAX_FOLDERS);
        assert!(path.ends_with("a/b.txt"));
    }

    #[test]
    fn long_names_keep_their_extension() {
        let name = shorten(&format!("{}.jpeg", "ä".repeat(300)));
        assert!(name.len() <= 200 && name.ends_with("ä.jpeg"));
    }

    #[tokio::test]
    async fn existing_files_are_not_overwritten() {
        let folder = tempfile::tempdir().unwrap();
        for (wanted, expected) in [
            ("a.tar.gz", "a.tar.gz"),
            ("a.tar.gz", "a.tar (1).gz"),
            ("a.tar.gz", "a.tar (2).gz"),
            ("folder", "folder (1)"),
        ] {
            std::fs::create_dir_all(folder.path().join("folder")).unwrap();
            let name = reserve_name(&folder.path().join(wanted)).await.unwrap();
            assert_eq!(name, folder.path().join(expected));
        }
    }
}
