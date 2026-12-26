//! Shared EcoLink core: device identity, QR pairing and encrypted sessions.
//! Used by the Android and Windows apps through uniffi and by the PC tools directly.

mod browse;
mod discovery;
mod error;
mod identity;
mod introduce;
mod media;
mod model;
mod net;
mod node;
mod pairing;
#[cfg(feature = "store")]
mod store;
mod tls;
mod transfer;
mod wake;
mod wire;

#[allow(clippy::doc_markdown)]
mod proto {
    include!(concat!(env!("OUT_DIR"), "/ecolink.v1.rs"));
}

pub use browse::{FileProvider, FileProviderError};
pub use error::CoreError;
pub use identity::generate_identity;
pub use media::{MediaFrame, MediaReceiver, MediaSender, SendOutcome, StreamKind};
pub use model::{DeviceInfo, DeviceKind, PeerRecord, decode_peers, encode_peers};
pub use node::{DisconnectReason, Node, NodeConfig, NodeEvent, NodeListener};
pub use pairing::{OfferPreview, PairingCode, inspect_code};
#[cfg(feature = "store")]
pub use store::{LogEntry, Store};
pub use proto::app_message::FeatureMessage;
pub use proto::stream_control::StreamAction;
pub use proto::{
    CallInfo, CallInput, CallRoute, CallsInfo, CameraOptions, ClipboardItem, ContactInfo, DeviceStatus,
    FileEntry, FolderPage, NotificationButton, NotificationInfo, NotificationInput, NowPlayingInfo,
    PhoneBookInfo, PlayerCommand, PointerInput, RecentCallInfo, StreamInfo, StreamOptions,
};
pub use transfer::{FileHandle, FileSource, Transfer, TransferState};
pub use wake::{WakeCall, check_wake_call};

uniffi::setup_scaffolding!();
