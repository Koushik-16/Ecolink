//! X25519MLKEM768: the key exchange of every EcoLink connection.
//!
//! It combines X25519 with ML-KEM-768 (FIPS 203). The result stays secret as
//! long as one of the two holds, so a recorded connection cannot be read later
//! with a quantum computer, nor by a flaw in the younger algorithm alone.
//!
//! Key shares and secrets have the order of draft-ietf-tls-ecdhe-mlkem: first
//! ML-KEM, then X25519.

use ml_kem::kem::{Decapsulate, Encapsulate, Kem, KeyExport};
use ml_kem::{Ciphertext, MlKem768, ml_kem_768};
use rustls::crypto::ring::kx_group::X25519;
use rustls::crypto::{ActiveKeyExchange, CompletedKeyExchange, SharedSecret, SupportedKxGroup};
use rustls::ffdhe_groups::FfdheGroup;
use rustls::{Error, NamedGroup, PeerMisbehaved, ProtocolVersion};
use zeroize::{Zeroize, Zeroizing};

const X25519_LEN: usize = 32;
const INVALID: Error = Error::PeerMisbehaved(PeerMisbehaved::InvalidKeyShare);

#[derive(Debug)]
pub(crate) struct X25519MlKem768;

impl SupportedKxGroup for X25519MlKem768 {
    fn start(&self) -> Result<Box<dyn ActiveKeyExchange>, Error> {
        let classical = X25519.start()?;
        let (decapsulation_key, encapsulation_key) = MlKem768::generate_keypair();
        let share = [encapsulation_key.to_bytes().as_slice(), classical.pub_key()].concat();
        Ok(Box::new(Started { classical, decapsulation_key, share }))
    }

    /// The answering side: ML-KEM needs the other key share first.
    fn start_and_complete(&self, share: &[u8]) -> Result<CompletedKeyExchange, Error> {
        let (key, classical_share) = split(share)?;
        // Refuses keys of a wrong length or with values that are not reduced.
        let key = key.try_into().map_err(|_| INVALID)?;
        let key = ml_kem_768::EncapsulationKey::new(&key).map_err(|_| INVALID)?;
        let classical = X25519.start_and_complete(classical_share)?;
        let (ciphertext, mut secret) = key.encapsulate();
        let completed = CompletedKeyExchange {
            group: self.name(),
            pub_key: [ciphertext.as_slice(), &classical.pub_key].concat(),
            secret: combine(&secret, &classical.secret),
        };
        secret.zeroize();
        Ok(completed)
    }

    fn ffdhe_group(&self) -> Option<FfdheGroup<'static>> {
        None
    }

    fn name(&self) -> NamedGroup {
        NamedGroup::X25519MLKEM768
    }

    fn usable_for_version(&self, version: ProtocolVersion) -> bool {
        version == ProtocolVersion::TLSv1_3
    }
}

struct Started {
    classical: Box<dyn ActiveKeyExchange>,
    /// Erased when dropped.
    decapsulation_key: ml_kem_768::DecapsulationKey,
    share: Vec<u8>,
}

impl ActiveKeyExchange for Started {
    fn complete(self: Box<Self>, share: &[u8]) -> Result<SharedSecret, Error> {
        let (ciphertext, classical_share) = split(share)?;
        let ciphertext: Ciphertext<MlKem768> = ciphertext.try_into().map_err(|_| INVALID)?;
        // Also refuses crafted keys that would make the X25519 secret zero.
        let classical = self.classical.complete(classical_share)?;
        let mut secret = self.decapsulation_key.decapsulate(&ciphertext);
        let combined = combine(&secret, &classical);
        secret.zeroize();
        Ok(combined)
    }

    fn pub_key(&self) -> &[u8] {
        &self.share
    }

    fn ffdhe_group(&self) -> Option<FfdheGroup<'static>> {
        None
    }

    fn group(&self) -> NamedGroup {
        NamedGroup::X25519MLKEM768
    }
}

/// The ML-KEM part and the X25519 part of a key share.
fn split(share: &[u8]) -> Result<(&[u8], &[u8]), Error> {
    share.len().checked_sub(X25519_LEN).map(|at| share.split_at(at)).ok_or(INVALID)
}

fn combine(post_quantum: &[u8], classical: &SharedSecret) -> SharedSecret {
    let secret = Zeroizing::new([post_quantum, classical.secret_bytes()].concat());
    SharedSecret::from(secret.as_slice())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn both_sides_get_the_same_new_secret() {
        let exchange = || {
            let client = X25519MlKem768.start().unwrap();
            assert_eq!(client.pub_key().len(), 1184 + 32);
            let server = X25519MlKem768.start_and_complete(client.pub_key()).unwrap();
            assert_eq!(server.pub_key.len(), 1088 + 32);
            let secret = client.complete(&server.pub_key).unwrap();
            assert_eq!(secret.secret_bytes(), server.secret.secret_bytes());
            assert_eq!(secret.secret_bytes().len(), 64);
            secret
        };
        assert_ne!(exchange().secret_bytes(), exchange().secret_bytes());
    }

    #[test]
    fn both_parts_count() {
        for damaged in [0, 1088] {
            let client = X25519MlKem768.start().unwrap();
            let server = X25519MlKem768.start_and_complete(client.pub_key()).unwrap();
            let mut share = server.pub_key.clone();
            share[damaged] ^= 1;
            let secret = client.complete(&share).unwrap();
            assert_ne!(secret.secret_bytes(), server.secret.secret_bytes());
        }
    }

    #[test]
    fn invalid_shares_are_refused() {
        let good = X25519MlKem768.start().unwrap().pub_key().to_vec();
        let refused = |share: &[u8]| X25519MlKem768.start_and_complete(share).is_err();
        assert!(!refused(&good));
        assert!(refused(&[]) && refused(&good[..31]) && refused(&good[1..]));
        assert!(refused(&[good.as_slice(), &[0]].concat()));
        // FIPS 203 requires values below 3329; this one is 4095.
        let mut not_reduced = good.clone();
        not_reduced[..2].copy_from_slice(&[0xff, 0xff]);
        assert!(refused(&not_reduced));
        // An all-zero X25519 key would make that half of the secret predictable.
        let mut zero = good.clone();
        zero[1184..].fill(0);
        assert!(refused(&zero));

        let server = X25519MlKem768.start_and_complete(&good).unwrap().pub_key;
        let zero = [&server[..1088], &[0; 32]].concat();
        for share in [&[][..], &server[1..], &zero] {
            assert!(X25519MlKem768.start().unwrap().complete(share).is_err());
        }
    }
}
