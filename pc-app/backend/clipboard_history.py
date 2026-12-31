from __future__ import annotations

import json
import os
import subprocess
import sys
import threading
import time
from typing import Any

from .store import SideKickStore

_WINRT_HISTORY_PS = r"""
$ErrorActionPreference = 'SilentlyContinue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[Windows.ApplicationModel.DataTransfer.Clipboard,Windows.ApplicationModel.DataTransfer,ContentType=WindowsRuntime] | Out-Null
[Windows.ApplicationModel.DataTransfer.StandardDataFormats,Windows.ApplicationModel.DataTransfer,ContentType=WindowsRuntime] | Out-Null
if (-not [Windows.ApplicationModel.DataTransfer.Clipboard]::IsHistoryEnabled()) {
    Write-Output '[]'
    exit 0
}
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]
function Await($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(2500) | Out-Null
    $netTask.Result
}
$res = Await ([Windows.ApplicationModel.DataTransfer.Clipboard]::GetHistoryItemsAsync()) ([Windows.ApplicationModel.DataTransfer.ClipboardHistoryItemsResult])
$out = @()
if ($res -and $res.Items) {
    foreach ($item in ($res.Items | Select-Object -First 25)) {
        try {
            if ($item.Content.Contains([Windows.ApplicationModel.DataTransfer.StandardDataFormats]::Text)) {
                $txt = Await ($item.Content.GetTextAsync()) ([string])
                if ($txt -and $txt.Trim().Length -gt 0) {
                    $ts = $item.Timestamp.ToUnixTimeMilliseconds()
                    $out += [PSCustomObject]@{ text = $txt; ts = $ts }
                }
            }
        } catch {}
    }
}
$out | ConvertTo-Json -Compress
"""


class ClipboardHistoryManager:
    """Tracks live Windows clipboard changes and imports Win11 Clipboard History (Win+V)."""

    def __init__(self, store: SideKickStore) -> None:
        self.store = store
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._last_seen = ""

    def start_watcher(self) -> None:
        if os.environ.get("SIDEKICK_DATA_DIR") is not None:
            return
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop.clear()
        self._thread = threading.Thread(target=self._watch_loop, daemon=True)
        self._thread.start()

    def stop_watcher(self) -> None:
        self._stop.set()

    def _read_current_clipboard(self) -> str:
        try:
            import pyperclip

            return str(pyperclip.paste() or "")
        except Exception:
            return ""

    def _watch_loop(self) -> None:
        # Seed with current clipboard on startup.
        current = self._read_current_clipboard()
        if current.strip():
            self._last_seen = current
            self.store.add_clipboard_item(current, source="windows")

        while not self._stop.is_set():
            time.sleep(1.0)
            try:
                val = self._read_current_clipboard()
                if val.strip() and val != self._last_seen:
                    self._last_seen = val
                    self.store.add_clipboard_item(val, source="windows")
            except Exception:
                pass

    def capture_current(self) -> None:
        if os.environ.get("SIDEKICK_DATA_DIR") is not None:
            return
        current = self._read_current_clipboard()
        if current.strip():
            self._last_seen = current
            self.store.add_clipboard_item(current, source="windows")

    def sync_windows_history(self) -> int:
        if sys.platform != "win32" or os.environ.get("SIDEKICK_DATA_DIR") is not None:
            return 0
        try:
            creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            proc = subprocess.run(
                ["powershell", "-NoProfile", "-NonInteractive", "-Command", _WINRT_HISTORY_PS],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=3.5,
                creationflags=creationflags,
            )
            raw = (proc.stdout or "").strip()
            if not raw:
                return 0
            parsed = json.loads(raw)
            if isinstance(parsed, dict):
                parsed = [parsed]
            if not isinstance(parsed, list):
                return 0
            added = 0
            # Insert oldest first so newest ends up with latest timestamp ordering.
            for entry in reversed(parsed):
                if not isinstance(entry, dict):
                    continue
                txt = str(entry.get("text") or "")
                ts = entry.get("ts")
                ts_int = int(ts) if isinstance(ts, (int, float)) and ts > 0 else None
                if txt.strip():
                    self.store.add_clipboard_item(txt, source="windows", ts=ts_int)
                    added += 1
            return added
        except Exception:
            return 0

    def get_items(self, refresh_win: bool = False, limit: int = 50) -> list[dict[str, Any]]:
        if refresh_win:
            self.sync_windows_history()
        self.capture_current()
        return self.store.list_clipboard_items(limit=limit)
