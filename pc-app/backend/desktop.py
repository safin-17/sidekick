from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes
import os
import shutil
import socket
import subprocess
import sys
import threading
import time
import webbrowser
from pathlib import Path
from typing import Any

from .config import configure_portable_env, get_app_data_dir, get_bundle_root

APP_USER_MODEL_ID = "com.safin.sidekick.companion"


def _ensure_safe_stdio() -> None:
    if sys.stdout is not None and sys.stderr is not None:
        return
    try:
        log_dir = get_app_data_dir()
        log_dir.mkdir(parents=True, exist_ok=True)
        stream = open(log_dir / "sidekick.log", "a", encoding="utf-8", buffering=1)
    except Exception:
        stream = open(os.devnull, "w", encoding="utf-8")
    if sys.stdout is None:
        sys.stdout = stream
    if sys.stderr is None:
        sys.stderr = stream


def _set_app_user_model_id() -> None:
    if sys.platform != "win32":
        return
    try:
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(APP_USER_MODEL_ID)
    except Exception:
        pass


def _resolve_icon_path() -> Path | None:
    candidates = [
        get_bundle_root() / "assets" / "sidekick.ico",
        Path(__file__).resolve().parents[1] / "assets" / "sidekick.ico",
    ]
    return next((p for p in candidates if p.exists() and p.is_file()), None)


