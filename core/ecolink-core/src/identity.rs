use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::Zeroizing;

use crate::CoreError;

const IDENTITY_LEN: usize = 64;

/// The long-term keys of this device: Ed25519 proves who it is, X25519 is
/// exchanged at pairing time for per-file encryption.
pub(crate) struct Identity {
    sign_seed: Zeroizing<[u8; 32]>,
    kx_secret: Zeroizing<[u8; 32]>,
    pub sign_public: [u8; 32],
    pub kx_public: [u8; 32],
}

impl Identity {
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, CoreError> {
        if bytes.len() != IDENTITY_LEN {
            return Err(CoreError::InvalidIdentity);
        }
        let mut sign_seed = Zeroizing::new([0u8; 32]);
        let mut kx_secret = Zeroizing::new([0u8; 32]);
        sign_seed.copy_from_slice(&bytes[..32]);
        kx_secret.copy_from_slice(&bytes[32..]);
        Ok(Self {
            sign_public: SigningKey::from_bytes(&sign_seed).verifying_key().to_bytes(),
            kx_public: PublicKey::from(&StaticSecret::from(*kx_secret)).to_bytes(),
            sign_seed,
            kx_secret,
        })
    }

    /// PKCS#8 v1 encoding of the Ed25519 key, as rustls expects it.
    pub fn sign_key_pkcs8(&self) -> Zeroizing<Vec<u8>> {
        const PREFIX: [u8; 16] = [
            0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04, 0x22,
            0x04, 0x20,
        ];
        let mut der = Zeroizing::new(Vec::with_capacity(PREFIX.len() + 32));
        der.extend_from_slice(&PREFIX);
        der.extend_from_slice(self.sign_seed.as_ref());
        der
    }

    /// The secret shared with the owner of `kx_public`. Derive keys from it.
    pub fn agree(&self, kx_public: [u8; 32]) -> Option<Zeroizing<[u8; 32]>> {
        let shared = StaticSecret::from(*self.kx_secret).diffie_hellman(&PublicKey::from(kx_public));
        // False for crafted public keys that would make the secret predictable.
        shared.was_contributory().then(|| Zeroizing::new(shared.to_bytes()))
    }

    pub fn sign(&self, message: &[u8]) -> Vec<u8> {
        SigningKey::from_bytes(&self.sign_seed).sign(message).to_bytes().to_vec()
    }
}

pub(crate) fn verify(sign_public: &[u8; 32], message: &[u8], signature: &[u8]) -> bool {
    let (Ok(key), Ok(signature)) =
        (VerifyingKey::from_bytes(sign_public), Signature::from_slice(signature))
    else {
        return false;
    };
    key.verify_strict(message, &signature).is_ok()
}

/// Creates the secret keys of a new device. The caller must store the result
/// encrypted (Android Keystore, Windows TPM) and pass it to every `Node`.
#[uniffi::export]
pub fn generate_identity() -> Vec<u8> {
    random_bytes::<IDENTITY_LEN>().to_vec()
}

pub(crate) fn random_bytes<const N: usize>() -> [u8; N] {
    let mut bytes = [0u8; N];
    getrandom::fill(&mut bytes).expect("the operating system has no random source");
    bytes
}

pub(crate) fn random_id() -> String {
    random_bytes::<16>().iter().map(|b| format!("{b:02x}")).collect()
}

/// Device ids are derived from the public key, so a device cannot claim the id
/// of another one.
pub(crate) fn device_id(sign_public: &[u8; 32]) -> String {
    let hash = blake3::derive_key("EcoLink v1 device id", sign_public);
    hash[..16].iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_is_stable_and_unique() {
        let bytes = generate_identity();
        let a = Identity::from_bytes(&bytes).unwrap();
        let b = Identity::from_bytes(&bytes).unwrap();
        let other = Identity::from_bytes(&generate_identity()).unwrap();
        assert_eq!(a.sign_public, b.sign_public);
        assert_eq!(a.kx_public, b.kx_public);
        assert_ne!(device_id(&a.sign_public), device_id(&other.sign_public));
        assert_eq!(device_id(&a.sign_public).len(), 32);
    }

    #[test]
    fn damaged_identity_is_refused() {
        assert_eq!(Identity::from_bytes(&[1; 63]).err(), Some(CoreError::InvalidIdentity));
    }
}
