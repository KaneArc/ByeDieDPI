//! MTProto "obfuscated2" transport, the proxy side.
//!
//! A client sends 64 random looking bytes. Bytes 8..40 are a pre-key, 40..56 an IV. The AES-256-CTR key is
//! SHA-256(pre-key + secret). Decrypted, bytes 56..60 are the transport tag and 60..62 the signed DC index
//! (negative for media DCs). Towards Telegram the proxy sends its own init whose keys are the raw bytes,
//! so Telegram needs no secret.

use aes::cipher::{KeyIvInit, StreamCipher};
use aes::Aes256;
use ctr::Ctr128BE;
use sha2::{Digest, Sha256};

pub type Ctr = Ctr128BE<Aes256>;

pub const HANDSHAKE_LEN: usize = 64;
const SKIP: usize = 8;
const PREKEY: usize = 32;
const IV: usize = 16;
const TAG_POS: usize = 56;
const DC_POS: usize = 60;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Proto {
    Abridged,
    Intermediate,
    Padded,
}

impl Proto {
    pub fn tag(self) -> [u8; 4] {
        match self {
            Proto::Abridged => [0xef; 4],
            Proto::Intermediate => [0xee; 4],
            Proto::Padded => [0xdd; 4],
        }
    }

    fn from_tag(bytes: &[u8]) -> Option<Proto> {
        match bytes {
            [0xef, 0xef, 0xef, 0xef] => Some(Proto::Abridged),
            [0xee, 0xee, 0xee, 0xee] => Some(Proto::Intermediate),
            [0xdd, 0xdd, 0xdd, 0xdd] => Some(Proto::Padded),
            _ => None,
        }
    }
}

/// The 16 byte key of a proxy secret. Secrets from `tg://proxy` links may start with a `dd` mode byte.
pub fn secret_key(raw: &[u8]) -> Vec<u8> {
    if raw.len() >= 17 && (raw[0] == 0xdd || raw[0] == 0xee) {
        raw[1..17].to_vec()
    } else {
        raw.to_vec()
    }
}

pub fn make(key: &[u8], iv: &[u8]) -> Ctr {
    Ctr::new_from_slices(key, iv).expect("key is 32 bytes and iv is 16 bytes")
}

fn skip_handshake(cipher: &mut Ctr) {
    cipher.apply_keystream(&mut [0u8; HANDSHAKE_LEN]);
}

fn key_for(prekey: &[u8], secret: &[u8]) -> [u8; 32] {
    let mut hash = Sha256::new();
    hash.update(prekey);
    hash.update(secret);
    hash.finalize().into()
}

pub struct Handshake {
    /// Signed DC index as sent by the client.
    pub dc_index: i16,
    pub proto: Proto,
    prekey_iv: [u8; PREKEY + IV],
}

impl Handshake {
    pub fn dc(&self) -> u32 {
        self.dc_index.unsigned_abs() as u32
    }

    pub fn is_media(&self) -> bool {
        self.dc_index < 0
    }
}

/// Decodes a client handshake. `None` for a wrong secret or anything that is not an MTProto client.
pub fn parse_handshake(init: &[u8; HANDSHAKE_LEN], secret: &[u8]) -> Option<Handshake> {
    let key = key_for(&init[SKIP..SKIP + PREKEY], secret);
    let mut plain = *init;
    make(&key, &init[SKIP + PREKEY..SKIP + PREKEY + IV]).apply_keystream(&mut plain);

    let proto = Proto::from_tag(&plain[TAG_POS..TAG_POS + 4])?;
    let dc_index = i16::from_le_bytes([plain[DC_POS], plain[DC_POS + 1]]);
    let mut prekey_iv = [0u8; PREKEY + IV];
    prekey_iv.copy_from_slice(&init[SKIP..SKIP + PREKEY + IV]);
    Some(Handshake { dc_index, proto, prekey_iv })
}

fn random(buf: &mut [u8]) {
    getrandom::getrandom(buf).expect("the system random generator is available");
}