def _try_wake_existing_instance(port: int) -> bool:
    """Fast single-instance wake: if SideKick is already running in tray, pop it open in <50ms."""
    try:
        import json
        import urllib.request

        req = urllib.request.Request(
            f"http://127.0.0.1:{port}/api/desktop/show",
            method="POST",
            data=b"{}",
            headers={"Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=0.35) as resp:
            if resp.status != 200:
                return False
            data = json.loads(resp.read().decode("utf-8", errors="ignore") or "{}")
            return bool(data.get("ok"))
    except Exception:
        return False


def _wait_for_port(port: int, timeout_s: float = 5.0) -> bool:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.2):
                return True
        except OSError:
            time.sleep(0.05)
    return False


def _bring_window_to_front(title: str) -> None:
    if sys.platform != "win32":
        return
    try:
        user32 = ctypes.windll.user32
        hwnd = user32.FindWindowW(None, title)
        if hwnd:
            user32.ShowWindow(hwnd, 9)  # SW_RESTORE
            user32.BringWindowToTop(hwnd)
            user32.SetForegroundWindow(hwnd)
    except Exception:
        pass


def _apply_window_icon(title: str) -> None:
    if sys.platform != "win32":
        return
    ico_path = _resolve_icon_path()
    try:
        user32 = ctypes.windll.user32
        IMAGE_ICON = 1
        LR_LOADFROMFILE = 0x0010
        WM_SETICON = 0x0080
        ICON_SMALL = 0
        ICON_BIG = 1

        hwnd = 0
        for _ in range(30):
            hwnd = user32.FindWindowW(None, title)
            if hwnd:
                break
            time.sleep(0.05)
        if not hwnd:
            return

        if ico_path is not None:
            hicon_big = user32.LoadImageW(None, str(ico_path), IMAGE_ICON, 48, 48, LR_LOADFROMFILE)
            hicon_small = user32.LoadImageW(None, str(ico_path), IMAGE_ICON, 32, 32, LR_LOADFROMFILE)
            if hicon_big:
                user32.SendMessageW(hwnd, WM_SETICON, ICON_BIG, hicon_big)
            if hicon_small:
                user32.SendMessageW(hwnd, WM_SETICON, ICON_SMALL, hicon_small)

        try:
            dwmapi = ctypes.windll.dwmapi
            dark = ctypes.c_int(1)
            dwmapi.DwmSetWindowAttribute(hwnd, 20, ctypes.byref(dark), ctypes.sizeof(dark))
            bg_bgr = ctypes.c_int(0x00120B07)
            dwmapi.DwmSetWindowAttribute(hwnd, 34, ctypes.byref(bg_bgr), ctypes.sizeof(bg_bgr))
            dwmapi.DwmSetWindowAttribute(hwnd, 35, ctypes.byref(bg_bgr), ctypes.sizeof(bg_bgr))
            fg_bgr = ctypes.c_int(0x00F9F5F1)
            dwmapi.DwmSetWindowAttribute(hwnd, 36, ctypes.byref(fg_bgr), ctypes.sizeof(fg_bgr))
            backdrop_none = ctypes.c_int(1)
            dwmapi.DwmSetWindowAttribute(hwnd, 38, ctypes.byref(backdrop_none), ctypes.sizeof(backdrop_none))
        except Exception:
            pass
    except Exception:
        pass


class DesktopApi:
    """Bridge exposed to React UI as window.pywebview.api."""

    def __init__(self) -> None:
        self._window: Any = None
        self._spotlight: Any = None
        self._tray: Any = None
        self._url: str = ""
        self._title: str = "SideKick Companion"
        self._is_fullscreen = False
        self.quitting = False
        self.on_quit: Any = None

    def bind_windows(self, main_window: Any, spotlight_window: Any = None, url: str = "") -> None:
        self._window = main_window
        self._spotlight = spotlight_window
        if url:
            self._url = url

    def show_main(self) -> dict[str, bool]:
        if self._window is None:
            return {"ok": False}
        try:
            self._window.show()
            self._window.restore()
            _bring_window_to_front(self._title)
            return {"ok": True}
        except Exception:
            return {"ok": False}

    def toggle_spotlight(self) -> dict[str, bool]:
        if not self._url:
            return {"visible": False}
        try:
            if self._spotlight is None:
                import webview

                self._spotlight = webview.create_window(
                    title="SideKick Spotlight",
                    url=f"{self._url}/?mode=spotlight&autovoice=1",
                    width=620,
                    height=136,
                    frameless=True,
                    on_top=True,
                    resizable=False,
                    background_color="#070B12",
                    js_api=self,
                )
            else:
                self._spotlight.show()
                self._spotlight.evaluate_js("window.dispatchEvent(new CustomEvent('sidekick-spotlight-open'))")
            _bring_window_to_front("SideKick Spotlight")
            return {"visible": True}
        except Exception:
            self.show_main()
            return {"visible": False}

    def hide_spotlight(self) -> dict[str, bool]:
        if self._spotlight is None:
            return {"ok": False}
        try:
            self._spotlight.hide()
            return {"ok": True}
        except Exception:
            return {"ok": False}

    def toggle_fullscreen(self) -> dict[str, bool]:
        if self._window is None:
            return {"fullscreen": False}
        try:
            self._window.toggle_fullscreen()
            self._is_fullscreen = not self._is_fullscreen
        except Exception:
            pass
        return {"fullscreen": self._is_fullscreen}

    def get_fullscreen(self) -> dict[str, bool]:
        return {"fullscreen": self._is_fullscreen}

    def open_external(self, url: str) -> dict[str, bool]:
        if isinstance(url, str) and url.startswith(("https://", "http://")):
            try:
                webbrowser.open(url)
                return {"ok": True}
            except Exception:
                return {"ok": False}
        return {"ok": False}

    def _dispose_tray(self) -> None:
        tray = self._tray
        if tray is None:
            return
        self._tray = None

        def _do_dispose() -> None:
            try:
                tray.Visible = False
                tray.Dispose()
            except Exception:
                pass

        try:
            native = getattr(self._window, "native", None) if self._window is not None else None
            if native is not None and getattr(native, "InvokeRequired", False):
                from System import Action  # type: ignore

                native.BeginInvoke(Action(_do_dispose))
                return
        except Exception:
            pass
        _do_dispose()

    def quit_app(self) -> None:
        self.quitting = True
        self._dispose_tray()
        if self.on_quit is not None:
            try:
                self.on_quit()
            except Exception:
                pass
        try:
            if self._spotlight is not None:
                self._spotlight.destroy()
        except Exception:
            pass
        try:
            if self._window is not None:
                self._window.destroy()
        except Exception:
            pass


def _attach_system_tray(api: DesktopApi, window: Any) -> None:
    """Create the WinForms NotifyIcon on the main window's STA UI thread."""
    if sys.platform != "win32":
        return

    def _create_tray_on_ui_thread() -> None:
        try:
            import System.Drawing  # type: ignore
            import System.Windows.Forms  # type: ignore

            ico_path = _resolve_icon_path()
            tray = System.Windows.Forms.NotifyIcon()
            if ico_path is not None:
                tray.Icon = System.Drawing.Icon(str(ico_path))
            tray.Text = "SideKick Companion"
            tray.Visible = True

            menu = System.Windows.Forms.ContextMenuStrip()
            item_open = menu.Items.Add("Open SideKick")
            item_open.Click += lambda _s, _e: api.show_main()
            item_spot = menu.Items.Add("Spotlight (Ctrl+Alt+Space)")
            item_spot.Click += lambda _s, _e: api.toggle_spotlight()
            menu.Items.Add("-")
            item_quit = menu.Items.Add("Quit SideKick")
            item_quit.Click += lambda _s, _e: api.quit_app()

            tray.ContextMenuStrip = menu
            tray.DoubleClick += lambda _s, _e: api.show_main()
            api._tray = tray
        except Exception:
            pass

    try:
        native = getattr(window, "native", None)
        if native is not None:
            from System import Action  # type: ignore

            if getattr(native, "InvokeRequired", False):
                native.BeginInvoke(Action(_create_tray_on_ui_thread))
            else:
                _create_tray_on_ui_thread()
    except Exception:
        pass


def _start_global_hotkey_listener(api: DesktopApi) -> None:
    """Register OS-wide Ctrl+Alt+Space hotkey on Windows to summon the Spotlight command bar."""
    if sys.platform != "win32":
        return

    def _pump() -> None:
        user32 = ctypes.windll.user32
        MOD_ALT = 0x0001
        MOD_CONTROL = 0x0002
        MOD_NOREPEAT = 0x4000
        VK_SPACE = 0x20
        WM_HOTKEY = 0x0312
        HOTKEY_ID = 1

        if not user32.RegisterHotKey(None, HOTKEY_ID, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, VK_SPACE):
            return
        try:
            msg = ctypes.wintypes.MSG()
            while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) != 0:
                if msg.message == WM_HOTKEY and msg.wParam == HOTKEY_ID:
                    api.toggle_spotlight()
                user32.TranslateMessage(ctypes.byref(msg))
                user32.DispatchMessageW(ctypes.byref(msg))
        finally:
            user32.UnregisterHotKey(None, HOTKEY_ID)

    threading.Thread(target=_pump, daemon=True).start()


