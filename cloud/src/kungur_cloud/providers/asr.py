import base64
import subprocess
import tempfile
import wave
from functools import lru_cache
from pathlib import Path

import httpx

from . import ProviderConfigurationError, check_key


class MissingWhisper(ProviderConfigurationError):
    pass


def run(*args):
    return subprocess.run(args, capture_output=True, check=True, timeout=600).stdout


SAFE = [
    "-v",
    "error",
    "-protocol_whitelist",
    "file",
    "-format_whitelist",
    "wav,ogg,mp3,mov,matroska,webm,aac,flac",
]


def normalize(src, dst):
    run(
        "ffmpeg",
        "-nostdin",
        "-y",
        *SAFE,
        "-i",
        src,
        "-vn",
        "-ac",
        "1",
        "-ar",
        "16000",
        "-c:a",
        "pcm_s16le",
        dst,
    )


def duration(path):
    return float(
        run(
            "ffprobe", *SAFE, "-show_entries", "format=duration", "-of", "csv=p=0", path
        )
    )


def join(parts, target):
    with tempfile.TemporaryDirectory() as tmp, wave.open(str(target), "wb") as out:
        out.setparams((1, 2, 16000, 0, "NONE", ""))
        for part in parts:
            path = Path(tmp) / "part.wav"
            normalize(part, path)
            with wave.open(str(path), "rb") as f:
                while data := f.readframes(65536):
                    out.writeframesraw(data)


@lru_cache(maxsize=1)
def local(model):
    try:
        from faster_whisper import WhisperModel
    except ImportError:
        raise MissingWhisper("Install kungur-cloud[local] for faster_whisper")
    return WhisperModel(model, device="cpu", compute_type="int8")


def transcribe(cfg, path):
    if cfg["provider"] != "faster_whisper":
        check_key(cfg)
    with tempfile.TemporaryDirectory() as tmp:
        wav = Path(tmp) / "audio.wav"
        normalize(path, wav)
        seconds = duration(wav)
        model = cfg["model"]
        if cfg["provider"] == "faster_whisper":
            segments, _ = local(model).transcribe(
                str(wav), language=cfg["language"] or None
            )
            return "".join(s.text for s in segments).strip(), seconds
        upload = wav
        if wav.stat().st_size > 20 * 1024**2:
            upload = wav.with_suffix(".ogg")
            run(
                "ffmpeg",
                "-nostdin",
                "-v",
                "error",
                "-i",
                wav,
                "-c:a",
                "libopus",
                "-b:a",
                "24k",
                upload,
            )
        base = cfg["base_url"].rstrip("/")
        headers = (
            {"Authorization": "Bearer " + cfg["api_key"]} if cfg["api_key"] else {}
        )
        if cfg["provider"] == "openrouter":
            fmt = upload.suffix.lstrip(".")
            body = {
                "model": model,
                "input_audio": {
                    "data": base64.b64encode(upload.read_bytes()).decode("ascii"),
                    "format": fmt,
                },
            }
            if cfg["language"]:
                body["language"] = cfg["language"]
            res = httpx.post(
                base + "/audio/transcriptions",
                headers=headers,
                json=body,
                timeout=300,
            )
        else:
            fields = {"model": model}
            if cfg["language"]:
                fields["language"] = cfg["language"]
            with upload.open("rb") as f:
                res = httpx.post(
                    base + "/audio/transcriptions",
                    headers=headers,
                    data=fields,
                    files={"file": (upload.name, f, "audio/" + upload.suffix[1:])},
                    timeout=300,
                )
        res.raise_for_status()
        return res.json()["text"].strip(), seconds


def test(cfg):
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "silence.wav"
        with wave.open(str(path), "wb") as f:
            f.setparams((1, 2, 16000, 0, "NONE", ""))
            f.writeframes(bytes(32000))
        transcribe(cfg, path)
