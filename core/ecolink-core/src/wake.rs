//! Wake-up calls without a server. A connected device gets a message on its
//! session. One that sleeps is called over Bluetooth LE (Android delivers the
//! advertisement even when the app is not running) or with Wake-on-LAN (PC).

use std::net::{Ipv4Addr, SocketAddr};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio::net::UdpSocket;
use zeroize::Zeroizing;

use crate::identity::{Identity, device_id};
use crate::{CoreError, PeerRecord, net};

/// Length of the secret that two devices share for their calls.
pub(crate) const SECRET_LEN: usize = 32;
/// "EL" and the format version. Scanners filter on these bytes.
const MAGIC: [u8; 3] = *b"EL\x01";
const TAG_LEN: usize = 16;
/// Tags change every minute, so a recorded advertisement is soon useless.
const SLOT_SECONDS: u64 = 60;
/// Clocks of devices that are rarely online can differ by a few minutes.
const SLOT_TOLERANCE: u64 = 5;

const WAKE_ON_LAN_PORT: u16 = 9;
const MAC_LEN: usize = 6;
const MAX_MACS: usize = 4;

/// How a wake-up call was started.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WakeCall {
    /// The device is connected and gets the call at once.
    pub connected: bool,
    /// Manufacturer data (company id 0xFFFF) to advertise over Bluetooth LE for
    /// about 30 seconds. Also useful when connected: the link may have just died.
    pub advertisement: Vec<u8>,
}

/// Reads a received advertisement. Returns the paired device that is calling
/// this one, or `None` if the call is for someone else, too old or not genuine.
/// Works without a running node, because the app may have been started for it.
#[uniffi::export]
pub fn check_wake_call(
    identity: Vec<u8>,
    peers: Vec<PeerRecord>,
    advertisement: Vec<u8>,
) -> Result<Option<String>, CoreError> {
    let me = Identity::from_bytes(&identity)?;
    Ok(find_caller(&me, &peers, &advertisement, current_slot()))
}

fn find_caller(me: &Identity, peers: &[PeerRecord], advertisement: &[u8], now: u64) -> Option<String> {
    let tag: [u8; TAG_LEN] = advertisement.strip_prefix(&MAGIC)?.try_into().ok()?;
    let my_id = device_id(&me.sign_public);
    peers
        .iter()
        .find(|peer| {
            let Some(key) = shared_key(me, peer) else { return false };
            (now.saturating_sub(SLOT_TOLERANCE)..=now + SLOT_TOLERANCE)
                .any(|slot| make_tag(&key, &my_id, slot) == tag)
        })
        .map(|peer| peer.device_id.clone())
}

pub(crate) fn advertisement(me: &Identity, target: &PeerRecord) -> Option<Vec<u8>> {
    advertisement_at(me, target, current_slot())
}

fn advertisement_at(me: &Identity, target: &PeerRecord, slot: u64) -> Option<Vec<u8>> {
    let tag = make_tag(&*shared_key(me, target)?, &target.device_id, slot);
    Some([MAGIC.as_slice(), &tag].concat())
}

fn current_slot() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs() / SLOT_SECONDS
}

/// Only the two paired devices can compute this key. Calls are sent outside of a
/// session, and a quantum computer could break X25519 alone. The random secret
/// was exchanged inside a session, whose key exchange is post-quantum. It is
/// missing only until the first session of a new or updated pair.
fn shared_key(me: &Identity, peer: &PeerRecord) -> Option<Zeroizing<[u8; 32]>> {
    let shared = me.agree(peer.kx_public_key.as_slice().try_into().ok()?)?;
    let material = Zeroizing::new([shared.as_slice(), &peer.wake_secret].concat());
    Some(Zeroizing::new(blake3::derive_key("EcoLink v2 wake call", &material)))
}

/// Contains the target's id, so a device never answers its own call.
fn make_tag(key: &[u8; 32], target_id: &str, slot: u64) -> [u8; TAG_LEN] {
    let mut hasher = blake3::Hasher::new_keyed(key);
    hasher.update(&slot.to_be_bytes());
    hasher.update(target_id.as_bytes());
    let mut tag = [0; TAG_LEN];
    hasher.finalize_xof().fill(&mut tag);
    tag
}

