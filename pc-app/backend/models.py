from __future__ import annotations

import json
import sys
import time
import uuid
from enum import Enum
from pathlib import Path
from typing import Any

from pydantic import BaseModel, Field


def _resolve_schema_path() -> Path:
    if getattr(sys, "frozen", False):
        return Path(getattr(sys, "_MEIPASS", Path(sys.executable).resolve().parent)) / "shared" / "action-schema.json"
    return Path(__file__).resolve().parents[2] / "shared" / "action-schema.json"


SCHEMA_PATH = _resolve_schema_path()
_VALIDATOR: Any = None


def _get_validator() -> Any:
    global _VALIDATOR
    if _VALIDATOR is None:
        from jsonschema import Draft202012Validator

        schema = json.loads(SCHEMA_PATH.read_text(encoding="utf-8"))
        _VALIDATOR = Draft202012Validator(schema)
    return _VALIDATOR


class AiTier(str, Enum):
    LOCAL_RULE = "LOCAL_RULE"
    LAPTOP = "LAPTOP"
    CLOUD_1 = "CLOUD_1"
    CLOUD_2 = "CLOUD_2"
    PHONE_LOCAL_AI = "PHONE_LOCAL_AI"
    QUEUED = "QUEUED"


TIER_BADGES: dict[str, str] = {
    AiTier.LOCAL_RULE.value: "Local Rule",
    AiTier.LAPTOP.value: "Laptop",
    AiTier.CLOUD_1.value: "Cloud 1",
    AiTier.CLOUD_2.value: "Cloud 2",
    AiTier.PHONE_LOCAL_AI.value: "Phone Local AI",
    AiTier.QUEUED.value: "Queued",
}


class RoutingMode(str, Enum):
    AUTO = "AUTO"
    LAPTOP_ONLY = "LAPTOP_ONLY"
    CLOUD_ONLY = "CLOUD_ONLY"
    PHONE_LOCAL_ONLY = "PHONE_LOCAL_ONLY"
    OFFLINE_RULES_ONLY = "OFFLINE_RULES_ONLY"


class ConnectionState(str, Enum):
    LAN = "LAN"
    CLOUD = "CLOUD"
    OFFLINE = "OFFLINE"


def validate_action_plan(payload: dict[str, Any]) -> tuple[bool, list[str]]:
    errors = sorted(_get_validator().iter_errors(payload), key=lambda err: list(err.path))
    if not errors:
        return True, []
    return False, [f"{'.'.join(str(p) for p in err.path) or 'root'}: {err.message}" for err in errors]


def now_ms() -> int:
    return int(time.time() * 1000)


class TimelineEvent(BaseModel):
    id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    ts: int = Field(default_factory=now_ms)
    source: str = "pc"  # "pc" | "phone" | "system"
    transcript: str
    status: str = "pending"  # pending | awaiting_confirmation | completed | aborted | dry_run | error
    ai_tier: str = AiTier.LAPTOP.value
    spoken_reply: str = ""
    steps_status: list[dict[str, Any]] = Field(default_factory=list)
    plan_json: dict[str, Any] | None = None
    requires_confirmation: bool = False
    dry_run: bool = False


class PinnedItem(BaseModel):
    id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    title: str
    body: str = ""
    is_url: bool = False
    source_device: str = "pc"
    ts: int = Field(default_factory=now_ms)


class CommandRequest(BaseModel):
    transcript: str = Field(min_length=1, max_length=2000)
    dry_run: bool | None = None
    source: str = "pc"


class ClipboardPushRequest(BaseModel):
    text: str | None = None
    source_device: str = "pc"


class QuickNoteRequest(BaseModel):
    title: str = Field(min_length=1, max_length=160)
    body: str = Field(default="", max_length=4000)
    is_url: bool = False


class KillSwitchRequest(BaseModel):
    reason: str = "User triggered Stop / Kill Switch"
    source_device: str = "pc"


class SettingsPatchRequest(BaseModel):
    dry_run: bool | None = None
    routing_mode: RoutingMode | None = None
    hotkey: str | None = None
    device_name: str | None = None
    lan_endpoint: str | None = None
    lan_model: str | None = None
    cloud1_model: str | None = None
    cloud2_provider: str | None = None
    cloud2_endpoint: str | None = None
    cloud2_model: str | None = None
    notification_toasts_enabled: bool | None = None
    notification_toast_apps: list[str] | None = None
    auto_otp_clipboard: bool | None = None
    mirror_pc_notifications: bool | None = None
    wake_word_enabled: bool | None = None
    confirm_before_sending_messages: bool | None = None


class PcNotifyPhoneRequest(BaseModel):
    title: str = Field(min_length=1, max_length=160)
    body: str = Field(default="", max_length=600)
    app_name: str = Field(default="SideKick PC", max_length=80)


class PinRuleRequest(BaseModel):
    phrase: str = Field(min_length=1, max_length=400)
    plan_json: dict[str, Any]
    created_by: str = "pc"


class CustomRule(BaseModel):
    id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    phrase: str
    normalized_phrase: str
    plan_json: dict[str, Any]
    created_by: str = "pc"
    use_count: int = 0
    created_ts: int = Field(default_factory=now_ms)


class QueuedCommand(BaseModel):
    id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    transcript: str
    source: str = "pc"
    plan_json: dict[str, Any] | None = None
    status: str = "queued"  # queued | expired | retried | cancelled
    reason: str = ""
    created_ts: int = Field(default_factory=now_ms)
    expires_ts: int = Field(default_factory=lambda: now_ms() + 15 * 60 * 1000)


class PcControlRequest(BaseModel):
    command: str = Field(min_length=1, max_length=40)
    value: int | None = Field(default=None, ge=0, le=100)


class OpenPcAppRequest(BaseModel):
    app_name: str = Field(default="", max_length=120)
    url: str = Field(default="", max_length=1000)


class NotificationReplyRequest(BaseModel):
    key: str = Field(min_length=1, max_length=300)
    message: str = Field(min_length=1, max_length=1600)
    app_name: str = Field(default="", max_length=80)
    sender: str = Field(default="", max_length=120)


class NotificationDismissRequest(BaseModel):
    key: str = Field(min_length=1, max_length=300)


class SecretsUpdateRequest(BaseModel):
    gemini_api_key: str | None = None
    cloud2_api_key: str | None = None


class PairingPayload(BaseModel):
    v: int = 1
    host: str
    remote_host: str | None = None
    port: int
    token: str
    device: str


class AutomationRule(BaseModel):
    id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    name: str = Field(min_length=1, max_length=120)
    enabled: bool = True
    target: str = "pc"  # "pc" | "phone" | "both"
    trigger_type: str = "manual"
    trigger_config: dict[str, Any] = Field(default_factory=dict)
    action_command: str = ""
    action_steps: list[dict[str, Any]] = Field(default_factory=list)
    created_by: str = "pc"
    last_run_ts: int | None = None
    run_count: int = 0
    created_ts: int = Field(default_factory=now_ms)


class AutomationCreateRequest(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    target: str = "pc"
    trigger_type: str = "manual"
    trigger_config: dict[str, Any] = Field(default_factory=dict)
    action_command: str = Field(min_length=1, max_length=400)
    action_steps: list[dict[str, Any]] = Field(default_factory=list)
    enabled: bool = True


class AutomationPatchRequest(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    enabled: bool | None = None
    target: str | None = None
    trigger_type: str | None = None
    trigger_config: dict[str, Any] | None = None
    action_command: str | None = Field(default=None, min_length=1, max_length=400)
    action_steps: list[dict[str, Any]] | None = None
