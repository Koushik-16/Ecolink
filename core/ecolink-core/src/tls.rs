//! TLS 1.3 with raw Ed25519 public keys (RFC 7250) instead of certificates.
//! Each side proves it owns its key; the caller decides which keys to trust.
//!
//! The key exchange is always hybrid post-quantum, see `kx`. There is no
//! fallback: a device that cannot do it is refused.

use std::sync::Arc;
use std::time::Duration;

use quinn::crypto::rustls::{QuicClientConfig, QuicServerConfig};
use quinn::{ClientConfig, Connection, IdleTimeout, ServerConfig, TransportConfig, VarInt};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::client::{AlwaysResolvesClientRawPublicKeys, Resumption};
use rustls::crypto::{CryptoProvider, ring, verify_tls13_signature_with_raw_key};
use rustls::crypto::ring::cipher_suite::{
    TLS13_AES_128_GCM_SHA256, TLS13_AES_256_GCM_SHA384, TLS13_CHACHA20_POLY1305_SHA256,
};
use rustls::pki_types::{
    CertificateDer, PrivatePkcs8KeyDer, ServerName, SubjectPublicKeyInfoDer, UnixTime,
};
use rustls::server::AlwaysResolvesServerRawPublicKeys;
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::sign::CertifiedKey;
use rustls::{
    CertificateError, DigitallySignedStruct, DistinguishedName, Error, PeerIncompatible,
    SignatureScheme,
};

use crate::{CoreError, identity::Identity, kx::X25519MlKem768};

/// Bytes. More waiting datagrams would only be late.
pub(crate) const DATAGRAM_BUFFER: usize = 256 * 1024;
const ALPN: &[u8] = b"ecolink/1";
pub(crate) const SERVER_NAME: &str = "ecolink";
/// DER header of an Ed25519 SubjectPublicKeyInfo; the 32 key bytes follow.
const SPKI_PREFIX: [u8; 12] =
    [0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00];

fn encode_key(public: &[u8; 32]) -> Vec<u8> {
    [SPKI_PREFIX.as_slice(), public].concat()
}

fn decode_key(spki: &[u8]) -> Option<[u8; 32]> {
    spki.strip_prefix(&SPKI_PREFIX)?.try_into().ok()
}

/// The key the other side proved it owns during the handshake.
pub(crate) fn peer_key(connection: &quinn::Connection) -> Option<[u8; 32]> {
    let identity = connection.peer_identity()?;
    let keys = identity.downcast::<Vec<CertificateDer<'static>>>().ok()?;
    decode_key(keys.first()?)
}

/// `ring` has no post-quantum key exchange, which is why rustls deprecates it.
/// It is kept because it cross-compiles to Android without extra tools; `kx`
/// adds what is missing.
///
/// The first cipher is the one that devices agree on. QUIC does not start
/// without AES-128: the standard demands it for the very first packets, which
/// are hidden with a key that everybody knows.
#[allow(deprecated)]
fn crypto_provider() -> Arc<CryptoProvider> {
    Arc::new(CryptoProvider {
        cipher_suites: vec![
            TLS13_AES_256_GCM_SHA384,
            TLS13_CHACHA20_POLY1305_SHA256,
            TLS13_AES_128_GCM_SHA256,
        ],
        kx_groups: vec![&X25519MlKem768],
        ..ring::default_provider()
    })
}

fn certified_key(identity: &Identity) -> Result<Arc<CertifiedKey>, CoreError> {
    let pkcs8 = identity.sign_key_pkcs8();
    let signer = ring::sign::any_eddsa_type(&PrivatePkcs8KeyDer::from(pkcs8.as_slice()))
        .map_err(|_| CoreError::InvalidIdentity)?;
    let public = CertificateDer::from(encode_key(&identity.sign_public));
    Ok(Arc::new(CertifiedKey::new(vec![public], signer)))
}

