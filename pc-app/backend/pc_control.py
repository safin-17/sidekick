from __future__ import annotations

import ctypes
import ctypes.wintypes
import io
import os
import shutil
import subprocess
import sys
import threading
import time
import webbrowser
from pathlib import Path
from typing import Any

from .config import get_app_data_dir

# Win32 Virtual-Key codes for media & volume control
_VK_VOLUME_MUTE = 0xAD
_VK_VOLUME_DOWN = 0xAE
_VK_VOLUME_UP = 0xAF
_VK_MEDIA_NEXT = 0xB0
_VK_MEDIA_PREV = 0xB1
_VK_MEDIA_PLAY_PAUSE = 0xB3
_KEYEVENTF_KEYUP = 0x0002

_COMMON_APPS: dict[str, tuple[str, ...]] = {
    "chrome": ("chrome.exe", "chrome"),
    "google chrome": ("chrome.exe", "chrome"),
    "edge": ("msedge.exe",),
    "vscode": ("code", "code.cmd"),
    "vs code": ("code", "code.cmd"),
    "code": ("code", "code.cmd"),
    "notepad": ("notepad.exe",),
    "calc": ("calc.exe",),
    "calculator": ("calc.exe",),
    "explorer": ("explorer.exe",),
    "files": ("explorer.exe",),
    "file explorer": ("explorer.exe",),
    "terminal": ("wt.exe", "cmd.exe"),
    "windows terminal": ("wt.exe",),
    "cmd": ("cmd.exe",),
    "powershell": ("powershell.exe",),
    "paint": ("mspaint.exe",),
    "task manager": ("taskmgr.exe",),
    "settings": ("ms-settings:",),
    "spotify": ("spotify.exe",),
    "discord": ("discord.exe",),
    "steam": ("steam.exe",),
}

_COMMON_URLS: dict[str, str] = {
    "youtube": "https://www.youtube.com",
    "gmail": "https://mail.google.com",
    "instagram": "https://www.instagram.com",
    "messenger": "https://www.messenger.com",
    "whatsapp": "https://web.whatsapp.com",
    "github": "https://github.com",
    "chatgpt": "https://chatgpt.com",
    "reddit": "https://www.reddit.com",
    "twitter": "https://x.com",
    "x": "https://x.com",
}


def _tap_vk(vk: int, count: int = 1) -> None:
    if sys.platform != "win32":
        return
    user32 = ctypes.windll.user32
    for _ in range(max(1, count)):
        user32.keybd_event(vk, 0, 0, 0)
        user32.keybd_event(vk, 0, _KEYEVENTF_KEYUP, 0)


def _enable_shutdown_privilege() -> bool:
    """Grant SeShutdownPrivilege to the current process token (required by SetSuspendState on Windows 11)."""
    if sys.platform != "win32":
        return False
    try:
        TOKEN_ADJUST_PRIVILEGES = 0x0020
        TOKEN_QUERY = 0x0008
        SE_PRIVILEGE_ENABLED = 0x0002

        class LUID(ctypes.Structure):
            _fields_ = [("LowPart", ctypes.wintypes.DWORD), ("HighPart", ctypes.wintypes.LONG)]

        class LUID_AND_ATTRIBUTES(ctypes.Structure):
            _fields_ = [("Luid", LUID), ("Attributes", ctypes.wintypes.DWORD)]

        class TOKEN_PRIVILEGES(ctypes.Structure):
            _fields_ = [("PrivilegeCount", ctypes.wintypes.DWORD), ("Privileges", LUID_AND_ATTRIBUTES * 1)]

        advapi32 = ctypes.windll.advapi32
        kernel32 = ctypes.windll.kernel32
        token = ctypes.wintypes.HANDLE()
        if not advapi32.OpenProcessToken(
            kernel32.GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, ctypes.byref(token)
        ):
            return False
        try:
            luid = LUID()
            if not advapi32.LookupPrivilegeValueW(None, "SeShutdownPrivilege", ctypes.byref(luid)):
                return False
            tp = TOKEN_PRIVILEGES()
            tp.PrivilegeCount = 1
            tp.Privileges[0].Luid = luid
            tp.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED
            return bool(advapi32.AdjustTokenPrivileges(token, False, ctypes.byref(tp), 0, None, None))
        finally:
            kernel32.CloseHandle(token)
    except Exception:
        return False


