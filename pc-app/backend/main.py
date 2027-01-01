from __future__ import annotations

import asyncio
import mimetypes
import os
import re
import threading
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

from fastapi import Depends, FastAPI, File, Header, HTTPException, Query, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, Response
from fastapi.staticfiles import StaticFiles

from .apk_updates import get_latest_apk_info, get_latest_apk_path
from .automations import AutomationEngine
from .clipboard_history import ClipboardHistoryManager, write_image_to_windows_clipboard
from .config import ConfigManager, get_bundle_root
from .model_cache import get_cached_model_path, list_catalog, start_pc_cache_download
from .models import (
    AiTier,
    AutomationCreateRequest,
    AutomationPatchRequest,
    AutomationRule,
    ClipboardPushRequest,
    CommandRequest,
    KillSwitchRequest,
    NotificationDismissRequest,
    NotificationReplyRequest,
    OpenPcAppRequest,
    PcControlRequest,
    PcNotifyPhoneRequest,
    PinRuleRequest,
    PinnedItem,
    QuickNoteRequest,
    SecretsUpdateRequest,
    SettingsPatchRequest,
    TimelineEvent,
    now_ms,
    validate_action_plan,
)
from .ollama_helper import ensure_ollama_running
from .pairing import generate_qr_response
from .pc_control import (
    capture_screenshot_bytes,
    execute_pc_control,
    get_active_window_info,
    get_now_playing,
    get_pc_brightness,
    get_pc_health_metrics,
    open_pc_app_or_url,
)
from .router import InferenceRouter, run_diagnostics
from .store import SideKickStore
from .stt import VoiceRecorder
from .win_notify import show_windows_toast
from .ws_hub import WsHub

FRONTEND_DIST = get_bundle_root() / "frontend" / "dist"


def _build_m1_preview_plan(transcript: str, ai_tier: str) -> dict[str, Any]:
    """Create a schema-valid placeholder plan for Milestone 1 command dispatch."""
    lower = transcript.lower()
    if any(word in lower for word in ("text ", "sms ", "message ", "whatsapp ")):
        return {
            "schema_version": "1.0",
            "plan_id": str(uuid.uuid4()),
            "ai_tier": ai_tier,
            "spoken_reply": f"Prepared draft preview for: {transcript}",
            "requires_confirmation": True,
            "confidence": 0.9,
            "steps": [
                {
                    "action": "draft_sms",
                    "recipient_query": "Contact",
                    "body": transcript,
                }
            ],
        }
    return {
        "schema_version": "1.0",
        "plan_id": str(uuid.uuid4()),
        "ai_tier": ai_tier,
        "spoken_reply": f"Synced to SideKick timeline: {transcript}",
        "requires_confirmation": False,
        "confidence": 0.95,
        "steps": [
            {
                "action": "answer_only",
                "text": transcript,
            }
        ],
    }


