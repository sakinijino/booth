//! Manual check for playback.rs on a real Mac: feed a 24 kHz mono i16 WAV
//! (e.g. the output of `booth translate --decode-out`) through Player.
//!
//!     cargo run -p booth-core --example play_wav -- /tmp/booth_out.wav

#[cfg(not(target_os = "macos"))]
fn main() {
    eprintln!("play_wav is macOS-only");
}

#[cfg(target_os = "macos")]
fn main() {
    use booth_core::pipeline::PcmSink;
    use booth_core::playback::Player;

    let path = std::env::args()
        .nth(1)
        .expect("usage: play_wav <24k-mono.wav>");
    let bytes = std::fs::read(&path).expect("read wav");

    // Locate the "data" chunk; the file comes from our own encoder, so we
    // only handle canonical RIFF layout.
    let data_pos = bytes
        .windows(4)
        .position(|w| w == b"data")
        .expect("no data chunk");
    let pcm: Vec<i16> = bytes[data_pos + 8..]
        .as_chunks::<2>()
        .0
        .iter()
        .map(|c| i16::from_le_bytes([c[0], c[1]]))
        .collect();
    let secs = pcm.len() as f64 / 24_000.0;
    println!("{path}: {:.1}s @24kHz mono, playing…", secs);

    let mut player = Player::new(1.0).expect("open output device");
    // Pace pushes at real time: the ring buffer only holds 30 s and drops
    // when full, so dumping the whole clip at once would truncate it.
    for chunk in pcm.chunks(2400) {
        player.push(chunk).expect("playback failed");
        std::thread::sleep(std::time::Duration::from_millis(100));
    }
    // Let the tail drain.
    std::thread::sleep(std::time::Duration::from_millis(500));
    println!("done");
}
