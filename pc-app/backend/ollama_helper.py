from __future__ import annotations

import ctypes
import ctypes.wintypes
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
    """Pure Win32 Toolhelp32 process check — zero subprocesses, zero CMD popups."""
    if sys.platform != "win32":
        return False
    try:
        TH32CS_SNAPPROCESS = 0x00000002

        class PROCESSENTRY32W(ctypes.Structure):
            _fields_ = [
                ("dwSize", ctypes.wintypes.DWORD),
                ("cntUsage", ctypes.wintypes.DWORD),
                ("th32ProcessID", ctypes.wintypes.DWORD),
                ("th32DefaultHeapID", ctypes.c_size_t),
                ("th32ModuleID", ctypes.wintypes.DWORD),
                ("cntThreads", ctypes.wintypes.DWORD),
                ("th32ParentProcessID", ctypes.wintypes.DWORD),
                ("pcPriClassBase", ctypes.c_long),
                ("dwFlags", ctypes.wintypes.DWORD),
                ("szExeFile", ctypes.wintypes.WCHAR * 260),
            ]

        kernel32 = ctypes.windll.kernel32
        snap = kernel32.CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)
        if snap == ctypes.c_void_p(-1).value or not snap:
            return False
        try:
            entry = PROCESSENTRY32W()
            entry.dwSize = ctypes.sizeof(PROCESSENTRY32W)
            if not kernel32.Process32FirstW(snap, ctypes.byref(entry)):
                return False
            while True:
                if entry.szExeFile.lower() == "ollama.exe":
                    return True
                if not kernel32.Process32NextW(snap, ctypes.byref(entry)):
                    break
            return False
        finally:
            kernel32.CloseHandle(snap)
    except Exception:
        return False


def ensure_ollama_running(wait_s: float = 8.0) -> dict[str, Any]:
    """Ensure local Ollama server is running silently on port 11434 (CUDA RTX 4060, models on D:)."""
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
            # Skip slow ~12s Intel Iris Xe Vulkan probe so CUDA RTX 4060 comes up fast.
            env["OLLAMA_VULKAN"] = "0"
            # Keep model warm in VRAM so phone requests answer fast without reloading.
            env["OLLAMA_KEEP_ALIVE"] = "15m"

            popen_kwargs: dict[str, Any] = {
                "env": env,
                "stdin": subprocess.DEVNULL,
                "stdout": subprocess.DEVNULL,
                "stderr": subprocess.DEVNULL,
                "close_fds": True,
            }
            if sys.platform == "win32":
                si = subprocess.STARTUPINFO()
                si.dwFlags |= subprocess.STARTF_USESHOWWINDOW
                si.wShowWindow = 0  # SW_HIDE
                # NEVER combine DETACHED_PROCESS with CREATE_NO_WINDOW!
                popen_kwargs["creationflags"] = (
                    getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)
                    | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0x00000200)
                )
                popen_kwargs["startupinfo"] = si

            subprocess.Popen([str(ollama_exe), "serve"], **popen_kwargs)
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