/// What a known device may send before it has to wait.
const RECEIVE_WINDOW: VarInt = VarInt::from_u32(32 * 1024 * 1024);
const MAX_STREAMS: VarInt = VarInt::from_u32(256);

/// Anybody in the network can open a connection, so it starts with room for a greeting only.
pub(crate) fn trust(connection: &Connection) {
    connection.set_receive_window(RECEIVE_WINDOW);
    connection.set_max_concurrent_bi_streams(MAX_STREAMS);
}

fn transport() -> TransportConfig {
    let mut transport = TransportConfig::default();
    // Phones stop for a while when they are locked. A short sleep must not end the session.
    // A changed network is noticed at once, without this timeout; see `network_changed`.
    transport.keep_alive_interval(Some(Duration::from_secs(4)));
    transport.max_idle_timeout(Some(IdleTimeout::try_from(Duration::from_secs(30)).unwrap()));
    // Room for a full-speed file transfer on fast Wi-Fi.
    transport.stream_receive_window((8u32 * 1024 * 1024).into());
    transport.receive_window(RECEIVE_WINDOW);
    transport.send_window(16 * 1024 * 1024);
    transport.max_concurrent_bidi_streams(MAX_STREAMS);
    transport.max_concurrent_uni_streams(0u32.into());
    // Packets of other devices, see `relay`. When it is full, the oldest ones are
    // dropped. A larger one would only add delay.
    transport.datagram_send_buffer_size(DATAGRAM_BUFFER);
    transport
}

fn server_tls(identity: &Identity) -> Result<rustls::ServerConfig, CoreError> {
    let provider = crypto_provider();
    let mut tls = rustls::ServerConfig::builder_with_provider(provider.clone())
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(tls_setup)?
        .with_client_cert_verifier(Arc::new(AnyDevice(provider)))
        .with_cert_resolver(Arc::new(AlwaysResolvesServerRawPublicKeys::new(certified_key(identity)?)));
    tls.alpn_protocols = vec![ALPN.to_vec()];
    tls.send_tls13_tickets = 0;
    Ok(tls)
}

pub(crate) fn server_config(identity: &Identity) -> Result<ServerConfig, CoreError> {
    let crypto = QuicServerConfig::try_from(server_tls(identity)?).map_err(tls_setup)?;
    let mut config = ServerConfig::with_crypto(Arc::new(crypto));
    let mut transport = transport();
    transport.receive_window((128u32 * 1024).into());
    transport.max_concurrent_bidi_streams(1u32.into());
    config.transport_config(Arc::new(transport));
    Ok(config)
}

fn client_tls(
    identity: &Identity,
    expected: [u8; 32],
    provider: Arc<CryptoProvider>,
) -> Result<rustls::ClientConfig, CoreError> {
    let mut tls = rustls::ClientConfig::builder_with_provider(provider.clone())
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(tls_setup)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(PinnedDevice { expected, provider }))
        .with_client_cert_resolver(Arc::new(AlwaysResolvesClientRawPublicKeys::new(certified_key(identity)?)));
    tls.alpn_protocols = vec![ALPN.to_vec()];
    tls.resumption = Resumption::disabled();
    Ok(tls)
}

/// Configuration for a connection that only accepts the device owning `expected`.
pub(crate) fn client_config(identity: &Identity, expected: [u8; 32]) -> Result<ClientConfig, CoreError> {
    let tls = client_tls(identity, expected, crypto_provider())?;
    let crypto = QuicClientConfig::try_from(tls).map_err(tls_setup)?;
    let mut config = ClientConfig::new(Arc::new(crypto));
    config.transport_config(Arc::new(transport()));
    Ok(config)
}

fn tls_setup(error: impl std::fmt::Display) -> CoreError {
    CoreError::Network { reason: error.to_string() }
}