def create_app(data_dir: Path | None = None) -> FastAPI:
    config = ConfigManager(data_dir=data_dir)
    store = SideKickStore(config.get_db_path())
    router = InferenceRouter(config=config, store=store)
    hub = WsHub(config=config, store=store, router=router)
    automations = AutomationEngine(config=config, store=store, hub=hub, router=router)
    hub.automations = automations
    recorder = VoiceRecorder(config=config)
    clipboard_mgr = ClipboardHistoryManager(store=store, data_dir=config.data_dir)
    transfers_dir = config.data_dir / "transfers"
    transfers_dir.mkdir(parents=True, exist_ok=True)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        automations.start()
        try:
            yield
        finally:
            await automations.stop()

    app = FastAPI(title="SideKick Companion API", version="1.8.0", lifespan=lifespan)
    app.state.config = config
    app.state.store = store
    app.state.hub = hub
    app.state.router = router
    app.state.automations = automations
    app.state.recorder = recorder
    app.state.clipboard_mgr = clipboard_mgr
    app.state.active_cancel_event = None
    app.state.active_command_task = None
    app.state.main_loop = None
    app.state.on_show_desktop = None
    app.state.on_wake_word = None

    def _on_voice_event(event_type: str, payload: dict[str, Any]) -> None:
        loop = app.state.main_loop
        if loop is None or loop.is_closed():
            return
        try:
            asyncio.run_coroutine_threadsafe(hub.broadcast_ui(event_type, payload), loop)
        except Exception:
            pass

    recorder.set_event_callback(_on_voice_event)

    async def _execute_kill_switch(payload: dict[str, Any], notify_phone: bool) -> dict[str, Any]:
        cancel_ev = app.state.active_cancel_event
        in_flight = False
        if cancel_ev is not None:
            cancel_ev.set()
            in_flight = True
        cmd_task = app.state.active_command_task
        if cmd_task is not None and not cmd_task.done():
            cmd_task.cancel()
        mic_aborted = recorder.cancel_recording()
        aborted = store.abort_active_events()
        sent = await hub.send_to_phone("kill_switch", payload) if notify_phone else False

        parts = [f"Aborted {aborted} active run(s)"]
        if in_flight:
            parts.append("cancelled in-flight AI")
        if mic_aborted:
            parts.append("stopped mic")

        event = TimelineEvent(
            source=str(payload.get("source_device") or "pc"),
            transcript="Stop / Kill Switch triggered",
            status="aborted",
            ai_tier=AiTier.LOCAL_RULE.value,
            spoken_reply=", ".join(parts) + ".",
            steps_status=[
                {
                    "label": (
                        "Signal sent to phone"
                        if (notify_phone and sent)
                        else ("Triggered from phone" if not notify_phone else "Local runs aborted (phone offline)")
                    ),
                    "state": "done",
                    "ts": now_ms(),
                }
            ],
        )
        store.upsert_event(event)
        await hub.broadcast_ui("kill_switch", payload)
        await hub.broadcast_ui("timeline_sync_all", {"items": [item.model_dump() for item in store.list_events(limit=100)]})
        return {
            "ok": True,
            "aborted_count": aborted,
            "mic_aborted": mic_aborted,
            "in_flight_cancelled": in_flight,
            "sent_to_phone": sent,
        }

    async def _handle_phone_kill(payload: dict[str, Any]) -> None:
        await _execute_kill_switch(payload, notify_phone=False)

    hub.on_phone_kill_switch = _handle_phone_kill

    app.add_middleware(
        CORSMiddleware,
        allow_origins=["*"],
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
    )

    def require_phone_token(
        authorization: str | None = Header(default=None),
        x_sidekick_token: str | None = Header(default=None),
        token: str | None = Query(default=None),
    ) -> str:
        resolved: str | None = None
        if authorization and authorization.lower().startswith("bearer "):
            resolved = authorization[7:].strip()
        elif x_sidekick_token:
            resolved = x_sidekick_token.strip()
        elif token:
            resolved = token.strip()
        if not hub.verify_token(resolved):
            raise HTTPException(status_code=401, detail="Invalid pairing token")
        return resolved or ""

    @app.get("/api/health")
    async def health() -> dict[str, Any]:
        return {"ok": True, "service": "sidekick-pc", "version": "1.8.0"}

    @app.get("/api/pc/health-metrics")
    async def api_pc_health_metrics() -> dict[str, Any]:
        return {**get_pc_health_metrics(), "active_window": get_active_window_info()}

    @app.post("/api/ollama/start")
    async def api_ollama_start() -> dict[str, Any]:
        res = await asyncio.to_thread(ensure_ollama_running, 18.0)
        router.invalidate_cache()
        await hub.broadcast_tier_status(force=True)
        return res

    @app.get("/api/pc/now-playing")
    async def api_pc_now_playing() -> dict[str, Any]:
        return await asyncio.to_thread(get_now_playing, False)

    @app.post("/api/pc/notify-phone")
    async def api_pc_notify_phone(req: PcNotifyPhoneRequest) -> dict[str, Any]:
        delivered = await hub.notify_phone(req.title, req.body, req.app_name)
        return {"ok": True, "delivered": delivered}

    @app.post("/api/voice/wake-check")
    async def api_voice_wake_check(
        file: UploadFile = File(...),
        _token: str = Depends(require_phone_token),
    ) -> dict[str, Any]:
        raw = await file.read()
        return await asyncio.to_thread(recorder.check_wake_wav, raw)

    @app.get("/api/rules")
    async def api_list_custom_rules() -> dict[str, Any]:
        return {"items": [r.model_dump() for r in store.list_custom_rules(limit=100)]}

    @app.post("/api/rules/pin")
    async def api_pin_custom_rule(req: PinRuleRequest) -> dict[str, Any]:
        rule = store.upsert_custom_rule(req.phrase, req.plan_json, created_by=req.created_by)
        items = [r.model_dump() for r in store.list_custom_rules(limit=100)]
        await hub.broadcast_ui("custom_rules_sync", {"items": items})
        await hub.send_to_phone("custom_rules_sync", {"items": items})
        return {"ok": True, "item": rule.model_dump()}

    @app.delete("/api/rules/{rule_id}")
    async def api_delete_custom_rule(rule_id: str) -> dict[str, Any]:
        deleted = store.delete_custom_rule(rule_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Rule not found")
        items = [r.model_dump() for r in store.list_custom_rules(limit=100)]
        await hub.broadcast_ui("custom_rules_sync", {"items": items})
        await hub.send_to_phone("custom_rules_sync", {"items": items})
        return {"ok": True, "id": rule_id}

    @app.get("/api/queue")
    async def api_list_queue() -> dict[str, Any]:
        return {"items": [q.model_dump() for q in store.list_queued_commands(limit=50)]}

    @app.post("/api/queue/{item_id}/retry")
    async def api_retry_queued(item_id: str) -> dict[str, Any]:
        q = store.get_queued_command(item_id)
        if q is None:
            raise HTTPException(status_code=404, detail="Queued command not found")
        store.update_queued_status(item_id, "retried")
        items = [it.model_dump() for it in store.list_queued_commands(limit=50)]
        await hub.broadcast_ui("queue_sync", {"items": items})
        if q.plan_json is not None and hub.phone_ws is not None:
            dispatched = await hub.send_to_phone(
                "command_dispatch",
                {
                    "event_id": str(uuid.uuid4()),
                    "transcript": q.transcript,
                    "source": q.source,
                    "dry_run": False,
                    "approved": True,
                    "ai_tier": AiTier.LOCAL_RULE.value,
                    "plan": q.plan_json,
                },
            )
            return {"ok": True, "dispatched_to_phone": dispatched}
        res = await submit_command(CommandRequest(transcript=q.transcript, source=q.source))
        return res

    @app.delete("/api/queue/{item_id}")
    async def api_delete_queued(item_id: str) -> dict[str, Any]:
        deleted = store.delete_queued_command(item_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Queued command not found")
        items = [it.model_dump() for it in store.list_queued_commands(limit=50)]
        await hub.broadcast_ui("queue_sync", {"items": items})
        return {"ok": True, "id": item_id}

    @app.post("/api/desktop/show")
    async def desktop_show() -> dict[str, Any]:
        cb = app.state.on_show_desktop
        if cb is None:
            raise HTTPException(status_code=503, detail="No desktop window attached")
        try:
            res = cb()
        except Exception:
            raise HTTPException(status_code=503, detail="Desktop window unavailable")
        if isinstance(res, dict) and res.get("ok") is False:
            raise HTTPException(status_code=503, detail="Desktop window unavailable")
        return {"ok": True}

    @app.post("/api/pc/control")
    async def api_pc_control(req: PcControlRequest) -> dict[str, Any]:
        res = await asyncio.to_thread(execute_pc_control, req.command, req.value, config.data_dir)
        return res

    @app.post("/api/pc/open")
    async def api_pc_open(req: OpenPcAppRequest) -> dict[str, Any]:
        return await asyncio.to_thread(open_pc_app_or_url, req.app_name, req.url)

    @app.get("/api/pc/brightness")
    async def api_pc_brightness() -> dict[str, Any]:
        val = await asyncio.to_thread(get_pc_brightness)
        return {"ok": val is not None, "brightness": val}

    @app.get("/api/pc/screenshot")
    async def api_pc_screenshot() -> Response:
        raw = await asyncio.to_thread(capture_screenshot_bytes, config.data_dir)
        return Response(content=raw, media_type="image/jpeg")

    @app.get("/api/apk/latest")
    async def apk_latest() -> dict[str, Any]:
        return get_latest_apk_info()

    @app.get("/api/apk/download")
    async def apk_download(_token: str = Depends(require_phone_token)) -> FileResponse:
        apk_path = get_latest_apk_path()
        if apk_path is None or not apk_path.exists():
            raise HTTPException(status_code=404, detail="No SideKick APK found")
        return FileResponse(
            path=str(apk_path),
            filename=apk_path.name,
            media_type="application/vnd.android.package-archive",
        )

    @app.get("/api/status")
    async def status() -> dict[str, Any]:
        return hub.get_status()

    @app.get("/api/models/catalog")
    async def models_catalog() -> dict[str, Any]:
        return {"items": list_catalog()}

    @app.post("/api/models/cache/{model_id}")
    async def cache_model(model_id: str) -> dict[str, Any]:
        res = start_pc_cache_download(model_id)
        if not res.get("ok"):
            raise HTTPException(status_code=404, detail=res.get("error", "Unknown model"))
        return res

    @app.get("/api/models/download/{filename}")
    async def download_cached_model(filename: str, _token: str = Depends(require_phone_token)) -> FileResponse:
        path = get_cached_model_path(filename)
        if path is None:
            raise HTTPException(status_code=404, detail="Model not cached on PC")
        return FileResponse(path=str(path), filename=path.name, media_type="application/octet-stream")

    @app.post("/api/sync/ai-config")
    async def sync_ai_config() -> dict[str, Any]:
        pushed = await hub.push_ai_config_to_phone()
        return {"ok": True, "pushed_to_phone": pushed}

    @app.get("/api/pairing/qr")
    async def get_pairing_qr() -> dict[str, Any]:
        return generate_qr_response(config)

    @app.post("/api/pairing/rotate")
    async def rotate_pairing_qr() -> dict[str, Any]:
        config.rotate_pairing_token()
        if hub.phone_ws is not None:
            try:
                await hub.phone_ws.close(code=4401, reason="Pairing token rotated")
            except Exception:
                pass
            hub.phone_ws = None
            hub.latency_ms = None
            await hub.broadcast_status()
        return generate_qr_response(config)

    @app.get("/api/timeline")
    async def list_timeline(limit: int = Query(default=100, ge=1, le=500)) -> dict[str, Any]:
        return {"items": [item.model_dump() for item in store.list_events(limit=limit)]}

    @app.delete("/api/timeline/{event_id}")
    async def delete_timeline_event(event_id: str) -> dict[str, Any]:
        deleted = store.delete_event(event_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Event not found")
        await hub.broadcast_ui("timeline_delete", {"id": event_id})
        await hub.send_to_phone("timeline_delete", {"id": event_id})
        return {"ok": True, "id": event_id}

    @app.delete("/api/timeline")
    async def clear_timeline() -> dict[str, Any]:
        count = store.clear_events()
        await hub.broadcast_ui("timeline_clear", {})
        await hub.send_to_phone("timeline_clear", {})
        return {"ok": True, "deleted": count}

    @app.post("/api/timeline/sync")
    async def sync_timeline(event: TimelineEvent, _token: str = Depends(require_phone_token)) -> dict[str, Any]:
        store.upsert_event(event)
        await hub.broadcast_ui("timeline_upsert", event.model_dump())
        return {"ok": True, "event": event.model_dump()}

    @app.post("/api/command")
    async def submit_command(req: CommandRequest) -> dict[str, Any]:
        dry_run = bool(config.data.get("dry_run", False)) if req.dry_run is None else req.dry_run
        cancel_event = threading.Event()
        app.state.active_cancel_event = cancel_event
        app.state.active_command_task = asyncio.current_task()
        try:
            ctx = hub.build_router_context(store)
            plan, tier, trace = await asyncio.to_thread(router.route, req.transcript, cancel_event, ctx)
        except asyncio.CancelledError:
            cancel_event.set()
            aborted_event = TimelineEvent(
                source=req.source,
                transcript=req.transcript,
                status="aborted",
                ai_tier=AiTier.LOCAL_RULE.value,
                spoken_reply="Aborted via Stop / Kill Switch.",
                steps_status=[{"label": "Cancelled mid-flight", "state": "done", "ts": now_ms()}],
                dry_run=dry_run,
            )
            store.upsert_event(aborted_event)
            await hub.broadcast_ui("timeline_upsert", aborted_event.model_dump())
            return {"ok": False, "aborted": True, "dispatched_to_phone": False, "event": aborted_event.model_dump()}
        finally:
            if app.state.active_cancel_event is cancel_event:
                app.state.active_cancel_event = None
                app.state.active_command_task = None

        if cancel_event.is_set():
            aborted_event = TimelineEvent(
                source=req.source,
                transcript=req.transcript,
                status="aborted",
                ai_tier=AiTier.LOCAL_RULE.value,
                spoken_reply="Aborted via Stop / Kill Switch.",
                steps_status=[{"label": note, "state": "done", "ts": now_ms()} for note in trace],
                dry_run=dry_run,
            )
            store.upsert_event(aborted_event)
            await hub.broadcast_ui("timeline_upsert", aborted_event.model_dump())
            await hub.broadcast_status()
            return {"ok": False, "aborted": True, "dispatched_to_phone": False, "event": aborted_event.model_dump()}

        valid, errors = validate_action_plan(plan)
        if not valid:
            raise HTTPException(status_code=422, detail={"errors": errors})

        dispatched = False
        steps_list = plan.get("steps") or []
        automation_steps = [
            s
            for s in steps_list
            if isinstance(s, dict) and s.get("action") in ("create_automation", "run_automation", "manage_automation")
        ]
        pc_steps = [
            s
            for s in steps_list
            if isinstance(s, dict) and s.get("action") in ("pc_control", "open_pc_app")
        ]
        msg_actions = {"draft_sms", "send_sms", "draft_whatsapp", "send_app_message", "reply_notification"}
        confirm_msgs = bool(config.data.get("confirm_before_sending_messages", False))
        has_msg_step = any(isinstance(s, dict) and s.get("action") in msg_actions for s in steps_list)
        if confirm_msgs and has_msg_step:
            plan["requires_confirmation"] = True
        needs_origin_confirm = (not dry_run) and bool(plan.get("requires_confirmation")) and (req.source == "pc")

        steps_status = [
            {
                "label": note,
                "state": "done",
                "ts": now_ms(),
            }
            for note in trace
        ]

        if not dry_run and not needs_origin_confirm and automation_steps and len(automation_steps) == len(steps_list):
            auto_logs = await automations.apply_plan_automation_steps(automation_steps, source=req.source)
            for line in auto_logs:
                steps_status.append({"label": line, "state": "done", "ts": now_ms()})
            status_str = "completed"
        elif not dry_run and not needs_origin_confirm and pc_steps and len(pc_steps) == len(steps_list):
            for s in pc_steps:
                if s.get("action") == "pc_control":
                    res = await asyncio.to_thread(
                        execute_pc_control, str(s.get("command") or ""), s.get("value"), config.data_dir
                    )
                    steps_status.append({"label": str(res.get("detail") or "Executed on PC"), "state": "done", "ts": now_ms()})
                else:
                    res = await asyncio.to_thread(
                        open_pc_app_or_url, str(s.get("app_name") or ""), str(s.get("url") or "")
                    )
                    steps_status.append({"label": str(res.get("detail") or "Executed on PC"), "state": "done", "ts": now_ms()})
            status_str = "completed"
        elif dry_run:
            status_str = "dry_run"
        elif needs_origin_confirm:
            status_str = "awaiting_confirmation"
            steps_status.append({"label": "Awaiting your approval on PC", "state": "active", "ts": now_ms()})
        elif tier == AiTier.QUEUED.value and hub.phone_ws is None:
            status_str = "queued"
        elif plan.get("requires_confirmation"):
            status_str = "awaiting_confirmation"
        elif hub.phone_ws is not None:
            status_str = "pending"
        else:
            status_str = "completed"

        event = TimelineEvent(
            source=req.source,
            transcript=req.transcript,
            status=status_str,
            ai_tier=tier,
            spoken_reply=str(plan["spoken_reply"]),
            steps_status=steps_status,
            plan_json=plan,
            requires_confirmation=bool(plan["requires_confirmation"]),
            dry_run=dry_run,
        )
        store.upsert_event(event)
        await hub.broadcast_ui("timeline_upsert", event.model_dump())
        await hub.broadcast_status()

        # Origin-side Safety Gate: do NOT dispatch to phone until approved on PC.
        handled_locally = (pc_steps and len(pc_steps) == len(steps_list)) or (
            automation_steps and len(automation_steps) == len(steps_list)
        )
        if not dry_run and not needs_origin_confirm and not handled_locally:
            dispatched = await hub.send_to_phone(
                "command_dispatch",
                {
                    "event_id": event.id,
                    "transcript": event.transcript,
                    "source": event.source,
                    "dry_run": dry_run,
                    "approved": True,
                    "ai_tier": tier,
                    "plan": plan,
                },
            )
            if not dispatched and hub.phone_ws is None and status_str in ("pending", "queued"):
                store.add_queued_command(
                    transcript=event.transcript,
                    source=event.source,
                    plan_json=plan,
                    reason="Phone offline",
                    ttl_minutes=15,
                )
                await hub.broadcast_ui("queue_sync", {"items": [it.model_dump() for it in store.list_queued_commands(limit=50)]})

        return {
            "ok": True,
            "dispatched_to_phone": dispatched,
            "awaiting_pc_approval": needs_origin_confirm,
            "event": event.model_dump(),
        }

    @app.post("/api/command/{event_id}/approve")
    async def approve_command(event_id: str) -> dict[str, Any]:
        event = store.get_event(event_id)
        if event is None or event.plan_json is None:
            raise HTTPException(status_code=404, detail="Pending command not found")
        event.requires_confirmation = False
        event.status = "pending" if hub.phone_ws is not None else "queued"
        event.steps_status = [s for s in event.steps_status if s.get("label") != "Awaiting your approval on PC"]
        event.steps_status.append({"label": "Approved on PC", "state": "done", "ts": now_ms()})
        store.upsert_event(event)
        await hub.broadcast_ui("timeline_upsert", event.model_dump())

        dispatched = await hub.send_to_phone(
            "command_dispatch",
            {
                "event_id": event.id,
                "transcript": event.transcript,
                "source": event.source,
                "dry_run": False,
                "approved": True,
                "ai_tier": event.ai_tier,
                "plan": event.plan_json,
            },
        )
        return {"ok": True, "dispatched_to_phone": dispatched, "event": event.model_dump()}

    @app.post("/api/command/{event_id}/cancel")
    async def cancel_command(event_id: str) -> dict[str, Any]:
        event = store.get_event(event_id)
        if event is None:
            raise HTTPException(status_code=404, detail="Command not found")
        event.requires_confirmation = False
        event.status = "aborted"
        event.spoken_reply = "Cancelled on PC."
        event.steps_status = [s for s in event.steps_status if s.get("label") != "Awaiting your approval on PC"]
        event.steps_status.append({"label": "Cancelled on PC", "state": "done", "ts": now_ms()})
        store.upsert_event(event)
        await hub.broadcast_ui("timeline_upsert", event.model_dump())
        return {"ok": True, "event": event.model_dump()}

    @app.get("/api/notifications")
    async def list_notifications() -> dict[str, Any]:
        return {"items": hub.list_notifications()}

    @app.post("/api/notifications/reply")
    async def reply_notification(req: NotificationReplyRequest) -> dict[str, Any]:
        delivered = await hub.send_to_phone(
            "notification_reply",
            {
                "key": req.key,
                "message": req.message,
                "app_name": req.app_name,
                "sender": req.sender,
            },
        )
        label = req.sender or req.app_name or "notification"
        event = TimelineEvent(
            source="pc",
            transcript=f"Reply → {label}: {req.message}",
            status="completed" if delivered else "queued",
            ai_tier=AiTier.LOCAL_RULE.value if delivered else AiTier.QUEUED.value,
            spoken_reply="Sent quick-reply to phone." if delivered else "Phone offline — reply not sent.",
            steps_status=[
                {
                    "label": "Quick-reply sent over LAN" if delivered else "Phone offline",
                    "state": "done" if delivered else "pending",
                    "ts": now_ms(),
                }
            ],
        )
        store.upsert_event(event)
        if delivered:
            hub.append_own_reply(req.key, req.message)
            await hub.broadcast_ui("notifications_sync", {"items": hub.list_notifications()})
        await hub.broadcast_ui("timeline_upsert", event.model_dump())
        return {"ok": True, "delivered": delivered, "event": event.model_dump()}

    @app.post("/api/notifications/dismiss")
    async def dismiss_notification(req: NotificationDismissRequest) -> dict[str, Any]:
        hub.active_notifications.pop(req.key, None)
        await hub.send_to_phone("notification_dismiss", {"key": req.key})
        await hub.broadcast_ui("notifications_sync", {"items": hub.list_notifications()})
        await hub.broadcast_status()
        return {"ok": True}

    @app.get("/api/voice/status")
    async def voice_status() -> dict[str, Any]:
        return recorder.get_status()

    @app.post("/api/voice/start")
    async def voice_start() -> dict[str, Any]:
        app.state.main_loop = asyncio.get_running_loop()
        return recorder.start_recording(auto_stop=True)

    @app.post("/api/voice/stop")
    async def voice_stop() -> dict[str, Any]:
        app.state.main_loop = asyncio.get_running_loop()
        return await asyncio.to_thread(recorder.stop_and_transcribe)

    @app.post("/api/voice/cancel")
    async def voice_cancel() -> dict[str, Any]:
        return {"ok": recorder.cancel_recording()}

    @app.post("/api/secrets")
    async def update_secrets(req: SecretsUpdateRequest) -> dict[str, Any]:
        if req.gemini_api_key is not None:
            config.set_secret("gemini_api_key", req.gemini_api_key)
        if req.cloud2_api_key is not None:
            config.set_secret("cloud2_api_key", req.cloud2_api_key)
        router.invalidate_cache()
        await hub.broadcast_tier_status(force=True)
        pushed = await hub.push_ai_config_to_phone()
        return {"ok": True, "secrets": config.secrets_status(), "pushed_to_phone": pushed}

    @app.post("/api/diagnostics/test")
    async def test_diagnostics() -> dict[str, Any]:
        return await asyncio.to_thread(
            run_diagnostics,
            config,
            hub.phone_ws is not None,
            hub.latency_ms,
            recorder.get_status(),
        )

    @app.get("/api/clipboard/history")
    async def list_clipboard_history(refresh_win: bool = Query(default=True)) -> dict[str, Any]:
        items = await asyncio.to_thread(clipboard_mgr.get_items, refresh_win, 50)
        return {"items": items}

    @app.get("/api/clipboard/image/{item_id}")
    async def get_clipboard_image(item_id: str) -> FileResponse:
        item = store.get_clipboard_item(item_id)
        if not item or item.get("item_type") != "image" or not item.get("image_path"):
            raise HTTPException(status_code=404, detail="Clipboard image not found")
        p = Path(str(item["image_path"]))
        if not p.exists() or not p.is_file():
            raise HTTPException(status_code=404, detail="Image file missing")
        return FileResponse(path=str(p), filename=p.name, media_type="image/png")

    @app.post("/api/clipboard/push-image")
    async def push_clipboard_image(payload: dict[str, Any] | None = None) -> dict[str, Any]:
        item_id = str((payload or {}).get("item_id") or "").strip()
        item = store.get_clipboard_item(item_id) if item_id else None
        if item is None:
            item = await asyncio.to_thread(clipboard_mgr.capture_current_image, "windows", True)
        if item is None or item.get("item_type") != "image":
            return {"ok": False, "delivered": False, "error": "No image or screenshot found in clipboard."}
        delivered = await hub.send_to_phone(
            "clipboard_image_push",
            {
                "id": item["id"],
                "filename": f"sidekick_clip_{item['id'][:8]}.png",
                "mime_type": "image/png",
                "download_path": f"/api/clipboard/image/{item['id']}",
            },
        )
        ev = TimelineEvent(
            source="pc",
            transcript=f"Clipboard Image → Phone: {item.get('text') or 'Image'}",
            status="completed" if delivered else "queued",
            ai_tier=AiTier.LOCAL_RULE.value if delivered else AiTier.QUEUED.value,
            spoken_reply="Sent image to phone clipboard." if delivered else "Phone offline — image queued.",
            steps_status=[{"label": "Delivered image over LAN" if delivered else "Phone offline", "state": "done" if delivered else "pending", "ts": now_ms()}],
        )
        store.upsert_event(ev)
        await hub.broadcast_ui("timeline_upsert", ev.model_dump())
        return {"ok": True, "delivered": delivered, "item": item}

    @app.post("/api/clipboard/from-phone-image")
    async def clipboard_from_phone_image(
        file: UploadFile = File(...),
        _token: str = Depends(require_phone_token),
    ) -> dict[str, Any]:
        raw = await file.read()
        if not raw:
            raise HTTPException(status_code=400, detail="Empty image")
        label = (file.filename or "Photo from phone").strip()[:120]
        item = await asyncio.to_thread(clipboard_mgr.save_incoming_image, raw, label, "phone")
        copied = await asyncio.to_thread(write_image_to_windows_clipboard, raw)
        show_windows_toast("Photo copied from phone", "Press Ctrl+V to paste immediately.", "SideKick Clipboard")
        await hub.broadcast_ui("clipboard_push", {"text": label, "source_device": "phone", "item_type": "image"})
        ev = TimelineEvent(
            source="phone",
            transcript=f"Image pushed from phone: {label}",
            status="completed",
            ai_tier=AiTier.LOCAL_RULE.value,
            spoken_reply="Copied photo to Windows clipboard." if copied else "Saved image from phone.",
            steps_status=[{"label": "Ready to paste (Ctrl+V)" if copied else "Saved in clipboard history", "state": "done", "ts": now_ms()}],
        )
        store.upsert_event(ev)
        await hub.broadcast_ui("timeline_upsert", ev.model_dump())
        return {"ok": True, "copied_to_clipboard": copied, "item": item}

    def _safe_filename(name: str) -> str:
        base = Path(name or "file.bin").name
        cleaned = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", base).strip(" .")
        return cleaned[:160] or "file.bin"

    @app.get("/api/files")
    async def list_files() -> dict[str, Any]:
        return {"items": store.list_file_transfers(limit=40)}

    @app.post("/api/files/send-to-phone")
    async def send_file_to_phone(file: UploadFile = File(...)) -> dict[str, Any]:
        safe_name = _safe_filename(file.filename or "file.bin")
        tid = str(uuid.uuid4())
        out_path = transfers_dir / f"{tid[:8]}_{safe_name}"
        size = 0
        with open(out_path, "wb") as f:
            while True:
                chunk = await file.read(1024 * 1024)
                if not chunk:
                    break
                f.write(chunk)
                size += len(chunk)
        mime = file.content_type or mimetypes.guess_type(safe_name)[0] or "application/octet-stream"
        rec = store.add_file_transfer(
            filename=safe_name,
            size_bytes=size,
            mime_type=mime,
            direction="pc_to_phone",
            file_path=str(out_path),
            transfer_id=tid,
        )
        delivered = await hub.send_to_phone(
            "file_incoming",
            {
                "id": tid,
                "filename": safe_name,
                "size_bytes": size,
                "mime_type": mime,
                "download_path": f"/api/files/download/{tid}",
            },
        )
        await hub.broadcast_ui("files_sync", {"items": store.list_file_transfers(limit=40)})
        return {"ok": True, "delivered": delivered, "item": {k: v for k, v in rec.items() if k != "file_path"}}

    @app.get("/api/files/download/{transfer_id}")
    async def download_file_transfer(transfer_id: str, _token: str = Depends(require_phone_token)) -> FileResponse:
        rec = store.get_file_transfer(transfer_id)
        if not rec:
            raise HTTPException(status_code=404, detail="Transfer not found")
        p = Path(str(rec["file_path"]))
        if not p.exists() or not p.is_file():
            raise HTTPException(status_code=404, detail="File no longer available on PC")
        return FileResponse(path=str(p), filename=str(rec["filename"]), media_type=str(rec["mime_type"]))

    @app.post("/api/files/upload-from-phone")
    async def upload_file_from_phone(
        file: UploadFile = File(...),
        _token: str = Depends(require_phone_token),
    ) -> dict[str, Any]:
        safe_name = _safe_filename(file.filename or "file.bin")
        tid = str(uuid.uuid4())
        out_path = transfers_dir / safe_name
        if out_path.exists():
            out_path = transfers_dir / f"{out_path.stem}_{tid[:6]}{out_path.suffix}"
        size = 0
        with open(out_path, "wb") as f:
            while True:
                chunk = await file.read(1024 * 1024)
                if not chunk:
                    break
                f.write(chunk)
                size += len(chunk)
        mime = file.content_type or mimetypes.guess_type(safe_name)[0] or "application/octet-stream"
        rec = store.add_file_transfer(
            filename=out_path.name,
            size_bytes=size,
            mime_type=mime,
            direction="phone_to_pc",
            file_path=str(out_path),
            transfer_id=tid,
        )
        show_windows_toast(f"File received: {out_path.name}", f"Saved to {transfers_dir}", "SideKick Transfer")
        await hub.broadcast_ui("files_sync", {"items": store.list_file_transfers(limit=40)})
        await hub.broadcast_ui("toast", {"message": f"Received {out_path.name} from phone"})
        return {"ok": True, "item": {k: v for k, v in rec.items() if k != "file_path"}}

    @app.post("/api/files/open-folder")
    async def open_transfers_folder() -> dict[str, Any]:
        transfers_dir.mkdir(parents=True, exist_ok=True)
        try:
            os.startfile(str(transfers_dir))
            return {"ok": True, "path": str(transfers_dir)}
        except Exception as exc:
            return {"ok": False, "error": str(exc)}

    @app.delete("/api/files/{transfer_id}")
    async def delete_file_transfer(transfer_id: str) -> dict[str, Any]:
        removed = store.delete_file_transfer(transfer_id)
        if not removed:
            raise HTTPException(status_code=404, detail="Transfer not found")
        try:
            p = Path(str(removed["file_path"]))
            if p.exists():
                p.unlink()
        except Exception:
            pass
        await hub.broadcast_ui("files_sync", {"items": store.list_file_transfers(limit=40)})
        return {"ok": True, "id": transfer_id}

    @app.delete("/api/clipboard/history/{item_id}")
    async def delete_clipboard_history_item(item_id: str) -> dict[str, Any]:
        deleted = store.delete_clipboard_item(item_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Clipboard item not found")
        return {"ok": True, "id": item_id}

    @app.post("/api/clipboard/push")
    async def push_clipboard(req: ClipboardPushRequest) -> dict[str, Any]:
        text = req.text
        if not text:
            try:
                import pyperclip

                text = pyperclip.paste()
            except Exception:
                text = ""
        if not text:
            raise HTTPException(status_code=400, detail="Clipboard is empty")

        store.add_clipboard_item(text, source=req.source_device or "pc")
        delivered = await hub.send_to_phone(
            "clipboard_push",
            {"text": text, "source_device": config.data.get("device_name", "pc")},
        )
        preview = text.strip().replace("\n", " ")[:48]
        event = TimelineEvent(
            source="pc",
            transcript=f"Clipboard Push → Phone ({len(text)} chars): {preview}",
            status="completed" if delivered else "queued",
            ai_tier=AiTier.LOCAL_RULE.value if delivered else AiTier.QUEUED.value,
            spoken_reply="Sent to phone clipboard." if delivered else "Phone offline — clipboard queued.",
            steps_status=[
                {
                    "label": "Delivered to phone over LAN" if delivered else "Phone not connected",
                    "state": "done" if delivered else "pending",
                    "ts": now_ms(),
                }
            ],
        )
        store.upsert_event(event)
        await hub.broadcast_ui("timeline_upsert", event.model_dump())
        return {"ok": True, "delivered": delivered, "length": len(text), "preview": preview, "event": event.model_dump()}

    @app.post("/api/note/send")
    async def send_quick_note(req: QuickNoteRequest) -> dict[str, Any]:
        note = PinnedItem(
            title=req.title,
            body=req.body,
            is_url=req.is_url or req.body.startswith(("http://", "https://")),
            source_device=str(config.data.get("device_name", "pc")),
        )
        store.upsert_pinned(note)
        delivered = await hub.send_to_phone("quick_note", note.model_dump())

        event = TimelineEvent(
            source="pc",
            transcript=f"Quick Note → Phone: {note.title}",
            status="completed" if delivered else "queued",
            ai_tier=AiTier.LOCAL_RULE.value if delivered else AiTier.QUEUED.value,
            spoken_reply=note.body or note.title,
            steps_status=[
                {
                    "label": "Pinned locally & sent to phone" if delivered else "Pinned locally (phone offline)",
                    "state": "done" if delivered else "pending",
                    "ts": now_ms(),
                }
            ],
        )
        store.upsert_event(event)
        await hub.broadcast_ui("quick_note", note.model_dump())
        await hub.broadcast_ui("timeline_upsert", event.model_dump())
        return {"ok": True, "delivered": delivered, "note": note.model_dump(), "event": event.model_dump()}

    @app.get("/api/pinned")
    async def list_pinned() -> dict[str, Any]:
        return {"items": [item.model_dump() for item in store.list_pinned()]}

    @app.get("/api/automations")
    async def list_automations() -> dict[str, Any]:
        return {"items": [r.model_dump() for r in store.list_automations(limit=200)]}

    @app.post("/api/automations")
    async def create_automation(req: AutomationCreateRequest) -> dict[str, Any]:
        target = req.target.strip().lower()
        if target not in ("pc", "phone", "both"):
            target = "pc"
        rule = AutomationRule(
            name=req.name.strip(),
            enabled=req.enabled,
            target=target,
            trigger_type=req.trigger_type.strip().lower(),
            trigger_config=dict(req.trigger_config or {}),
            action_command=req.action_command.strip(),
            action_steps=list(req.action_steps or []),
            created_by="pc",
        )
        store.upsert_automation(rule)
        await automations.sync_all()
        return {"ok": True, "item": rule.model_dump()}

    @app.patch("/api/automations/{rule_id}")
    async def patch_automation(rule_id: str, req: AutomationPatchRequest) -> dict[str, Any]:
        existing = store.get_automation(rule_id)
        if existing is None:
            raise HTTPException(status_code=404, detail="Automation not found")
        updates = req.model_dump(exclude_none=True)
        for k, v in updates.items():
            setattr(existing, k, v)
        store.upsert_automation(existing)
        await automations.sync_all()
        return {"ok": True, "item": existing.model_dump()}

    @app.delete("/api/automations/{rule_id}")
    async def delete_automation(rule_id: str) -> dict[str, Any]:
        deleted = store.delete_automation(rule_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Automation not found")
        await automations.sync_all()
        return {"ok": True, "id": rule_id}

    @app.post("/api/automations/{rule_id}/run")
    async def run_automation(rule_id: str) -> dict[str, Any]:
        existing = store.find_automation(rule_id)
        if existing is None:
            raise HTTPException(status_code=404, detail="Automation not found")
        return await automations.execute_rule(existing, reason="Manual run from PC")

    @app.delete("/api/pinned/{item_id}")
    async def delete_pinned(item_id: str) -> dict[str, Any]:
        deleted = store.delete_pinned(item_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Pinned item not found")
        await hub.broadcast_ui("pinned_sync", {"items": [p.model_dump() for p in store.list_pinned(limit=50)]})
        await hub.send_to_phone("pinned_delete", {"id": item_id})
        return {"ok": True}

    @app.post("/api/kill")
    async def trigger_kill_switch(req: KillSwitchRequest | None = None) -> dict[str, Any]:
        payload = (req or KillSwitchRequest()).model_dump()
        return await _execute_kill_switch(payload, notify_phone=True)

    @app.patch("/api/settings")
    async def update_settings(req: SettingsPatchRequest) -> dict[str, Any]:
        updates = req.model_dump(exclude_none=True)
        if "routing_mode" in updates:
            updates["routing_mode"] = updates["routing_mode"].value
        config.update(updates)
        if "wake_word_enabled" in updates:
            if updates["wake_word_enabled"]:
                wake_cb = app.state.on_wake_word or (lambda: None)
                recorder.start_wake_word(wake_cb)
            else:
                recorder.stop_wake_word()
        router.invalidate_cache()
        await hub.broadcast_tier_status(force=True)
        await hub.push_ai_config_to_phone()
        await hub.send_to_phone(
            "hello",
            {
                "device_name": config.data.get("device_name"),
                "platform": "windows",
                "version": "1.8.0",
                "routing_mode": config.data.get("routing_mode"),
                "dry_run": bool(config.data.get("dry_run", False)),
            },
        )
        return hub.get_status()

    @app.websocket("/ws/phone")
    async def ws_phone(ws: WebSocket) -> None:
        auth_header = ws.headers.get("authorization")
        token = ws.query_params.get("token")
        if not token and auth_header and auth_header.lower().startswith("bearer "):
            token = auth_header[7:].strip()

        if not hub.verify_token(token):
            await ws.close(code=4401, reason="Unauthorized")
            return

        await ws.accept()
        await hub.register_phone(ws)
        try:
            while True:
                data = await ws.receive_json()
                if isinstance(data, dict):
                    await hub.handle_phone_message(data)
        except (WebSocketDisconnect, RuntimeError):
            pass
        finally:
            await hub.unregister_phone(ws)

    @app.websocket("/ws/ui")
    async def ws_ui(ws: WebSocket) -> None:
        app.state.main_loop = asyncio.get_running_loop()
        await hub.register_ui(ws)
        try:
            while True:
                # Keep-alive channel; UI invokes REST actions for mutations.
                await ws.receive_text()
        except WebSocketDisconnect:
            pass
        finally:
            hub.unregister_ui(ws)

    if FRONTEND_DIST.exists():
        assets_dir = FRONTEND_DIST / "assets"
        if assets_dir.exists():
            app.mount("/assets", StaticFiles(directory=str(assets_dir)), name="assets")

        @app.get("/{full_path:path}")
        async def serve_spa(full_path: str) -> FileResponse:
            candidate = FRONTEND_DIST / full_path
            if full_path and candidate.exists() and candidate.is_file():
                return FileResponse(str(candidate))
            return FileResponse(str(FRONTEND_DIST / "index.html"))

    return app


app = create_app()