/// Keeps only addresses that can belong to a single network adapter.
pub(crate) fn clean_macs(macs: &[Vec<u8>]) -> Vec<Vec<u8>> {
    macs.iter()
        .filter(|mac| mac.len() == MAC_LEN && mac[0] & 1 == 0 && mac.iter().any(|b| *b != 0))
        .take(MAX_MACS)
        .cloned()
        .collect()
}

fn magic_packet(mac: &[u8]) -> Vec<u8> {
    [[0xff; MAC_LEN].as_slice(), &mac.repeat(16)].concat()
}

/// Sends Wake-on-LAN packets on every local network. Nothing answers them, so
/// they are repeated in case one is lost.
pub(crate) async fn wake_on_lan(macs: Vec<Vec<u8>>) {
    let Ok(socket) = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).await else { return };
    if socket.set_broadcast(true).is_err() {
        return;
    }
    for _ in 0..5 {
        for target in net::broadcast_addresses() {
            for mac in &macs {
                let target = SocketAddr::from((target, WAKE_ON_LAN_PORT));
                let _ = socket.send_to(&magic_packet(mac), target).await;
            }
        }
        tokio::time::sleep(Duration::from_secs(1)).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{DeviceKind, generate_identity};

    fn device() -> (Identity, PeerRecord) {
        let identity = Identity::from_bytes(&generate_identity()).unwrap();
        let record = PeerRecord {
            device_id: device_id(&identity.sign_public),
            name: String::new(),
            kind: DeviceKind::Phone,
            model: String::new(),
            sign_public_key: identity.sign_public.to_vec(),
            kx_public_key: identity.kx_public.to_vec(),
            endpoints: vec![],
            paired_at_ms: 0,
            wake_macs: vec![],
            introduced: vec![],
            wake_secret: vec![5; SECRET_LEN],
        };
        (identity, record)
    }

    #[test]
    fn only_the_called_device_recognizes_a_call() {
        let (pc, pc_record) = device();
        let (phone, phone_record) = device();
        let (tablet, tablet_record) = device();
        let call = advertisement_at(&pc, &phone_record, 1000).unwrap();
        // Has to fit into one legacy advertisement.
        assert_eq!(call.len(), 19);

        let known = [tablet_record, pc_record.clone()];
        assert_eq!(find_caller(&phone, &known, &call, 1000), Some(pc_record.device_id.clone()));
        assert_eq!(find_caller(&tablet, std::slice::from_ref(&pc_record), &call, 1000), None);
        assert_eq!(find_caller(&pc, &[phone_record], &call, 1000), None);
        assert_eq!(find_caller(&phone, &[], &call, 1000), None);
    }

    #[test]
    fn old_and_damaged_calls_are_ignored() {
        let (pc, pc_record) = device();
        let (phone, phone_record) = device();
        let peers = [pc_record];
        let call = advertisement_at(&pc, &phone_record, 1000).unwrap();
        assert!(find_caller(&phone, &peers, &call, 1005).is_some());
        assert!(find_caller(&phone, &peers, &call, 995).is_some());
        assert_eq!(find_caller(&phone, &peers, &call, 1006), None);
        assert_eq!(find_caller(&phone, &peers, &call[..18], 1000), None);
        let mut damaged = call.clone();
        damaged[18] ^= 1;
        assert_eq!(find_caller(&phone, &peers, &damaged, 1000), None);
        assert_eq!(find_caller(&phone, &peers, b"", 1000), None);
    }

    #[test]
    fn a_call_needs_the_shared_secret() {
        let (pc, mut pc_record) = device();
        let (phone, phone_record) = device();
        let call = advertisement_at(&pc, &phone_record, 1000).unwrap();
        for wrong in [vec![], vec![6; SECRET_LEN]] {
            pc_record.wake_secret = wrong;
            assert_eq!(find_caller(&phone, std::slice::from_ref(&pc_record), &call, 1000), None);
        }
    }

    #[test]
    fn magic_packet_has_the_standard_form() {
        let packet = magic_packet(&[2, 0, 0, 0, 0, 9]);
        assert_eq!(packet.len(), 102);
        assert_eq!(packet[..6], [0xff; 6]);
        assert!(packet[6..].chunks(6).all(|mac| mac == [2, 0, 0, 0, 0, 9]));
    }

    #[test]
    fn unusable_adapter_addresses_are_dropped() {
        let good = vec![2, 0, 0, 0, 0, 9];
        let macs = [vec![0; 6], vec![0xff; 6], vec![1, 2, 3], good.clone()];
        assert_eq!(clean_macs(&macs), [good]);
    }
}
