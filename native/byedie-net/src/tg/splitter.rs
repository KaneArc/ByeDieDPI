//! Telegram's WebSocket endpoint expects exactly one MTProto transport packet per WebSocket message.
//! TCP gives no such boundaries, so the stream from the client is cut into packets here before it is
//! encrypted for Telegram. Only the packet being assembled is kept.

use super::obfs::{Ctr, Proto};
use aes::cipher::StreamCipher;

pub struct Splitter {
    proto: Proto,
    packet: Vec<u8>,
    header: [u8; 4],
    header_len: usize,
    packet_len: Option<usize>,
    disabled: bool,
}

impl Splitter {
    pub fn new(proto: Proto) -> Self {
        Splitter { proto, packet: Vec::new(), header: [0; 4], header_len: 0, packet_len: None, disabled: false }
    }

    fn required_header(&self) -> usize {
        match self.proto {
            Proto::Abridged if self.header_len == 0 || !matches!(self.header[0], 0x7f | 0xff) => 1,
            _ => 4,
        }
    }

    /// Total packet length (header included) once the header is complete. `Some(0)` means the length is
    /// unusable (zero or overflowing) and splitting must be given up.
    fn parsed_len(&self) -> Option<usize> {
        match self.proto {
            Proto::Abridged => {
                let extended = matches!(self.header[0], 0x7f | 0xff);
                let header = if extended { 4 } else { 1 };
                if self.header_len < header {
                    return None;
                }
                let words = if extended {
                    u32::from_le_bytes([self.header[1], self.header[2], self.header[3], 0]) as usize
                } else {
                    (self.header[0] & 0x7f) as usize
                };
                Some(match words.checked_mul(4) {
                    Some(0) | None => 0,
                    Some(payload) => payload + header,
                })
            }
            Proto::Intermediate | Proto::Padded => {
                if self.header_len < 4 {
                    return None;
                }
                let payload = (u32::from_le_bytes(self.header) & 0x7fff_ffff) as usize;
                Some(if payload == 0 { 0 } else { payload + 4 })
            }
        }
    }

    fn take(&mut self, chunk: &mut [u8], cipher: &mut Ctr) {
        cipher.apply_keystream(chunk);
        self.packet.extend_from_slice(chunk);
    }

    /// Cuts decrypted client bytes into packets and encrypts them in stream order for Telegram.
    pub fn split_and_encrypt(&mut self, plain: &mut [u8], cipher: &mut Ctr) -> Vec<Vec<u8>> {
        if plain.is_empty() {
            return Vec::new();
        }
        if self.disabled {
            cipher.apply_keystream(plain);
            return vec![plain.to_vec()];
        }

        let mut parts = Vec::new();
        let mut offset = 0;
        while offset < plain.len() {
            if self.packet_len.is_none() {
                let required = self.required_header();
                let take = (required - self.header_len).min(plain.len() - offset);
                let end = offset + take;
                self.header[self.header_len..self.header_len + take].copy_from_slice(&plain[offset..end]);
                self.header_len += take;
                self.take(&mut plain[offset..end], cipher);
                offset = end;
                if self.header_len < required {
                    continue;
                }
                let Some(len) = self.parsed_len() else { continue };
                if len == 0 {
                    // Not a length we can follow: pass the rest through as one message from now on
                    self.take(&mut plain[offset..], cipher);
                    parts.push(std::mem::take(&mut self.packet));
                    self.disabled = true;
                    self.header_len = 0;
                    return parts;
                }
                self.packet_len = Some(len);
            }

            let len = self.packet_len.expect("set above");
            let take = (len - self.packet.len()).min(plain.len() - offset);
            let end = offset + take;
            self.take(&mut plain[offset..end], cipher);
            offset = end;
            if self.packet.len() == len {
                parts.push(std::mem::take(&mut self.packet));
                self.header_len = 0;
                self.packet_len = None;
            }
        }
        parts
    }

    /// Bytes of an incomplete last packet, sent as they are when the client closes.
    pub fn flush(&mut self) -> Vec<Vec<u8>> {
        if self.packet.is_empty() {
            return Vec::new();
        }
        self.header_len = 0;
        self.packet_len = None;
        vec![std::mem::take(&mut self.packet)]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tg::obfs::make;

    fn run(proto: Proto, input: &[u8], chunks: &[usize]) -> Vec<Vec<u8>> {
        let key = [5u8; 32];
        let iv = [6u8; 16];
        let mut enc = make(&key, &iv);
        let mut dec = make(&key, &iv);
        let mut splitter = Splitter::new(proto);
        let mut out = Vec::new();
        let mut pos = 0;
        for size in chunks {
            let end = (pos + size).min(input.len());
            let mut piece = input[pos..end].to_vec();
            out.extend(splitter.split_and_encrypt(&mut piece, &mut enc));
            pos = end;
        }
        out.extend(splitter.flush());
        // the output must decrypt back to the input
        for part in out.iter_mut() {
            dec.apply_keystream(part);
        }
        out
    }

    fn intermediate(payload: usize) -> Vec<u8> {
        let mut p = (payload as u32).to_le_bytes().to_vec();
        p.extend(vec![0xab; payload]);
        p
    }

    #[test]
    fn intermediate_packets_are_separated_however_tcp_chunks_them() {
        let mut input = intermediate(8);
        input.extend(intermediate(20));
        input.extend(intermediate(4));
        for chunks in [vec![1000], vec![3, 1, 5, 7, 100], vec![1; 100]] {
            let parts = run(Proto::Intermediate, &input, &chunks);
            assert_eq!(parts.len(), 3, "chunks {:?}", chunks);
            assert_eq!(parts[0], intermediate(8));
            assert_eq!(parts[1], intermediate(20));
            assert_eq!(parts[2], intermediate(4));
        }
    }

    #[test]
    fn abridged_short_and_extended_headers() {
        let mut short = vec![2u8];
        short.extend(vec![1u8; 8]);
        let mut long = vec![0x7fu8, 3, 0, 0];
        long.extend(vec![2u8; 12]);
        let mut input = short.clone();
        input.extend(&long);
        let parts = run(Proto::Abridged, &input, &[4, 4, 4, 100]);
        assert_eq!(parts, vec![short, long]);
    }

    #[test]
    fn an_unusable_length_disables_splitting() {
        let input = vec![0u8, 0, 0, 0, 1, 2, 3, 4, 5];
        let parts = run(Proto::Intermediate, &input, &[100]);
        let joined: Vec<u8> = parts.concat();
        assert_eq!(joined, input);
    }
}