fn verify_signature(
    provider: &CryptoProvider,
    message: &[u8],
    key: &CertificateDer<'_>,
    signature: &DigitallySignedStruct,
) -> Result<HandshakeSignatureValid, Error> {
    verify_tls13_signature_with_raw_key(
        message,
        &SubjectPublicKeyInfoDer::from(key.as_ref()),
        signature,
        &provider.signature_verification_algorithms,
    )
}

/// Used when dialling: the key must be the one from the QR code or registry.
#[derive(Debug)]
struct PinnedDevice {
    expected: [u8; 32],
    provider: Arc<CryptoProvider>,
}

impl ServerCertVerifier for PinnedDevice {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, Error> {
        if decode_key(end_entity) == Some(self.expected) {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(CertificateError::ApplicationVerificationFailure.into())
        }
    }

    fn verify_tls12_signature(
        &self,
        _message: &[u8],
        _cert: &CertificateDer<'_>,
        _dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        Err(PeerIncompatible::Tls12NotOffered.into())
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_signature(&self.provider, message, cert, dss)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        vec![SignatureScheme::ED25519]
    }

    fn requires_raw_public_keys(&self) -> bool {
        true
    }
}

/// Used when accepting: any device may prove its key. The node then drops the
/// connection unless that key is paired or is pairing right now.
#[derive(Debug)]
struct AnyDevice(Arc<CryptoProvider>);

impl ClientCertVerifier for AnyDevice {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn verify_client_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> Result<ClientCertVerified, Error> {
        match decode_key(end_entity) {
            Some(_) => Ok(ClientCertVerified::assertion()),
            None => Err(CertificateError::BadEncoding.into()),
        }
    }

    fn verify_tls12_signature(
        &self,
        _message: &[u8],
        _cert: &CertificateDer<'_>,
        _dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        Err(PeerIncompatible::Tls12NotOffered.into())
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_signature(&self.0, message, cert, dss)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        vec![SignatureScheme::ED25519]
    }

    fn requires_raw_public_keys(&self) -> bool {
        true
    }
}

#[cfg(test)]
mod tests {
    use std::io::{Read, Write};
    use std::net::{TcpListener, TcpStream};
    use std::process::{Child, Command, Stdio};

    use rustls::{CipherSuite, ClientConnection, NamedGroup, ServerConnection};

    use super::*;
    use crate::generate_identity;

    fn identity() -> Identity {
        Identity::from_bytes(&generate_identity()).unwrap()
    }

    fn client(expected: [u8; 32], provider: Arc<CryptoProvider>) -> ClientConnection {
        let config = client_tls(&identity(), expected, provider).unwrap();
        ClientConnection::new(Arc::new(config), SERVER_NAME.try_into().unwrap()).unwrap()
    }

    fn handshake(client: &mut ClientConnection, server: &mut ServerConnection) -> Result<(), Error> {
        while client.is_handshaking() || server.is_handshaking() {
            let mut bytes = Vec::new();
            while client.wants_write() {
                client.write_tls(&mut bytes).unwrap();
            }
            let mut unread = bytes.as_slice();
            while !unread.is_empty() {
                server.read_tls(&mut unread).unwrap();
                server.process_new_packets()?;
            }
            let mut bytes = Vec::new();
            while server.wants_write() {
                server.write_tls(&mut bytes).unwrap();
            }
            let mut unread = bytes.as_slice();
            while !unread.is_empty() {
                client.read_tls(&mut unread).unwrap();
                client.process_new_packets()?;
            }
        }
        Ok(())
    }

