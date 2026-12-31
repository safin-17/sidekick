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


# --- Trackpad / Mouse helpers (Win32 mouse_event) ---
_MOUSEEVENTF_MOVE = 0x0001
_MOUSEEVENTF_LEFTDOWN = 0x0002
_MOUSEEVENTF_LEFTUP = 0x0004
_MOUSEEVENTF_RIGHTDOWN = 0x0008
_MOUSEEVENTF_RIGHTUP = 0x0010
_MOUSEEVENTF_MIDDLEDOWN = 0x0020
_MOUSEEVENTF_MIDDLEUP = 0x0040
_MOUSEEVENTF_WHEEL = 0x0800


def move_pc_mouse(dx: int, dy: int) -> dict[str, Any]:
    ix = max(-400, min(400, int(dx)))
    iy = max(-400, min(400, int(dy)))
    if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
        try:
            ctypes.windll.user32.mouse_event(_MOUSEEVENTF_MOVE, ix, iy, 0, 0)
        except Exception:
            return {"ok": False, "dx": ix, "dy": iy}
    return {"ok": True, "dx": ix, "dy": iy}


def click_pc_mouse(button: str = "left", double: bool = False) -> dict[str, Any]:
    btn = (button or "left").strip().lower()
    if btn == "right":
        down, up = _MOUSEEVENTF_RIGHTDOWN, _MOUSEEVENTF_RIGHTUP
    elif btn == "middle":
        down, up = _MOUSEEVENTF_MIDDLEDOWN, _MOUSEEVENTF_MIDDLEUP
    else:
        btn = "left"
        down, up = _MOUSEEVENTF_LEFTDOWN, _MOUSEEVENTF_LEFTUP
    if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
        try:
            user32 = ctypes.windll.user32
            for _ in range(2 if double else 1):
                user32.mouse_event(down, 0, 0, 0, 0)
                user32.mouse_event(up, 0, 0, 0, 0)
                if double:
                    time.sleep(0.05)
        except Exception:
            return {"ok": False, "button": btn, "double": double}
    return {"ok": True, "button": btn, "double": double}


def scroll_pc_mouse(delta: int) -> dict[str, Any]:
    d = max(-10, min(10, int(delta)))
    if sys.platform == "win32" and os.environ.get("SIDEKICK_DATA_DIR") is None:
        try:
            ctypes.windll.user32.mouse_event(_MOUSEEVENTF_WHEEL, 0, 0, d * 120, 0)
        except Exception:
            return {"ok": False, "delta": d}
    return {"ok": True, "delta": d}


# --- Now Playing (WinRT GlobalSystemMediaTransportControls) ---
_now_playing_cache: dict[str, Any] = {"ts": 0.0, "data": {"title": "", "artist": "", "app": "", "playing": False}}
_now_playing_lock = threading.Lock()


