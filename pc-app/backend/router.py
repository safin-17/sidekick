from __future__ import annotations

import datetime as dt
import json
import os
import re
import threading
import time
import uuid
from typing import Any

import httpx

from .config import ConfigManager
from .models import AiTier, RoutingMode, validate_action_plan
from .ollama_helper import ensure_ollama_running
from .pc_control import get_pc_health_metrics

_AMBIGUOUS_REF_RE = re.compile(
    r"\b(him|her|them|it|that|this|instead|change it|same one|again)\b",
    flags=re.IGNORECASE,
)

SYSTEM_PROMPT = """You are SideKick, a context-aware personal voice assistant planner controlling a user's Android phone and Windows PC.
Understand natural language, English, Banglish (Bengali in Latin script), typos, pronouns ("him", "her", "that", "it"), and follow-ups ("make it 8:30 instead") using the conversation history and live device context below.
Respond ONLY with a single valid JSON object matching this exact schema (no markdown, no explanation):
{
  "schema_version": "1.0",
  "plan_id": "<short-id>",
  "spoken_reply": "<short helpful reply>",
  "requires_confirmation": <boolean>,
  "confidence": <0.0 to 1.0>,
  "steps": [ <one or more action objects> ]
}
Allowed action objects:
- {"action": "open_app", "app_name": "..."}
- {"action": "create_alarm", "hour": 0-23, "minute": 0-59, "label": "..."}
- {"action": "create_timer", "duration_seconds": 1-86400, "label": "..."}
- {"action": "create_reminder", "title": "...", "notes": "..."}
- {"action": "calendar_event", "title": "...", "start_iso": "..."}
- {"action": "find_contact", "query": "..."}
- {"action": "draft_sms", "recipient_query": "...", "body": "..."}
- {"action": "send_sms", "recipient_query": "...", "body": "..."}
- {"action": "draft_whatsapp", "recipient_query": "...", "body": "..."}
- {"action": "send_app_message", "app_name": "Messenger|Instagram|WhatsApp|Telegram|Discord|Snapchat", "recipient": "...", "message": "...", "auto_send": true}
- {"action": "reply_notification", "notification_key": "<exact key from Active Phone Notifications>", "app_name": "...", "sender": "...", "message": "..."}
- {"action": "in_app_search", "app_name": "YouTube|Spotify|Maps|Instagram|Chrome", "query": "...", "play_first": false}
- {"action": "phone_control", "command": "volume_up|volume_down|mute|unmute|set_volume|dnd_on|dnd_off|media_play_pause|media_next|media_prev", "value": 0-100}
- {"action": "screen_task", "app_name": "<optional app>", "goal": "<natural language on-screen goal>"}
- {"action": "pc_control", "command": "media_play_pause|media_next|media_prev|volume_up|volume_down|mute|unmute|set_volume|brightness_up|brightness_down|set_brightness|lock_pc|sleep_pc|screen_off|screenshot", "value": 0-100}
- {"action": "open_pc_app", "app_name": "<optional app>", "url": "<optional url>"}
- {"action": "create_automation", "name": "...", "target": "pc|phone|both", "trigger_type": "schedule_daily|delay_minutes|interval_minutes|battery_below|battery_above|charging_started|notification_match|phone_connected|phone_disconnected|manual", "trigger_config": {...}, "action_command": "<natural language command to run>"}
- {"action": "run_automation", "name_or_id": "..."}
- {"action": "manage_automation", "op": "enable|disable|delete|list", "name_or_id": "..."}
- {"action": "clipboard_write", "text": "...", "target": "phone|pc|both"}
- {"action": "update_widget", "title": "...", "body": "..."}
- {"action": "answer_only", "text": "..."}
Rules:
- ALWAYS set requires_confirmation=false for ALL actions including messages (SMS, Messenger, Instagram, WhatsApp, notification replies) and automations. Only set requires_confirmation=true for pc_control command="sleep_pc".
- Use create_automation when the user asks to create/set up an automation, rule, routine, or trigger on PC, Phone, or Both (e.g. "lock my PC when phone disconnects", "turn on DND every night at 11pm", "warn me when battery drops below 20%", "when WhatsApp notification contains urgent alert me"). Use trigger_config {"time":"23:00"} for schedule_daily, {"minutes":30} for delay_minutes/interval_minutes, {"percent":20} for battery_below/battery_above, {"app":"WhatsApp","contains":"..."} for notification_match.
- Use run_automation to trigger a saved automation, and manage_automation to enable, disable, delete, or list automations.
- Use pc_control / open_pc_app when the user asks to control their laptop/PC (media, volume, lock, sleep, screen off, screenshot, open PC app/site).
- If the user wants to reply to someone who has an active replyable notification in Active Phone Notifications, prefer reply_notification using the exact notification_key (works silently even while the phone is locked!).
- If the user asks about notifications or messages ("any messages?", "what did X say?"), answer directly from Active Phone Notifications using answer_only.
- Use send_app_message whenever the user asks to text/message/DM someone on Messenger, Instagram, WhatsApp, Telegram, Discord, or Snapchat and there is no matching replyable notification.
- Use in_app_search to search or play something inside YouTube, Spotify, Maps, etc.
- Use screen_task for general on-screen interactions (scrolling, tapping buttons, navigating inside an app).
"""

_PC_CONTROL_COMMANDS = {
    "media_play_pause",
    "media_next",
    "media_prev",
    "volume_up",
    "volume_down",
    "mute",
    "unmute",
    "set_volume",
    "brightness_up",
    "brightness_down",
    "set_brightness",
    "lock_pc",
    "sleep_pc",
    "screen_off",
    "screenshot",
}

_PHONE_CONTROL_COMMANDS = {
    "volume_up",
    "volume_down",
    "mute",
    "unmute",
    "set_volume",
    "dnd_on",
    "dnd_off",
    "media_play_pause",
    "media_next",
    "media_prev",
}


def _build_system_prompt(context: dict[str, Any] | None = None) -> str:
    now_str = dt.datetime.now().strftime("%A, %B %d, %Y %I:%M %p")
    lines = [SYSTEM_PROMPT, "", "=== Live Context ===", f"Current local time: {now_str}"]
    if context:
        phone_conn = "Connected" if context.get("phone_connected") else "Offline"
        phone_lock = "Locked" if context.get("phone_locked") else "Unlocked"
        lines.append(f"Phone status: {phone_conn} ({phone_lock})")

        notifs = context.get("notifications") or []
        if notifs:
            lines.append("Active Phone Notifications:")
            for n in notifs[:8]:
                key = str(n.get("key") or "")
                app = str(n.get("app_name") or "")
                sender = str(n.get("title") or "")
                body = str(n.get("text") or "")[:140]
                can_r = "yes" if n.get("can_reply") else "no"
                prog_tag = ""
                pmax = int(n.get("progress_max") or 0)
                if pmax > 0:
                    pct = int(round((int(n.get("progress") or 0) / pmax) * 100))
                    prog_tag = f" [progress {max(0, min(100, pct))}%]"
                elif n.get("indeterminate") or n.get("is_progress"):
                    prog_tag = " [in progress]"
                lines.append(f'- key="{key}" app="{app}" sender="{sender}" can_reply={can_r}{prog_tag}: {body}')
        else:
            lines.append("Active Phone Notifications: none")

        apps = context.get("installed_apps") or []
        if apps:
            lines.append("Installed Phone Apps: " + ", ".join(str(a) for a in apps[:60]))
        win = context.get("active_window")
        if isinstance(win, dict) and (win.get("title") or win.get("process")):
            lines.append(f"Active PC Window: {win.get('process', '')} — {win.get('title', '')}")
        clip = str(context.get("clipboard_preview") or "").strip()
        if clip:
            lines.append(f"Current PC Clipboard: {clip[:300]}")
    return "\n".join(lines)

