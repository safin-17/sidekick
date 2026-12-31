from __future__ import annotations

import asyncio
import datetime as dt
import time
import uuid
from typing import Any

from .models import AiTier, AutomationRule, TimelineEvent, now_ms
from .pc_control import execute_pc_control, open_pc_app_or_url
from .win_notify import show_windows_toast

_AUTOMATION_ACTIONS = {"create_automation", "run_automation", "manage_automation"}
_DAY_CODES = ("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")


def _try_copy_clipboard(text: str) -> None:
    try:
        import pyperclip

        pyperclip.copy(text)
    except Exception:
        pass


class AutomationEngine:
    """Evaluates scheduled and event-driven automations across Windows PC and Android."""

    def __init__(self, config: Any, store: Any, hub: Any, router: Any) -> None:
        self.config = config
        self.store = store
        self.hub = hub
        self.router = router
        self._task: asyncio.Task[None] | None = None
        self._stop_event = asyncio.Event()
        self._last_battery: int | None = None
        self._last_charging: bool | None = None
        self._cooldowns: dict[str, float] = {}

    def start(self) -> None:
        if self._task is not None and not self._task.done():
            return
        self._stop_event.clear()
        self._task = asyncio.create_task(self._scheduler_loop())

    async def stop(self) -> None:
        self._stop_event.set()
        if self._task is not None and not self._task.done():
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
        self._task = None

    def _can_fire_event(self, rule_id: str, cooldown_s: float = 60.0) -> bool:
        now = time.monotonic()
        last = self._cooldowns.get(rule_id)
        if last is not None and (now - last) < cooldown_s:
            return False
        self._cooldowns[rule_id] = now
        return True

    async def sync_all(self) -> None:
        payload = {"items": [r.model_dump() for r in self.store.list_automations(limit=200)]}
        await self.hub.broadcast_ui("automations_sync", payload)
        await self.hub.send_to_phone("automations_sync", payload)

    async def _scheduler_loop(self) -> None:
        try:
            while not self._stop_event.is_set():
                try:
                    await self.evaluate_time_triggers()
                except Exception:
                    pass
                try:
                    await asyncio.wait_for(self._stop_event.wait(), timeout=15.0)
                except asyncio.TimeoutError:
                    continue
        except asyncio.CancelledError:
            pass

    async def evaluate_time_triggers(self, now_dt: dt.datetime | None = None) -> list[str]:
        current = now_dt or dt.datetime.now()
        current_ms = int(current.timestamp() * 1000)
        hhmm = current.strftime("%H:%M")
        day_code = _DAY_CODES[current.weekday()]
        fired: list[str] = []

        for rule in self.store.list_automations(limit=200):
            if not rule.enabled:
                continue
            cfg = rule.trigger_config or {}
            ttype = rule.trigger_type

            if ttype == "schedule_daily":
                sched_time = str(cfg.get("time") or "").strip()
                if sched_time != hhmm:
                    continue
                days = [str(d).upper()[:3] for d in (cfg.get("days") or [])]
                if days and day_code not in days:
                    continue
                if rule.last_run_ts:
                    last_dt = dt.datetime.fromtimestamp(rule.last_run_ts / 1000.0)
                    if (
                        last_dt.date() == current.date()
                        and last_dt.hour == current.hour
                        and last_dt.minute == current.minute
                    ):
                        continue
                await self.execute_rule(rule, reason=f"Scheduled {hhmm}")
                fired.append(rule.id)

            elif ttype == "delay_minutes":
                if rule.run_count > 0:
                    continue
                try:
                    mins = max(1, int(cfg.get("minutes", 1)))
                except Exception:
                    mins = 1
                if current_ms >= rule.created_ts + mins * 60_000:
                    rule.enabled = False
                    self.store.upsert_automation(rule)
                    await self.execute_rule(rule, reason=f"After {mins} min delay")
                    fired.append(rule.id)

            elif ttype == "interval_minutes":
                try:
                    mins = max(1, int(cfg.get("minutes", 30)))
                except Exception:
                    mins = 30
                anchor = rule.last_run_ts or rule.created_ts
                if current_ms - anchor >= mins * 60_000:
                    await self.execute_rule(rule, reason=f"Every {mins} min")
                    fired.append(rule.id)

        return fired

    async def on_phone_connection(self, connected: bool) -> list[str]:
        target_trigger = "phone_connected" if connected else "phone_disconnected"
        fired: list[str] = []
        for rule in self.store.list_automations(limit=200):
            if not rule.enabled or rule.trigger_type != target_trigger:
                continue
            if not self._can_fire_event(rule.id):
                continue
            reason = "Phone connected" if connected else "Phone disconnected"
            await self.execute_rule(rule, reason=reason)
            fired.append(rule.id)
        return fired

    async def on_phone_telemetry(self, battery_pct: int | None, is_charging: bool) -> list[str]:
        fired: list[str] = []
        prev_bat = self._last_battery
        prev_chg = self._last_charging
        self._last_battery = battery_pct
        self._last_charging = is_charging

        for rule in self.store.list_automations(limit=200):
            if not rule.enabled:
                continue
            cfg = rule.trigger_config or {}
            ttype = rule.trigger_type

            if ttype == "battery_below" and isinstance(battery_pct, int):
                try:
                    threshold = int(cfg.get("percent", cfg.get("threshold", 20)))
                except Exception:
                    threshold = 20
                crossed = (prev_bat is None and battery_pct <= threshold) or (
                    prev_bat is not None and prev_bat > threshold and battery_pct <= threshold
                )
                if crossed and self._can_fire_event(rule.id):
                    await self.execute_rule(rule, reason=f"Battery dropped to {battery_pct}%")
                    fired.append(rule.id)

            elif ttype == "battery_above" and isinstance(battery_pct, int):
                try:
                    threshold = int(cfg.get("percent", cfg.get("threshold", 90)))
                except Exception:
                    threshold = 90
                crossed = (prev_bat is None and battery_pct >= threshold) or (
                    prev_bat is not None and prev_bat < threshold and battery_pct >= threshold
                )
                if crossed and self._can_fire_event(rule.id):
                    await self.execute_rule(rule, reason=f"Battery reached {battery_pct}%")
                    fired.append(rule.id)

            elif ttype == "charging_started":
                if prev_chg is False and is_charging and self._can_fire_event(rule.id):
                    await self.execute_rule(rule, reason="Phone charging started")
                    fired.append(rule.id)

        return fired

    async def on_notification_posted(self, notif: dict[str, Any]) -> list[str]:
        app_text = f"{notif.get('app_name') or ''} {notif.get('package_name') or ''}".lower()
        body_text = f"{notif.get('title') or ''} {notif.get('text') or ''} {notif.get('sub_text') or ''}".lower()
        fired: list[str] = []

        for rule in self.store.list_automations(limit=200):
            if not rule.enabled or rule.trigger_type != "notification_match":
                continue
            cfg = rule.trigger_config or {}
            app_filter = str(cfg.get("app") or "").strip().lower()
            contains = str(cfg.get("contains") or cfg.get("keyword") or "").strip().lower()
            if not app_filter and not contains:
                continue
            if app_filter and app_filter not in app_text:
                continue
            if contains and contains not in body_text:
                continue
            if not self._can_fire_event(rule.id):
                continue
            await self.execute_rule(rule, reason=f"Notification matched ({notif.get('app_name') or 'Phone'})")
            fired.append(rule.id)

        return fired

    async def execute_rule(self, rule: AutomationRule, reason: str = "Manual trigger") -> dict[str, Any]:
        updated = self.store.mark_automation_run(rule.id) or rule
        steps: list[dict[str, Any]] = [
            s for s in (updated.action_steps or []) if isinstance(s, dict) and s.get("action") not in _AUTOMATION_ACTIONS
        ]
        tier = AiTier.LOCAL_RULE.value
        spoken_reply = ""

        if not steps and updated.action_command.strip():
            try:
                ctx = self.hub.build_router_context(self.store)
                plan, routed_tier, _ = await asyncio.to_thread(
                    self.router.route, updated.action_command, None, ctx
                )
                tier = routed_tier
                spoken_reply = str(plan.get("spoken_reply") or "")
                steps = [
                    s
                    for s in (plan.get("steps") or [])
                    if isinstance(s, dict) and s.get("action") not in _AUTOMATION_ACTIONS
                ]
            except Exception as exc:
                spoken_reply = f"Failed to resolve automation command: {exc}"

        logs: list[str] = [reason]
        phone_steps: list[dict[str, Any]] = []

        for s in steps:
            act = str(s.get("action") or "")
            if act == "pc_control":
                res = await asyncio.to_thread(
                    execute_pc_control, str(s.get("command") or ""), s.get("value"), self.config.data_dir
                )
                logs.append(str(res.get("detail") or s.get("command")))
            elif act == "open_pc_app":
                res = await asyncio.to_thread(
                    open_pc_app_or_url, str(s.get("app_name") or ""), str(s.get("url") or "")
                )
                logs.append(str(res.get("detail") or "Opened on PC"))
            elif act == "clipboard_write" and str(s.get("target") or updated.target) in ("pc", "both"):
                txt = str(s.get("text") or "")
                if txt:
                    await asyncio.to_thread(_try_copy_clipboard, txt)
                    logs.append("Copied to Windows clipboard")
                if str(s.get("target") or updated.target) == "both":
                    phone_steps.append(s)
            elif act == "answer_only" and updated.target in ("pc", "both"):
                txt = str(s.get("text") or updated.action_command or updated.name)
                show_windows_toast(updated.name, txt, "SideKick Automation")
                logs.append(txt[:160])
                if updated.target == "both":
                    phone_steps.append(s)
            else:
                phone_steps.append(s)

        if phone_steps:
            plan_payload = {
                "schema_version": "1.0",
                "plan_id": str(uuid.uuid4())[:8],
                "ai_tier": tier,
                "spoken_reply": spoken_reply or f"Ran automation: {updated.name}",
                "requires_confirmation": False,
                "confidence": 0.95,
                "steps": phone_steps,
            }
            sent = await self.hub.send_to_phone(
                "command_dispatch",
                {
                    "event_id": str(uuid.uuid4()),
                    "transcript": f"Automation: {updated.name}",
                    "source": "automation",
                    "dry_run": False,
                    "approved": True,
                    "ai_tier": tier,
                    "plan": plan_payload,
                },
            )
            logs.append("Dispatched to phone" if sent else "Phone offline (skipped phone steps)")

        summary = spoken_reply or f"Ran '{updated.name}' ({reason})"
        event = TimelineEvent(
            source="automation",
            transcript=f"Automation: {updated.name}",
            status="completed",
            ai_tier=tier,
            spoken_reply=summary,
            steps_status=[{"label": line, "state": "done", "ts": now_ms()} for line in logs],
        )
        self.store.upsert_event(event)
        await self.hub.broadcast_ui("timeline_upsert", event.model_dump())
        await self.hub.broadcast_ui("toast", {"message": f"Automation ran: {updated.name}"})
        try:
            await self.hub.notify_phone(f"Automation: {updated.name}", summary, "SideKick Automation")
        except Exception:
            pass
        await self.sync_all()
        return {"ok": True, "rule": updated.model_dump(), "logs": logs}

    async def apply_plan_automation_steps(self, steps: list[dict[str, Any]], source: str = "pc") -> list[str]:
        logs: list[str] = []
        changed = False

        for s in steps:
            act = str(s.get("action") or "")
            if act == "create_automation":
                target = str(s.get("target") or "pc").lower()
                if target not in ("pc", "phone", "both"):
                    target = "pc"
                rule = AutomationRule(
                    name=str(s.get("name") or "New Automation")[:120],
                    enabled=True,
                    target=target,
                    trigger_type=str(s.get("trigger_type") or "manual"),
                    trigger_config=dict(s.get("trigger_config") or {}),
                    action_command=str(s.get("action_command") or "")[:400],
                    action_steps=list(s.get("action_steps") or []),
                    created_by=source,
                )
                self.store.upsert_automation(rule)
                changed = True
                logs.append(f"Created {target.upper()} automation: {rule.name} ({rule.trigger_type})")

            elif act == "run_automation":
                q = str(s.get("name_or_id") or "")
                found = self.store.find_automation(q)
                if found is None:
                    logs.append(f"Automation not found: {q}")
                else:
                    await self.execute_rule(found, reason=f"Triggered via {source}")
                    logs.append(f"Executed automation: {found.name}")

            elif act == "manage_automation":
                op = str(s.get("op") or "list").lower()
                q = str(s.get("name_or_id") or "")
                if op == "list":
                    items = self.store.list_automations(limit=20)
                    if not items:
                        logs.append("No automations configured yet.")
                    else:
                        logs.append(
                            "Automations: " + ", ".join(f"{r.name} [{'on' if r.enabled else 'off'}]" for r in items)
                        )
                else:
                    found = self.store.find_automation(q)
                    if found is None:
                        logs.append(f"Automation not found: {q}")
                    elif op == "delete":
                        self.store.delete_automation(found.id)
                        changed = True
                        logs.append(f"Deleted automation: {found.name}")
                    elif op == "enable":
                        found.enabled = True
                        self.store.upsert_automation(found)
                        changed = True
                        logs.append(f"Enabled automation: {found.name}")
                    elif op == "disable":
                        found.enabled = False
                        self.store.upsert_automation(found)
                        changed = True
                        logs.append(f"Disabled automation: {found.name}")

        if changed:
            await self.sync_all()
        return logs
