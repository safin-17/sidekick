from __future__ import annotations

import os
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path
from typing import Any


def is_ollama_online(timeout_s: float = 0.6) -> bool:
    try:
        with urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=timeout_s) as resp:
            return resp.status == 200
    except Exception:
        return False


def _is_ollama_process_running() -> bool:
    if sys.platform != "win32":
        return False
    try:
        res = subprocess.run(
            ["tasklist", "/FI", "IMAGENAME eq ollama.exe", "/NH"],
            capture_output=True,
            text=True,
            timeout=2,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return "ollama.exe" in (res.stdout or "").lower()
    except Exception:
        return False


def ensure_ollama_running(wait_s: float = 8.0) -> dict[str, Any]:
    """Ensure local Ollama server is running fast on port 11434 (CUDA RTX 4060, models on D:)."""
    if is_ollama_online(timeout_s=0.6):
        return {"ok": True, "started": False, "detail": "Ollama already running"}

    already_proc = _is_ollama_process_running()
    started = False

    if not already_proc:
        candidates = [
            Path(r"D:\antigravityprojects\tools\Ollama\ollama.exe"),
            Path(shutil.which("ollama") or ""),
        ]
        ollama_exe = next((p for p in candidates if str(p) and p.exists() and p.is_file()), None)
        if ollama_exe is None:
            return {"ok": False, "started": False, "detail": "Ollama binary not found"}

        try:
            ollama_home = ollama_exe.parent
            ollama_models = ollama_home / "models"
            ollama_models.mkdir(parents=True, exist_ok=True)
            env = os.environ.copy()
            env["OLLAMA_HOST"] = "0.0.0.0:11434"
            env["OLLAMA_MODELS"] = str(ollama_models)
            env["OLLAMA_HOME"] = str(ollama_home)
            # Skip slow ~12s Intel Iris Xe Vulkan probe so CUDA RTX 4060 comes up immediately.
            env["OLLAMA_VULKAN"] = "0"

            creationflags = 0
            if sys.platform == "win32":
                creationflags = (
                    getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)
                    | getattr(subprocess, "DETACHED_PROCESS", 0x00000008)
                    | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0x00000200)
                )
            subprocess.Popen(
                [str(ollama_exe), "serve"],
                env=env,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                close_fds=True,
                creationflags=creationflags,
            )
            started = True
        except Exception as exc:
            return {"ok": False, "started": False, "detail": f"Failed to start Ollama: {exc}"}

    if wait_s <= 0:
        return {
            "ok": True,
            "started": started,
            "detail": "Starting Ollama in background" if started else "Ollama already starting",
        }

    deadline = time.monotonic() + wait_s
    while time.monotonic() < deadline:
        time.sleep(0.25)
        if is_ollama_online(timeout_s=0.5):
            return {
                "ok": True,
                "started": started,
                "detail": "Ollama started and ready" if started else "Ollama ready",
            }

    return {
        "ok": False,
        "started": started,
        "detail": "Ollama launched, still warming up",
    }