def find_available_port(preferred: int) -> int:
    for candidate in range(preferred, preferred + 25):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            try:
                s.bind(("0.0.0.0", candidate))
                return candidate
            except OSError:
                continue
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("0.0.0.0", 0))
        return int(s.getsockname()[1])


def ensure_ollama_running() -> None:
    try:
        import urllib.request

        with urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=0.6) as resp:
            if resp.status == 200:
                return
    except Exception:
        pass

    candidates = [
        Path(r"D:\antigravityprojects\tools\Ollama\ollama.exe"),
        Path(shutil.which("ollama") or ""),
    ]
    ollama_exe = next((p for p in candidates if str(p) and p.exists() and p.is_file()), None)
    if ollama_exe is None:
        return

    try:
        ollama_home = ollama_exe.parent
        ollama_models = ollama_home / "models"
        ollama_models.mkdir(parents=True, exist_ok=True)
        env = os.environ.copy()
        env["OLLAMA_HOST"] = "0.0.0.0:11434"
        env["OLLAMA_MODELS"] = str(ollama_models)
        env["OLLAMA_HOME"] = str(ollama_home)
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        subprocess.Popen(
            [str(ollama_exe), "serve"],
            env=env,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=creationflags,
        )
    except Exception:
        pass


def main() -> None:
    data_dir = configure_portable_env()
    _ensure_safe_stdio()
    _set_app_user_model_id()

    parser = argparse.ArgumentParser(description="SideKick Windows PC Companion")
    parser.add_argument("--headless", action="store_true", help="Run server without opening a window")
    parser.add_argument("--browser", action="store_true", help="Open UI in default browser instead of pywebview")
    parser.add_argument("--port", type=int, default=None, help="Preferred TCP port (defaults to 18420)")
    args = parser.parse_args()

    preferred_port = args.port or 18420

    # Single-instance fast wake when reopening from Explorer/shortcut while running in tray.
    if not args.headless and not args.browser and _try_wake_existing_instance(preferred_port):
        return

    port = find_available_port(preferred_port)
    url = f"http://127.0.0.1:{port}"

    state: dict[str, Any] = {"server": None, "broadcaster": None, "app": None}

    def _boot_backend(api_ref: DesktopApi | None) -> None:
        import uvicorn

        from .main import app as fastapi_app

        config = fastapi_app.state.config
        config.runtime_port = port
        if api_ref is not None:
            fastapi_app.state.on_show_desktop = api_ref.show_main

        uv_config = uvicorn.Config(fastapi_app, host="0.0.0.0", port=port, log_level="warning", log_config=None)
        server = uvicorn.Server(uv_config)
        state["server"] = server
        state["app"] = fastapi_app
        threading.Thread(target=server.run, daemon=True).start()
        _wait_for_port(port, timeout_s=5.0)

        def _start_mdns() -> None:
            try:
                from .pairing import MdnsBroadcaster

                broadcaster = MdnsBroadcaster(port=port, device_name=str(config.data.get("device_name", "SideKick PC")))
                state["broadcaster"] = broadcaster
                broadcaster.start()
            except Exception:
                pass

        def _start_background_helpers() -> None:
            threading.Thread(target=ensure_ollama_running, daemon=True).start()
            try:
                fastapi_app.state.clipboard_mgr.start_watcher()
            except Exception:
                pass

        for delay_s, fn in (
            (1.5, _start_mdns),
            (2.0, _start_background_helpers),
            (4.0, fastapi_app.state.recorder.preload),
        ):
            timer = threading.Timer(delay_s, fn)
            timer.daemon = True
            timer.start()

    try:
        if args.headless:
            _boot_backend(None)
            print(f"SideKick backend running at {url} (Ctrl+C to stop)", flush=True)
            while True:
                time.sleep(1)
        elif args.browser:
            _boot_backend(None)
            webbrowser.open(url)
            print(f"Opened {url} in browser (Ctrl+C to stop)", flush=True)
            while True:
                time.sleep(1)
        else:
            api = DesktopApi()
            # Boot FastAPI/Uvicorn cleanly BEFORE starting pywebview/CLR to avoid import-lock deadlocks.
            _boot_backend(api)

            import webview

            title = "SideKick Companion"
            ico_path = _resolve_icon_path()
            window = webview.create_window(
                title=title,
                url=url,
                width=1280,
                height=760,
                min_size=(960, 620),
                background_color="#070B12",
                shadow=False,
                js_api=api,
            )
            api.bind_windows(window, None, url=url)

            def _cleanup() -> None:
                app_obj = state.get("app")
                if app_obj is not None:
                    try:
                        app_obj.state.clipboard_mgr.stop_watcher()
                    except Exception:
                        pass
                srv = state.get("server")
                if srv is not None:
                    srv.should_exit = True
                bc = state.get("broadcaster")
                if bc is not None:
                    bc.stop()

            api.on_quit = _cleanup

            def on_closing() -> bool:
                if api.quitting:
                    return True
                try:
                    window.hide()
                except Exception:
                    pass
                return False

            def on_shown() -> None:
                threading.Thread(target=_apply_window_icon, args=(title,), daemon=True).start()
                _attach_system_tray(api, window)
                _start_global_hotkey_listener(api)

            window.events.closing += on_closing
            window.events.shown += on_shown
            webview.start(
                storage_path=str(data_dir / "webview2"),
                private_mode=False,
                icon=str(ico_path) if ico_path is not None else None,
            )
    except KeyboardInterrupt:
        pass
    finally:
        app_obj = state.get("app")
        if app_obj is not None:
            try:
                app_obj.state.clipboard_mgr.stop_watcher()
            except Exception:
                pass
        srv = state.get("server")
        if srv is not None:
            srv.should_exit = True
        bc = state.get("broadcaster")
        if bc is not None:
            bc.stop()


if __name__ == "__main__":
    main()