def get_pc_brightness() -> int | None:
    """Read current Windows display brightness (0-100) via WMI."""
    if sys.platform != "win32":
        return None
    if os.environ.get("SIDEKICK_DATA_DIR") is not None:
        return 70
    try:
        res = subprocess.run(
            [
                "powershell",
                "-NoProfile",
                "-WindowStyle",
                "Hidden",
                "-Command",
                "(Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness | Select-Object -First 1).CurrentBrightness",
            ],
            capture_output=True,
            text=True,
            timeout=4,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        raw = (res.stdout or "").strip()
        if raw.isdigit():
            return max(0, min(100, int(raw)))
    except Exception:
        pass
    return None


def set_pc_brightness(pct: int) -> tuple[bool, int]:
    """Set Windows display brightness (0-100) via WMI WmiMonitorBrightnessMethods."""
    clamped = max(0, min(100, int(pct)))
    if sys.platform != "win32":
        return False, clamped
    if os.environ.get("SIDEKICK_DATA_DIR") is not None:
        return True, clamped
    try:
        res = subprocess.run(
            [
                "powershell",
                "-NoProfile",
                "-WindowStyle",
                "Hidden",
                "-Command",
                f"$m = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods | Select-Object -First 1; if ($m) {{ Invoke-CimMethod -InputObject $m -MethodName WmiSetBrightness -Arguments @{{ Timeout = 1; Brightness = {clamped} }} | Out-Null; Write-Output 'OK' }}",
            ],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return ("OK" in (res.stdout or "")), clamped
    except Exception:
        return False, clamped


def capture_screenshot_bytes(data_dir: Path | None = None, max_width: int = 1440) -> bytes:
    """Capture current primary desktop screen as compact JPEG bytes and cache last_screenshot.jpg."""
    from PIL import ImageGrab

    img = ImageGrab.grab().convert("RGB")
    if img.width > max_width:
        ratio = max_width / float(img.width)
        img = img.resize((max_width, int(img.height * ratio)))
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=82)
    raw = buf.getvalue()
    try:
        out_dir = data_dir or get_app_data_dir()
        out_dir.mkdir(parents=True, exist_ok=True)
        (out_dir / "last_screenshot.jpg").write_bytes(raw)
    except Exception:
        pass
    return raw


def execute_pc_control(command: str, value: int | None = None, data_dir: Path | None = None) -> dict[str, Any]:
    """Execute a Windows PC media, volume, brightness, power, screen, or screenshot action."""
    cmd = (command or "").strip().lower()
    if cmd == "media_play_pause":
        _tap_vk(_VK_MEDIA_PLAY_PAUSE)
        return {"ok": True, "command": cmd, "detail": "Toggled PC media play/pause"}
    if cmd == "media_next":
        _tap_vk(_VK_MEDIA_NEXT)
        return {"ok": True, "command": cmd, "detail": "Skipped to next track on PC"}
    if cmd == "media_prev":
        _tap_vk(_VK_MEDIA_PREV)
        return {"ok": True, "command": cmd, "detail": "Previous track on PC"}
    if cmd in ("mute", "unmute"):
        _tap_vk(_VK_VOLUME_MUTE)
        return {"ok": True, "command": cmd, "detail": "Toggled PC mute"}
    if cmd == "volume_up":
        _tap_vk(_VK_VOLUME_UP, count=3)
        return {"ok": True, "command": cmd, "detail": "Turned PC volume up"}
    if cmd == "volume_down":
        _tap_vk(_VK_VOLUME_DOWN, count=3)
        return {"ok": True, "command": cmd, "detail": "Turned PC volume down"}
    if cmd == "set_volume":
        pct = max(0, min(100, int(value if value is not None else 50)))
        if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
            _tap_vk(_VK_VOLUME_DOWN, count=50)
            if pct > 0:
                _tap_vk(_VK_VOLUME_UP, count=max(1, round(pct / 2.0)))
        return {"ok": True, "command": cmd, "value": pct, "detail": f"Set PC volume to ~{pct}%"}
    if cmd == "set_brightness":
        target = max(0, min(100, int(value if value is not None else 50)))
        ok, applied = set_pc_brightness(target)
        return {
            "ok": ok,
            "command": cmd,
            "value": applied,
            "detail": f"Set PC brightness to {applied}%" if ok else "Could not adjust brightness on this display",
        }
    if cmd == "brightness_up":
        cur = get_pc_brightness()
        target = min(100, (cur + 15) if cur is not None else 75)
        ok, applied = set_pc_brightness(target)
        return {
            "ok": ok,
            "command": cmd,
            "value": applied,
            "detail": f"Raised PC brightness to {applied}%" if ok else "Could not adjust brightness on this display",
        }
    if cmd == "brightness_down":
        cur = get_pc_brightness()
        target = max(5, (cur - 15) if cur is not None else 35)
        ok, applied = set_pc_brightness(target)
        return {
            "ok": ok,
            "command": cmd,
            "value": applied,
            "detail": f"Lowered PC brightness to {applied}%" if ok else "Could not adjust brightness on this display",
        }
    if cmd == "lock_pc":
        if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
            ctypes.windll.user32.LockWorkStation()
        return {"ok": True, "command": cmd, "detail": "Locked PC"}
    if cmd == "screen_off":
        if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
            ctypes.windll.user32.SendMessageW(0xFFFF, 0x0112, 0xF170, 2)
        return {"ok": True, "command": cmd, "detail": "Turned off PC display"}
    if cmd == "sleep_pc":
        if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
            def _do_sleep() -> None:
                time.sleep(0.35)
                _enable_shutdown_privilege()
                ok = False
                try:
                    # Hibernate=False, ForceCritical=False (better for Windows 11 S0 Modern Standby), DisableWakeEvent=False
                    ok = bool(ctypes.windll.powrprof.SetSuspendState(False, False, False))
                except Exception:
                    ok = False
                if not ok:
                    try:
                        subprocess.Popen(
                            [
                                "powershell",
                                "-NoProfile",
                                "-WindowStyle",
                                "Hidden",
                                "-Command",
                                "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.Application]::SetSuspendState('Suspend', $false, $false)",
                            ],
                            stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                        )
                    except Exception:
                        pass

            threading.Thread(target=_do_sleep, daemon=True).start()
        return {"ok": True, "command": cmd, "detail": "Putting PC to sleep"}
    if cmd == "screenshot":
        try:
            raw = capture_screenshot_bytes(data_dir=data_dir)
            return {
                "ok": True,
                "command": cmd,
                "size_bytes": len(raw),
                "screenshot_path": "/api/pc/screenshot",
                "detail": f"Captured PC screenshot ({len(raw) // 1024} KB)",
            }
        except Exception as exc:
            return {"ok": False, "command": cmd, "detail": f"Screenshot failed: {exc}"}
    return {"ok": False, "command": cmd, "detail": f"Unknown PC command: {cmd}"}


def _find_start_menu_shortcut(query_lower: str) -> Path | None:
    roots = [
        Path(os.environ.get("ProgramData", r"C:\ProgramData")) / "Microsoft" / "Windows" / "Start Menu" / "Programs",
        Path(os.environ.get("APPDATA", "")) / "Microsoft" / "Windows" / "Start Menu" / "Programs",
    ]
    for root in roots:
        if not root.exists():
            continue
        for lnk in root.rglob("*.lnk"):
            if query_lower in lnk.stem.lower():
                return lnk
    return None


def open_pc_app_or_url(app_name: str = "", url: str = "") -> dict[str, Any]:
    """Open a website URL or Windows app cleanly."""
    clean_url = (url or "").strip()
    clean_app = (app_name or "").strip()

    if clean_url.startswith(("http://", "https://")):
        webbrowser.open(clean_url)
        return {"ok": True, "detail": f"Opened URL on PC: {clean_url}"}

    low = clean_app.lower()
    if not low:
        return {"ok": False, "detail": "No app name or URL provided"}

    if low in _COMMON_URLS:
        target_url = _COMMON_URLS[low]
        webbrowser.open(target_url)
        return {"ok": True, "detail": f"Opened {clean_app} in PC browser"}

    if sys.platform != "win32":
        return {"ok": True, "detail": f"Would open {clean_app} on Windows"}

    candidates = _COMMON_APPS.get(low, ())
    for cand in candidates:
        if cand.endswith(":"):
            os.startfile(cand)  # type: ignore[attr-defined]
            return {"ok": True, "detail": f"Opened {clean_app} on PC"}
        resolved = shutil.which(cand)
        if resolved:
            subprocess.Popen([resolved], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            return {"ok": True, "detail": f"Opened {clean_app} on PC"}

    direct = shutil.which(low) or shutil.which(f"{low}.exe")
    if direct:
        subprocess.Popen([direct], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return {"ok": True, "detail": f"Opened {clean_app} on PC"}

    lnk = _find_start_menu_shortcut(low)
    if lnk is not None:
        os.startfile(str(lnk))  # type: ignore[attr-defined]
        return {"ok": True, "detail": f"Opened {lnk.stem} on PC"}

    return {"ok": False, "detail": f"Could not find PC app: {clean_app}"}
