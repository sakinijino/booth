fn main() {
    // TCC's system-audio-recording prompt requires NSAudioCaptureUsageDescription;
    // for a plain CLI binary it must be embedded as an __info_plist section.
    println!(
        "cargo:rustc-link-arg-bins=-Wl,-sectcreate,__TEXT,__info_plist,{}/Info.plist",
        std::env::var("CARGO_MANIFEST_DIR").unwrap()
    );
    println!("cargo:rerun-if-changed=Info.plist");
}
