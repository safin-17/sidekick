from __future__ import annotations

import asyncio
import hmac
import re
import uuid
from typing import Any, Awaitable, Callable

from fastapi import WebSocket

from .apk_updates import get_latest_apk_info
from .config import ConfigManager, get_lan_ip
from .models import AiTier, AutomationRule, ConnectionState, PinnedItem, TimelineEvent, now_ms
from .pairing import get_remote_vpn_ip
from .pc_control import (
    click_pc_mouse,
    execute_pc_control,
    get_active_window_info,
    get_now_playing,
    get_pc_health_metrics,
    move_pc_mouse,
    open_pc_app_or_url,
    poll_windows_notifications,
    scroll_pc_mouse,
)
from .store import SideKickStore
from .win_notify import show_windows_toast

_IGNORED_NOTIF_PHRASES = (
    "chat heads active",
    "chat head active",
    "chat bubbles active",
    "chat bubble active",
    "bubbles active",
    "start a conversation",
    "messenger is displaying over other apps",
)
_IGNORED_CONV_COUNT_RE = re.compile(r"^\d+\s+conversations?$", flags=re.IGNORECASE)


def _is_ignored_notification(item: dict[str, Any]) -> bool:
    title = str(item.get("title") or "").strip()
    text = str(item.get("text") or "").strip()
    sub = str(item.get("sub_text") or "").strip()
    pkg = str(item.get("package_name") or "").lower()
    app = str(item.get("app_name") or "").lower()
    combined = f"{title} {text} {sub}".lower()
    if any(p in combined for p in _IGNORED_NOTIF_PHRASES):
        return True
    if _IGNORED_CONV_COUNT_RE.fullmatch(text):
        if "orca" in pkg or "messenger" in app or "chat head" in title.lower() or "bubble" in title.lower():
            return True
    return False

_OTP_KEYWORDS = re.compile(
    r"\b(otp|verification|verify|passcode|one[- ]?time|2fa|security code|login code|auth(?:entication)? code|confirm(?:ation)? code|\bcode\b|\bpin\b)\b",
    flags=re.IGNORECASE,
)
_OTP_PREFIX_CODE = re.compile(
    r"(?:otp|code|passcode|pin|verification(?:\s+code)?)\s*(?:is|:|-|=)?\s*(\d{4,8})\b",
    flags=re.IGNORECASE,
)
_OTP_STANDALONE = re.compile(r"\b(\d{4,8})\b")


def extract_otp_code(title: str, text: str) -> str | None:
    """Extract a 4-8 digit OTP / 2FA code from a notification when OTP context keywords are present."""
    combined = f"{title} {text}".strip()
    if not combined or not _OTP_KEYWORDS.search(combined):
        return None
    m_pref = _OTP_PREFIX_CODE.search(combined)
    if m_pref:
        return m_pref.group(1)
    for m in _OTP_STANDALONE.finditer(combined):
        code = m.group(1)
        if len(code) == 4 and 2020 <= int(code) <= 2035:
            continue
        return code
    return None


def make_envelope(msg_type: str, payload: dict[str, Any]) -> dict[str, Any]:
    return {
        "type": msg_type,
        "id": str(uuid.uuid4()),
        "ts": now_ms(),
        "payload": payload,
    }


def _try_write_pc_clipboard(text: str) -> None:
    try:
        import pyperclip

        pyperclip.copy(text)
    except Exception:
        pass


