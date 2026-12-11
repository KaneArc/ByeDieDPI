//! Fake IPv4 addresses (198.18.0.0/16) that carry a routing decision through the tunnel: the Android side hands
//! them out (DNS answers and rewritten destinations of proxied apps) and registers what each one stands for.

use std::sync::RwLock;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Target {
    /// A domain; the upstream proxy resolves it.
    Domain { name: String, proxy: String },
    /// The real address of a connection of a proxied app.
    Address { ip: [u8; 4], proxy: String },
}

impl Target {
    pub fn proxy_id(&self) -> &str {
        match self {
            Target::Domain { proxy, .. } | Target::Address { proxy, .. } => proxy,
        }
    }
}

pub struct FakeTable {
    slots: RwLock<Vec<Option<Target>>>,
}

pub const SLOTS: usize = 65_536;

pub fn is_fake(ip: &[u8; 4]) -> bool {
    ip[0] == 198 && ip[1] == 18
}

impl FakeTable {
    pub fn new() -> Self {
        FakeTable { slots: RwLock::new(vec![None; SLOTS]) }
    }

    pub fn set(&self, slot: u16, target: Target) {
        if let Ok(mut slots) = self.slots.write() {
            slots[slot as usize] = Some(target);
        }
    }

    pub fn lookup(&self, ip: &[u8; 4]) -> Option<Target> {
        if !is_fake(ip) {
            return None;
        }
        let slot = ((ip[2] as usize) << 8) | ip[3] as usize;
        self.slots.read().ok().and_then(|slots| slots[slot].clone())
    }
}

impl Default for FakeTable {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lookup_follows_registration() {
        let table = FakeTable::new();
        assert!(table.lookup(&[198, 18, 0, 5]).is_none());
        table.set(5, Target::Domain { name: "a.com".into(), proxy: "p".into() });
        table.set(0x0102, Target::Address { ip: [1, 2, 3, 4], proxy: "q".into() });
        assert_eq!(table.lookup(&[198, 18, 0, 5]).unwrap().proxy_id(), "p");
        assert_eq!(table.lookup(&[198, 18, 1, 2]), Some(Target::Address { ip: [1, 2, 3, 4], proxy: "q".into() }));
        assert!(table.lookup(&[8, 8, 8, 8]).is_none());
    }
}
