//! Tap 输出（f32 @ 设备采样率）→ 流水线输入（s16le mono @ 16 kHz、定长分块）。
//!
//! 线性插值对语音足够（与 playback.rs 的上采样同思路，这里是下采样），
//! 纯函数无平台依赖，Linux 上照常测试。

pub struct Converter {
    /// 每输出一个样本，源侧前进多少个样本（src_rate / dst_rate）。
    step: f64,
    /// 源样本流中的当前读取位置（跨 push 携带小数部分）。
    pos: f64,
    /// 上一批输入的最后一个样本，供跨批插值。
    last: f32,
    chunk_bytes: usize,
    pending: Vec<u8>,
}

impl Converter {
    pub fn new(src_rate: u32, dst_rate: u32, chunk_ms: u32) -> Self {
        let chunk_bytes = (dst_rate as u64 * chunk_ms as u64 / 1000) as usize * 2;
        Self {
            step: src_rate as f64 / dst_rate as f64,
            pos: 0.0,
            last: 0.0,
            chunk_bytes,
            pending: Vec::with_capacity(chunk_bytes),
        }
    }

    pub fn finish(self) -> Option<Vec<u8>> {
        (!self.pending.is_empty()).then_some(self.pending)
    }

    /// 喂入一批源样本，返回零个或多个填满的分块。
    pub fn push(&mut self, input: &[f32]) -> Vec<Vec<u8>> {
        if input.is_empty() {
            return Vec::new();
        }
        let mut chunks = Vec::new();
        let mut pos = self.pos;
        while pos < input.len() as f64 {
            let idx = pos as isize - 1;
            let a = if idx < 0 {
                self.last
            } else {
                input[idx as usize]
            };
            let b = input[(pos as usize).min(input.len() - 1)];
            let frac = (pos - pos.floor()) as f32;
            let s = a + (b - a) * frac;
            let sample = (s.clamp(-1.0, 1.0) * 32767.0).round() as i16;
            self.pending.extend_from_slice(&sample.to_le_bytes());
            if self.pending.len() == self.chunk_bytes {
                chunks.push(std::mem::replace(
                    &mut self.pending,
                    Vec::with_capacity(self.chunk_bytes),
                ));
            }
            pos += self.step;
        }
        self.pos = pos - input.len() as f64;
        self.last = *input.last().unwrap();
        chunks
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn streaming_preserves_the_final_partial_packet() {
        let mut converter = Converter::new(48_000, 16_000, crate::DEFAULT_CHUNK_MS);
        let chunks = converter.push(&vec![0.5; 48_000]);
        assert_eq!(chunks.len(), 12);
        assert!(chunks.iter().all(|c| c.len() == 2560));
        assert_eq!(converter.finish().unwrap().len(), 1280);
    }

    #[test]
    fn downsample_3to1_produces_expected_chunks() {
        // 48k → 16k，100ms 块 = 1600 样本 = 4800 源样本。
        let mut c = Converter::new(48_000, 16_000, 100);
        let chunks = c.push(&vec![0.5f32; 4800]);
        assert_eq!(chunks.len(), 1);
        assert_eq!(chunks[0].len(), 1600 * 2);
        // 恒定信号插值后仍恒定（首样本从初始 last=0 插值，属一个样本的
        // 启动延迟，与 playback.rs 同约定；从第二个样本起为稳态）。
        let v = i16::from_le_bytes([chunks[0][2], chunks[0][3]]);
        assert_eq!(v, (0.5f32 * 32767.0).round() as i16);
    }

    #[test]
    fn chunk_spans_multiple_pushes() {
        let mut c = Converter::new(48_000, 16_000, 100);
        assert!(c.push(&vec![0.1f32; 2400]).is_empty()); // 半块
        let chunks = c.push(&vec![0.1f32; 2400]); // 补齐
        assert_eq!(chunks.len(), 1);
    }

    #[test]
    fn same_rate_passthrough_length() {
        let mut c = Converter::new(16_000, 16_000, 100);
        let chunks = c.push(&vec![0.0f32; 16_000]);
        assert_eq!(chunks.len(), 10); // 1 秒 = 10 个 100ms 块
    }

    #[test]
    fn sine_energy_survives_downsample() {
        let mut c = Converter::new(48_000, 16_000, 100);
        // 440 Hz 正弦 1 秒。
        let src: Vec<f32> = (0..48_000)
            .map(|i| (i as f32 * 440.0 * 2.0 * std::f32::consts::PI / 48_000.0).sin() * 0.8)
            .collect();
        let chunks = c.push(&src);
        assert_eq!(chunks.len(), 10);
        let mut sum = 0f64;
        let mut n = 0usize;
        for ch in &chunks {
            for pair in ch.as_chunks::<2>().0 {
                let v = i16::from_le_bytes([pair[0], pair[1]]) as f64 / 32768.0;
                sum += v * v;
                n += 1;
            }
        }
        let rms = (sum / n as f64).sqrt();
        // 0.8 幅度正弦的 RMS ≈ 0.566。
        assert!((rms - 0.566).abs() < 0.01, "rms={rms}");
    }
}