    #[test]
    fn sessions_are_post_quantum_and_have_no_fallback() {
        let me = identity();
        let server = || ServerConnection::new(Arc::new(server_tls(&me).unwrap())).unwrap();

        let (mut client_side, mut server_side) = (client(me.sign_public, crypto_provider()), server());
        handshake(&mut client_side, &mut server_side).unwrap();
        let group = client_side.negotiated_key_exchange_group().unwrap().name();
        assert_eq!(group, NamedGroup::X25519MLKEM768);
        let cipher = client_side.negotiated_cipher_suite().unwrap().suite();
        assert_eq!(cipher, CipherSuite::TLS13_AES_256_GCM_SHA384);

        // Version 0.1.0 of EcoLink could do X25519 only.
        #[allow(deprecated)]
        let classical = client(me.sign_public, Arc::new(ring::default_provider()));
        let result = handshake(&mut { classical }, &mut server());
        assert_eq!(result, Err(PeerIncompatible::NoKxGroupsInCommon.into()));
    }

    struct Tool(Child);

    impl Drop for Tool {
        fn drop(&mut self) {
            let _ = self.0.kill();
            let _ = self.0.wait();
        }
    }

    fn openssl(arguments: &str) -> Command {
        let mut command = Command::new("openssl");
        command.args(arguments.split(' ')).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped());
        command
    }

    /// Our key exchange against an independent one, in both directions.
    /// `cargo test -p ecolink-core --lib openssl -- --ignored`
    #[test]
    #[ignore = "needs OpenSSL 3.5 or newer"]
    fn openssl_agrees() {
        let me = identity();

        // OpenSSL calls us.
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let command =
            format!("s_client -connect 127.0.0.1:{port} -groups X25519MLKEM768 -enable_server_rpk -enable_client_rpk -alpn ecolink/1");
        let mut tool = Tool(openssl(&command).spawn().unwrap());
        let (mut stream, _) = listener.accept().unwrap();
        stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let mut server = ServerConnection::new(Arc::new(server_tls(&me).unwrap())).unwrap();
        // It has no device key and is refused, but only after the key exchange.
        let refused = server.complete_io(&mut stream).unwrap_err();
        assert!(refused.to_string().contains("certificate"), "{refused}");
        drop(stream);
        let _ = tool.0.wait();
        let mut said = String::new();
        tool.0.stdout.take().unwrap().read_to_string(&mut said).unwrap();
        assert!(said.contains("X25519MLKEM768") && said.contains("TLS_AES_256_GCM_SHA384"), "{said}");

        // We call OpenSSL, which has the same device key.
        let folder = tempfile::tempdir().unwrap();
        let path = |name: &str| folder.path().join(name).to_str().unwrap().replace('\\', "/");
        let (der, key, certificate) = (path("key.der"), path("key.pem"), path("certificate.pem"));
        std::fs::write(&der, me.sign_key_pkcs8().as_slice()).unwrap();
        for command in [
            format!("pkey -inform DER -in {der} -out {key}"),
            format!("req -x509 -new -key {key} -subj /CN=ecolink -out {certificate}"),
        ] {
            let done = openssl(&command).output().unwrap();
            assert!(done.status.success(), "{}", String::from_utf8_lossy(&done.stderr));
        }
        let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
        let command = format!(
            "s_server -accept 127.0.0.1:{port} -key {key} -cert {certificate} -groups X25519MLKEM768 \
             -enable_server_rpk -enable_client_rpk -verify 1 -alpn ecolink/1 -rev"
        );
        let _tool = Tool(openssl(&command).spawn().unwrap());
        let mut stream = (0..50)
            .find_map(|_| {
                std::thread::sleep(Duration::from_millis(100));
                TcpStream::connect(("127.0.0.1", port)).ok()
            })
            .expect("OpenSSL does not answer");
        stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let mut client = client(me.sign_public, crypto_provider());
        while client.is_handshaking() {
            client.complete_io(&mut stream).unwrap();
        }
        // With -rev it sends every line back in reverse.
        client.writer().write_all(b"hello\n").unwrap();
        let mut answer = [0; 6];
        rustls::Stream::new(&mut client, &mut stream).read_exact(&mut answer).unwrap();
        assert_eq!(&answer, b"olleh\n");
        assert_eq!(client.negotiated_key_exchange_group().unwrap().name(), NamedGroup::X25519MLKEM768);
    }
}
