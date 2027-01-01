from __future__ import annotations

import io
import shutil
import threading
import time
import wave
from pathlib import Path
from typing import Any, Callable

import httpx

from .config import ConfigManager, configure_portable_env

WHISPER_MODEL_NAME = "base.en"
WHISPER_INITIAL_PROMPT = (
    "SideKick voice commands: open YouTube, Instagram, Messenger, WhatsApp, Spotify, "
    "set an alarm for 7:30 PM, set a timer for 5 minutes, text someone on Messenger, remind me."
)


def _purge_corrupted_whisper_cache(hub_dir: Path, force: bool = False) -> bool:
    """Remove faster-whisper cache if resolved snapshot files are missing or 0-byte."""
    model_dir = hub_dir / f"models--Systran--faster-whisper-{WHISPER_MODEL_NAME}"
    if not model_dir.exists():
        return False
    corrupted = force
    if not corrupted:
        for req_name in ("config.json", "model.bin", "tokenizer.json", "vocabulary.txt"):
            for p in model_dir.rglob(req_name):
                try:
                    target = p.resolve(strict=True)
                    if target.stat().st_size == 0:
                        corrupted = True
                        break
                except OSError:
                    corrupted = True
                    break
            if corrupted:
                break
    if corrupted:
        shutil.rmtree(model_dir, ignore_errors=True)
        return True
    return False


