//! Stream a WAV file as 16 kHz mono s16le chunks.
//! Only the two adjacent input frames used for interpolation are retained.

use std::{io::Read, path::Path};

use anyhow::{ensure, Context, Result};
use booth_core::frames::{CHUNK_BYTES, SOURCE_SAMPLE_RATE};
use hound::{SampleFormat, WavReader};

pub fn open(path: &Path) -> Result<WavStream<std::io::BufReader<std::fs::File>>> {
    let reader =
        WavReader::open(path).with_context(|| format!("无法打开 WAV 文件 {}", path.display()))?;
    WavStream::new(reader)
}

pub struct WavStream<R> {
    reader: WavReader<R>,
    input_frame: u64,
    output_frame: u64,
    output_len: u64,
    left: f32,
    right: f32,
}

impl<R: Read> WavStream<R> {
    fn new(reader: WavReader<R>) -> Result<Self> {
        let spec = reader.spec();
        ensure!(
            spec.sample_rate > 0 && spec.channels > 0,
            "WAV 音频格式无效"
        );
        ensure!(
            (1..=32).contains(&spec.bits_per_sample),
            "不支持的 WAV 位深"
        );
        let output_len = u64::from(reader.duration()) * u64::from(SOURCE_SAMPLE_RATE)
            / u64::from(spec.sample_rate);
        ensure!(output_len > 0, "WAV 文件没有可用的音频");
        let mut stream = Self {
            reader,
            input_frame: 0,
            output_frame: 0,
            output_len,
            left: 0.,
            right: 0.,
        };
        stream.left = stream.read_mono()?;
        stream.right = stream.read_mono()?;
        Ok(stream)
    }

    pub fn seconds(&self) -> f64 {
        self.output_len as f64 / SOURCE_SAMPLE_RATE as f64
    }

    fn read_mono(&mut self) -> Result<f32> {
        let spec = self.reader.spec();
        self.input_frame += 1;
        if self.input_frame > u64::from(self.reader.duration()) {
            // Extend the final frame by one sample for interpolation.
            return Ok(self.left);
        }
        let mut sum = 0.;
        for _ in 0..spec.channels {
            sum += match spec.sample_format {
                SampleFormat::Int => {
                    let scale = (1u64 << (spec.bits_per_sample - 1)) as f32;
                    self.reader
                        .samples::<i32>()
                        .next()
                        .context("WAV 数据不完整")?? as f32
                        / scale
                }
                SampleFormat::Float => self
                    .reader
                    .samples::<f32>()
                    .next()
                    .context("WAV 数据不完整")??,
            };
        }
        Ok(sum / f32::from(spec.channels))
    }

    pub fn next_chunk(&mut self) -> Result<Option<Vec<u8>>> {
        if self.output_frame >= self.output_len {
            return Ok(None);
        }
        let rate = u64::from(SOURCE_SAMPLE_RATE);
        let mut out = Vec::with_capacity(CHUNK_BYTES);
        while out.len() < CHUNK_BYTES && self.output_frame < self.output_len {
            let pos = self.output_frame * u64::from(self.reader.spec().sample_rate);
            let index = pos / rate;
            while self.input_frame < index + 2 {
                self.left = self.right;
                self.right = self.read_mono()?;
            }
            let fraction = (pos % rate) as f32 / rate as f32;
            let sample = self.left + (self.right - self.left) * fraction;
            out.extend_from_slice(&((sample.clamp(-1., 1.) * 32767.) as i16).to_le_bytes());
            self.output_frame += 1;
        }
        Ok(Some(out))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn wav(rate: u32, frames: usize) -> WavStream<Cursor<Vec<u8>>> {
        let spec = hound::WavSpec {
            channels: 2,
            sample_rate: rate,
            bits_per_sample: 16,
            sample_format: SampleFormat::Int,
        };
        let mut bytes = Cursor::new(Vec::new());
        let mut writer = hound::WavWriter::new(&mut bytes, spec).unwrap();
        for i in 0..frames {
            writer
                .write_sample(if i % 2 == 0 { 0i16 } else { 16384i16 })
                .unwrap();
            writer.write_sample(0i16).unwrap();
        }
        writer.finalize().unwrap();
        bytes.set_position(0);
        WavStream::new(WavReader::new(bytes).unwrap()).unwrap()
    }

    #[test]
    fn upsamples_stereo_across_chunks_and_repeats_last_sample() {
        let mut stream = wav(8000, CHUNK_BYTES / 4 + 2);
        let first = stream.next_chunk().unwrap().unwrap();
        assert_eq!(first.len(), CHUNK_BYTES);
        let last = stream.next_chunk().unwrap().unwrap();
        let samples: Vec<_> = last
            .as_chunks::<2>()
            .0
            .iter()
            .copied()
            .map(i16::from_le_bytes)
            .collect();
        assert_eq!(samples, [0, 4095, 8191, 8191]);
        assert!(stream.next_chunk().unwrap().is_none());
    }

    #[test]
    fn downsampling_uses_exact_sample_counts() {
        let mut stream = wav(44100, 44100);
        assert_eq!(stream.seconds(), 1.);
        for _ in 0..12 {
            assert_eq!(stream.next_chunk().unwrap().unwrap().len(), CHUNK_BYTES);
        }
        assert_eq!(stream.next_chunk().unwrap().unwrap().len(), 1280);
        assert!(stream.next_chunk().unwrap().is_none());
    }

    #[test]
    fn streams_repository_fixture() {
        let mut stream = open(Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../testdata/speech_en_8k.wav"
        )))
        .unwrap();
        let mut size = 0;
        while let Some(chunk) = stream.next_chunk().unwrap() {
            assert!(chunk.len() <= CHUNK_BYTES);
            size += chunk.len();
        }
        assert_eq!(size, stream.output_len as usize * 2);
    }
}
