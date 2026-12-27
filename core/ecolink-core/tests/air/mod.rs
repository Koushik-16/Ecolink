//! A simulated Bluetooth stream.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use ecolink_core::{Node, RadioChannel, RadioLink};

/// One direction of a Bluetooth stream. Like the real one, it is slow and cuts
/// the bytes anywhere.
#[derive(Default)]
pub struct Air {
    other: OnceLock<Arc<RadioLink>>,
    other_end: OnceLock<Arc<Air>>,
    pub closed: AtomicBool,
}

impl RadioChannel for Air {
    fn write(&self, data: Vec<u8>) -> bool {
        for part in data.chunks(700) {
            if self.closed.load(Ordering::Relaxed) {
                return false;
            }
            std::thread::sleep(Duration::from_millis(1));
            self.other.wait().received(part.to_vec());
        }
        true
    }

    fn disconnect(&self) {
        if !self.closed.swap(true, Ordering::Relaxed) {
            self.other_end.wait().closed.store(true, Ordering::Relaxed);
            self.other.wait().closed();
        }
    }
}

pub fn connect(phone: &Node, pc: &Node) -> Arc<Air> {
    let (from_phone, from_pc) = (Arc::new(Air::default()), Arc::new(Air::default()));
    let _ = from_phone.other_end.set(from_pc.clone());
    let _ = from_pc.other_end.set(from_phone.clone());
    let at_phone = phone.open_radio(from_phone.clone()).unwrap();
    let at_pc = pc.open_radio(from_pc.clone()).unwrap();
    let _ = from_phone.other.set(at_pc);
    let _ = from_pc.other.set(at_phone);
    from_phone
}