class VoiceRecorder:
    """Windows microphone recorder + preloaded faster-whisper (base.en) STT with auto-stop silence detection."""

    SAMPLE_RATE = 16000
    CHANNELS = 1
    CALIBRATION_S = 0.35
    SILENCE_STOP_S = 1.25
    NO_SPEECH_TIMEOUT_S = 7.0
    MAX_DURATION_S = 20.0

    def __init__(self, config: ConfigManager) -> None:
        self.config = config
        self._lock = threading.Lock()
        self._load_lock = threading.Lock()
        self._stream: Any = None
        self._frames: list[Any] = []
        self._recording = False
        self._transcribing = False
        self._cancelled = False
        self._whisper_model: Any = None
        self._whisper_device = "cpu"
        self._whisper_error: str | None = None
        self._on_event: Callable[[str, dict[str, Any]], None] | None = None
        self._monitor_thread: threading.Thread | None = None
        self._start_ts = 0.0
        self._last_speech_ts = 0.0
        self._speech_detected = False
        self._noise_floor = 0.012
        self._ambient_samples: list[float] = []
        self._wake_running = False
        self._wake_thread: threading.Thread | None = None
        self._on_wake: Callable[[], None] | None = None
        self._wake_cooldown_until = 0.0

    def set_event_callback(self, cb: Callable[[str, dict[str, Any]], None] | None) -> None:
        self._on_event = cb

    def _emit(self, event_type: str, payload: dict[str, Any]) -> None:
        cb = self._on_event
        if cb is None:
            return
        try:
            cb(event_type, payload)
        except Exception:
            pass

    def preload(self) -> None:
        """Warm up faster-whisper model in the background so first mic click is instant."""
        try:
            self._load_whisper()
        except Exception as exc:
            self._whisper_error = str(exc)

    def get_status(self) -> dict[str, Any]:
        mic_ok = False
        mic_name = "Unavailable"
        error: str | None = None
        try:
            import sounddevice as sd

            default_in = sd.query_devices(kind="input")
            mic_ok = True
            mic_name = str(default_in.get("name", "Default Microphone"))
        except Exception as exc:
            error = str(exc)

        whisper_available = False
        try:
            import faster_whisper  # noqa: F401

            whisper_available = True
        except Exception:
            whisper_available = False

        return {
            "recording": self._recording,
            "transcribing": self._transcribing,
            "wake_word_enabled": self._wake_running,
            "microphone_available": mic_ok,
            "microphone_name": mic_name,
            "faster_whisper_installed": whisper_available,
            "whisper_model": WHISPER_MODEL_NAME,
            "whisper_loaded": self._whisper_model is not None,
            "whisper_device": self._whisper_device,
            "groq_fallback_ready": bool(self.config.get_secret("cloud2_api_key")),
            "error": error or self._whisper_error,
        }

    def start_recording(self, auto_stop: bool = True) -> dict[str, Any]:
        with self._lock:
            if self._recording:
                return {"ok": True, "recording": True}
            if self._transcribing:
                return {"ok": False, "error": "Still transcribing previous audio."}
            try:
                import numpy as np
                import sounddevice as sd
            except Exception as exc:
                return {"ok": False, "error": f"sounddevice not available: {exc}"}

            self._frames = []
            self._cancelled = False
            self._start_ts = time.monotonic()
            self._last_speech_ts = self._start_ts
            self._speech_detected = False
            self._noise_floor = 0.012
            self._ambient_samples = []

            def callback(indata: Any, _frames_count: int, _time_info: Any, _status: Any) -> None:
                chunk = indata.copy()
                self._frames.append(chunk)
                try:
                    rms = float(np.sqrt(np.mean(np.square(chunk))))
                except Exception:
                    return
                now = time.monotonic()
                elapsed = now - self._start_ts
                if elapsed <= self.CALIBRATION_S:
                    self._ambient_samples.append(rms)
                    avg = sum(self._ambient_samples) / len(self._ambient_samples)
                    self._noise_floor = max(0.010, avg * 2.2)
                else:
                    threshold = max(0.016, self._noise_floor)
                    if rms > threshold:
                        self._speech_detected = True
                        self._last_speech_ts = now

            try:
                self._stream = sd.InputStream(
                    samplerate=self.SAMPLE_RATE,
                    channels=self.CHANNELS,
                    dtype="float32",
                    callback=callback,
                )
                self._stream.start()
                self._recording = True
            except Exception as exc:
                self._stream = None
                self._recording = False
                return {
                    "ok": False,
                    "error": f"Could not open microphone: {exc}. Check Windows Privacy → Microphone permissions.",
                }

        self._emit("voice_state", {"state": "listening"})

        if auto_stop:
            t = threading.Thread(target=self._auto_stop_monitor, daemon=True)
            self._monitor_thread = t
            t.start()

        return {"ok": True, "recording": True, "auto_stop": auto_stop}

    def _auto_stop_monitor(self) -> None:
        while True:
            time.sleep(0.08)
            with self._lock:
                if not self._recording or self._cancelled:
                    return
                now = time.monotonic()
                elapsed = now - self._start_ts
                speech_done = self._speech_detected and (now - self._last_speech_ts >= self.SILENCE_STOP_S)
                no_speech = (not self._speech_detected) and (elapsed >= self.NO_SPEECH_TIMEOUT_S)
                hit_cap = elapsed >= self.MAX_DURATION_S

            if speech_done or hit_cap:
                self._finish_and_emit()
                return
            if no_speech:
                self._abort_no_speech()
                return

    def _abort_no_speech(self) -> None:
        with self._lock:
            if not self._recording:
                return
            stream = self._stream
            self._stream = None
            self._recording = False
            self._frames = []
        if stream is not None:
            try:
                stream.stop()
                stream.close()
            except Exception:
                pass
        if not self._cancelled:
            self._emit("voice_result", {"ok": False, "error": "No speech detected — try speaking closer to the mic."})
            self._emit("voice_state", {"state": "idle"})

    def _finish_and_emit(self) -> None:
        self._emit("voice_state", {"state": "transcribing"})
        result = self.stop_and_transcribe()
        if not self._cancelled:
            self._emit("voice_result", result)
            self._emit("voice_state", {"state": "idle"})

    def _load_whisper(self) -> Any:
        if self._whisper_model is not None:
            return self._whisper_model
        with self._load_lock:
            if self._whisper_model is not None:
                return self._whisper_model
            configure_portable_env(self.config.data_dir)
            hub_dir = self.config.data_dir / "cache" / "huggingface" / "hub"
            hub_dir.mkdir(parents=True, exist_ok=True)
            _purge_corrupted_whisper_cache(hub_dir)
            from faster_whisper import WhisperModel

            def _try_load() -> Any:
                m = WhisperModel(
                    WHISPER_MODEL_NAME,
                    device="cpu",
                    compute_type="int8",
                    cpu_threads=4,
                    download_root=str(hub_dir),
                )
                self._whisper_device = "cpu"
                return m

            try:
                model = _try_load()
            except Exception as exc:
                msg = str(exc).lower()
                if "json.exception" in msg or "unable to open file" in msg or "unexpected end of input" in msg:
                    _purge_corrupted_whisper_cache(hub_dir, force=True)
                    model = _try_load()
                else:
                    raise

            self._whisper_model = model
            self._whisper_error = None
            return model

    def _transcribe_groq(self, pcm_wav_bytes: bytes) -> str | None:
        api_key = self.config.get_secret("cloud2_api_key")
        if not api_key:
            return None
        endpoint = str(self.config.data.get("cloud2_endpoint", "https://api.groq.com/openai/v1")).rstrip("/")
        if "groq.com" not in endpoint:
            return None
        try:
            files = {"file": ("speech.wav", pcm_wav_bytes, "audio/wav")}
            data = {"model": "whisper-large-v3-turbo", "language": "en"}
            resp = httpx.post(
                f"{endpoint}/audio/transcriptions",
                headers={"Authorization": f"Bearer {api_key}"},
                files=files,
                data=data,
                timeout=20.0,
            )
            if resp.status_code == 200:
                return str(resp.json().get("text") or "").strip()
        except Exception:
            return None
        return None

    def cancel_recording(self) -> bool:
        """Immediately abort an active microphone recording without transcribing or emitting results."""
        with self._lock:
            was_active = self._recording or self._stream is not None or self._transcribing
            self._cancelled = True
            stream = self._stream
            self._stream = None
            self._recording = False
            self._frames = []
        if stream is not None:
            try:
                stream.stop()
                stream.close()
            except Exception:
                pass
        self._emit("voice_state", {"state": "idle"})
        return was_active

    def _transcribe_audio(self, audio: Any) -> dict[str, Any]:
        import numpy as np

        if self._cancelled:
            return {"ok": False, "error": "Cancelled."}

        # Gentle peak normalization so quiet laptop mics transcribe cleanly.
        peak = float(np.max(np.abs(audio))) if audio.size > 0 else 0.0
        if 0.005 < peak < 0.5:
            audio = np.clip(audio * (0.85 / peak), -1.0, 1.0).astype(np.float32)

        # Encode WAV in memory for Groq fallback.
        pcm16 = (np.clip(audio, -1.0, 1.0) * 32767.0).astype(np.int16)
        wav_buf = io.BytesIO()
        with wave.open(wav_buf, "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(self.SAMPLE_RATE)
            wf.writeframes(pcm16.tobytes())
        wav_bytes = wav_buf.getvalue()

        # Primary: Local faster-whisper base.en ($0)
        try:
            model = self._load_whisper()
            if self._cancelled:
                return {"ok": False, "error": "Cancelled."}
            try:
                segments, _info = model.transcribe(
                    audio,
                    beam_size=2,
                    vad_filter=True,
                    condition_on_previous_text=False,
                    initial_prompt=WHISPER_INITIAL_PROMPT,
                )
                transcript = " ".join(seg.text.strip() for seg in segments if seg.text.strip()).strip()
            except Exception:
                segments, _info = model.transcribe(
                    audio,
                    beam_size=2,
                    vad_filter=False,
                    condition_on_previous_text=False,
                    initial_prompt=WHISPER_INITIAL_PROMPT,
                )
                transcript = " ".join(seg.text.strip() for seg in segments if seg.text.strip()).strip()

            if transcript:
                return {
                    "ok": True,
                    "transcript": transcript,
                    "engine": f"faster-whisper {WHISPER_MODEL_NAME} ({self._whisper_device})",
                }
            return {
                "ok": False,
                "error": "Heard silence — speak closer to the mic and try again.",
            }
        except Exception as exc:
            self._whisper_error = str(exc)

        if self._cancelled:
            return {"ok": False, "error": "Cancelled."}

        # Fallback: Groq free Whisper endpoint if key is saved
        groq_text = self._transcribe_groq(wav_bytes)
        if groq_text:
            return {"ok": True, "transcript": groq_text, "engine": "groq-whisper"}

        return {
            "ok": False,
            "error": self._whisper_error or "Could not transcribe speech. Try speaking clearly or configure a Groq key.",
        }

    def stop_and_transcribe(self) -> dict[str, Any]:
        with self._lock:
            if not self._recording or self._stream is None:
                return {"ok": False, "error": "Not currently recording."}
            stream = self._stream
            self._stream = None
            self._recording = False
            self._transcribing = True
            frames = list(self._frames)
            self._frames = []

        try:
            stream.stop()
            stream.close()
        except Exception:
            pass

        try:
            if not frames:
                return {"ok": False, "error": "No audio captured. Speak louder and try again."}

            import numpy as np

            audio = np.concatenate(frames, axis=0).flatten().astype(np.float32)
            if audio.size < self.SAMPLE_RATE // 4:
                return {"ok": False, "error": "Recording too short — speak a short command and try again."}

            return self._transcribe_audio(audio)
        finally:
            with self._lock:
                self._transcribing = False

    # --- Optional Hands-Free Wake Word ("Hey SideKick") ---
    def start_wake_word(self, on_detected: Callable[[], None]) -> bool:
        """Listen passively with zero Whisper CPU during silence; fires on_detected on 'hey sidekick'."""
        self._on_wake = on_detected
        if self._wake_running:
            return True
        try:
            import numpy as np  # noqa: F401
            import sounddevice as sd  # noqa: F401
        except Exception:
            return False
        self._wake_running = True
        t = threading.Thread(target=self._wake_loop, daemon=True)
        self._wake_thread = t
        t.start()
        return True

    def stop_wake_word(self) -> None:
        self._wake_running = False

    def check_wake_wav(self, wav_bytes: bytes) -> dict[str, Any]:
        """Silently verify a short 16kHz PCM WAV from Android AudioRecord for 'hey sidekick'."""
        if not wav_bytes:
            return {"ok": False, "matched": False, "command": "", "transcript": ""}
        try:
            import numpy as np

            with wave.open(io.BytesIO(wav_bytes), "rb") as wf:
                raw = wf.readframes(wf.getnframes())
                if not raw:
                    return {"ok": True, "matched": False, "command": "", "transcript": ""}
                audio = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
            if audio.size < int(self.SAMPLE_RATE * 0.35):
                return {"ok": True, "matched": False, "command": "", "transcript": ""}
            peak = float(np.max(np.abs(audio)))
            if 0.005 < peak < 0.5:
                audio = np.clip(audio * (0.85 / peak), -1.0, 1.0).astype(np.float32)
            model = self._load_whisper()
            segments, _ = model.transcribe(
                audio,
                beam_size=1,
                vad_filter=True,
                condition_on_previous_text=False,
                initial_prompt="Hey SideKick, SideKick",
            )
            heard = " ".join(s.text.strip() for s in segments if s.text.strip()).strip()
            low = heard.lower()
            for phrase in ("hey sidekick", "hey side kick", "sidekick", "side kick"):
                if phrase in low:
                    idx = low.index(phrase) + len(phrase)
                    remainder = heard[idx:].strip(" ,.:;!?")
                    return {
                        "ok": True,
                        "matched": True,
                        "command": remainder,
                        "transcript": heard,
                    }
            return {"ok": True, "matched": False, "command": "", "transcript": heard}
        except Exception as exc:
            return {"ok": False, "matched": False, "command": "", "transcript": "", "error": str(exc)}

    def _wake_loop(self) -> None:
        import numpy as np
        import sounddevice as sd

        chunk_samples = int(self.SAMPLE_RATE * 0.25)
        max_burst_chunks = 7  # ~1.75s max wake utterance
        energy_threshold = 0.022

        while self._wake_running:
            if self._recording or self._transcribing or time.monotonic() < self._wake_cooldown_until:
                time.sleep(0.25)
                continue
            try:
                with sd.InputStream(samplerate=self.SAMPLE_RATE, channels=1, dtype="float32", blocksize=chunk_samples) as st:
                    burst: list[Any] = []
                    silent_after = 0
                    while self._wake_running and not self._recording and not self._transcribing:
                        data, _overflow = st.read(chunk_samples)
                        rms = float(np.sqrt(np.mean(np.square(data))))
                        if not burst:
                            if rms < energy_threshold:
                                continue
                            burst.append(data.copy())
                        else:
                            burst.append(data.copy())
                            if rms < energy_threshold * 0.7:
                                silent_after += 1
                            else:
                                silent_after = 0
                            if silent_after >= 2 or len(burst) >= max_burst_chunks:
                                break
                if not burst or not self._wake_running or self._recording or self._transcribing:
                    continue
                audio = np.concatenate(burst, axis=0).flatten().astype(np.float32)
                if audio.size < int(self.SAMPLE_RATE * 0.45):
                    continue
                model = self._load_whisper()
                segments, _ = model.transcribe(
                    audio,
                    beam_size=1,
                    vad_filter=True,
                    condition_on_previous_text=False,
                    initial_prompt="Hey SideKick, SideKick",
                )
                heard = " ".join(s.text.strip() for s in segments if s.text.strip()).lower()
                if any(p in heard for p in ("hey sidekick", "hey side kick", "sidekick", "side kick")):
                    self._wake_cooldown_until = time.monotonic() + 4.0
                    cb = self._on_wake
                    if cb is not None:
                        try:
                            cb()
                        except Exception:
                            pass
            except Exception:
                time.sleep(0.8)
