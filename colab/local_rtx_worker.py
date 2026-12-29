# ==============================================================================
# EUPHONY AI STEM WORKER (LOCAL WINDOWS RTX GPU -> CLOUDINARY / SUPABASE)
# ==============================================================================
# Runs locally on your NVIDIA RTX 2050 (or CPU fallback) instead of waiting on
# Google Colab T4 queues. Polls Supabase for songs with `needs_stems: true`,
# separates 4 stems (Vocals, Drums, Bass, Other) via Demucs, encodes 192kbps MP3s
# via bundled ffmpeg, uploads to Cloudinary (+ mirror), and updates Supabase.
# ==============================================================================

import os
import shutil
import subprocess
import tempfile
import time

import imageio_ffmpeg
import numpy as np
import requests
import torch
from demucs.apply import apply_model
from demucs.pretrained import get_model
from supabase import Client, create_client

# --- Configuration ---
SUPABASE_URL = os.environ.get("EUPHONY_SUPABASE_URL", "https://gbkaflawosewcrmjkmrt.supabase.co")
SUPABASE_KEY = os.environ.get("EUPHONY_SUPABASE_KEY", "sb_publishable_6XDSsjzOs-pig92lW5wvJQ_BYFEzikN")

CLOUDINARY_CLOUD_NAME = "cpsimhz1"
CLOUDINARY_PRESET = "app_songs"
CLOUDINARY_UPLOAD_URL = f"https://api.cloudinary.com/v1_1/{CLOUDINARY_CLOUD_NAME}/auto/upload"

MIRROR_CLOUD_NAME = "skqqgkpt"
MIRROR_UPLOAD_URL = f"https://api.cloudinary.com/v1_1/{MIRROR_CLOUD_NAME}/auto/upload"

FFMPEG_EXE = imageio_ffmpeg.get_ffmpeg_exe()
supabase: Client = create_client(SUPABASE_URL, SUPABASE_KEY)

print("⏳ Loading Demucs (htdemucs) AI Model...")
if torch.cuda.is_available():
    device = "cuda"
    gpu_name = torch.cuda.get_device_name(0)
    print(f"🚀 Using NVIDIA GPU: {gpu_name}")
else:
    device = "cpu"
    print("⚠️ CUDA GPU not detected; running on CPU.")

model = get_model("htdemucs")
model.to(device)
model.eval()
SAMPLE_RATE = int(getattr(model, "samplerate", 44100))
print(f"✅ Demucs model ready on {device.upper()} (sample rate: {SAMPLE_RATE} Hz)!")


def decode_audio_to_tensor(input_path: str) -> torch.Tensor:
    """Decodes any audio file to float32 stereo [2, samples] tensor using bundled ffmpeg."""
    cmd = [
        FFMPEG_EXE,
        "-y",
        "-v",
        "error",
        "-i",
        input_path,
        "-ar",
        str(SAMPLE_RATE),
        "-ac",
        "2",
        "-f",
        "f32le",
        "pipe:1",
    ]
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
    if proc.returncode != 0 or not proc.stdout:
        err = proc.stderr.decode("utf-8", errors="ignore").strip()
        raise RuntimeError(f"FFmpeg decode failed: {err or proc.returncode}")

    audio = np.frombuffer(proc.stdout, dtype=np.float32)
    samples = len(audio) // 2
    audio = audio[: samples * 2].reshape(samples, 2).T.copy()
    return torch.from_numpy(audio)


