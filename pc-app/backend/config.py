from __future__ import annotations

import json
import os
import secrets
import socket
import sys
from pathlib import Path
from typing import Any

SERVICE_NAME = "SideKickCompanion"
TOKEN_KEY = "pairing_token"
DEFAULT_PORT = 18420


def get_bundle_root() -> Path:
    if getattr(sys, "frozen", False):
        return Path(getattr(sys, "_MEIPASS", Path(sys.executable).resolve().parent))
    return Path(__file__).resolve().parents[1]


def get_app_data_dir() -> Path:
    override = os.environ.get("SIDEKICK_DATA_DIR")
    if override:
        base = Path(override)
    elif getattr(sys, "frozen", False):
        exe_dir = Path(sys.executable).resolve().parent
        base = (exe_dir.parent / "data") if exe_dir.name.lower() == "sidekick-app" else (exe_dir / "data")
    else:
        base = Path(__file__).resolve().parents[2] / "data"
    base.mkdir(parents=True, exist_ok=True)
    return base


def configure_portable_env(data_dir: Path | None = None) -> Path:
    """Keep all SideKick caches, WebView2 storage, HuggingFace & Ollama models on D:."""
    d = data_dir or get_app_data_dir()
    hf_dir = d / "cache" / "huggingface"
    wv_dir = d / "webview2"
    models_dir = d / "models"
    for p in (d, hf_dir, hf_dir / "hub", wv_dir, models_dir):
        p.mkdir(parents=True, exist_ok=True)

    os.environ.setdefault("HF_HOME", str(hf_dir))
    os.environ.setdefault("HUGGINGFACE_HUB_CACHE", str(hf_dir / "hub"))
    os.environ.setdefault("XDG_CACHE_HOME", str(d / "cache"))
    os.environ.setdefault("WEBVIEW2_USER_DATA_FOLDER", str(wv_dir))

    tools_ollama = Path(r"D:\antigravityprojects\tools\Ollama")
    ollama_models = (tools_ollama / "models") if tools_ollama.exists() else (d / "ollama-models")
    ollama_models.mkdir(parents=True, exist_ok=True)
    os.environ.setdefault("OLLAMA_MODELS", str(ollama_models))
    return d


