//! A PC tells its devices about each other, so that they connect directly
//! without another QR code. Among them may be further PCs.
//!
//! Only public keys and addresses are passed on. A device accepts this from its
//! paired PCs only.

use std::net::SocketAddr;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::identity::device_id;
use crate::model::clean_text;
use crate::node::{Inner, MAX_ENDPOINTS, lock};
use crate::proto::{self, envelope::Body};
use crate::{DeviceKind, NodeEvent, PeerRecord};

/// The other device may hear of its introduction a little later.
const INTRODUCTION_TIME: Duration = Duration::from_secs(30);

fn introduction_of(peer: &PeerRecord) -> Body {
    Body::Introduction(proto::Introduction {
        sign_public_key: peer.sign_public_key.clone(),
        kx_public_key: peer.kx_public_key.clone(),
        name: peer.name.clone(),
        kind: peer.kind.to_proto(),
        model: peer.model.clone(),
        endpoints: peer.endpoints.clone(),
    })
}

/// The first address is where the PC has just seen it.
fn address_of(peer: &PeerRecord) -> Option<Body> {
    let endpoint = peer.endpoints.first()?.clone();
    Some(Body::PeerAddress(proto::PeerAddress { device_id: peer.device_id.clone(), endpoint }))
}

/// Checks an introduction from the paired device `from`.
fn new_peer(from: DeviceKind, other: proto::Introduction) -> Option<PeerRecord> {
    let kind = DeviceKind::from_proto(other.kind);
    let key = <[u8; 32]>::try_from(other.sign_public_key.as_slice()).ok()?;
    if from != DeviceKind::Pc || other.kx_public_key.len() != 32 {
        return None;
    }
    let mut endpoints = other.endpoints;
    endpoints.retain(|e| is_local(e));
    endpoints.truncate(MAX_ENDPOINTS);
    let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
    Some(PeerRecord {
        device_id: device_id(&key),
        name: clean_text(&other.name),
        kind,
        model: clean_text(&other.model),
        sign_public_key: other.sign_public_key,
        kx_public_key: other.kx_public_key,
        endpoints,
        paired_at_ms: now.as_millis().try_into().unwrap_or(0),
        wake_macs: Vec::new(),
        introduced: Vec::new(),
        wake_secret: Vec::new(),
    })
}

/// Only devices in the same network, never an address on the internet.
fn is_local(endpoint: &str) -> bool {
    matches!(endpoint.parse(), Ok(SocketAddr::V4(a))
        if a.port() != 0 && (a.ip().is_private() || a.ip().is_link_local() || a.ip().is_loopback()))
}

impl Inner {
    /// On the PC: tells a device that has just connected and the other connected
    /// ones about each other. Those that know each other already learn the current
    /// addresses: not every hotspot passes broadcasts on between its devices.
    pub(crate) fn introduce(&self, id: &str) {
        if self.device.kind != DeviceKind::Pc || !self.introduces.load(Ordering::Relaxed) {
            return;
        }
        let (several_pcs, connected) = {
            let sessions = lock(&self.sessions);
            let several_pcs = sessions.get(id).is_some_and(|s| s.several_pcs);
            let others = sessions.iter().filter(|(other, _)| *other != id);
            (several_pcs, others.map(|(other, s)| (other.clone(), s.several_pcs)).collect::<Vec<_>>())
        };
        let pairs: Vec<(PeerRecord, PeerRecord, bool)> = {
            let peers = lock(&self.peers);
            let Some(new) = peers.get(id) else { return };
            connected
                .iter()
                .filter_map(|(other, theirs)| Some((peers.get(other)?, *theirs)))
                // An older version refuses a second PC, and would undo the pairing.
                .filter(|(other, theirs)| {
                    (new.kind != DeviceKind::Pc || *theirs) && (other.kind != DeviceKind::Pc || several_pcs)
                })
                .map(|(other, _)| {
                    let known = new.introduced.contains(&other.device_id)
                        && other.introduced.contains(&new.device_id);
                    (new.clone(), other.clone(), known)
                })
                .collect()
        };
        for (one, other, known) in pairs {
            // A device that has just left gets it on its next connection.
            for (to, about) in [(&one, &other), (&other, &one)] {
                let message = if known { address_of(about) } else { Some(introduction_of(about)) };
                if let Some(message) = message {
                    let _ = self.send_control(&to.device_id, message);
                }
            }
        }
    }