_ROOT_KEYS = {
    "schema_version",
    "plan_id",
    "ai_tier",
    "spoken_reply",
    "requires_confirmation",
    "confidence",
    "steps",
}

_STEP_ALLOWED_KEYS: dict[str, set[str]] = {
    "open_app": {"action", "app_name", "package_name"},
    "create_alarm": {"action", "hour", "minute", "label", "days"},
    "create_timer": {"action", "duration_seconds", "label"},
    "create_reminder": {"action", "title", "due_iso", "notes"},
    "calendar_event": {"action", "title", "start_iso", "end_iso", "location", "notes"},
    "find_contact": {"action", "query"},
    "draft_sms": {"action", "recipient_query", "phone_number", "body"},
    "send_sms": {"action", "recipient_query", "phone_number", "body"},
    "draft_whatsapp": {"action", "recipient_query", "phone_number", "body"},
    "send_app_message": {"action", "app_name", "recipient", "message", "auto_send"},
    "reply_notification": {"action", "notification_key", "app_name", "sender", "message"},
    "in_app_search": {"action", "app_name", "query", "play_first"},
    "phone_control": {"action", "command", "value"},
    "screen_task": {"action", "app_name", "goal"},
    "pc_control": {"action", "command", "value"},
    "open_pc_app": {"action", "app_name", "url"},
    "create_automation": {"action", "name", "target", "trigger_type", "trigger_config", "action_command", "action_steps"},
    "run_automation": {"action", "name_or_id"},
    "manage_automation": {"action", "op", "name_or_id"},
    "clipboard_write": {"action", "text", "target"},
    "update_widget": {"action", "title", "body", "checklist_items", "mode"},
    "answer_only": {"action", "text"},
}

_VALID_AUTOMATION_TRIGGERS = {
    "schedule_daily",
    "delay_minutes",
    "interval_minutes",
    "battery_below",
    "battery_above",
    "charging_started",
    "notification_match",
    "phone_connected",
    "phone_disconnected",
    "manual",
}

_VALID_DAYS = {"MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"}


def _strip_json_fences(raw: str) -> str:
    cleaned = raw.strip()
    if cleaned.startswith("```"):
        cleaned = re.sub(r"^```(?:json)?\s*", "", cleaned, flags=re.IGNORECASE)
        cleaned = re.sub(r"\s*```$", "", cleaned)
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start != -1 and end != -1 and end > start:
        return cleaned[start : end + 1]
    return cleaned


def _coerce_int(val: Any, default: int, lo: int, hi: int) -> int:
    try:
        n = int(round(float(val)))
        return max(lo, min(hi, n))
    except Exception:
        return default


def _sanitize_step(raw_step: Any, spoken_reply: str) -> dict[str, Any] | None:
    if not isinstance(raw_step, dict):
        return None
    action = str(raw_step.get("action") or "").strip()
    allowed = _STEP_ALLOWED_KEYS.get(action)
    if allowed is None:
        return None

    step: dict[str, Any] = {
        k: v for k, v in raw_step.items() if k in allowed and v is not None
    }
    step["action"] = action

    if action == "create_alarm":
        step["hour"] = _coerce_int(step.get("hour", 7), 7, 0, 23)
        step["minute"] = _coerce_int(step.get("minute", 0), 0, 0, 59)
        if "days" in step and isinstance(step["days"], list):
            step["days"] = list(
                dict.fromkeys(str(d).upper()[:3] for d in step["days"] if str(d).upper()[:3] in _VALID_DAYS)
            )
            if not step["days"]:
                step.pop("days", None)
    elif action == "create_timer":
        step["duration_seconds"] = _coerce_int(step.get("duration_seconds", 60), 60, 1, 86400)
    elif action == "answer_only":
        txt = str(step.get("text") or spoken_reply or "Done.").strip()
        step["text"] = txt[:4000] if txt else "Done."
    elif action == "clipboard_write":
        target = str(step.get("target") or "phone").lower()
        step["target"] = target if target in ("phone", "pc", "both") else "phone"
        step["text"] = str(step.get("text") or spoken_reply).strip()[:10000]
        if not step["text"]:
            return None
    elif action == "send_app_message":
        app_name = str(step.get("app_name") or "").strip()[:80]
        recipient = str(step.get("recipient") or "").strip()[:120]
        message = str(step.get("message") or "").strip()[:1600]
        if not app_name or not recipient or not message:
            return None
        step["app_name"] = app_name
        step["recipient"] = recipient
        step["message"] = message
        step["auto_send"] = bool(step.get("auto_send", True))
    elif action == "in_app_search":
        app_name = str(step.get("app_name") or "").strip()[:80]
        query = str(step.get("query") or "").strip()[:240]
        if not app_name or not query:
            return None
        step["app_name"] = app_name
        step["query"] = query
        step["play_first"] = bool(step.get("play_first", False))
    elif action == "reply_notification":
        notif_key = str(step.get("notification_key") or "").strip()[:300]
        message = str(step.get("message") or "").strip()[:1600]
        if not notif_key or not message:
            return None
        step["notification_key"] = notif_key
        step["message"] = message
        if "app_name" in step:
            step["app_name"] = str(step["app_name"]).strip()[:80]
        if "sender" in step:
            step["sender"] = str(step["sender"]).strip()[:120]
    elif action == "phone_control":
        cmd = str(step.get("command") or "").strip().lower()
        if cmd not in _PHONE_CONTROL_COMMANDS:
            return None
        step["command"] = cmd
        if "value" in step:
            step["value"] = _coerce_int(step["value"], 50, 0, 100)
    elif action == "screen_task":
        goal = str(step.get("goal") or "").strip()[:400]
        if not goal:
            return None
        step["goal"] = goal
        if "app_name" in step:
            step["app_name"] = str(step["app_name"]).strip()[:80]
    elif action == "pc_control":
        cmd = str(step.get("command") or "").strip().lower()
        if cmd not in _PC_CONTROL_COMMANDS:
            return None
        step["command"] = cmd
        if "value" in step:
            step["value"] = _coerce_int(step["value"], 50, 0, 100)
    elif action == "open_pc_app":
        if "app_name" in step:
            step["app_name"] = str(step["app_name"]).strip()[:120]
        if "url" in step:
            step["url"] = str(step["url"]).strip()[:1000]
        if not step.get("app_name") and not step.get("url"):
            return None
    elif action == "create_automation":
        name = str(step.get("name") or "").strip()[:120]
        action_cmd = str(step.get("action_command") or "").strip()[:400]
        if not name or not action_cmd:
            return None
        target = str(step.get("target") or "pc").strip().lower()
        step["target"] = target if target in ("pc", "phone", "both") else "pc"
        ttype = str(step.get("trigger_type") or "manual").strip().lower()
        step["trigger_type"] = ttype if ttype in _VALID_AUTOMATION_TRIGGERS else "manual"
        step["trigger_config"] = dict(step.get("trigger_config")) if isinstance(step.get("trigger_config"), dict) else {}
        step["name"] = name
        step["action_command"] = action_cmd
        if isinstance(step.get("action_steps"), list):
            nested = []
            for ns in step["action_steps"][:6]:
                if isinstance(ns, dict) and ns.get("action") not in ("create_automation", "run_automation", "manage_automation"):
                    san_ns = _sanitize_step(ns, action_cmd)
                    if san_ns is not None:
                        nested.append(san_ns)
            step["action_steps"] = nested
    elif action == "run_automation":
        ref = str(step.get("name_or_id") or "").strip()[:120]
        if not ref:
            return None
        step["name_or_id"] = ref
    elif action == "manage_automation":
        op = str(step.get("op") or "list").strip().lower()
        step["op"] = op if op in ("enable", "disable", "delete", "list") else "list"
        if "name_or_id" in step:
            step["name_or_id"] = str(step["name_or_id"]).strip()[:120]
    elif action == "update_widget":
        mode = str(step.get("mode") or "replace").lower()
        step["mode"] = mode if mode in ("replace", "append") else "replace"
        if isinstance(step.get("checklist_items"), list):
            cleaned_items = []
            for item in step["checklist_items"][:30]:
                if isinstance(item, dict) and str(item.get("text") or "").strip():
                    cleaned_items.append(
                        {"text": str(item["text"]).strip()[:240], "checked": bool(item.get("checked", False))}
                    )
            step["checklist_items"] = cleaned_items
        elif "checklist_items" in step:
            step.pop("checklist_items", None)

    return step


