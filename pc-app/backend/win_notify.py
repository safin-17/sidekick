from __future__ import annotations

import os
import subprocess
import sys
import threading
import time
import xml.sax.saxutils as xml_escape

_LAST_TOAST_TS = 0.0
_LOCK = threading.Lock()
_MIN_GAP_S = 1.5


def show_windows_toast(title: str, body: str, app_label: str = "") -> None:
    """Display a non-blocking Windows 10/11 desktop toast notification for mirrored phone alerts."""
    if sys.platform != "win32":
        return
    # Skip spawning PowerShell toast subprocesses during automated pytest runs.
    if os.environ.get("SIDEKICK_DATA_DIR") is not None or "pytest" in sys.modules:
        return

    global _LAST_TOAST_TS
    now = time.monotonic()
    with _LOCK:
        if now - _LAST_TOAST_TS < _MIN_GAP_S:
            return
        _LAST_TOAST_TS = now

    heading = f"{app_label} · {title}" if (app_label and title) else (app_label or title or "SideKick")
    safe_title = xml_escape.escape(heading[:120])
    safe_body = xml_escape.escape((body or "")[:240])

    ps_script = f"""
try {{
    [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] > $null
    [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] > $null
    $xmlText = '<toast><visual><binding template="ToastGeneric"><text>{safe_title}</text><text>{safe_body}</text></binding></visual></toast>'
    $xml = New-Object Windows.Data.Xml.Dom.XmlDocument
    $xml.LoadXml($xmlText)
    $toast = New-Object Windows.UI.Notifications.ToastNotification $xml
    [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('com.safin.sidekick.companion').Show($toast)
}} catch {{}}
""".strip()

    def _run() -> None:
        try:
            creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            subprocess.Popen(
                ["powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps_script],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=creationflags,
            )
        except Exception:
            pass

    threading.Thread(target=_run, daemon=True).start()
