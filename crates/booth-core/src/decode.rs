//! Incremental Ogg Opus decoding for TTS sentences.
//!
//! The server streams each sentence as an independent Ogg Opus stream in
//! ~3 KB fragments (event 352). Measured against the real service, every
//! fragment carries multiple complete small pages, so PCM can start flowing
//! after the very first fragment — no need to wait for sentence end (the old
//! Python/ffmpeg implementation buffered the whole sentence, then forked an
//! ffmpeg process per sentence).
//!
//! Ogg framing is parsed by hand (pages + lacing-value packet reassembly);
//! packets go straight to libopus. Output is 24 kHz mono i16.

use opus::{Channels, Decoder};

pub const TTS_SAMPLE_RATE: u32 = 24_000;
/// Max Opus frame is 120 ms; at 24 kHz mono that is 2880 samples.
const MAX_FRAME_SAMPLES: usize = 2880;

#[derive(Debug, thiserror::Error)]
pub enum DecodeError {
    #[error("opus decoder init failed: {0}")]
    Init(opus::Error),
    #[error("opus decode failed: {0}")]
    Decode(opus::Error),
    #[error("malformed ogg stream: {0}")]
    BadStream(&'static str),
}

/// Decoder for one sentence's Ogg Opus stream. `reset()` before each new
/// sentence (event 350) — every sentence restarts with OpusHead/OpusTags.
pub struct SentenceDecoder {
    decoder: Decoder,
    buffer: Vec<u8>,
    /// Bytes of `buffer` already consumed as complete pages.
    consumed: usize,
    /// Carry-over for a packet spanning pages (lacing value 255 at page end).
    partial_packet: Vec<u8>,
    packets_seen: usize,
}

impl SentenceDecoder {
    pub fn new() -> Result<Self, DecodeError> {
        Ok(Self {
            decoder: Decoder::new(TTS_SAMPLE_RATE, Channels::Mono).map_err(DecodeError::Init)?,
            buffer: Vec::new(),
            consumed: 0,
            partial_packet: Vec::new(),
            packets_seen: 0,
        })
    }

    /// Start a new sentence (new Ogg stream, new header packets).
    pub fn reset(&mut self) -> Result<(), DecodeError> {
        // libopus decoder state is per-stream; recreate for a clean slate.
        self.decoder =
            Decoder::new(TTS_SAMPLE_RATE, Channels::Mono).map_err(DecodeError::Init)?;
        self.buffer.clear();
        self.consumed = 0;
        self.partial_packet.clear();
        self.packets_seen = 0;
        Ok(())
    }

    /// Feed one 352 fragment; returns whatever PCM became decodable.
    pub fn push(&mut self, chunk: &[u8]) -> Result<Vec<i16>, DecodeError> {
        self.buffer.extend_from_slice(chunk);
        let mut pcm = Vec::new();
        while let Some((packets, page_len)) = self.next_page()? {
            self.consumed += page_len;
            for packet in packets {
                self.decode_packet(&packet, &mut pcm)?;
            }
        }
        // Reclaim consumed bytes occasionally to bound memory.
        if self.consumed > 64 * 1024 {
            self.buffer.drain(..self.consumed);
            self.consumed = 0;
        }
        Ok(pcm)
    }

    /// Parse one complete page at the current position, returning finished
    /// packets (continuation handled via `partial_packet`).
    #[allow(clippy::type_complexity)]
    fn next_page(&mut self) -> Result<Option<(Vec<Vec<u8>>, usize)>, DecodeError> {
        let data = &self.buffer[self.consumed..];
        if data.len() < 27 {
            return Ok(None);
        }
        if &data[..4] != b"OggS" {
            return Err(DecodeError::BadStream("missing OggS capture pattern"));
        }
        let n_segments = data[26] as usize;
        let header_len = 27 + n_segments;
        if data.len() < header_len {
            return Ok(None);
        }
        let lacing = &data[27..header_len];
        let body_len: usize = lacing.iter().map(|&b| b as usize).sum();
        if data.len() < header_len + body_len {
            return Ok(None);
        }

        let body = &data[header_len..header_len + body_len];
        let mut packets = Vec::new();
        let mut offset = 0;
        for &lace in lacing {
            let end = offset + lace as usize;
            self.partial_packet.extend_from_slice(&body[offset..end]);
            offset = end;
            if lace < 255 {
                packets.push(std::mem::take(&mut self.partial_packet));
            }
        }
        Ok(Some((packets, header_len + body_len)))
    }

    fn decode_packet(&mut self, packet: &[u8], pcm: &mut Vec<i16>) -> Result<(), DecodeError> {
        let index = self.packets_seen;
        self.packets_seen += 1;
        // Packet 0 = OpusHead, packet 1 = OpusTags: metadata, not audio.
        if index < 2 {
            let expected: &[u8] = if index == 0 { b"OpusHead" } else { b"OpusTags" };
            if !packet.starts_with(expected) {
                return Err(DecodeError::BadStream("missing Opus header packet"));
            }
            return Ok(());
        }
        if packet.is_empty() {
            return Ok(());
        }
        let mut out = vec![0i16; MAX_FRAME_SAMPLES];
        let n = self
            .decoder
            .decode(packet, &mut out, false)
            .map_err(DecodeError::Decode)?;
        pcm.extend_from_slice(&out[..n]);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Real TTS sentence captured from the service (testdata/replay).
    const SENTENCE: &[u8] = include_bytes!("../../../testdata/replay/sentence_001.ogg");

    #[test]
    fn decodes_whole_sentence_at_once() {
        let mut d = SentenceDecoder::new().unwrap();
        let pcm = d.push(SENTENCE).unwrap();
        // ~30 KB of Opus should be a few seconds of 24 kHz audio.
        let secs = pcm.len() as f64 / TTS_SAMPLE_RATE as f64;
        assert!(secs > 1.0 && secs < 10.0, "unexpected duration {secs}s");
        // Should not be silence.
        let peak = pcm.iter().map(|s| s.unsigned_abs()).max().unwrap();
        assert!(peak > 1000, "decoded audio is near-silent (peak {peak})");
    }

    #[test]
    fn incremental_push_matches_single_push() {
        let mut whole = SentenceDecoder::new().unwrap();
        let expected = whole.push(SENTENCE).unwrap();

        // Feed in ~3 KB fragments like event 352 delivers.
        let mut d = SentenceDecoder::new().unwrap();
        let mut pcm = Vec::new();
        let mut first_fragment_samples = None;
        for chunk in SENTENCE.chunks(3000) {
            let out = d.push(chunk).unwrap();
            if first_fragment_samples.is_none() && !out.is_empty() {
                first_fragment_samples = Some((pcm.len(), out.len()));
            }
            pcm.extend_from_slice(&out);
        }
        assert_eq!(pcm, expected);
        // Streaming property: PCM must flow from the very first fragment.
        let (before, _) = first_fragment_samples.expect("no PCM produced");
        assert_eq!(before, 0, "first PCM did not come from first fragment");
    }

    #[test]
    fn reset_allows_second_sentence() {
        let mut d = SentenceDecoder::new().unwrap();
        let first = d.push(SENTENCE).unwrap();
        d.reset().unwrap();
        let second = d.push(SENTENCE).unwrap();
        assert_eq!(first, second);
    }

    #[test]
    fn rejects_garbage() {
        let mut d = SentenceDecoder::new().unwrap();
        assert!(d.push(b"definitely not an ogg stream, longer than 27 bytes").is_err());
    }
}
