from __future__ import annotations

import threading
from pathlib import Path
from typing import Any

import httpx

from .config import get_app_data_dir

MODEL_CATALOG: list[dict[str, Any]] = [
    {
        "id": "qwen25-0.5b",
        "name": "Qwen 2.5 0.5B Instruct",
        "filename": "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        "size_label": "~550 MB",
        "ram_hint": "4 GB+ RAM",
        "url": "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
    },
    {
        "id": "qwen25-1.5b",
        "name": "Qwen 2.5 1.5B Instruct",
        "filename": "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        "size_label": "~1.6 GB",
        "ram_hint": "6 GB+ RAM",
        "url": "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
    },
]

_STATE_LOCK = threading.Lock()
_DOWNLOAD_STATE: dict[str, dict[str, Any]] = {}


def get_models_dir() -> Path:
    d = get_app_data_dir() / "models"
    d.mkdir(parents=True, exist_ok=True)
    return d


def get_cached_model_path(filename: str) -> Path | None:
    safe_name = Path(filename).name
    candidate = get_models_dir() / safe_name
    return candidate if candidate.exists() and candidate.is_file() else None


def list_catalog() -> list[dict[str, Any]]:
    models_dir = get_models_dir()
    out: list[dict[str, Any]] = []
    with _STATE_LOCK:
        for item in MODEL_CATALOG:
            path = models_dir / item["filename"]
            st = _DOWNLOAD_STATE.get(item["id"], {})
            out.append(
                {
                    **item,
                    "cached_on_pc": path.exists() and path.is_file(),
                    "cached_bytes": path.stat().st_size if path.exists() else 0,
                    "downloading": bool(st.get("downloading", False)),
                    "progress": float(st.get("progress", 0.0)),
                    "label": str(st.get("label", "")),
                    "error": st.get("error"),
                }
            )
    return out


def start_pc_cache_download(model_id: str) -> dict[str, Any]:
    spec = next((m for m in MODEL_CATALOG if m["id"] == model_id), None)
    if spec is None:
        return {"ok": False, "error": "Unknown model id"}

    with _STATE_LOCK:
        cur = _DOWNLOAD_STATE.get(model_id, {})
        if cur.get("downloading"):
            return {"ok": True, "already_running": True}
        _DOWNLOAD_STATE[model_id] = {"downloading": True, "progress": 0.0, "label": "Starting...", "error": None}

    def _worker() -> None:
        dest = get_models_dir() / spec["filename"]
        part = get_models_dir() / f"{spec['filename']}.part"
        try:
            with httpx.stream("GET", spec["url"], follow_redirects=True, timeout=180.0) as resp:
                resp.raise_for_status()
                total = int(resp.headers.get("content-length") or 0)
                written = 0
                with part.open("wb") as f:
                    for chunk in resp.iter_bytes(chunk_size=256 * 1024):
                        f.write(chunk)
                        written += len(chunk)
                        pct = (written / total) if total > 0 else 0.0
                        mb_done = written // (1024 * 1024)
                        mb_total = total // (1024 * 1024) if total > 0 else 0
                        lbl = f"{mb_done} / {mb_total} MB" if mb_total else f"{mb_done} MB"
                        with _STATE_LOCK:
                            _DOWNLOAD_STATE[model_id] = {"downloading": True, "progress": round(pct, 4), "label": lbl, "error": None}
            if dest.exists():
                dest.unlink()
            part.rename(dest)
            with _STATE_LOCK:
                _DOWNLOAD_STATE[model_id] = {"downloading": False, "progress": 1.0, "label": "Cached on PC — ready for fast LAN transfer", "error": None}
        except Exception as exc:
            with _STATE_LOCK:
                _DOWNLOAD_STATE[model_id] = {"downloading": False, "progress": 0.0, "label": "", "error": str(exc)}

    threading.Thread(target=_worker, daemon=True).start()
    return {"ok": True, "started": True}