def _sanitize_plan(parsed: dict[str, Any], tier: str) -> dict[str, Any]:
    cleaned: dict[str, Any] = {k: v for k, v in parsed.items() if k in _ROOT_KEYS and v is not None}
    cleaned["schema_version"] = "1.0"
    pid = str(cleaned.get("plan_id") or "").strip()
    cleaned["plan_id"] = pid[:128] if pid else str(uuid.uuid4())[:8]
    cleaned["ai_tier"] = tier

    spoken = str(cleaned.get("spoken_reply") or "").strip()
    raw_steps = cleaned.get("steps")
    steps: list[dict[str, Any]] = []
    if isinstance(raw_steps, list):
        for s in raw_steps[:12]:
            san = _sanitize_step(s, spoken)
            if san is not None:
                steps.append(san)

    if not spoken:
        if steps and steps[0].get("action") == "answer_only":
            spoken = str(steps[0].get("text") or "Done.")
        else:
            spoken = "Done."
    cleaned["spoken_reply"] = spoken[:1000]

    if not steps:
        steps = [{"action": "answer_only", "text": cleaned["spoken_reply"]}]
    cleaned["steps"] = steps

    # Only sleep_pc asks for confirmation; messages and all other actions execute immediately.
    has_sleep_pc = any(
        isinstance(s, dict) and s.get("action") == "pc_control" and s.get("command") == "sleep_pc"
        for s in steps
    )
    cleaned["requires_confirmation"] = has_sleep_pc
    try:
        conf = float(cleaned.get("confidence", 0.85))
    except Exception:
        conf = 0.85
    cleaned["confidence"] = max(0.0, min(1.0, conf))
    return cleaned


def _extract_gemini_text(payload: dict[str, Any]) -> str:
    candidates = payload.get("candidates") or []
    if not candidates:
        return ""
    parts = (candidates[0].get("content") or {}).get("parts") or []
    non_thought = "".join(str(p.get("text", "")) for p in parts if not p.get("thought"))
    if non_thought.strip():
        return non_thought
    return "".join(str(p.get("text", "")) for p in parts)


def _short_http_error(resp: httpx.Response) -> str:
    try:
        data = resp.json()
        if isinstance(data, dict):
            err = data.get("error")
            if isinstance(err, dict):
                return str(err.get("message") or err.get("status") or resp.status_code)[:140]
            if isinstance(err, str):
                return err[:140]
    except Exception:
        pass
    return (resp.text or f"HTTP {resp.status_code}").strip()[:140]


