//! Core Audio Process Tap spike: capture all system audio WITHOUT BlackHole.
//!
//! Flow: mono global tap → private aggregate device (tap auto-start) →
//! IOProc pulls f32 → 6 s capture while afplay provides a signal →
//! RMS check + WAV dump.

use std::sync::Mutex;

use cidre::core_audio::aggregate_device_keys as agg_keys;
use cidre::{cat, cf, core_audio as ca, ns, os};

static CAPTURED: Mutex<Vec<f32>> = Mutex::new(Vec::new());

static CALLBACKS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

extern "C" fn io_proc(
    _device: ca::Device,
    _now: &cat::AudioTimeStamp,
    input_data: &cat::AudioBufList<4>,
    _input_time: &cat::AudioTimeStamp,
    _output_data: &mut cat::AudioBufList<1>,
    _output_time: &cat::AudioTimeStamp,
    _client_data: Option<&mut std::ffi::c_void>,
) -> os::Status {
    let n = input_data.number_buffers.min(4) as usize;
    if CALLBACKS.fetch_add(1, std::sync::atomic::Ordering::Relaxed) == 0 {
        eprintln!("first callback: {} input buffer(s)", input_data.number_buffers);
        for (i, buf) in input_data.buffers[..n].iter().enumerate() {
            eprintln!(
                "  buf[{i}]: channels={} bytes={} null={}",
                buf.number_channels,
                buf.data_bytes_size,
                buf.data.is_null()
            );
        }
    }
    let mut out = CAPTURED.lock().unwrap();
    for buf in &input_data.buffers[..n] {
        if buf.data.is_null() {
            continue;
        }
        let samples = unsafe {
            std::slice::from_raw_parts(buf.data as *const f32, (buf.data_bytes_size / 4) as usize)
        };
        match buf.number_channels {
            1 => out.extend_from_slice(samples),
            2 => out.extend(samples.chunks_exact(2).map(|p| (p[0] + p[1]) * 0.5)),
            c => {
                let c = c as usize;
                out.extend(
                    samples
                        .chunks_exact(c)
                        .map(|f| f.iter().sum::<f32>() / c as f32),
                );
            }
        }
    }
    os::Status::NO_ERR
}

fn write_wav_i16(path: &str, samples: &[f32], rate: u32) {
    let mut bytes = Vec::with_capacity(44 + samples.len() * 2);
    let data_len = (samples.len() * 2) as u32;
    bytes.extend_from_slice(b"RIFF");
    bytes.extend_from_slice(&(36 + data_len).to_le_bytes());
    bytes.extend_from_slice(b"WAVEfmt ");
    bytes.extend_from_slice(&16u32.to_le_bytes());
    bytes.extend_from_slice(&1u16.to_le_bytes()); // PCM
    bytes.extend_from_slice(&1u16.to_le_bytes()); // mono
    bytes.extend_from_slice(&rate.to_le_bytes());
    bytes.extend_from_slice(&(rate * 2).to_le_bytes());
    bytes.extend_from_slice(&2u16.to_le_bytes());
    bytes.extend_from_slice(&16u16.to_le_bytes());
    bytes.extend_from_slice(b"data");
    bytes.extend_from_slice(&data_len.to_le_bytes());
    for s in samples {
        bytes.extend_from_slice(&((s.clamp(-1.0, 1.0) * 32767.0) as i16).to_le_bytes());
    }
    std::fs::write(path, bytes).expect("write wav");
}

fn main() -> os::Result {
    // 1. Mono mixdown tap of every process (empty exclusion list).
    let desc = ca::TapDesc::with_mono_global_tap_excluding_processes(&ns::Array::new());
    let tap = desc.create_process_tap()?;
    let asbd = tap.asbd()?;
    let tap_uid = tap.uid()?;
    println!("tap uid: {tap_uid:?}");
    println!("tap format: {asbd:?}");
    let rate = asbd.sample_rate as u32;

    // 2. Private aggregate device hosting the tap.
    let output_uid = ca::System::default_output_device()?.uid()?;
    println!("default output uid: {output_uid:?}");
    let uuid = cf::Uuid::new().to_cf_string();
    let dict = cf::DictionaryOf::with_keys_values(
        &[
            agg_keys::is_private(),
            agg_keys::tap_auto_start(),
            agg_keys::name(),
            agg_keys::main_sub_device(),
            agg_keys::uid(),
        ],
        &[
            cf::Boolean::value_true().as_type_ref(),
            cf::Boolean::value_true(),
            cf::str!(c"booth-tap-spike"),
            &output_uid,
            &uuid,
        ],
    );
    let mut agg = ca::AggregateDevice::with_desc(&dict)?;
    println!("aggregate device created");
    // The output device is the aggregate's clock source; without a sub-device
    // AudioDeviceStart fails with 'nope' (illegal operation).
    let subs = cf::ArrayOf::<cf::String>::from_slice(&[output_uid.as_ref()]);
    agg.set_full_sub_device_list(subs)?;
    println!("sub device list set");
    let taps = cf::ArrayOf::<cf::String>::from_slice(&[tap_uid.as_ref()]);
    agg.set_tap_list(&taps)?;
    println!("tap list set");

    // 3. IOProc + start, afplay supplies a known signal.
    let proc_id = agg.create_io_proc_id(io_proc, None)?;
    println!("io proc created");
    let started = ca::device_start(agg, Some(proc_id))?;
    println!("device started, capturing 6s…");
    let mut player = std::process::Command::new("afplay")
        .arg("/tmp/booth_out2.wav")
        .spawn()
        .expect("spawn afplay");

    std::thread::sleep(std::time::Duration::from_secs(6));
    started.stop()?;
    let _ = player.kill();

    // 4. Analyze.
    let samples = CAPTURED.lock().unwrap();
    let secs = samples.len() as f64 / rate as f64;
    let rms = (samples.iter().map(|s| (*s as f64) * (*s as f64)).sum::<f64>()
        / samples.len().max(1) as f64)
        .sqrt();
    let peak = samples.iter().fold(0f32, |m, s| m.max(s.abs()));
    println!(
        "captured {} samples ({secs:.2}s @ {rate} Hz), rms={rms:.4}, peak={peak:.4}",
        samples.len()
    );
    write_wav_i16("/tmp/tap_capture.wav", &samples, rate);
    println!("wrote /tmp/tap_capture.wav");
    if rms < 1e-4 {
        println!("WARNING: capture is (near) silence — permission or routing issue?");
    }
    Ok(())
}
