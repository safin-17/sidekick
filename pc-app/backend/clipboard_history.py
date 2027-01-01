from __future__ import annotations

import ctypes
import hashlib
import io
import json
import os
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path
from typing import Any

from .store import SideKickStore
from .win_subproc import hidden_subprocess_kwargs

_IMAGE_EXTS = {".png", ".jpg", ".jpeg", ".webp", ".bmp"}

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


def write_image_to_windows_clipboard(image_bytes: bytes) -> bool:
    """Write image bytes as CF_DIB to the Windows clipboard so Ctrl+V pastes immediately."""
    if sys.platform != "win32":
        return False
    try:
        from PIL import Image

        with Image.open(io.BytesIO(image_bytes)) as img:
            rgb = img.convert("RGB")
            buf = io.BytesIO()
            rgb.save(buf, "BMP")
            dib = buf.getvalue()[14:]  # Strip 14-byte BITMAPFILEHEADER

        CF_DIB = 8
        GMEM_MOVEABLE = 0x0002
        user32 = ctypes.windll.user32
        kernel32 = ctypes.windll.kernel32
        kernel32.GlobalAlloc.argtypes = [ctypes.c_uint, ctypes.c_size_t]
        kernel32.GlobalAlloc.restype = ctypes.c_void_p
        kernel32.GlobalLock.argtypes = [ctypes.c_void_p]
        kernel32.GlobalLock.restype = ctypes.c_void_p
        kernel32.GlobalUnlock.argtypes = [ctypes.c_void_p]
        user32.SetClipboardData.argtypes = [ctypes.c_uint, ctypes.c_void_p]
        user32.SetClipboardData.restype = ctypes.c_void_p

        if not user32.OpenClipboard(None):
            return False
        try:
            user32.EmptyClipboard()
            hmem = kernel32.GlobalAlloc(GMEM_MOVEABLE, len(dib))
            if not hmem:
                return False
            ptr = kernel32.GlobalLock(hmem)
            if not ptr:
                return False
            ctypes.memmove(ptr, dib, len(dib))
            kernel32.GlobalUnlock(hmem)
            user32.SetClipboardData(CF_DIB, hmem)
            return True
        finally:
            user32.CloseClipboard()
    except Exception:
        return False


class ClipboardHistoryManager:
    """Tracks live Windows text + image clipboard changes and imports Win11 Clipboard History."""

    def __init__(self, store: SideKickStore, data_dir: Path | None = None) -> None:
        self.store = store
        self.images_dir = (data_dir / "clipboard_images") if data_dir else (store.db_path.parent / "clipboard_images")
        self.images_dir.mkdir(parents=True, exist_ok=True)
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._last_seen = ""
        self._last_img_sha = ""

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

    def _prune_images(self, max_files: int = 20) -> None:
        try:
            files = sorted(
                (p for p in self.images_dir.iterdir() if p.is_file()),
                key=lambda p: p.stat().st_mtime,
                reverse=True,
            )
            for old in files[max_files:]:
                try:
                    old.unlink()
                except Exception:
                    pass
        except Exception:
            pass

    def capture_current_image(self, source: str = "windows", force: bool = False) -> dict[str, Any] | None:
        if sys.platform != "win32":
            return None
        try:
            from PIL import Image, ImageGrab

            grabbed = ImageGrab.grabclipboard()
            img_obj = None
            label = "Screenshot / Copied Image"
            if isinstance(grabbed, Image.Image):
                img_obj = grabbed
            elif isinstance(grabbed, list) and len(grabbed) == 1:
                p = Path(str(grabbed[0]))
                if p.exists() and p.is_file() and p.suffix.lower() in _IMAGE_EXTS:
                    label = p.name
                    img_obj = Image.open(p)

            if img_obj is None:
                return None

            buf = io.BytesIO()
            img_obj.save(buf, format="PNG")
            raw = buf.getvalue()
            w, h = img_obj.size
            try:
                img_obj.close()
            except Exception:
                pass
            digest = hashlib.sha256(raw).hexdigest()
            if not force and digest == self._last_img_sha:
                return None
            self._last_img_sha = digest
            item_id = str(uuid.uuid4())
            out_path = self.images_dir / f"{item_id}.png"
            out_path.write_bytes(raw)
            self._prune_images(20)
            return self.store.add_clipboard_image(
                image_path=str(out_path),
                label=f"{label} ({w}×{h})",
                source=source,
                item_id=item_id,
            )
        except Exception:
            return None

    def save_incoming_image(self, image_bytes: bytes, label: str = "Photo from phone", source: str = "phone") -> dict[str, Any]:
        item_id = str(uuid.uuid4())
        out_path = self.images_dir / f"{item_id}.png"
        try:
            from PIL import Image

            with Image.open(io.BytesIO(image_bytes)) as img:
                rgb = img.convert("RGBA") if img.mode in ("RGBA", "LA", "P") else img.convert("RGB")
                rgb.save(out_path, format="PNG")
                w, h = rgb.size
            full_label = f"{label} ({w}×{h})"
        except Exception:
            out_path.write_bytes(image_bytes)
            full_label = label
        self._last_img_sha = hashlib.sha256(out_path.read_bytes()).hexdigest()
        self._prune_images(20)
        return self.store.add_clipboard_image(
            image_path=str(out_path),
            label=full_label,
            source=source,
            item_id=item_id,
        )

    def _watch_loop(self) -> None:
        current = self._read_current_clipboard()
        if current.strip():
            self._last_seen = current
            self.store.add_clipboard_item(current, source="windows")
        self.capture_current_image(source="windows")

        while not self._stop.is_set():
            time.sleep(1.2)
            try:
                val = self._read_current_clipboard()
                if val.strip() and val != self._last_seen:
                    self._last_seen = val
                    self.store.add_clipboard_item(val, source="windows")
                else:
                    self.capture_current_image(source="windows")
            except Exception:
                pass

    def capture_current(self) -> None:
        if os.environ.get("SIDEKICK_DATA_DIR") is not None:
            return
        current = self._read_current_clipboard()
        if current.strip():
            self._last_seen = current
            self.store.add_clipboard_item(current, source="windows")
        self.capture_current_image(source="windows")

    def sync_windows_history(self) -> int:
        if sys.platform != "win32" or os.environ.get("SIDEKICK_DATA_DIR") is not None:
            return 0
        try:
            proc = subprocess.run(
                ["powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", _WINRT_HISTORY_PS],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=3.5,
                **hidden_subprocess_kwargs(),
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
