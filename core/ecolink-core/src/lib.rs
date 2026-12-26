//! Shared EcoLink core: device identity, QR pairing and encrypted sessions.
//! Used by the Android and Windows apps through uniffi and by the PC tools directly.

mod discovery;
mod error;
mod identity;
mod model;
mod net;
mod node;
mod pairing;
#[cfg(feature = "store")]
mod store;
mod tls;
mod wake;
mod wire;

mod proto {
    include!(concat!(env!("OUT_DIR"), "/ecolink.v1.rs"));
}

pub use error::CoreError;
pub use identity::generate_identity;
pub use model::{DeviceInfo, DeviceKind, DeviceStatus, PeerRecord, decode_peers, encode_peers};
pub use node::{DisconnectReason, Node, NodeConfig, NodeEvent, NodeListener};
pub use pairing::{OfferPreview, PairingCode, inspect_code};
#[cfg(feature = "store")]
pub use store::{LogEntry, Store};
pub use wake::{WakeCall, check_wake_call};

uniffi::setup_scaffolding!();
