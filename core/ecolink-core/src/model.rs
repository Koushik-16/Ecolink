use prost::Message;

use crate::{CoreError, identity::device_id, proto};

const MAX_TEXT_CHARS: usize = 64;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DeviceKind {
    Phone,
    Tablet,
    Pc,
}

impl DeviceKind {
    pub(crate) fn to_proto(self) -> i32 {
        let kind = match self {
            Self::Phone => proto::DeviceKind::Phone,
            Self::Tablet => proto::DeviceKind::Tablet,
            Self::Pc => proto::DeviceKind::Pc,
        };
        kind as i32
    }

    /// Kinds added by newer versions are shown as a phone.
    pub(crate) fn from_proto(kind: i32) -> Self {
        match proto::DeviceKind::try_from(kind) {
            Ok(proto::DeviceKind::Pc) => Self::Pc,
            Ok(proto::DeviceKind::Tablet) => Self::Tablet,
            _ => Self::Phone,
        }
    }
}

/// How this device introduces itself to others.
#[derive(Debug, Clone, uniffi::Record)]
pub struct DeviceInfo {
    pub name: String,
    pub kind: DeviceKind,
    pub model: String,
    pub app_version: String,
}

/// A paired device. Platforms store it encrypted: it contains a secret and
/// describes the user's devices.
#[derive(Clone, PartialEq, Eq, uniffi::Record)]
pub struct PeerRecord {
    pub device_id: String,
    pub name: String,
    pub kind: DeviceKind,
    pub model: String,
    pub sign_public_key: Vec<u8>,
    pub kx_public_key: Vec<u8>,
    /// `ip:port`, most recently used first.
    pub endpoints: Vec<String>,
    pub paired_at_ms: i64,
    /// Network adapters a sleeping PC can be woken through; empty for others.
    pub wake_macs: Vec<Vec<u8>>,
    /// Only on a PC: ids of the devices this one was introduced to.
    pub introduced: Vec<String>,
    /// Both devices know it. Protects wake-up calls; empty until the first session.
    pub wake_secret: Vec<u8>,
}

/// Leaves the secret out.
impl std::fmt::Debug for PeerRecord {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PeerRecord")
            .field("device_id", &self.device_id)
            .field("name", &self.name)
            .field("kind", &self.kind)
            .field("endpoints", &self.endpoints)
            .field("introduced", &self.introduced)
            .finish_non_exhaustive()
    }
}

impl PeerRecord {
    pub(crate) fn sign_key(&self) -> Result<[u8; 32], CoreError> {
        self.sign_public_key.as_slice().try_into().map_err(|_| CoreError::InvalidPeers)
    }
}

/// Text from another device is shown in the UI: keep it short and printable.
/// Invisible characters that change the direction of the text after them. They can make
/// "gpj.exe" look like "exe.jpg".
pub(crate) fn turns_text(c: char) -> bool {
    matches!(c, '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}')
}

pub(crate) fn clean_text(text: &str) -> String {
    let clean: String = text.chars().filter(|c| !c.is_control() && !turns_text(*c)).take(MAX_TEXT_CHARS).collect();
    clean.trim().to_owned()
}

#[uniffi::export]
pub fn encode_peers(peers: Vec<PeerRecord>) -> Vec<u8> {
    let peers = peers
        .into_iter()
        .map(|p| proto::StoredPeer {
            name: p.name,
            kind: p.kind.to_proto(),
            model: p.model,
            sign_public_key: p.sign_public_key,
            kx_public_key: p.kx_public_key,
            endpoints: p.endpoints,
            paired_at_ms: p.paired_at_ms,
            wake_macs: p.wake_macs,
            introduced: p.introduced,
            wake_secret: p.wake_secret,
        })
        .collect();
    proto::StoredPeers { peers }.encode_to_vec()
}

#[uniffi::export]
pub fn decode_peers(bytes: Vec<u8>) -> Result<Vec<PeerRecord>, CoreError> {
    let stored = proto::StoredPeers::decode(bytes.as_slice()).map_err(|_| CoreError::InvalidPeers)?;
    stored
        .peers
        .into_iter()
        .map(|p| {
            let key: [u8; 32] =
                p.sign_public_key.as_slice().try_into().map_err(|_| CoreError::InvalidPeers)?;
            Ok(PeerRecord {
                device_id: device_id(&key),
                name: p.name,
                kind: DeviceKind::from_proto(p.kind),
                model: p.model,
                sign_public_key: p.sign_public_key,
                kx_public_key: p.kx_public_key,
                endpoints: p.endpoints,
                paired_at_ms: p.paired_at_ms,
                wake_macs: p.wake_macs,
                introduced: p.introduced,
                wake_secret: p.wake_secret,
            })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn peers_survive_storage() {
        let peer = PeerRecord {
            device_id: device_id(&[7; 32]),
            name: "Desk".into(),
            kind: DeviceKind::Pc,
            model: "Custom".into(),
            sign_public_key: vec![7; 32],
            kx_public_key: vec![8; 32],
            endpoints: vec!["192.168.1.5:47800".into()],
            paired_at_ms: 42,
            wake_macs: vec![vec![2, 0, 0, 0, 0, 9]],
            introduced: vec!["other".into()],
            wake_secret: vec![9; 32],
        };
        assert_eq!(decode_peers(encode_peers(vec![peer.clone()])).unwrap(), vec![peer]);
        assert_eq!(decode_peers(vec![0xff, 0xff]), Err(CoreError::InvalidPeers));
    }

    #[test]
    fn remote_text_is_cleaned() {
        assert_eq!(clean_text(" a\n\u{7}b "), "ab");
        assert_eq!(clean_text("a\u{202E}b\u{2066}c"), "abc");
        assert_eq!(clean_text(&"x".repeat(500)).len(), 64);
    }
}