/// Init packet for the Telegram side, with the transport tag and DC index embedded.
pub fn relay_init(proto: Proto, dc_index: i16) -> [u8; HANDSHAKE_LEN] {
    loop {
        let mut raw = [0u8; HANDSHAKE_LEN];
        random(&mut raw);
        // Prefixes Telegram or middle boxes would take for HTTP, TLS or another transport
        let reserved = raw[0] == 0xef
            || matches!(&raw[..4], b"HEAD" | b"POST" | b"GET " | [0xee, 0xee, 0xee, 0xee] | [0xdd, 0xdd, 0xdd, 0xdd] | [0x16, 0x03, 0x01, 0x02])
            || raw[4..8] == [0, 0, 0, 0];
        if reserved {
            continue;
        }

        let mut keystream = raw;
        make(&raw[SKIP..SKIP + PREKEY], &raw[SKIP + PREKEY..SKIP + PREKEY + IV]).apply_keystream(&mut keystream);

        let mut tail = [0u8; 8];
        tail[..4].copy_from_slice(&proto.tag());
        tail[4..6].copy_from_slice(&dc_index.to_le_bytes());
        random(&mut tail[6..]);

        let mut init = raw;
        for i in 0..8 {
            // keystream byte = encrypted ^ plain
            init[TAG_POS + i] = tail[i] ^ (keystream[TAG_POS + i] ^ raw[TAG_POS + i]);
        }
        return init;
    }
}

/// The four cipher streams of one proxied connection.
pub struct Ciphers {
    /// client -> proxy
    pub client_dec: Ctr,
    /// proxy -> client
    pub client_enc: Ctr,
    /// proxy -> Telegram
    pub tg_enc: Ctr,
    /// Telegram -> proxy
    pub tg_dec: Ctr,
}

