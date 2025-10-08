#!/usr/bin/env python3
"""Debug audio capture to verify BlackHole is working"""
import time

import numpy as np
import sounddevice as sd

print("=" * 60)
print("Audio Device Debug")
print("=" * 60)

# List all audio devices
print("\nAvailable audio devices:")
print(sd.query_devices())

print("\n" + "=" * 60)
print("Testing audio capture for 5 seconds...")
print("Please play some audio (YouTube, music, etc.)")
print("=" * 60)

# Test capture
duration = 5  # seconds
sample_rate = 16000
channels = 1

audio_data = []


def callback(indata, frames, time_info, status):
    if status:
        print(f"Status: {status}")
    # Calculate volume level
    volume = np.abs(indata).mean()
    if volume > 0.001:  # If we detect audio
        print(f"📊 Audio detected! Volume: {volume:.4f}")
    audio_data.append(indata.copy())


try:
    with sd.InputStream(
        samplerate=sample_rate, channels=channels, dtype=np.int16, callback=callback
    ):
        print("\n🎤 Recording from default input device...")
        print(f"Sample rate: {sample_rate}Hz, Channels: {channels}")
        print(f"Duration: {duration} seconds\n")
        time.sleep(duration)

    print("\n" + "=" * 60)
    if audio_data:
        total_audio = np.concatenate(audio_data)
        max_volume = np.abs(total_audio).max()
        avg_volume = np.abs(total_audio).mean()

        print(f"✅ Captured {len(total_audio)} samples")
        print(f"📊 Max volume: {max_volume}")
        print(f"📊 Average volume: {avg_volume}")

        if max_volume > 100:
            print("✅ Audio capture working! Volume detected.")
        else:
            print("⚠️  Very low volume. Check:")
            print("   1. System Preferences > Sound > Input = BlackHole")
            print("   2. System Preferences > Sound > Output = Multi-Output Device")
            print("   3. Playing audio from another app")
    else:
        print("❌ No audio data captured")

except Exception as e:
    print(f"❌ Error: {e}")
    print("\nPlease ensure:")
    print("1. BlackHole is installed")
    print("2. System Preferences > Sound > Input is set to BlackHole")

print("=" * 60)
