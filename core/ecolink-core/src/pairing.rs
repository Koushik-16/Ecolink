use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::time::{Duration, Instant};

use base64::{Engine, prelude::BASE64_URL_SAFE_NO_PAD};
use prost::Message;

use crate::{CoreError, DeviceInfo, DeviceKind, identity, model::clean_text, proto};

const PREFIX: &str = "ecolink:";
/// 2: devices have to support the post-quantum key exchange.
const VERSION: u32 = 2;
const MAX_FAILURES: u8 = 5;
pub(crate) const SECRET_LEN: usize = 16;

/// A code to show as a QR code. Treat `text` as a secret until it expires.
#[derive(Clone, uniffi::Record)]
pub struct PairingCode {
    pub text: String,
    pub valid_for_ms: u64,
}

/// What a scanned code says, so the user can confirm before pairing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OfferPreview {
    pub device_id: String,
    pub device_name: String,
    pub kind: DeviceKind,
}

/// Reads a scanned code without contacting the other device.
#[uniffi::export]
pub fn inspect_code(text: String) -> Result<OfferPreview, CoreError> {
    let offer = ScannedOffer::parse(&text)?;
    Ok(OfferPreview {
        device_id: identity::device_id(&offer.sign_public),
        device_name: offer.device_name,
        kind: offer.kind,
    })
}

pub(crate) struct ScannedOffer {
    pub device_name: String,
    pub kind: DeviceKind,
    pub sign_public: [u8; 32],
    pub secret: [u8; SECRET_LEN],
    pub endpoints: Vec<SocketAddr>,
}

impl ScannedOffer {
    pub fn parse(text: &str) -> Result<Self, CoreError> {
        let encoded = text.trim().strip_prefix(PREFIX).ok_or(CoreError::InvalidCode)?;
        let bytes = BASE64_URL_SAFE_NO_PAD.decode(encoded).map_err(|_| CoreError::InvalidCode)?;
        let offer =
            proto::PairingOffer::decode(bytes.as_slice()).map_err(|_| CoreError::InvalidCode)?;
        match offer.version {
            VERSION => {}
            0 => return Err(CoreError::InvalidCode),
            _ => return Err(CoreError::UnsupportedVersion),
        }
        let endpoints: Vec<SocketAddr> = offer
            .endpoints
            .iter()
            .filter_map(|e| {
                let port = u16::try_from(e.port).ok().filter(|p| *p != 0)?;
                Some(SocketAddr::new(IpAddr::V4(Ipv4Addr::from_bits(e.address)), port))
            })
            .take(8)
            .collect();
        if endpoints.is_empty() {
            return Err(CoreError::InvalidCode);
        }
        Ok(Self {
            device_name: clean_text(&offer.device_name),
            kind: DeviceKind::from_proto(offer.kind),
            sign_public: offer.sign_public_key.try_into().map_err(|_| CoreError::InvalidCode)?,
            secret: offer.secret.try_into().map_err(|_| CoreError::InvalidCode)?,
            endpoints,
        })
    }
}

/// The code this device is currently showing.
pub(crate) struct ActiveOffer {
    secret: [u8; SECRET_LEN],
    expires: Instant,
    failures: u8,
}

pub(crate) enum OfferCheck {
    Accepted,
    Refused { reason: proto::PairRejection, close_offer: bool },
}

impl ActiveOffer {
    pub fn new(valid_for: Duration) -> Self {
        Self {
            secret: identity::random_bytes(),
            expires: Instant::now() + valid_for,
            failures: 0,
        }
    }

    pub fn encode(&self, me: &DeviceInfo, sign_public: &[u8; 32], addrs: &[(Ipv4Addr, u16)]) -> String {
        let offer = proto::PairingOffer {
            version: VERSION,
            device_name: clean_text(&me.name),
            kind: me.kind.to_proto(),
            sign_public_key: sign_public.to_vec(),
            secret: self.secret.to_vec(),
            endpoints: addrs
                .iter()
                .map(|(ip, port)| proto::Ipv4Endpoint { address: ip.to_bits(), port: (*port).into() })
                .collect(),
        };
        format!("{PREFIX}{}", BASE64_URL_SAFE_NO_PAD.encode(offer.encode_to_vec()))
    }

    pub fn is_expired(&self) -> bool {
        Instant::now() >= self.expires
    }