    /// The device `from` introduces another one.
    pub(crate) fn meet(self: &Arc<Self>, from: &str, other: proto::Introduction) {
        let Some(from_kind) = lock(&self.peers).get(from).map(|p| p.kind) else { return };
        let Some(peer) = new_peer(from_kind, other) else { return };
        let id = peer.device_id.clone();
        if id == self.id {
            return;
        }
        let is_known = lock(&self.peers).contains_key(&id);
        if is_known {
            // The first one is where the PC has just seen it.
            if let Some(address) = peer.endpoints.first().and_then(|e| e.parse().ok()) {
                self.peer_found(&id, address);
            }
        } else {
            lock(&self.introductions).insert(id.clone(), Instant::now());
            self.save_paired(&peer);
            self.spawn_link(id.clone(), None);
        }
        let _ = self.send_control(from, Body::Introduced(proto::Introduced { device_id: id }));
    }

    /// The device `from` says where another one is now.
    pub(crate) fn seen_at(&self, from: &str, seen: &proto::PeerAddress) {
        let is_pc = lock(&self.peers).get(from).is_some_and(|p| p.kind == DeviceKind::Pc);
        if is_pc
            && seen.device_id != from
            && is_local(&seen.endpoint)
            && let Ok(address) = seen.endpoint.parse()
        {
            self.peer_found(&seen.device_id, address);
        }
    }

    /// On the PC: `id` confirms that it knows `other` now.
    pub(crate) fn introduced(&self, id: &str, other: String) {
        let updated = {
            let mut peers = lock(&self.peers);
            if self.device.kind != DeviceKind::Pc || !peers.contains_key(&other) {
                return;
            }
            let known: Vec<String> = peers.keys().cloned().collect();
            let Some(peer) = peers.get_mut(id) else { return };
            if peer.introduced.contains(&other) {
                return;
            }
            peer.introduced.retain(|i| known.contains(i));
            peer.introduced.push(other);
            peer.clone()
        };
        self.emit(NodeEvent::PeerUpdated { peer: updated });
    }

    /// True while the other device may not have heard of this one yet.
    pub(crate) fn is_just_introduced(&self, id: &str) -> bool {
        lock(&self.introductions).get(id).is_some_and(|at| at.elapsed() < INTRODUCTION_TIME)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn introduction(kind: DeviceKind) -> proto::Introduction {
        proto::Introduction {
            sign_public_key: vec![7; 32],
            kx_public_key: vec![8; 32],
            name: "Tab\n".into(),
            kind: kind.to_proto(),
            model: "Test".into(),
            endpoints: vec!["192.168.1.7:47800".into(), "nonsense".into(), "8.8.8.8:47800".into()],
        }
    }

    #[test]
    fn only_a_pc_may_introduce() {
        use DeviceKind::{Pc, Phone, Tablet};
        let peer = new_peer(Pc, introduction(Tablet)).unwrap();
        assert_eq!((peer.name.as_str(), peer.endpoints.len()), ("Tab", 1));
        assert_eq!(peer.device_id, device_id(&[7; 32]));
        assert_eq!(new_peer(Pc, introduction(Pc)).unwrap().kind, Pc);
        assert!(new_peer(Tablet, introduction(Tablet)).is_none());
        assert!(new_peer(Phone, introduction(Pc)).is_none());
        let short = proto::Introduction { kx_public_key: vec![1], ..introduction(Tablet) };
        assert!(new_peer(Pc, short).is_none());
    }
}