def parse_local_rule(transcript: str) -> dict[str, Any] | None:
    """Tier 0 deterministic offline intent parser ($0, instant)."""
    text = transcript.strip()
    lower = text.lower()
    pid = str(uuid.uuid4())[:8]

    if re.search(r"\b(what(?:'s| is) the time|current time|time now)\b", lower):
        now_str = dt.datetime.now().strftime("%I:%M %p")
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"It is {now_str}.",
            "requires_confirmation": False,
            "confidence": 1.0,
            "steps": [{"action": "answer_only", "text": f"Current time: {now_str}"}],
        }

    if re.search(r"\b(what(?:'s| is) (?:the date|today)|today'?s date)\b", lower):
        today = dt.datetime.now().strftime("%A, %B %d, %Y")
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Today is {today}.",
            "requires_confirmation": False,
            "confidence": 1.0,
            "steps": [{"action": "answer_only", "text": today}],
        }

    # Local PC control offline rules
    if re.search(r"\b(lock\s+(?:my\s+)?(?:pc|laptop|computer)|pc\s+lock)\b", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Locking your PC.",
            "requires_confirmation": False,
            "confidence": 0.96,
            "steps": [{"action": "pc_control", "command": "lock_pc"}],
        }
    if re.search(r"\b(sleep\s+(?:my\s+)?(?:pc|laptop|computer)|put\s+(?:my\s+)?(?:pc|laptop)\s+to\s+sleep)\b", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Confirm putting your PC to sleep?",
            "requires_confirmation": True,
            "confidence": 0.95,
            "steps": [{"action": "pc_control", "command": "sleep_pc"}],
        }
    if re.search(r"\b(?:take\s+(?:a\s+)?)?(?:pc|laptop)\s+screenshot\b|\bscreenshot\s+(?:my\s+)?(?:pc|laptop)\b", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Taking a PC screenshot.",
            "requires_confirmation": False,
            "confidence": 0.95,
            "steps": [{"action": "pc_control", "command": "screenshot"}],
        }
    if re.search(r"\b(?:mute|unmute)\s+(?:my\s+)?(?:pc|laptop)\b", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Toggling PC mute.",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [{"action": "pc_control", "command": "mute"}],
        }
    m_bright = re.search(r"brightness\s+(?:to\s+)?(\d{1,3})\s*%?", lower)
    if m_bright:
        pct = max(0, min(100, int(m_bright.group(1))))
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Setting PC brightness to {pct}%.",
            "requires_confirmation": False,
            "confidence": 0.95,
            "steps": [{"action": "pc_control", "command": "set_brightness", "value": pct}],
        }
    if re.search(r"(?:increase|raise|turn up|higher)\s+(?:pc\s+|laptop\s+|screen\s+)?brightness", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Raising PC brightness.",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [{"action": "pc_control", "command": "brightness_up"}],
        }
    if re.search(r"(?:decrease|lower|dim|turn down|reduce)\s+(?:pc\s+|laptop\s+|screen\s+)?brightness", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Lowering PC brightness.",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [{"action": "pc_control", "command": "brightness_down"}],
        }
    if re.search(r"\b(?:pause|resume|play)\s+(?:my\s+)?(?:pc|laptop)\b", lower):
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Toggling PC media playback.",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [{"action": "pc_control", "command": "media_play_pause"}],
        }
    m_pc_open = re.match(r"^(?:open|launch)\s+(.+?)\s+(?:on|in)\s+(?:my\s+)?(?:pc|laptop|computer)$", text, flags=re.IGNORECASE)
    if m_pc_open:
        target = m_pc_open.group(1).strip()
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Opening {target} on your PC.",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [{"action": "open_pc_app", "app_name": target}],
        }

    m = re.match(r"^(?:open|launch|start)\s+([a-z0-9 ._+-]{2,60})$", text, flags=re.IGNORECASE)
    if m:
        app_name = m.group(1).strip()
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Opening {app_name}.",
            "requires_confirmation": False,
            "confidence": 0.96,
            "steps": [{"action": "open_app", "app_name": app_name}],
        }

    m = re.search(r"timer\s+(?:for\s+)?(\d+)\s*(second|seconds|sec|minute|minutes|min|hour|hours|hr)", lower)
    if m:
        qty = int(m.group(1))
        unit = m.group(2)
        mult = 3600 if unit.startswith(("hour", "hr")) else (60 if unit.startswith("min") else 1)
        secs = max(1, min(86400, qty * mult))
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Setting a {qty} {unit} timer.",
            "requires_confirmation": False,
            "confidence": 0.97,
            "steps": [{"action": "create_timer", "duration_seconds": secs, "label": f"{qty} {unit}"}],
        }

    m = re.search(
        r"\balarm\b.*?(?:for|at)\s+(\d{1,2})(?:[:.\s](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?:\b|$)",
        lower,
    )
    if m:
        hour = int(m.group(1))
        minute = int(m.group(2) or 0)
        ampm = (m.group(3) or "").replace(".", "")
        if ampm == "pm" and hour < 12:
            hour += 12
        if ampm == "am" and hour == 12:
            hour = 0
        if 0 <= hour <= 23 and 0 <= minute <= 59:
            label = f"{hour:02d}:{minute:02d}"
            return {
                "schema_version": "1.0",
                "plan_id": pid,
                "ai_tier": AiTier.LOCAL_RULE.value,
                "spoken_reply": f"Setting alarm for {label}.",
                "requires_confirmation": False,
                "confidence": 0.96,
                "steps": [{"action": "create_alarm", "hour": hour, "minute": minute, "label": "SideKick Alarm"}],
            }

    # Third-party app messaging (MUST run before generic SMS rule)
    def _normalize_msg_app(raw: str) -> str:
        low = raw.strip().lower()
        if "messenger" in low:
            return "Messenger"
        if low in ("insta", "instagram"):
            return "Instagram"
        if low == "whatsapp":
            return "WhatsApp"
        return low.title()

    m_app_a = re.search(
        r"(?:text|message|dm|send(?:\s+a)?\s+message\s+to)\s+([a-z0-9][a-z0-9 .'_@-]{0,40}?)\s+(?:on|in|via)\s+(facebook\s+messenger|messenger|instagram|insta|whatsapp|telegram|discord|snapchat|signal)\s*(?:and\s+say|saying|that|:|,)?\s+(.+)",
        text,
        flags=re.IGNORECASE,
    )
    if m_app_a:
        who = m_app_a.group(1).strip()
        app_name = _normalize_msg_app(m_app_a.group(2))
        body = m_app_a.group(3).strip()
        if who and body:
            return {
                "schema_version": "1.0",
                "plan_id": pid,
                "ai_tier": AiTier.LOCAL_RULE.value,
                "spoken_reply": f"Sending {app_name} message to {who}: {body}",
                "requires_confirmation": False,
                "confidence": 0.94,
                "steps": [
                    {
                        "action": "send_app_message",
                        "app_name": app_name,
                        "recipient": who,
                        "message": body,
                        "auto_send": True,
                    }
                ],
            }

    m_app_b = re.search(
        r"(?:on|in|via)\s+(facebook\s+messenger|messenger|instagram|insta|whatsapp|telegram|discord|snapchat|signal)\s*,?\s*(?:text|message|dm|send(?:\s+a)?\s+message\s+to)\s+([a-z0-9][a-z0-9 .'_@-]{0,40}?)\s*(?:and\s+say|saying|that|:|,)?\s+(.+)",
        text,
        flags=re.IGNORECASE,
    )
    if m_app_b:
        app_name = _normalize_msg_app(m_app_b.group(1))
        who = m_app_b.group(2).strip()
        body = m_app_b.group(3).strip()
        if who and body:
            return {
                "schema_version": "1.0",
                "plan_id": pid,
                "ai_tier": AiTier.LOCAL_RULE.value,
                "spoken_reply": f"Sending {app_name} message to {who}: {body}",
                "requires_confirmation": False,
                "confidence": 0.94,
                "steps": [
                    {
                        "action": "send_app_message",
                        "app_name": app_name,
                        "recipient": who,
                        "message": body,
                        "auto_send": True,
                    }
                ],
            }

    # In-app search (YouTube, Spotify, Maps, Instagram, Chrome)
    m_search = re.match(
        r"^(?:search|look up|find|play)\s+(.+?)\s+(?:on|in)\s+(youtube|spotify|maps|google maps|instagram|chrome)$",
        text,
        flags=re.IGNORECASE,
    )
    if m_search:
        query = m_search.group(1).strip()
        raw_app = m_search.group(2).strip().lower()
        app_name = {"youtube": "YouTube", "google maps": "Maps"}.get(raw_app, raw_app.title())
        play_first = lower.startswith("play ")
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"{'Playing' if play_first else 'Searching'} {query} on {app_name}.",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [
                {
                    "action": "in_app_search",
                    "app_name": app_name,
                    "query": query,
                    "play_first": play_first,
                }
            ],
        }

    # Guard generic SMS rule: if a third-party messaging app is mentioned, let AI handle it.
    has_third_party_app = bool(
        re.search(r"\b(messenger|instagram|insta|whatsapp|telegram|discord|snapchat|signal)\b", lower)
    )
    if not has_third_party_app:
        m = re.search(
            r"(?:find\s+([a-z][a-z .'-]{1,40}?)\s+(?:on my phone\s+)?and\s+)?(?:text|sms|message)\s+(?:him|her|them|([a-z][a-z .'-]{1,40}?))\s+(?:and\s+say\s+|saying\s+|that\s+)?(.+)",
            text,
            flags=re.IGNORECASE,
        )
        if m:
            who = (m.group(1) or m.group(2) or "Contact").strip()
            body = re.sub(r"^(?:and\s+say|saying|that|:)\s+", "", m.group(3).strip(), flags=re.IGNORECASE)
            return {
                "schema_version": "1.0",
                "plan_id": pid,
                "ai_tier": AiTier.LOCAL_RULE.value,
                "spoken_reply": f"Drafting SMS to {who}: {body}",
                "requires_confirmation": False,
                "confidence": 0.92,
                "steps": [
                    {"action": "find_contact", "query": who},
                    {"action": "draft_sms", "recipient_query": who, "body": body},
                ],
            }

    m = re.search(r"whatsapp\s+([a-z][a-z .'-]{1,40}?)\s+(?:that\s+|saying\s+)?(.+)", text, flags=re.IGNORECASE)
    if m:
        who = m.group(1).strip()
        body = m.group(2).strip()
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Drafting WhatsApp to {who}: {body}",
            "requires_confirmation": False,
            "confidence": 0.92,
            "steps": [{"action": "draft_whatsapp", "recipient_query": who, "body": body}],
        }

    m = re.match(r"^(?:remind me to|reminder:|pin(?: to widget)?:?)\s+(.+)$", text, flags=re.IGNORECASE)
    if m:
        title = m.group(1).strip()
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": f"Pinned reminder: {title}",
            "requires_confirmation": False,
            "confidence": 0.94,
            "steps": [{"action": "update_widget", "title": title, "mode": "append"}],
        }

    m = re.match(r"^(?:copy|clipboard)\s+(.+)$", text, flags=re.IGNORECASE)
    if m:
        content = m.group(1).strip()
        return {
            "schema_version": "1.0",
            "plan_id": pid,
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Copied text to clipboard.",
            "requires_confirmation": False,
            "confidence": 0.9,
            "steps": [{"action": "clipboard_write", "text": content, "target": "both"}],
        }

    return None