class WsHub:
    def __init__(self, config: ConfigManager, store: SideKickStore, router: Any | None = None) -> None:
        self.config = config
        self.store = store
        self.router = router
        self.phone_ws: WebSocket | None = None
        self.ui_clients: set[WebSocket] = set()
        self.latency_ms: int | None = None
        self.last_pong_ts: int | None = None
        self._last_broadcast_tier: str | None = None
        self.on_phone_kill_switch: Callable[[dict[str, Any]], Awaitable[None]] | None = None
        self.automations: Any = None
        self.active_notifications: dict[str, dict[str, Any]] = {}
        self.app_icons: dict[str, str] = {}
        self.installed_apps: list[str] = []
        self.phone_locked: bool = False
        self.phone_telemetry: dict[str, Any] = store.get_last_device() or {
            "device_name": "No phone paired yet",
            "platform": "android",
            "battery_pct": None,
            "is_charging": False,
            "network_type": "offline",
            "active_tier": AiTier.LOCAL_RULE.value,
        }
        self._heartbeat_task: asyncio.Task[None] | None = None
        self._last_media_snapshot: dict[str, Any] = {}
        self._seen_win_notif_ids: set[int] = set()

    def _compute_tier_info(self, force: bool = False) -> dict[str, Any]:
        if self.router is not None:
            return self.router.get_tier_status(force=force)
        return {
            "effective_tier": self.phone_telemetry.get("active_tier", AiTier.LOCAL_RULE.value),
            "availability": {},
            "ollama_models": [],
        }

    def verify_token(self, token: str | None) -> bool:
        if not token:
            return False
        expected = self.config.get_pairing_token()
        return hmac.compare_digest(token.strip(), expected)

    def list_notifications(self) -> list[dict[str, Any]]:
        items = sorted(
            self.active_notifications.values(),
            key=lambda x: int(x.get("ts") or 0),
            reverse=True,
        )
        return items[:50]

    def _should_toast_notification(self, notif: dict[str, Any]) -> bool:
        if notif.get("is_ongoing") and (notif.get("is_progress") or int(notif.get("progress_max") or 0) > 0 or notif.get("indeterminate")):
            return False
        if not bool(self.config.data.get("notification_toasts_enabled", True)):
            return False
        allow_list = self.config.data.get("notification_toast_apps") or []
        if not allow_list:
            return False
        app_low = str(notif.get("app_name") or "").lower()
        pkg_low = str(notif.get("package_name") or "").lower()
        for entry in allow_list:
            token = str(entry).strip().lower()
            if token and (token in app_low or token in pkg_low):
                return True
        return False

    def build_router_context(self, store: SideKickStore) -> dict[str, Any]:
        """Build rolling conversation memory + live device/notification context for LLM routing."""
        recent_events = store.list_events(limit=24)
        history_turns: list[dict[str, str]] = []
        skip_prefixes = (
            "Stop / Kill Switch",
            "Clipboard Push",
            "Clipboard pushed from phone",
            "Quick Note",
            "Note from phone",
            "Reply → ",
        )
        for ev in reversed(recent_events):
            t = (ev.transcript or "").strip()
            if not t or t.startswith(skip_prefixes):
                continue
            history_turns.append({"role": "user", "content": t})
            if ev.spoken_reply:
                history_turns.append({"role": "assistant", "content": ev.spoken_reply})
        active_window = get_active_window_info()
        clipboard_preview = ""
        try:
            import pyperclip

            clipboard_preview = str(pyperclip.paste() or "").strip()[:300]
        except Exception:
            pass
        return {
            "phone_connected": self.phone_ws is not None,
            "phone_locked": self.phone_locked,
            "history": history_turns[-10:],
            "notifications": self.list_notifications()[:8],
            "installed_apps": self.installed_apps[:60],
            "active_window": active_window,
            "clipboard_preview": clipboard_preview,
        }

    def get_status(self, force_tier_refresh: bool = False) -> dict[str, Any]:
        phone_connected = self.phone_ws is not None
        conn_state = ConnectionState.LAN.value if phone_connected else ConnectionState.OFFLINE.value
        tier_info = self._compute_tier_info(force=force_tier_refresh)
        return {
            "connection_state": conn_state,
            "phone_connected": phone_connected,
            "phone_locked": self.phone_locked,
            "latency_ms": self.latency_ms if phone_connected else None,
            "pc_device_name": self.config.data.get("device_name"),
            "lan_ip": get_lan_ip(),
            "remote_host": get_remote_vpn_ip(),
            "port": int(getattr(self.config, "runtime_port", self.config.data.get("port", 18420))),
            "routing_mode": self.config.data.get("routing_mode", "AUTO"),
            "dry_run": bool(self.config.data.get("dry_run", False)),
            "hotkey": self.config.data.get("hotkey", "Ctrl+Alt+Space"),
            "lan_endpoint": self.config.data.get("lan_endpoint", "http://127.0.0.1:11434/v1"),
            "cloud1_provider": self.config.data.get("cloud1_provider", "Gemini Flash-Lite"),
            "cloud1_model": self.config.data.get("cloud1_model", "gemini-3.5-flash-lite"),
            "cloud2_provider": self.config.data.get("cloud2_provider", "groq"),
            "cloud2_endpoint": self.config.data.get("cloud2_endpoint", "https://api.groq.com/openai/v1"),
            "cloud2_model": self.config.data.get("cloud2_model", "llama-3.1-8b-instant"),
            "lan_model": self.config.data.get("lan_model", "llama3.2:3b"),
            "notification_toasts_enabled": bool(self.config.data.get("notification_toasts_enabled", True)),
            "auto_otp_clipboard": bool(self.config.data.get("auto_otp_clipboard", True)),
            "mirror_pc_notifications": bool(self.config.data.get("mirror_pc_notifications", True)),
            "wake_word_enabled": bool(self.config.data.get("wake_word_enabled", False)),
            "confirm_before_sending_messages": bool(self.config.data.get("confirm_before_sending_messages", False)),
            "notification_toast_apps": list(self.config.data.get("notification_toast_apps") or []),
            "notification_count": len(self.active_notifications),
            "active_progress_count": sum(
                1
                for n in self.active_notifications.values()
                if n.get("is_progress") or int(n.get("progress_max") or 0) > 0 or n.get("indeterminate")
            ),
            "automation_count": len(self.store.list_automations(limit=200)),
            "secrets": self.config.secrets_status(),
            "active_tier": tier_info["effective_tier"],
            "last_tier": getattr(self.router, "last_tier", AiTier.LOCAL_RULE.value) if self.router else AiTier.LOCAL_RULE.value,
            "last_latency_ms": getattr(self.router, "last_latency_ms", 0) if self.router else 0,
            "quota": self.store.get_daily_quota(),
            "pc_health": get_pc_health_metrics(),
            "tier_availability": tier_info.get("availability", {}),
            "ollama_models": tier_info.get("ollama_models", []),
            "phone": self.phone_telemetry,
        }

    def build_ai_sync_payload(self) -> dict[str, Any]:
        lan_ep = str(self.config.data.get("lan_endpoint") or "http://127.0.0.1:11434/v1")
        lan_ip = get_lan_ip()
        phone_ollama_ep = lan_ep.replace("127.0.0.1", lan_ip).replace("localhost", lan_ip)
        tier_info = self._compute_tier_info()
        return {
            "ollama_endpoint": phone_ollama_ep,
            "ollama_model": str(self.config.data.get("lan_model") or "llama3.2:3b"),
            "cloud1_model": str(self.config.data.get("cloud1_model") or "gemini-3.5-flash-lite"),
            "gemini_api_key": self.config.get_secret("gemini_api_key"),
            "cloud2_endpoint": str(self.config.data.get("cloud2_endpoint") or "https://api.groq.com/openai/v1"),
            "cloud2_model": str(self.config.data.get("cloud2_model") or "llama-3.1-8b-instant"),
            "cloud2_api_key": self.config.get_secret("cloud2_api_key"),
            "remote_host": get_remote_vpn_ip() or "",
            "active_tier": tier_info["effective_tier"],
            "tier_availability": tier_info.get("availability", {}),
        }

    async def broadcast_tier_status(self, force: bool = False) -> None:
        tier_info = await asyncio.to_thread(self._compute_tier_info, force)
        eff = str(tier_info["effective_tier"])
        self._last_broadcast_tier = eff
        await self.broadcast_ui("state_snapshot", await asyncio.to_thread(self.get_status, False))
        await self.send_to_phone(
            "ai_tier_status",
            {
                "active_tier": eff,
                "tier_availability": tier_info.get("availability", {}),
                "ollama_models": tier_info.get("ollama_models", []),
            },
        )

    async def push_ai_config_to_phone(self) -> bool:
        payload = await asyncio.to_thread(self.build_ai_sync_payload)
        return await self.send_to_phone("ai_config_sync", payload)

    async def broadcast_ui(self, msg_type: str, payload: dict[str, Any]) -> None:
        if not self.ui_clients:
            return
        frame = make_envelope(msg_type, payload)
        dead: list[WebSocket] = []
        for ws in list(self.ui_clients):
            try:
                await ws.send_json(frame)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.ui_clients.discard(ws)

    async def broadcast_status(self) -> None:
        await self.broadcast_ui("state_snapshot", self.get_status())

    async def send_to_phone(self, msg_type: str, payload: dict[str, Any]) -> bool:
        if self.phone_ws is None:
            return False
        try:
            await self.phone_ws.send_json(make_envelope(msg_type, payload))
            return True
        except Exception:
            self.phone_ws = None
            await self.broadcast_status()
            return False

    async def notify_phone(self, title: str, body: str, app_name: str = "SideKick PC") -> bool:
        if not bool(self.config.data.get("mirror_pc_notifications", True)):
            return False
        if "sidekick" in app_name.lower() and not title:
            return False
        return await self.send_to_phone(
            "pc_notification",
            {
                "title": str(title)[:160],
                "body": str(body)[:500],
                "app_name": str(app_name)[:80],
                "ts": now_ms(),
            },
        )

    async def register_ui(self, ws: WebSocket) -> None:
        await ws.accept()
        self.ui_clients.add(ws)
        snapshot = await asyncio.to_thread(self.get_status, False)
        await ws.send_json(make_envelope("state_snapshot", snapshot))

    def unregister_ui(self, ws: WebSocket) -> None:
        self.ui_clients.discard(ws)

    async def register_phone(self, ws: WebSocket) -> None:
        if self.phone_ws is not None and self.phone_ws is not ws:
            try:
                await self.phone_ws.close(code=1000, reason="Replaced by new phone connection")
            except Exception:
                pass
        self.phone_ws = ws
        self.latency_ms = 14 if self.latency_ms is None else self.latency_ms
        tier_info = await asyncio.to_thread(self._compute_tier_info, False)
        await self.send_to_phone(
            "hello",
            {
                "device_name": self.config.data.get("device_name"),
                "platform": "windows",
                "version": "1.8.0",
                "remote_host": get_remote_vpn_ip() or "",
                "routing_mode": self.config.data.get("routing_mode", "AUTO"),
                "dry_run": bool(self.config.data.get("dry_run", False)),
                "active_tier": tier_info["effective_tier"],
                "tier_availability": tier_info.get("availability", {}),
                "latest_apk": get_latest_apk_info(),
            },
        )
        await self.push_ai_config_to_phone()
        await self.send_to_phone(
            "automations_sync",
            {"items": [r.model_dump() for r in self.store.list_automations(limit=200)]},
        )
        await self.send_to_phone(
            "pinned_sync",
            {"items": [p.model_dump() for p in self.store.list_pinned(limit=50)]},
        )
        await self.send_to_phone(
            "custom_rules_sync",
            {"items": [r.model_dump() for r in self.store.list_custom_rules(limit=100)]},
        )
        await self.send_to_phone("pc_health", get_pc_health_metrics())
        try:
            media = await asyncio.to_thread(get_now_playing, False)
            self._last_media_snapshot = media
            await self.send_to_phone("pc_media_status", media)
        except Exception:
            pass
        await self.broadcast_status()
        if self.automations is not None:
            await self.automations.on_phone_connection(True)
        if self._heartbeat_task is None or self._heartbeat_task.done():
            self._heartbeat_task = asyncio.create_task(self._heartbeat_loop())

    async def unregister_phone(self, ws: WebSocket) -> None:
        if self.phone_ws is ws:
            self.phone_ws = None
            self.latency_ms = None
            await self.broadcast_status()
            if self.automations is not None:
                await self.automations.on_phone_connection(False)

    async def _heartbeat_loop(self) -> None:
        tick = 0
        try:
            while self.phone_ws is not None:
                await asyncio.sleep(5)
                if self.phone_ws is None:
                    break
                await self.send_to_phone("ping", {"ts": now_ms()})
                tick += 1
                if tick % 3 == 0:
                    await self.send_to_phone("pc_health", get_pc_health_metrics())
                if tick % 4 == 0:
                    try:
                        media = await asyncio.to_thread(get_now_playing, True)
                        if media != self._last_media_snapshot:
                            self._last_media_snapshot = media
                            await self.send_to_phone("pc_media_status", media)
                    except Exception:
                        pass
                    if bool(self.config.data.get("mirror_pc_notifications", True)):
                        try:
                            win_notifs = await asyncio.to_thread(poll_windows_notifications, self._seen_win_notif_ids)
                            for wn in win_notifs[:5]:
                                await self.notify_phone(wn["title"], wn["body"], wn["app_name"])
                        except Exception:
                            pass
                if tick % 6 == 0:
                    tier_info = await asyncio.to_thread(self._compute_tier_info, False)
                    eff = str(tier_info["effective_tier"])
                    if eff != self._last_broadcast_tier:
                        self._last_broadcast_tier = eff
                        await self.broadcast_status()
                        await self.send_to_phone(
                            "ai_tier_status",
                            {
                                "active_tier": eff,
                                "tier_availability": tier_info.get("availability", {}),
                                "ollama_models": tier_info.get("ollama_models", []),
                            },
                        )
        except asyncio.CancelledError:
            pass

    async def handle_phone_message(self, frame: dict[str, Any]) -> None:
        msg_type = str(frame.get("type", ""))
        payload = frame.get("payload") or {}

        if msg_type in ("hello", "telemetry"):
            device_name = str(payload.get("device_name") or self.phone_telemetry.get("device_name") or "Android Phone")
            battery_pct = payload.get("battery_pct")
            is_charging = bool(payload.get("is_charging", False))
            network_type = str(payload.get("network_type") or "wifi")
            active_tier = str(payload.get("active_tier") or AiTier.LAPTOP.value)
            self.phone_telemetry = {
                "device_name": device_name,
                "platform": str(payload.get("platform") or "android"),
                "battery_pct": battery_pct,
                "is_charging": is_charging,
                "network_type": network_type,
                "active_tier": active_tier,
                "last_seen_ts": now_ms(),
            }
            if isinstance(payload.get("is_locked"), bool):
                self.phone_locked = bool(payload["is_locked"])
            if isinstance(payload.get("installed_apps"), list):
                self.installed_apps = [str(a).strip() for a in payload["installed_apps"] if str(a).strip()][:80]
            self.store.upsert_device(
                device_name=device_name,
                platform=self.phone_telemetry["platform"],
                battery_pct=battery_pct if isinstance(battery_pct, int) else None,
                is_charging=is_charging,
            )
            await self.broadcast_status()
            if self.automations is not None:
                await self.automations.on_phone_telemetry(
                    battery_pct if isinstance(battery_pct, int) else None,
                    is_charging,
                )

        elif msg_type == "device_context":
            if isinstance(payload.get("is_locked"), bool):
                self.phone_locked = bool(payload["is_locked"])
            if isinstance(payload.get("installed_apps"), list):
                self.installed_apps = [str(a).strip() for a in payload["installed_apps"] if str(a).strip()][:80]
            await self.broadcast_status()

        elif msg_type == "notification_snapshot":
            items = payload.get("items") or []
            merged: dict[str, dict[str, Any]] = {}
            for item in items:
                if isinstance(item, dict) and item.get("key") and not _is_ignored_notification(item):
                    k = str(item["key"])
                    merged[k] = self._merge_notification(k, item)
            self.active_notifications = merged
            await self.broadcast_ui("notifications_sync", {"items": self.list_notifications()})
            await self.broadcast_status()

        elif msg_type == "notification_posted":
            key = str(payload.get("key") or "")
            if key and not _is_ignored_notification(payload):
                enriched = self._merge_notification(key, payload)
                self.active_notifications[key] = enriched
                # Trim to 50 newest notifications.
                if len(self.active_notifications) > 50:
                    oldest_key = min(
                        self.active_notifications,
                        key=lambda k: int(self.active_notifications[k].get("ts") or 0),
                    )
                    self.active_notifications.pop(oldest_key, None)
                await self.broadcast_ui("notifications_sync", {"items": self.list_notifications()})
                await self.broadcast_status()
                # Auto OTP / 2FA -> Windows Clipboard
                if bool(self.config.data.get("auto_otp_clipboard", True)):
                    otp = extract_otp_code(str(enriched.get("title") or ""), str(enriched.get("text") or ""))
                    if otp:
                        _try_write_pc_clipboard(otp)
                        self.store.add_clipboard_item(otp, source="otp")
                        app_label = str(enriched.get("app_name") or "Phone")
                        show_windows_toast(f"OTP {otp} copied", "Press Ctrl+V to paste immediately.", app_label)
                        await self.broadcast_ui("toast", {"message": f"OTP {otp} copied to clipboard!"})
                        otp_ev = TimelineEvent(
                            source="phone",
                            transcript=f"Auto-copied OTP from {app_label}",
                            status="completed",
                            ai_tier=AiTier.LOCAL_RULE.value,
                            spoken_reply=f"Copied {otp} to Windows clipboard.",
                            steps_status=[{"label": "Ready to paste (Ctrl+V)", "state": "done", "ts": now_ms()}],
                        )
                        self.store.upsert_event(otp_ev)
                        await self.broadcast_ui("timeline_upsert", otp_ev.model_dump())
                elif self._should_toast_notification(enriched):
                    show_windows_toast(
                        title=str(enriched.get("title") or ""),
                        body=str(enriched.get("text") or ""),
                        app_label=str(enriched.get("app_name") or ""),
                    )
                if self.automations is not None:
                    await self.automations.on_notification_posted(enriched)

        elif msg_type in ("pc_mouse_move", "m"):
            dx = payload.get("dx", payload.get("x", 0))
            dy = payload.get("dy", payload.get("y", 0))
            try:
                move_pc_mouse(int(dx), int(dy))
            except Exception:
                pass

        elif msg_type == "pc_mouse_click":
            btn = str(payload.get("button") or "left")
            dbl = bool(payload.get("double", False))
            click_pc_mouse(btn, dbl)

        elif msg_type == "pc_mouse_scroll":
            delta = payload.get("delta", 0)
            try:
                scroll_pc_mouse(int(delta))
            except Exception:
                pass

        elif msg_type == "custom_rule_pin":
            phrase = str(payload.get("phrase") or "").strip()
            plan_json = payload.get("plan_json")
            if phrase and isinstance(plan_json, dict):
                self.store.upsert_custom_rule(phrase, plan_json, created_by="phone")
                items = [r.model_dump() for r in self.store.list_custom_rules(limit=100)]
                await self.broadcast_ui("custom_rules_sync", {"items": items})
                await self.send_to_phone("custom_rules_sync", {"items": items})

        elif msg_type == "custom_rule_delete":
            rid = str(payload.get("id") or "")
            if rid and self.store.delete_custom_rule(rid):
                items = [r.model_dump() for r in self.store.list_custom_rules(limit=100)]
                await self.broadcast_ui("custom_rules_sync", {"items": items})
                await self.send_to_phone("custom_rules_sync", {"items": items})

        elif msg_type == "pc_control":
            cmd = str(payload.get("command") or "")
            val = payload.get("value")
            result = await asyncio.to_thread(execute_pc_control, cmd, val if isinstance(val, int) else None, self.config.data_dir)
            ev = TimelineEvent(
                source="phone",
                transcript=f"PC Control: {cmd}" + (f" ({val}%)" if val is not None else ""),
                status="completed" if result.get("ok") else "error",
                ai_tier=AiTier.LOCAL_RULE.value,
                spoken_reply=str(result.get("detail") or ""),
                steps_status=[{"label": str(result.get("detail") or cmd), "state": "done", "ts": now_ms()}],
            )
            self.store.upsert_event(ev)
            await self.broadcast_ui("timeline_upsert", ev.model_dump())
            await self.send_to_phone("pc_control_result", result)

        elif msg_type == "open_pc_app":
            app_name = str(payload.get("app_name") or "")
            url = str(payload.get("url") or "")
            result = await asyncio.to_thread(open_pc_app_or_url, app_name, url)
            ev = TimelineEvent(
                source="phone",
                transcript=f"Open on PC: {app_name or url}",
                status="completed" if result.get("ok") else "error",
                ai_tier=AiTier.LOCAL_RULE.value,
                spoken_reply=str(result.get("detail") or ""),
                steps_status=[{"label": str(result.get("detail") or "Done"), "state": "done", "ts": now_ms()}],
            )
            self.store.upsert_event(ev)
            await self.broadcast_ui("timeline_upsert", ev.model_dump())
            await self.send_to_phone("pc_control_result", result)

        elif msg_type == "notification_removed":
            key = str(payload.get("key") or "")
            if key and self.active_notifications.pop(key, None) is not None:
                await self.broadcast_ui("notifications_sync", {"items": self.list_notifications()})
                await self.broadcast_status()

        elif msg_type == "notification_reply_result":
            ok = bool(payload.get("ok", False))
            msg = str(payload.get("detail") or ("Reply sent!" if ok else "Reply failed."))
            await self.broadcast_ui("toast", {"message": msg})

        elif msg_type == "pong":
            sent_ts = payload.get("ts")
            if isinstance(sent_ts, (int, float)):
                rtt = max(1, int(now_ms() - sent_ts))
                self.latency_ms = rtt
                self.last_pong_ts = now_ms()
                await self.broadcast_status()

        elif msg_type == "timeline_upsert":
            try:
                event = TimelineEvent(**payload)
                self.store.upsert_event(event)
                await self.broadcast_ui("timeline_upsert", event.model_dump())
            except Exception:
                pass

        elif msg_type == "clipboard_push":
            text = str(payload.get("text") or "")
            if text:
                _try_write_pc_clipboard(text)
                self.store.add_clipboard_item(text, source="phone")
                event = TimelineEvent(
                    source="phone",
                    transcript=f"Clipboard pushed from phone ({len(text)} chars)",
                    status="completed",
                    ai_tier=AiTier.LOCAL_RULE.value,
                    spoken_reply="Copied to Windows clipboard.",
                    steps_status=[{"label": "Clipboard updated on PC", "state": "done", "ts": now_ms()}],
                )
                self.store.upsert_event(event)
                await self.broadcast_ui("clipboard_push", {"text": text, "source_device": payload.get("source_device", "phone")})
                await self.broadcast_ui("timeline_upsert", event.model_dump())

        elif msg_type == "quick_note":
            note = PinnedItem(
                id=str(payload.get("id") or uuid.uuid4()),
                title=str(payload.get("title") or "Quick Note"),
                body=str(payload.get("body") or ""),
                is_url=bool(payload.get("is_url", False)),
                source_device=str(payload.get("source_device") or "phone"),
            )
            self.store.upsert_pinned(note)
            event = TimelineEvent(
                source="phone",
                transcript=f"Note from phone: {note.title}",
                status="completed",
                ai_tier=AiTier.LOCAL_RULE.value,
                spoken_reply=note.body or note.title,
                steps_status=[{"label": "Saved to Widgets & Rules", "state": "done", "ts": now_ms()}],
            )
            self.store.upsert_event(event)
            await self.broadcast_ui("quick_note", note.model_dump())
            await self.broadcast_ui("pinned_sync", {"items": [p.model_dump() for p in self.store.list_pinned(limit=50)]})
            await self.broadcast_ui("timeline_upsert", event.model_dump())

        elif msg_type == "pinned_sync":
            items = payload.get("items") or []
            for raw_item in items:
                if isinstance(raw_item, dict) and raw_item.get("id"):
                    try:
                        note = PinnedItem(
                            id=str(raw_item["id"]),
                            title=str(raw_item.get("title") or "Pinned"),
                            body=str(raw_item.get("body") or ""),
                            is_url=bool(raw_item.get("is_url", False)),
                            source_device=str(raw_item.get("source_device") or "phone"),
                            ts=int(raw_item.get("ts") or now_ms()),
                        )
                        self.store.upsert_pinned(note)
                    except Exception:
                        pass
            await self.broadcast_ui("pinned_sync", {"items": [p.model_dump() for p in self.store.list_pinned(limit=50)]})

        elif msg_type == "pinned_delete":
            item_id = str(payload.get("id") or "")
            if item_id:
                self.store.delete_pinned(item_id)
                await self.broadcast_ui("pinned_sync", {"items": [p.model_dump() for p in self.store.list_pinned(limit=50)]})

        elif msg_type == "kill_switch":
            if self.on_phone_kill_switch is not None:
                await self.on_phone_kill_switch(payload)
            else:
                self.store.abort_active_events()
                await self.broadcast_ui("kill_switch", payload)
                await self.broadcast_status()

        elif msg_type == "timeline_delete":
            event_id = str(payload.get("id") or "")
            if event_id:
                self.store.delete_event(event_id)
                await self.broadcast_ui("timeline_delete", {"id": event_id})

        elif msg_type == "timeline_clear":
            self.store.clear_events()
            await self.broadcast_ui("timeline_clear", {})

        elif msg_type == "automation_upsert":
            try:
                rule = AutomationRule(
                    id=str(payload.get("id") or uuid.uuid4()),
                    name=str(payload.get("name") or "Automation")[:120],
                    enabled=bool(payload.get("enabled", True)),
                    target=str(payload.get("target") or "pc").lower(),
                    trigger_type=str(payload.get("trigger_type") or "manual"),
                    trigger_config=dict(payload.get("trigger_config") or {}),
                    action_command=str(payload.get("action_command") or "")[:400],
                    action_steps=list(payload.get("action_steps") or []),
                    created_by=str(payload.get("created_by") or "phone"),
                )
                self.store.upsert_automation(rule)
                if self.automations is not None:
                    await self.automations.sync_all()
            except Exception:
                pass

        elif msg_type == "automation_toggle":
            rule_id = str(payload.get("id") or "")
            existing = self.store.get_automation(rule_id) if rule_id else None
            if existing is not None:
                existing.enabled = bool(payload.get("enabled", not existing.enabled))
                self.store.upsert_automation(existing)
                if self.automations is not None:
                    await self.automations.sync_all()

        elif msg_type == "automation_delete":
            rule_id = str(payload.get("id") or "")
            if rule_id and self.store.delete_automation(rule_id):
                if self.automations is not None:
                    await self.automations.sync_all()

        elif msg_type == "automation_run":
            ref = str(payload.get("id") or payload.get("name_or_id") or "")
            rule = self.store.find_automation(ref) if ref else None
            if rule is not None and self.automations is not None:
                await self.automations.execute_rule(rule, reason="Triggered from phone")

    def _merge_notification(self, key: str, incoming: dict[str, Any]) -> dict[str, Any]:
        item = dict(incoming)
        pkg = str(item.get("package_name") or "")
        icon = str(item.get("app_icon") or "")
        if pkg and icon:
            self.app_icons[pkg] = icon
        elif pkg and pkg in self.app_icons:
            item["app_icon"] = self.app_icons[pkg]

        existing = self.active_notifications.get(key)
        history: list[dict[str, Any]] = []
        if existing and isinstance(existing.get("messages"), list):
            history.extend(m for m in existing["messages"] if isinstance(m, dict))

        in_msgs = item.get("messages")
        if isinstance(in_msgs, list) and in_msgs:
            history.extend(m for m in in_msgs if isinstance(m, dict))
        else:
            txt = str(item.get("text") or "").strip()
            if txt and not item.get("is_progress"):
                history.append(
                    {
                        "sender": str(item.get("title") or item.get("app_name") or "Message"),
                        "text": txt,
                        "ts": int(item.get("ts") or now_ms()),
                    }
                )

        # Deduplicate while preserving chronological order.
        deduped: list[dict[str, Any]] = []
        seen: set[tuple[str, str, int]] = set()
        for m in history:
            sender = str(m.get("sender") or "")
            text = str(m.get("text") or "").strip()
            ts = int(m.get("ts") or 0)
            if not text:
                continue
            sig = (sender, text, ts)
            if sig not in seen:
                seen.add(sig)
                deduped.append({"sender": sender, "text": text, "ts": ts})
        item["messages"] = deduped[-15:]
        return item

    def append_own_reply(self, key: str, message: str) -> None:
        existing = self.active_notifications.get(key)
        if not existing:
            return
        msgs = list(existing.get("messages") or [])
        msgs.append({"sender": "You", "text": message, "ts": now_ms()})
        existing["messages"] = msgs[-15:]
        self.active_notifications[key] = existing
