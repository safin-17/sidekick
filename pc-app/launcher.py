from __future__ import annotations

import os
import sys
from pathlib import Path


def _resolve_portable_data_dir() -> Path:
    override = os.environ.get("SIDEKICK_DATA_DIR")
    if override:
        base = Path(override)
    elif getattr(sys, "frozen", False):
        exe_dir = Path(sys.executable).resolve().parent
        base = (exe_dir.parent / "data") if exe_dir.name.lower() == "sidekick-app" else (exe_dir / "data")
    else:
        base = Path(__file__).resolve().parent.parent / "data"
    base.mkdir(parents=True, exist_ok=True)
    return base


def _bootstrap_portable_env() -> Path:
    data_dir = _resolve_portable_data_dir()
    hf_dir = data_dir / "cache" / "huggingface"
    wv_dir = data_dir / "webview2"
    for p in (hf_dir, hf_dir / "hub", wv_dir, data_dir / "models"):
        p.mkdir(parents=True, exist_ok=True)
    os.environ.setdefault("HF_HOME", str(hf_dir))
    os.environ.setdefault("HUGGINGFACE_HUB_CACHE", str(hf_dir / "hub"))
    os.environ.setdefault("XDG_CACHE_HOME", str(data_dir / "cache"))
    os.environ.setdefault("WEBVIEW2_USER_DATA_FOLDER", str(wv_dir))

    tools_ollama = Path(r"D:\antigravityprojects\tools\Ollama")
    ollama_models = (tools_ollama / "models") if tools_ollama.exists() else (data_dir / "ollama-models")
    ollama_models.mkdir(parents=True, exist_ok=True)
    os.environ.setdefault("OLLAMA_MODELS", str(ollama_models))
    return data_dir


def _ensure_safe_stdio(log_dir: Path) -> None:
    """In PyInstaller console=False builds, stdout/stderr are None and break uvicorn logging."""
    if sys.stdout is not None and sys.stderr is not None:
        return
    try:
        log_dir.mkdir(parents=True, exist_ok=True)
        stream = open(log_dir / "sidekick.log", "a", encoding="utf-8", buffering=1)
    except Exception:
        stream = open(os.devnull, "w", encoding="utf-8")

    if sys.stdout is None:
        sys.stdout = stream
    if sys.stderr is None:
        sys.stderr = stream


_DATA_DIR = _bootstrap_portable_env()
_ensure_safe_stdio(_DATA_DIR)

from backend.desktop import main  # noqa: E402

if __name__ == "__main__":
    main()