pub fn ciphers(handshake: &Handshake, secret: &[u8], relay: &[u8; HANDSHAKE_LEN]) -> Ciphers {
    let prekey_iv = &handshake.prekey_iv;
    let mut client_dec = make(&key_for(&prekey_iv[..PREKEY], secret), &prekey_iv[PREKEY..]);
    skip_handshake(&mut client_dec);

    let mut reversed = handshake.prekey_iv;
    reversed.reverse();
    let client_enc = make(&key_for(&reversed[..PREKEY], secret), &reversed[PREKEY..]);

    let mut tg_enc = make(&relay[SKIP..SKIP + PREKEY], &relay[SKIP + PREKEY..SKIP + PREKEY + IV]);
    skip_handshake(&mut tg_enc);
    let mut tg_reversed = [0u8; PREKEY + IV];
    tg_reversed.copy_from_slice(&relay[SKIP..SKIP + PREKEY + IV]);
    tg_reversed.reverse();
    let tg_dec = make(&tg_reversed[..PREKEY], &tg_reversed[PREKEY..]);

    Ciphers { client_dec, client_enc, tg_enc, tg_dec }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// What a Telegram client does to start an obfuscated connection through a proxy.
    pub fn client_init(secret: &[u8], proto: Proto, dc_index: i16) -> ([u8; HANDSHAKE_LEN], Ctr, Ctr) {
        let mut init = [0u8; HANDSHAKE_LEN];
        random(&mut init);
        init[0] = 0x11;
        init[4] = 1;
        let key = key_for(&init[SKIP..SKIP + PREKEY], secret);
        let iv = init[SKIP + PREKEY..SKIP + PREKEY + IV].to_vec();
        let mut keystream = [0u8; HANDSHAKE_LEN];
        make(&key, &iv).apply_keystream(&mut keystream);
        let mut tail = [0u8; 8];
        tail[..4].copy_from_slice(&proto.tag());
        tail[4..6].copy_from_slice(&dc_index.to_le_bytes());
        for i in 0..8 {
            init[TAG_POS + i] = tail[i] ^ keystream[TAG_POS + i];
        }
        // the client keeps the same two streams the proxy derives, from the other side
        let mut enc = make(&key, &iv);
        skip_handshake(&mut enc);
        let mut reversed = [0u8; PREKEY + IV];
        reversed.copy_from_slice(&init[SKIP..SKIP + PREKEY + IV]);
        reversed.reverse();
        let dec = make(&key_for(&reversed[..PREKEY], secret), &reversed[PREKEY..]);
        (init, enc, dec)
    }

    #[test]
    fn parses_a_client_handshake() {
        let secret = [7u8; 16];
        for (proto, dc) in [(Proto::Abridged, 2i16), (Proto::Intermediate, -4), (Proto::Padded, 5)] {
            let (init, _, _) = client_init(&secret, proto, dc);
            let parsed = parse_handshake(&init, &secret).expect("valid handshake");
            assert_eq!(parsed.proto, proto);
            assert_eq!(parsed.dc_index, dc);
            assert_eq!(parsed.is_media(), dc < 0);
            assert_eq!(parsed.dc(), dc.unsigned_abs() as u32);
        }
    }

    #[test]
    fn rejects_a_wrong_secret_and_noise() {
        let (init, _, _) = client_init(&[1u8; 16], Proto::Padded, 2);
        assert!(parse_handshake(&init, &[2u8; 16]).is_none());
        assert!(parse_handshake(&[0x5a; HANDSHAKE_LEN], &[1u8; 16]).is_none());
    }

    #[test]
    fn strips_the_mode_byte_of_a_secret() {
        let mut dd = vec![0xdd];
        dd.extend_from_slice(&[9u8; 16]);
        assert_eq!(secret_key(&dd), vec![9u8; 16]);
        assert_eq!(secret_key(&[9u8; 16]), vec![9u8; 16]);
    }

    #[test]
    fn relay_init_is_readable_by_telegram() {
        let init = relay_init(Proto::Padded, -3);
        // Telegram decrypts the init with the raw keys and finds the tag and the DC index
        let mut plain = init;
        make(&init[SKIP..SKIP + PREKEY], &init[SKIP + PREKEY..SKIP + PREKEY + IV]).apply_keystream(&mut plain);
        assert_eq!(&plain[TAG_POS..TAG_POS + 4], &Proto::Padded.tag());
        assert_eq!(i16::from_le_bytes([plain[DC_POS], plain[DC_POS + 1]]), -3);
        assert_ne!(init[0], 0xef);
    }

    #[test]
    fn data_survives_the_whole_chain() {
        let secret = [3u8; 16];
        let (init, mut client_enc, mut client_dec) = client_init(&secret, Proto::Padded, 2);
        let handshake = parse_handshake(&init, &secret).unwrap();
        let relay = relay_init(handshake.proto, handshake.dc_index);
        let mut c = ciphers(&handshake, &secret, &relay);

        // client -> proxy -> Telegram
        let mut data = b"hello telegram".to_vec();
        client_enc.apply_keystream(&mut data);
        c.client_dec.apply_keystream(&mut data);
        assert_eq!(data, b"hello telegram");
        c.tg_enc.apply_keystream(&mut data);
        // Telegram's view: raw keys, past the init
        let mut telegram = make(&relay[SKIP..SKIP + PREKEY], &relay[SKIP + PREKEY..SKIP + PREKEY + IV]);
        skip_handshake(&mut telegram);
        telegram.apply_keystream(&mut data);
        assert_eq!(data, b"hello telegram");

        // Telegram -> proxy -> client
        let mut reply = b"hello client".to_vec();
        let mut reversed = [0u8; PREKEY + IV];
        reversed.copy_from_slice(&relay[SKIP..SKIP + PREKEY + IV]);
        reversed.reverse();
        make(&reversed[..PREKEY], &reversed[PREKEY..]).apply_keystream(&mut reply);
        c.tg_dec.apply_keystream(&mut reply);
        assert_eq!(reply, b"hello client");
        c.client_enc.apply_keystream(&mut reply);
        client_dec.apply_keystream(&mut reply);
        assert_eq!(reply, b"hello client");
    }
}