    pub fn check(&mut self, proof: &[u8], binding: &ProofBinding) -> OfferCheck {
        if self.is_expired() {
            return OfferCheck::Refused { reason: proto::PairRejection::Expired, close_offer: true };
        }
        if verify_proof(&self.secret, binding, proof) {
            return OfferCheck::Accepted;
        }
        self.failures += 1;
        OfferCheck::Refused {
            reason: proto::PairRejection::BadProof,
            close_offer: self.failures >= MAX_FAILURES,
        }
    }
}

/// Ties a proof to one TLS connection between two known keys, so it is useless
/// on any other connection.
pub(crate) struct ProofBinding {
    pub channel: [u8; 32],
    pub scanner_public: [u8; 32],
    pub shower_public: [u8; 32],
}

/// Shows that the scanning device read the QR code, without sending the secret.
pub(crate) fn make_proof(secret: &[u8; SECRET_LEN], binding: &ProofBinding) -> blake3::Hash {
    let key = blake3::derive_key("EcoLink v1 pairing proof", secret);
    let mut hasher = blake3::Hasher::new_keyed(&key);
    hasher.update(&binding.channel);
    hasher.update(&binding.scanner_public);
    hasher.update(&binding.shower_public);
    hasher.finalize()
}

fn verify_proof(secret: &[u8; SECRET_LEN], binding: &ProofBinding, proof: &[u8]) -> bool {
    let Ok(proof) = <[u8; 32]>::try_from(proof) else { return false };
    // blake3::Hash compares in constant time.
    make_proof(secret, binding) == blake3::Hash::from_bytes(proof)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn me() -> DeviceInfo {
        DeviceInfo {
            name: "Desk".into(),
            kind: DeviceKind::Pc,
            model: String::new(),
            app_version: String::new(),
        }
    }

    fn binding() -> ProofBinding {
        ProofBinding { channel: [1; 32], scanner_public: [2; 32], shower_public: [3; 32] }
    }

    #[test]
    fn code_round_trips() {
        let offer = ActiveOffer::new(Duration::from_secs(60));
        let text = offer.encode(&me(), &[9; 32], &[(Ipv4Addr::new(192, 168, 1, 5), 47800)]);
        let scanned = ScannedOffer::parse(&format!(" {text}\n")).unwrap();
        assert_eq!(scanned.secret, offer.secret);
        assert_eq!(scanned.sign_public, [9; 32]);
        assert_eq!(scanned.endpoints, vec!["192.168.1.5:47800".parse().unwrap()]);
        let preview = inspect_code(text).unwrap();
        assert_eq!((preview.device_name.as_str(), preview.kind), ("Desk", DeviceKind::Pc));
    }

    #[test]
    fn foreign_codes_are_refused() {
        for text in ["", "https://example.com", "ecolink:", "ecolink:!!!", "ecolink:AAAA"] {
            assert_eq!(inspect_code(text.into()), Err(CoreError::InvalidCode), "{text}");
        }
    }

    #[test]
    fn codes_of_other_versions_ask_for_an_update() {
        for version in [1, 3] {
            let offer = proto::PairingOffer { version, ..Default::default() };
            let text = format!("{PREFIX}{}", BASE64_URL_SAFE_NO_PAD.encode(offer.encode_to_vec()));
            assert_eq!(inspect_code(text), Err(CoreError::UnsupportedVersion));
        }
    }

    #[test]
    fn proof_is_bound_to_the_connection() {
        let mut offer = ActiveOffer::new(Duration::from_secs(60));
        let proof = make_proof(&offer.secret, &binding());
        let other_channel = ProofBinding { channel: [4; 32], ..binding() };
        assert!(matches!(offer.check(proof.as_bytes(), &other_channel), OfferCheck::Refused { .. }));
        assert!(matches!(offer.check(proof.as_bytes(), &binding()), OfferCheck::Accepted));
    }

    #[test]
    fn guessing_closes_the_offer() {
        let mut offer = ActiveOffer::new(Duration::from_secs(60));
        for attempt in 1..=MAX_FAILURES {
            let OfferCheck::Refused { close_offer, .. } = offer.check(&[0; 32], &binding()) else {
                panic!("a wrong proof was accepted");
            };
            assert_eq!(close_offer, attempt == MAX_FAILURES);
        }
    }

    #[test]
    fn expired_offer_refuses_a_valid_proof() {
        let mut offer = ActiveOffer::new(Duration::ZERO);
        let proof = make_proof(&offer.secret, &binding());
        assert!(matches!(
            offer.check(proof.as_bytes(), &binding()),
            OfferCheck::Refused { reason: proto::PairRejection::Expired, close_offer: true }
        ));
    }
}