def get_lan_ip() -> str:
    """Return the primary active RFC1918 / LAN IPv4 address for QR pairing."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        ip = sock.getsockname()[0]
        if ip and not ip.startswith("127."):
            return ip
    except OSError:
        pass
    finally:
        sock.close()

    try:
        hostname_ip = socket.gethostbyname(socket.gethostname())
        if hostname_ip:
            return hostname_ip
    except OSError:
        pass
    return "127.0.0.1"


def _read_keyring_token() -> str | None:
    try:
        import keyring

        value = keyring.get_password(SERVICE_NAME, TOKEN_KEY)
        if value and len(value) >= 16:
            return value
    except Exception:
        return None
    return None


def _write_keyring_token(token: str) -> bool:
    try:
        import keyring

        keyring.set_password(SERVICE_NAME, TOKEN_KEY, token)
        return True
    except Exception:
        return False


class ConfigManager:
    def __init__(self, data_dir: Path | None = None) -> None:
        self.data_dir = data_dir or get_app_data_dir()
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.config_path = self.data_dir / "config.json"
        self.token_fallback_path = self.data_dir / ".pairing_token"
        self.data = self._load_config()
        self.runtime_port: int = int(self.data.get("port", DEFAULT_PORT))

    def _default_config(self) -> dict[str, Any]:
        return {
            "port": DEFAULT_PORT,
            "device_name": f"{socket.gethostname()}",
            "routing_mode": "AUTO",
            "dry_run": False,
            "hotkey": "Ctrl+Alt+Space",
            "lan_endpoint": "http://127.0.0.1:11434/v1",
            "lan_model": "llama3.2:3b",
            "cloud1_provider": "Gemini Flash-Lite",
            "cloud1_model": "gemini-3.5-flash-lite",
            "cloud2_provider": "groq",
            "cloud2_endpoint": "https://api.groq.com/openai/v1",
            "cloud2_model": "llama-3.1-8b-instant",
            "notification_toasts_enabled": True,
            "auto_otp_clipboard": True,
            "mirror_pc_notifications": True,
            "wake_word_enabled": False,
            "confirm_before_sending_messages": False,
            "notification_toast_apps": [
                "Messenger",
                "WhatsApp",
                "Instagram",
                "Messages",
                "Phone",
                "Telegram",
                "Gmail",
                "Discord",
                "Snapchat",
            ],
        }

    def _load_config(self) -> dict[str, Any]:
        defaults = self._default_config()
        if self.config_path.exists():
            try:
                loaded = json.loads(self.config_path.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    defaults.update(loaded)
                    dirty = False
                    # Auto-migrate away from port 8765 (collides with PrintLedger).
                    if int(defaults.get("port", DEFAULT_PORT)) == 8765:
                        defaults["port"] = DEFAULT_PORT
                        dirty = True
                    # Auto-migrate retired Gemini models to gemini-3.5-flash-lite.
                    if defaults.get("cloud1_model") in (
                        "gemini-2.5-flash-lite",
                        "gemini-2.5-flash",
                        "gemini-2.0-flash",
                    ):
                        defaults["cloud1_model"] = "gemini-3.5-flash-lite"
                        dirty = True
                    # Normalize legacy display string for cloud2_provider.
                    if defaults.get("cloud2_provider") == "Groq / OpenRouter":
                        defaults["cloud2_provider"] = "groq"
                        dirty = True
                    if dirty:
                        self._save_config(defaults)
            except Exception:
                pass
        else:
            self._save_config(defaults)
        return defaults

    def _save_config(self, payload: dict[str, Any]) -> None:
        self.config_path.write_text(json.dumps(payload, indent=2), encoding="utf-8")

    def update(self, updates: dict[str, Any]) -> dict[str, Any]:
        allowed = {
            "port",
            "device_name",
            "routing_mode",
            "dry_run",
            "hotkey",
            "lan_endpoint",
            "lan_model",
            "cloud1_provider",
            "cloud1_model",
            "cloud2_provider",
            "cloud2_endpoint",
            "cloud2_model",
            "notification_toasts_enabled",
            "notification_toast_apps",
            "auto_otp_clipboard",
            "mirror_pc_notifications",
            "wake_word_enabled",
            "confirm_before_sending_messages",
        }
        for key, value in updates.items():
            if key in allowed and value is not None:
                self.data[key] = value
        self._save_config(self.data)
        return dict(self.data)

    def get_pairing_token(self) -> str:
        # In test mode (SIDEKICK_DATA_DIR override), isolate token per data_dir.
        if os.environ.get("SIDEKICK_DATA_DIR") is None:
            from_kr = _read_keyring_token()
            if from_kr:
                return from_kr

        if self.token_fallback_path.exists():
            token = self.token_fallback_path.read_text(encoding="utf-8").strip()
            if len(token) >= 16:
                return token

        return self.rotate_pairing_token()

    def rotate_pairing_token(self) -> str:
        token = secrets.token_hex(32)
        if os.environ.get("SIDEKICK_DATA_DIR") is None and _write_keyring_token(token):
            # Also keep a non-shared fallback copy removed to avoid stale tokens.
            if self.token_fallback_path.exists():
                try:
                    self.token_fallback_path.unlink()
                except OSError:
                    pass
            return token

        self.token_fallback_path.write_text(token, encoding="utf-8")
        return token

    def get_secret(self, name: str) -> str:
        if os.environ.get("SIDEKICK_DATA_DIR") is None:
            try:
                import keyring

                val = keyring.get_password(SERVICE_NAME, name)
                if val:
                    return val.strip()
            except Exception:
                pass
        p = self.data_dir / f".secret_{name}"
        if p.exists():
            return p.read_text(encoding="utf-8").strip()
        return ""

    def set_secret(self, name: str, value: str) -> None:
        cleaned = value.strip()
        if os.environ.get("SIDEKICK_DATA_DIR") is None:
            try:
                import keyring

                if cleaned:
                    keyring.set_password(SERVICE_NAME, name, cleaned)
                else:
                    try:
                        keyring.delete_password(SERVICE_NAME, name)
                    except Exception:
                        pass
                p = self.data_dir / f".secret_{name}"
                if p.exists():
                    p.unlink()
                return
            except Exception:
                pass
        p = self.data_dir / f".secret_{name}"
        if cleaned:
            p.write_text(cleaned, encoding="utf-8")
        elif p.exists():
            p.unlink()

    def secrets_status(self) -> dict[str, bool]:
        return {
            "gemini_api_key_set": bool(self.get_secret("gemini_api_key")),
            "cloud2_api_key_set": bool(self.get_secret("cloud2_api_key")),
        }

    def get_db_path(self) -> Path:
        return self.data_dir / "sidekick.db"