def encode_tensor_to_mp3(tensor: torch.Tensor, output_path: str, bitrate: str = "192k") -> None:
    """Encodes [2, samples] float32 tensor directly to MP3 using bundled ffmpeg."""
    pcm = tensor.detach().cpu().clamp(-1.0, 1.0).numpy().T.astype(np.float32).tobytes()
    cmd = [
        FFMPEG_EXE,
        "-y",
        "-v",
        "error",
        "-f",
        "f32le",
        "-ar",
        str(SAMPLE_RATE),
        "-ac",
        "2",
        "-i",
        "pipe:0",
        "-codec:a",
        "libmp3lame",
        "-b:a",
        bitrate,
        output_path,
    ]
    proc = subprocess.run(cmd, input=pcm, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
    if proc.returncode != 0 or not os.path.exists(output_path) or os.path.getsize(output_path) == 0:
        err = proc.stderr.decode("utf-8", errors="ignore").strip()
        raise RuntimeError(f"FFmpeg MP3 encode failed: {err or proc.returncode}")


def upload_stem_to_cloudinary(file_path: str, filename: str) -> str:
    """Uploads stem to primary Cloudinary (cpsimhz1) and mirrors to secondary (skqqgkpt)."""
    mime = "audio/mpeg" if filename.endswith(".mp3") else "audio/wav"
    with open(file_path, "rb") as f:
        res = requests.post(
            CLOUDINARY_UPLOAD_URL,
            data={"upload_preset": CLOUDINARY_PRESET},
            files={"file": (filename, f, mime)},
            timeout=120,
        )
    if res.status_code != 200:
        raise RuntimeError(f"Cloudinary upload failed ({res.status_code}): {res.text}")
    primary_url = res.json()["secure_url"]

    try:
        with open(file_path, "rb") as f2:
            requests.post(
                MIRROR_UPLOAD_URL,
                data={"upload_preset": CLOUDINARY_PRESET},
                files={"file": (filename, f2, mime)},
                timeout=30,
            )
        print(f"      ☁️ Mirrored {filename} to {MIRROR_CLOUD_NAME}")
    except Exception as e:
        print(f"      ⚠️ Mirror upload skipped: {e}")

    return primary_url


def process_song(song: dict) -> None:
    song_id = song["id"]
    title = song.get("title", "Unknown")
    audio_url = song.get("url")
    started_at = time.time()

    print(f"\n🎵 [Processing] '{title}' (ID: {song_id})")
    temp_dir = tempfile.mkdtemp(prefix="euphony_stems_")
    input_path = os.path.join(temp_dir, f"{song_id}_input.audio")

    try:
        print("   ⬇️ Downloading audio from CDN...")
        with requests.get(audio_url, stream=True, timeout=60) as dl:
            if dl.status_code != 200:
                raise RuntimeError(f"Audio download failed: HTTP {dl.status_code}")
            with open(input_path, "wb") as f:
                for chunk in dl.iter_content(chunk_size=1024 * 1024):
                    if chunk:
                        f.write(chunk)

        print("   🧠 Isolating stems with Demucs (Vocals, Drums, Bass, Other)...")
        wav = decode_audio_to_tensor(input_path)

        # Keep full wav on CPU and stream 6.5s chunks through GPU (prevents 4GB VRAM OOM on RTX 2050)
        with torch.no_grad():
            sources = apply_model(
                model,
                wav[None],
                device=device,
                shifts=0,
                split=True,
                overlap=0.15,
                segment=6.5 if device == "cuda" else None,
                progress=True,
            )[0]

        if device == "cuda":
            torch.cuda.empty_cache()

        stem_indices = {
            "drums": 0,
            "bass": 1,
            "other": 2,
            "vocals": 3,
        }

        uploaded_urls = {}
        ts = int(time.time())
        for stem_name, idx in stem_indices.items():
            stem_filename = f"{song_id}_{stem_name}_{ts}.mp3"
            stem_path = os.path.join(temp_dir, stem_filename)
            encode_tensor_to_mp3(sources[idx], stem_path, bitrate="192k")

            print(f"   ☁️ Uploading {stem_name} ({os.path.getsize(stem_path) // 1024} KB)...")
            url = upload_stem_to_cloudinary(stem_path, stem_filename)
            uploaded_urls[f"stem_{stem_name}"] = url
            print(f"      ✅ {stem_name}: {url}")

        print("   💾 Saving stem URLs to Supabase...")
        supabase.table("songs").update(
            {
                "stem_vocals": uploaded_urls["stem_vocals"],
                "stem_drums": uploaded_urls["stem_drums"],
                "stem_bass": uploaded_urls["stem_bass"],
                "stem_other": uploaded_urls["stem_other"],
                "needs_stems": False,
            }
        ).eq("id", song_id).execute()

        elapsed = time.time() - started_at
        print(f"   🎉 Finished '{title}' in {elapsed:.1f}s on {device.upper()}!")

    except Exception as e:
        print(f"   ❌ Error processing '{title}': {e}")
        try:
            supabase.table("songs").update({"needs_stems": False}).eq("id", song_id).execute()
        except Exception:
            pass
    finally:
        if device == "cuda":
            torch.cuda.empty_cache()
        shutil.rmtree(temp_dir, ignore_errors=True)


def run_worker() -> None:
    print("\n🎧 Euphony Local RTX Stem Worker is running and polling Supabase...")
    print("👉 Click 'Generate Stems' in the app or website and this worker will process it automatically.")
    print("👉 Press Ctrl+C to stop.\n")

    while True:
        try:
            res = (
                supabase.table("songs")
                .select("id, title, url, needs_stems")
                .eq("needs_stems", True)
                .limit(1)
                .execute()
            )
            songs = res.data if res else []
            if songs:
                process_song(songs[0])
            else:
                time.sleep(3)
        except KeyboardInterrupt:
            print("\n🛑 Worker stopped.")
            break
        except Exception as e:
            print(f"⚠️ Polling loop error: {e}")
            time.sleep(5)


if __name__ == "__main__":
    run_worker()
