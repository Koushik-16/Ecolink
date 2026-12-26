//! Shared EcoLink core: device identity, QR pairing and encrypted sessions.
//! Used by the Android app through uniffi and by the PC tools directly.

mod error;
mod identity;
mod model;
mod net;
mod node;
mod pairing;
mod tls;
mod wire;

mod proto {
    include!(concat!(env!("OUT_DIR"), "/ecolink.v1.rs"));
}

pub use error::CoreError;
pub use identity::generate_identity;
pub use model::{DeviceInfo, DeviceKind, PeerRecord, decode_peers, encode_peers};
pub use node::{DisconnectReason, Node, NodeConfig, NodeEvent, NodeListener};
pub use pairing::{OfferPreview, PairingCode, inspect_code};

uniffi::setup_scaffolding!();