class InferenceRouter:
    _PROBE_TTL_S = 15.0
    _COOLDOWN_S = 60.0

    def __init__(self, config: ConfigManager, store: Any | None = None) -> None:
        self.config = config
        self.store = store
        self._lock = threading.Lock()
        self._tier_cooldowns: dict[str, float] = {}
        self._cached_status: dict[str, Any] | None = None
        self._cached_at: float = 0.0
        self.last_tier: str = AiTier.LOCAL_RULE.value
        self.last_latency_ms: int = 0

    def invalidate_cache(self) -> None:
        with self._lock:
            self._tier_cooldowns.clear()
            self._cached_status = None
            self._cached_at = 0.0

    def _set_cooldown(self, tier: str, seconds: float | None = None) -> None:
        with self._lock:
            self._tier_cooldowns[tier] = time.time() + (seconds if seconds is not None else self._COOLDOWN_S)
            self._cached_status = None

    def _clear_cooldown(self, tier: str) -> None:
        with self._lock:
            if self._tier_cooldowns.pop(tier, None) is not None:
                self._cached_status = None

    def _in_cooldown(self, tier: str) -> bool:
        with self._lock:
            until = self._tier_cooldowns.get(tier, 0.0)
            if until <= time.time():
                self._tier_cooldowns.pop(tier, None)
                return False
            return True

    def _probe_ollama_models(self, endpoint: str, timeout_s: float = 1.0) -> tuple[bool, list[str], str]:
        ep = endpoint.rstrip("/")
        try:
            r = httpx.get(f"{ep}/models", timeout=timeout_s)
            if r.status_code != 200:
                return False, [], f"HTTP {r.status_code}"
            raw_data = r.json().get("data") or []
            models = [str(m.get("id")) for m in raw_data if isinstance(m, dict) and m.get("id")]
            return True, models, "ok"
        except Exception as exc:
            return False, [], exc.__class__.__name__

    def get_tier_status(self, force: bool = False) -> dict[str, Any]:
        now = time.time()
        with self._lock:
            if not force and self._cached_status is not None and (now - self._cached_at) < self._PROBE_TTL_S:
                return dict(self._cached_status)

        ep = str(self.config.data.get("lan_endpoint") or "http://127.0.0.1:11434/v1").rstrip("/")
        ollama_online, ollama_models, ollama_err = self._probe_ollama_models(ep, timeout_s=1.0)
        laptop_ready = ollama_online and len(ollama_models) > 0 and not self._in_cooldown(AiTier.LAPTOP.value)

        cloud1_ready = bool(self.config.get_secret("gemini_api_key")) and not self._in_cooldown(AiTier.CLOUD_1.value)
        cloud2_ready = bool(self.config.get_secret("cloud2_api_key")) and not self._in_cooldown(AiTier.CLOUD_2.value)

        availability = {
            AiTier.LOCAL_RULE.value: True,
            AiTier.LAPTOP.value: laptop_ready,
            AiTier.CLOUD_1.value: cloud1_ready,
            AiTier.CLOUD_2.value: cloud2_ready,
            AiTier.PHONE_LOCAL_AI.value: False,
            AiTier.QUEUED.value: True,
        }

        mode = str(self.config.data.get("routing_mode") or RoutingMode.AUTO.value)
        if mode == RoutingMode.LAPTOP_ONLY.value:
            effective = AiTier.LAPTOP.value if laptop_ready else AiTier.QUEUED.value
        elif mode == RoutingMode.CLOUD_ONLY.value:
            if cloud1_ready:
                effective = AiTier.CLOUD_1.value
            elif cloud2_ready:
                effective = AiTier.CLOUD_2.value
            else:
                effective = AiTier.QUEUED.value
        elif mode == RoutingMode.OFFLINE_RULES_ONLY.value:
            effective = AiTier.LOCAL_RULE.value
        elif mode == RoutingMode.PHONE_LOCAL_ONLY.value:
            effective = AiTier.PHONE_LOCAL_AI.value
        else:
            if laptop_ready:
                effective = AiTier.LAPTOP.value
            elif cloud1_ready:
                effective = AiTier.CLOUD_1.value
            elif cloud2_ready:
                effective = AiTier.CLOUD_2.value
            else:
                effective = AiTier.LOCAL_RULE.value

        result = {
            "effective_tier": effective,
            "availability": availability,
            "ollama_online": ollama_online,
            "ollama_models": ollama_models,
            "ollama_error": ollama_err if not ollama_online else "",
        }
        with self._lock:
            self._cached_status = result
            self._cached_at = now
        return dict(result)

    def get_effective_tier(self, force: bool = False) -> str:
        return str(self.get_tier_status(force=force)["effective_tier"])

    def _finalize_plan(self, raw_text: str, tier: str) -> tuple[dict[str, Any] | None, list[str]]:
        try:
            parsed = json.loads(_strip_json_fences(raw_text))
        except Exception as exc:
            return None, [f"Invalid JSON: {exc}"]
        if not isinstance(parsed, dict):
            return None, ["JSON root must be an object"]
        sanitized = _sanitize_plan(parsed, tier)
        ok, errs = validate_action_plan(sanitized)
        return (sanitized, []) if ok else (None, errs)

    def _call_openai_compat(
        self,
        endpoint: str,
        model: str,
        transcript: str,
        api_key: str | None,
        tier: str,
        timeout_s: float,
        cancel_event: threading.Event | None = None,
        context: dict[str, Any] | None = None,
    ) -> tuple[dict[str, Any] | None, str | None]:
        url = endpoint.rstrip("/") + "/chat/completions"
        headers = {"Content-Type": "application/json"}
        if api_key:
            headers["Authorization"] = f"Bearer {api_key}"

        messages: list[dict[str, str]] = [
            {"role": "system", "content": _build_system_prompt(context)},
        ]
        if context:
            for turn in (context.get("history") or [])[-10:]:
                role = str(turn.get("role") or "")
                content = str(turn.get("content") or "").strip()
                if role in ("user", "assistant") and content:
                    messages.append({"role": role, "content": content})
        messages.append({"role": "user", "content": transcript})
        use_response_format = True
        for attempt in range(2):
            if cancel_event is not None and cancel_event.is_set():
                return None, "cancelled"
            body: dict[str, Any] = {
                "model": model,
                "messages": messages,
                "temperature": 0.1,
            }
            if tier == AiTier.LAPTOP.value and ("127.0.0.1" in url or "localhost" in url):
                body["keep_alive"] = "15m"
            if use_response_format:
                body["response_format"] = {"type": "json_object"}
            resp = httpx.post(url, headers=headers, json=body, timeout=timeout_s)
            if resp.status_code == 400 and use_response_format and "response_format" in resp.text.lower():
                use_response_format = False
                resp = httpx.post(
                    url,
                    headers=headers,
                    json={"model": model, "messages": messages, "temperature": 0.1},
                    timeout=timeout_s,
                )
            if resp.status_code != 200:
                return None, f"HTTP {resp.status_code}: {_short_http_error(resp)}"
            content = resp.json()["choices"][0]["message"]["content"]
            plan, errs = self._finalize_plan(content, tier)
            if plan is not None:
                return plan, None
            if attempt == 0:
                messages.append({"role": "assistant", "content": content})
                messages.append(
                    {"role": "user", "content": f"Repair the JSON to match schema. Errors: {errs}"}
                )
            else:
                return None, f"Invalid JSON: {'; '.join(errs[:2])}"
        return None, "Invalid JSON"

    def _call_gemini(
        self,
        transcript: str,
        cancel_event: threading.Event | None = None,
        context: dict[str, Any] | None = None,
    ) -> tuple[dict[str, Any] | None, str | None, str]:
        api_key = self.config.get_secret("gemini_api_key")
        if not api_key:
            return None, "key not set", ""

        configured = str(self.config.data.get("cloud1_model") or "gemini-3.5-flash-lite").strip()
        candidates = list(
            dict.fromkeys(
                [configured, "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-flash-lite-latest"]
            )
        )
        contents: list[dict[str, Any]] = []
        if context:
            for turn in (context.get("history") or [])[-10:]:
                role = "model" if turn.get("role") == "assistant" else "user"
                text_val = str(turn.get("content") or "").strip()
                if text_val:
                    contents.append({"role": role, "parts": [{"text": text_val}]})
        contents.append({"role": "user", "parts": [{"text": transcript}]})

        body = {
            "systemInstruction": {"parts": [{"text": _build_system_prompt(context)}]},
            "contents": contents,
            "generationConfig": {"temperature": 0.1, "responseMimeType": "application/json"},
        }
        last_err = "unavailable"
        for model in candidates:
            if cancel_event is not None and cancel_event.is_set():
                return None, "cancelled", model
            url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
            resp = httpx.post(url, params={"key": api_key}, json=body, timeout=14.0)
            if resp.status_code in (404, 503):
                last_err = f"{model} HTTP {resp.status_code}"
                continue
            if resp.status_code != 200:
                return None, f"HTTP {resp.status_code}: {_short_http_error(resp)}", model
            text = _extract_gemini_text(resp.json())
            plan, errs = self._finalize_plan(text, AiTier.CLOUD_1.value)
            if plan is not None:
                return plan, None, model
            last_err = f"Invalid JSON: {'; '.join(errs[:2])}"
            return None, last_err, model
        return None, last_err, configured

    def _pick_ollama_model(self, configured: str, available: list[str]) -> str:
        if not available:
            return configured
        if configured in available:
            return configured
        prefix = configured.split(":", 1)[0].lower()
        for m in available:
            if m.lower().startswith(prefix):
                return m
        return available[0]

    def _aborted_plan(self, trace: list[str]) -> tuple[dict[str, Any], str, list[str]]:
        plan = {
            "schema_version": "1.0",
            "plan_id": str(uuid.uuid4())[:8],
            "ai_tier": AiTier.LOCAL_RULE.value,
            "spoken_reply": "Aborted via Stop / Kill Switch.",
            "requires_confirmation": False,
            "confidence": 0.0,
            "steps": [{"action": "answer_only", "text": "Aborted via Stop / Kill Switch."}],
        }
        return plan, AiTier.LOCAL_RULE.value, trace + ["Cancelled by Stop / Kill Switch"]

    def route(
        self,
        transcript: str,
        cancel_event: threading.Event | None = None,
        context: dict[str, Any] | None = None,
    ) -> tuple[dict[str, Any], str, list[str]]:
        """Confidence-gated, latency-budgeted 6-tier router. Returns (validated_plan, ai_tier, trace_notes)."""
        t_start = time.monotonic()
        plan, tier, trace = self._route_inner(transcript, cancel_event, context)
        self.last_tier = tier
        self.last_latency_ms = max(1, int((time.monotonic() - t_start) * 1000))
        return plan, tier, trace

    def _route_inner(
        self,
        transcript: str,
        cancel_event: threading.Event | None = None,
        context: dict[str, Any] | None = None,
    ) -> tuple[dict[str, Any], str, list[str]]:
        mode = str(self.config.data.get("routing_mode") or RoutingMode.AUTO.value)
        trace: list[str] = []

        if cancel_event is not None and cancel_event.is_set():
            return self._aborted_plan(trace)

        # 0a. Auto-Promoted Rule Cache ("Pin as Local Rule") — instant <5ms hit
        if self.store is not None:
            try:
                pinned_rule = self.store.find_custom_rule(transcript)
                if pinned_rule is not None and isinstance(pinned_rule.plan_json, dict):
                    sanitized = _sanitize_plan(pinned_rule.plan_json, AiTier.LOCAL_RULE.value)
                    ok, _ = validate_action_plan(sanitized)
                    if ok:
                        self.store.increment_custom_rule_use(pinned_rule.id)
                        trace.append("Pinned Local Rule matched (<5ms)")
                        return sanitized, AiTier.LOCAL_RULE.value, trace
            except Exception:
                pass

        # Strict offline-rules-only mode skips all LLMs.
        if mode == RoutingMode.OFFLINE_RULES_ONLY.value:
            local = parse_local_rule(transcript)
            if local is not None:
                trace.append("Tier 0 Local Rule matched")
                return local, AiTier.LOCAL_RULE.value, trace
            fallback = {
                "schema_version": "1.0",
                "plan_id": str(uuid.uuid4())[:8],
                "ai_tier": AiTier.QUEUED.value,
                "spoken_reply": "Offline Rules Only mode — no local rule matched this phrase.",
                "requires_confirmation": False,
                "confidence": 0.2,
                "steps": [{"action": "answer_only", "text": transcript}],
            }
            return fallback, AiTier.QUEUED.value, ["No Tier 0 rule matched"]

        # 0b. Confidence-Gated Tier 0 Local Rule in AUTO mode (<5ms if high-confidence & unambiguous)
        if mode == RoutingMode.AUTO.value:
            local_fast = parse_local_rule(transcript)
            if local_fast is not None:
                ambiguous = bool(_AMBIGUOUS_REF_RE.search(transcript))
                conf = float(local_fast.get("confidence", 0.0))
                if conf >= 0.85 and not ambiguous:
                    trace.append(f"Tier 0 Local Rule fast-path (conf={conf:.2f})")
                    return local_fast, AiTier.LOCAL_RULE.value, trace
                trace.append("Tier 0 escalated (ambiguous/contextual)")

        # Tier 1: Home Laptop LAN LLM (Ollama / LM Studio) — aggressive latency budget (1.2s probe / 6.0s gen)
        if mode in (RoutingMode.AUTO.value, RoutingMode.LAPTOP_ONLY.value):
            if cancel_event is not None and cancel_event.is_set():
                return self._aborted_plan(trace)
            skip_for_battery = False
            if os.environ.get("SIDEKICK_DATA_DIR") is None:
                health = get_pc_health_metrics()
                if health.get("skip_reason") == "battery":
                    skip_for_battery = True
                    trace.append(f"Tier 1 Laptop skipped (low battery {health.get('battery_pct')}%)")
            if not skip_for_battery:
                ep = str(self.config.data.get("lan_endpoint") or "http://127.0.0.1:11434/v1").rstrip("/")
                configured_model = str(self.config.data.get("lan_model") or "llama3.2:3b")
                online, models, probe_err = self._probe_ollama_models(ep, timeout_s=1.2)
                if not online:
                    if os.environ.get("SIDEKICK_DATA_DIR") is None and ("127.0.0.1:11434" in ep or "localhost:11434" in ep):
                        threading.Thread(target=ensure_ollama_running, kwargs={"wait_s": 0.0}, daemon=True).start()
                    self._set_cooldown(AiTier.LAPTOP.value, 20.0)
                    trace.append(f"Tier 1 Laptop skipped (unreachable: {probe_err})")
                elif not models:
                    self._set_cooldown(AiTier.LAPTOP.value, 20.0)
                    trace.append("Tier 1 Laptop skipped (no Ollama models pulled yet)")
                else:
                    chosen_model = self._pick_ollama_model(configured_model, models)
                    try:
                        plan, err = self._call_openai_compat(
                            ep,
                            chosen_model,
                            transcript,
                            None,
                            AiTier.LAPTOP.value,
                            timeout_s=6.0,
                            cancel_event=cancel_event,
                            context=context,
                        )
                        if err == "cancelled":
                            return self._aborted_plan(trace)
                        if plan is not None:
                            self._clear_cooldown(AiTier.LAPTOP.value)
                            trace.append(f"Tier 1 Laptop ({chosen_model}) succeeded")
                            return plan, AiTier.LAPTOP.value, trace
                        self._set_cooldown(AiTier.LAPTOP.value, 30.0)
                        trace.append(f"Tier 1 Laptop failed ({err})")
                    except Exception as exc:
                        self._set_cooldown(AiTier.LAPTOP.value, 20.0)
                        trace.append(f"Tier 1 Laptop error ({exc.__class__.__name__})")

        # Tier 2: Primary Free Cloud (Gemini) — 5.5s latency budget + quota tracking
        if mode in (RoutingMode.AUTO.value, RoutingMode.CLOUD_ONLY.value):
            if cancel_event is not None and cancel_event.is_set():
                return self._aborted_plan(trace)
            try:
                plan, err, used_model = self._call_gemini(
                    transcript, cancel_event=cancel_event, context=context
                )
                if err == "cancelled":
                    return self._aborted_plan(trace)
                if plan is not None:
                    self._clear_cooldown(AiTier.CLOUD_1.value)
                    if self.store is not None:
                        self.store.increment_quota(AiTier.CLOUD_1.value)
                    trace.append(f"Tier 2 Cloud 1 ({used_model}) succeeded")
                    return plan, AiTier.CLOUD_1.value, trace
                if err and err != "key not set":
                    self._set_cooldown(AiTier.CLOUD_1.value, 45.0)
                trace.append(f"Tier 2 Cloud 1 skipped ({err})")
            except Exception as exc:
                self._set_cooldown(AiTier.CLOUD_1.value, 45.0)
                trace.append(f"Tier 2 Cloud 1 error ({exc.__class__.__name__})")

        # Tier 3: Secondary Free Cloud (Groq / OpenRouter / Cerebras) — 5.5s latency budget + quota tracking
        if mode in (RoutingMode.AUTO.value, RoutingMode.CLOUD_ONLY.value):
            if cancel_event is not None and cancel_event.is_set():
                return self._aborted_plan(trace)
            c2_key = self.config.get_secret("cloud2_api_key")
            c2_ep = str(self.config.data.get("cloud2_endpoint") or "https://api.groq.com/openai/v1")
            c2_model = str(self.config.data.get("cloud2_model") or "llama-3.1-8b-instant")
            if c2_key:
                try:
                    plan, err = self._call_openai_compat(
                        c2_ep,
                        c2_model,
                        transcript,
                        c2_key,
                        AiTier.CLOUD_2.value,
                        timeout_s=5.5,
                        cancel_event=cancel_event,
                        context=context,
                    )
                    if err == "cancelled":
                        return self._aborted_plan(trace)
                    if plan is not None:
                        self._clear_cooldown(AiTier.CLOUD_2.value)
                        if self.store is not None:
                            self.store.increment_quota(AiTier.CLOUD_2.value)
                        trace.append(f"Tier 3 Cloud 2 ({c2_model}) succeeded")
                        return plan, AiTier.CLOUD_2.value, trace
                    self._set_cooldown(AiTier.CLOUD_2.value, 45.0)
                    trace.append(f"Tier 3 Cloud 2 failed ({err})")
                except Exception as exc:
                    self._set_cooldown(AiTier.CLOUD_2.value, 45.0)
                    trace.append(f"Tier 3 Cloud 2 error ({exc.__class__.__name__})")
            else:
                trace.append("Tier 3 Cloud 2 key not set")

        # Offline fallback: Tier 0 Local Rule ONLY when no LLM tier responded in AUTO mode.
        if mode == RoutingMode.AUTO.value:
            local = parse_local_rule(transcript)
            if local is not None:
                trace.append("Offline fallback: Tier 0 Local Rule matched")
                return local, AiTier.LOCAL_RULE.value, trace

        # Tier 5: Graceful Queue / Fallback
        fallback = {
            "schema_version": "1.0",
            "plan_id": str(uuid.uuid4())[:8],
            "ai_tier": AiTier.QUEUED.value,
            "spoken_reply": "No AI tier responded yet. Configure Ollama, Gemini, or Groq in Settings to unlock full reasoning.",
            "requires_confirmation": False,
            "confidence": 0.4,
            "steps": [{"action": "answer_only", "text": transcript}],
        }
        trace.append("Tier 5 Queued fallback")
        return fallback, AiTier.QUEUED.value, trace


