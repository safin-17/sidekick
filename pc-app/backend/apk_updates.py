from __future__ import annotations

import hashlib
import json
import os
import sys
from pathlib import Path
from typing import Any


def get_release_dir() -> Path:
    override = os.environ.get("SIDEKICK_RELEASE_DIR")
    if override:
        return Path(override)
    if getattr(sys, "frozen", False):
        exe_dir = Path(sys.executable).resolve().parent
        return exe_dir.parent if exe_dir.name.lower() == "sidekick-app" else exe_dir
    return Path(__file__).resolve().parents[2]


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def get_latest_apk_path() -> Path | None:
    rel_dir = get_release_dir()
    meta_path = rel_dir / "SideKick-update.json"
    if meta_path.exists():
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8-sig"))
            filename = str(meta.get("filename") or "")
            if filename:
                candidate = rel_dir / filename
                if candidate.exists() and candidate.is_file():
                    return candidate
        except Exception:
            pass

    apks = sorted(rel_dir.glob("SideKick-v*.apk"), key=lambda p: p.stat().st_mtime, reverse=True)
    return apks[0] if apks else None


def get_latest_apk_info() -> dict[str, Any]:
    rel_dir = get_release_dir()
    meta_path = rel_dir / "SideKick-update.json"
    apk_path = get_latest_apk_path()
    if apk_path is None or not apk_path.exists():
        return {"available": False}

    meta: dict[str, Any] = {}
    if meta_path.exists():
        try:
            loaded = json.loads(meta_path.read_text(encoding="utf-8-sig"))
            if isinstance(loaded, dict):
                meta = loaded
        except Exception:
            pass

    return {
        "available": True,
        "version_code": int(meta.get("version_code", 1)),
        "version_name": str(meta.get("version_name", "1.0.0")),
        "filename": apk_path.name,
        "size_bytes": apk_path.stat().st_size,
        "sha256": str(meta.get("sha256") or _sha256_file(apk_path)),
        "notes": str(meta.get("notes") or "SideKick Android update ready over LAN."),
        "download_path": "/api/apk/download",
    }