def get_now_playing(force: bool = False) -> dict[str, Any]:
    if sys.platform != "win32" or os.environ.get("SIDEKICK_DATA_DIR") is not None:
        return {"title": "", "artist": "", "app": "", "playing": False}
    now = time.monotonic()
    with _now_playing_lock:
        if not force and (now - _now_playing_cache["ts"]) < 2.5:
            return dict(_now_playing_cache["data"])

    ps_script = r"""
$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
Function Await($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(2000) | Out-Null
    return $netTask.Result
}
[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime] | Out-Null
$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
$sess = $mgr.GetCurrentSession()
if ($null -eq $sess) {
    Write-Output '{"title":"","artist":"","app":"","playing":false}'
    exit 0
}
$props = Await ($sess.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
$info = $sess.GetPlaybackInfo()
$out = @{
    title = [string]($props.Title)
    artist = [string]($props.Artist)
    app = [string]($sess.SourceAppUserModelId)
    playing = ($info.PlaybackStatus -eq 'Playing')
}
Write-Output ($out | ConvertTo-Json -Compress)
"""
    data = {"title": "", "artist": "", "app": "", "playing": False}
    try:
        import json

        res = subprocess.run(
            ["powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps_script],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        raw = (res.stdout or "").strip()
        if raw.startswith("{"):
            parsed = json.loads(raw)
            if isinstance(parsed, dict):
                data = {
                    "title": str(parsed.get("title") or "").strip()[:160],
                    "artist": str(parsed.get("artist") or "").strip()[:160],
                    "app": str(parsed.get("app") or "").strip()[:80],
                    "playing": bool(parsed.get("playing", False)),
                }
    except Exception:
        pass
    with _now_playing_lock:
        _now_playing_cache["ts"] = time.monotonic()
        _now_playing_cache["data"] = data
    return dict(data)


# --- Voice-Activated Screen OCR (Windows 11 Built-in WinRT OCR, 100% offline) ---
def ocr_pc_screen(data_dir: Path | None = None, copy_to_clipboard: bool = True) -> dict[str, Any]:
    if sys.platform != "win32":
        return {"ok": False, "text": "", "copied": False, "char_count": 0, "error": "OCR requires Windows"}
    if os.environ.get("SIDEKICK_DATA_DIR") is not None:
        return {"ok": True, "text": "Sample OCR text", "copied": bool(copy_to_clipboard), "char_count": 15}

    out_dir = data_dir or get_app_data_dir()
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp_png = out_dir / "tmp_ocr.png"
    try:
        from PIL import ImageGrab

        img = ImageGrab.grab().convert("RGB")
        img.save(tmp_png, format="PNG")
    except Exception as exc:
        return {"ok": False, "text": "", "copied": False, "char_count": 0, "error": f"Screen grab failed: {exc}"}

    escaped_path = str(tmp_png).replace("'", "''")
    ps_script = f"""
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {{ $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' }})[0]
Function Await($WinRtTask, $ResultType) {{
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(8000) | Out-Null
    return $netTask.Result
}}
[Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics.Imaging, ContentType = WindowsRuntime] | Out-Null
[Windows.Media.Ocr.OcrEngine, Windows.Media.Ocr, ContentType = WindowsRuntime] | Out-Null
$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync('{escaped_path}')) ([Windows.Storage.StorageFile])
$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
if ($null -eq $engine) {{
    $lang = [Windows.Globalization.Language]::new('en-US')
    $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($lang)
}}
$result = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
$stream.Dispose()
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Write-Output ($result.Lines | ForEach-Object {{ $_.Text }})
"""
    try:
        res = subprocess.run(
            ["powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps_script],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=14,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        text = (res.stdout or "").strip()
        if res.returncode != 0 and not text:
            err = (res.stderr or "WinRT OCR failed").strip()[:200]
            return {"ok": False, "text": "", "copied": False, "char_count": 0, "error": err}
        copied = False
        if copy_to_clipboard and text:
            try:
                import pyperclip

                pyperclip.copy(text)
                copied = True
            except Exception:
                pass
        return {
            "ok": True,
            "text": text,
            "copied": copied,
            "char_count": len(text),
            "detail": f"Extracted {len(text)} chars" + (" & copied to clipboard" if copied else "") if text else "No readable text found on screen",
        }
    except Exception as exc:
        return {"ok": False, "text": "", "copied": False, "char_count": 0, "error": f"OCR error: {exc}"}
    finally:
        try:
            if tmp_png.exists():
                tmp_png.unlink()
        except OSError:
            pass


# --- Windows Toast Notification Listener (PC -> Phone Mirror) ---
def poll_windows_notifications(since_ids: set[int]) -> list[dict[str, Any]]:
    if sys.platform != "win32" or os.environ.get("SIDEKICK_DATA_DIR") is not None:
        return []
    ps_script = r"""
$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
Function Await($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(2000) | Out-Null
    return $netTask.Result
}
[Windows.UI.Notifications.Management.UserNotificationListener, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
$listener = [Windows.UI.Notifications.Management.UserNotificationListener]::Current
$access = $listener.GetAccessStatus()
if ($access -ne 'Allowed') {
    Write-Output '[]'
    exit 0
}
$notifs = Await ($listener.GetNotificationsAsync([Windows.UI.Notifications.NotificationKinds]::Toast)) ([System.Collections.Generic.IReadOnlyList[Windows.UI.Notifications.UserNotification]])
$out = @()
foreach ($n in $notifs) {
    $app = [string]($n.AppInfo.DisplayInfo.DisplayName)
    if ($app -match 'SideKick') { continue }
    $binding = $n.Notification.Visual.GetBinding([Windows.UI.Notifications.KnownNotificationBindings]::ToastGeneric)
    $texts = @()
    if ($binding) {
        foreach ($t in $binding.GetTextElements()) {
            if ($t.Text) { $texts += [string]$t.Text }
        }
    }
    $title = if ($texts.Count -ge 1) { $texts[0] } else { '' }
    $body = if ($texts.Count -ge 2) { ($texts[1..($texts.Count-1)] -join ' ') } else { '' }
    if ($title -or $body) {
        $out += @{ id = [int]$n.Id; app_name = $app; title = $title; body = $body }
    }
}
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Write-Output ($out | ConvertTo-Json -Compress)
"""
    try:
        import json

        res = subprocess.run(
            ["powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps_script],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        raw = (res.stdout or "").strip()
        if not raw or raw == "[]":
            return []
        parsed = json.loads(raw)
        items = parsed if isinstance(parsed, list) else ([parsed] if isinstance(parsed, dict) else [])
        fresh: list[dict[str, Any]] = []
        for it in items:
            if not isinstance(it, dict):
                continue
            nid = int(it.get("id") or 0)
            if nid <= 0 or nid in since_ids:
                continue
            since_ids.add(nid)
            app_name = str(it.get("app_name") or "Windows").strip()
            title = str(it.get("title") or app_name).strip()
            if "sidekick" in app_name.lower() or "sidekick" in title.lower():
                continue
            fresh.append(
                {
                    "id": nid,
                    "app_name": app_name[:80],
                    "title": title[:160],
                    "body": str(it.get("body") or "").strip()[:500],
                }
            )
        return fresh
    except Exception:
        return []