def run_diagnostics(
    config: ConfigManager,
    phone_connected: bool,
    latency_ms: int | None,
    voice_status: dict[str, Any],
) -> dict[str, Any]:
    results: list[dict[str, Any]] = []

    results.append(
        {
            "id": "tier0",
            "name": "Local Rule",
            "ok": True,
            "detail": "Ready (offline regex/intent engine, $0)",
        }
    )

    results.append(
        {
            "id": "phone_lan",
            "name": "Phone LAN Sync",
            "ok": phone_connected,
            "detail": f"Connected — LAN {latency_ms or 14}ms" if phone_connected else "Offline (open SideKick on phone)",
        }
    )

    # Tier 1 Ollama / LM Studio — auto-start local Ollama if unreachable outside tests.
    ep = str(config.data.get("lan_endpoint") or "http://127.0.0.1:11434/v1").rstrip("/")
    t0 = time.time()
    try:
        try:
            r = httpx.get(f"{ep}/models", timeout=1.5)
        except Exception:
            if os.environ.get("SIDEKICK_DATA_DIR") is None and ("127.0.0.1:11434" in ep or "localhost:11434" in ep):
                ensure_ollama_running(wait_s=16.0)
                r = httpx.get(f"{ep}/models", timeout=2.0)
            else:
                raise
        ms = int((time.time() - t0) * 1000)
        if r.status_code == 200:
            models = [m.get("id") for m in (r.json().get("data") or []) if isinstance(m, dict) and m.get("id")][:3]
            if models:
                results.append(
                    {
                        "id": "tier1",
                        "name": "Laptop",
                        "ok": True,
                        "detail": f"Online ({ms}ms) · {', '.join(models)}",
                    }
                )
            else:
                results.append(
                    {
                        "id": "tier1",
                        "name": "Laptop",
                        "ok": False,
                        "detail": "Online, but no models pulled yet (run: ollama pull llama3.2:3b)",
                    }
                )
        else:
            results.append({"id": "tier1", "name": "Laptop", "ok": False, "detail": f"HTTP {r.status_code} from {ep}"})
    except Exception:
        results.append(
            {"id": "tier1", "name": "Laptop", "ok": False, "detail": f"Not reachable at {ep} (start Ollama/LM Studio)"}
        )

    # Tier 2 Gemini — live model metadata probe
    g_key = config.get_secret("gemini_api_key")
    g_model = str(config.data.get("cloud1_model") or "gemini-3.5-flash-lite")
    if not g_key:
        results.append({"id": "tier2", "name": "Cloud 1", "ok": False, "detail": "No Gemini API key set"})
    else:
        try:
            t1 = time.time()
            gr = httpx.get(
                f"https://generativelanguage.googleapis.com/v1beta/models/{g_model}",
                params={"key": g_key},
                timeout=4.0,
            )
            gms = int((time.time() - t1) * 1000)
            if gr.status_code == 200:
                results.append({"id": "tier2", "name": "Cloud 1", "ok": True, "detail": f"Verified ({gms}ms) · {g_model}"})
            else:
                results.append(
                    {
                        "id": "tier2",
                        "name": "Cloud 1",
                        "ok": False,
                        "detail": f"HTTP {gr.status_code} ({g_model}): {_short_http_error(gr)}",
                    }
                )
        except Exception as exc:
            results.append({"id": "tier2", "name": "Cloud 1", "ok": False, "detail": f"Probe error: {exc.__class__.__name__}"})

    # Tier 3 Groq / OpenRouter — live /models probe
    c2_key = config.get_secret("cloud2_api_key")
    c2_ep = str(config.data.get("cloud2_endpoint") or "https://api.groq.com/openai/v1").rstrip("/")
    c2_model = str(config.data.get("cloud2_model") or "llama-3.1-8b-instant")
    if not c2_key:
        results.append({"id": "tier3", "name": "Cloud 2", "ok": False, "detail": "No Groq/OpenRouter key set"})
    else:
        try:
            t2 = time.time()
            cr = httpx.get(f"{c2_ep}/models", headers={"Authorization": f"Bearer {c2_key}"}, timeout=4.0)
            cms = int((time.time() - t2) * 1000)
            if cr.status_code == 200:
                results.append({"id": "tier3", "name": "Cloud 2", "ok": True, "detail": f"Verified ({cms}ms) · {c2_model}"})
            else:
                results.append(
                    {
                        "id": "tier3",
                        "name": "Cloud 2",
                        "ok": False,
                        "detail": f"HTTP {cr.status_code}: {_short_http_error(cr)}",
                    }
                )
        except Exception as exc:
            results.append({"id": "tier3", "name": "Cloud 2", "ok": False, "detail": f"Probe error: {exc.__class__.__name__}"})

    mic_ok = bool(voice_status.get("microphone_available"))
    results.append(
        {
            "id": "mic",
            "name": "Microphone STT",
            "ok": mic_ok,
            "detail": f"{voice_status.get('microphone_name')} · faster-whisper {'ready' if voice_status.get('faster_whisper_installed') else 'missing'}"
            if mic_ok
            else f"No microphone detected ({voice_status.get('error')})",
        }
    )

    return {"checks": results, "ts": int(time.time() * 1000)}
