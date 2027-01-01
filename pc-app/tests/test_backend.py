from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from backend.main import create_app
from backend.models import validate_action_plan


@pytest.fixture()
def client(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> TestClient:
    monkeypatch.setenv("SIDEKICK_DATA_DIR", str(tmp_path))
    app = create_app(data_dir=tmp_path)
    return TestClient(app)


def test_action_schema_validation_accepts_multistep_plan() -> None:
    plan = {
        "schema_version": "1.0",
        "plan_id": "plan-001",
        "ai_tier": "LAPTOP",
        "spoken_reply": "Found Rafi. Ready to draft SMS.",
        "requires_confirmation": True,
        "confidence": 0.94,
        "steps": [
            {"action": "find_contact", "query": "Rafi"},
            {"action": "draft_sms", "recipient_query": "Rafi", "body": "I'll be late"},
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True
    assert errors == []


def test_action_schema_validation_rejects_unknown_action() -> None:
    bad_plan = {
        "schema_version": "1.0",
        "plan_id": "bad-001",
        "spoken_reply": "Invalid action",
        "requires_confirmation": False,
        "confidence": 0.5,
        "steps": [{"action": "delete_everything", "target": "phone"}],
    }
    valid, errors = validate_action_plan(bad_plan)
    assert valid is False
    assert len(errors) > 0


def test_pairing_qr_and_token_rotation(client: TestClient) -> None:
    r1 = client.get("/api/pairing/qr")
    assert r1.status_code == 200
    d1 = r1.json()
    assert d1["qr_data_uri"].startswith("data:image/png;base64,")
    assert d1["payload"]["v"] == 1
    old_token = d1["payload"]["token"]

    r2 = client.post("/api/pairing/rotate")
    assert r2.status_code == 200
    new_token = r2.json()["payload"]["token"]
    assert new_token != old_token


def test_unauthorized_phone_websocket_is_rejected(client: TestClient) -> None:
    with pytest.raises(WebSocketDisconnect) as exc_info:
        with client.websocket_connect("/ws/phone?token=wrong-token"):
            pass
    assert exc_info.value.code == 4401


def test_bidirectional_lan_sync_telemetry_and_utilities(client: TestClient) -> None:
    qr = client.get("/api/pairing/qr").json()
    token = qr["payload"]["token"]

    with client.websocket_connect(f"/ws/phone?token={token}") as phone_ws:
        hello_from_pc = phone_ws.receive_json()
        assert hello_from_pc["type"] == "hello"
        ai_sync = phone_ws.receive_json()
        assert ai_sync["type"] == "ai_config_sync"
        assert "ollama_endpoint" in ai_sync["payload"]
        auto_sync = phone_ws.receive_json()
        assert auto_sync["type"] == "automations_sync"
        pin_sync = phone_ws.receive_json()
        assert pin_sync["type"] == "pinned_sync"
        rules_sync = phone_ws.receive_json()
        assert rules_sync["type"] == "custom_rules_sync"
        health_sync = phone_ws.receive_json()
        assert health_sync["type"] == "pc_health"
        media_sync = phone_ws.receive_json()
        assert media_sync["type"] == "pc_media_status"

        phone_ws.send_json(
            {
                "type": "telemetry",
                "payload": {
                    "device_name": "Safin's Pixel 9 Pro",
                    "platform": "android",
                    "battery_pct": 84,
                    "is_charging": True,
                    "network_type": "wifi",
                    "active_tier": "LAPTOP",
                },
            }
        )

        # Give server a round-trip via status call
        status = client.get("/api/status").json()
        assert status["connection_state"] == "LAN"
        assert status["phone_connected"] is True
        assert status["phone"]["device_name"] == "Safin's Pixel 9 Pro"
        assert status["phone"]["battery_pct"] == 84

        # Dispatch command from PC -> no approval prompt; dispatches immediately to phone.
        cmd_res = client.post(
            "/api/command",
            json={"transcript": "Find Rafi on my phone and text him I'll be late", "dry_run": False},
        )
        assert cmd_res.status_code == 200
        assert cmd_res.json()["awaiting_pc_approval"] is False
        assert cmd_res.json()["dispatched_to_phone"] is True
        dispatched = phone_ws.receive_json()
        while dispatched["type"] == "ping":
            dispatched = phone_ws.receive_json()
        assert dispatched["type"] == "command_dispatch"
        assert dispatched["payload"]["approved"] is True
        assert dispatched["payload"]["transcript"] == "Find Rafi on my phone and text him I'll be late"

        # Clipboard push PC -> Phone
        clip_res = client.post("/api/clipboard/push", json={"text": "https://example.com"})
        assert clip_res.status_code == 200
        assert clip_res.json()["delivered"] is True
        clip_msg = phone_ws.receive_json()
        assert clip_msg["type"] == "clipboard_push"
        assert clip_msg["payload"]["text"] == "https://example.com"

        # Quick note PC -> Phone
        note_res = client.post("/api/note/send", json={"title": "Buy milk", "body": "2L whole milk"})
        assert note_res.status_code == 200
        assert note_res.json()["delivered"] is True
        note_msg = phone_ws.receive_json()
        assert note_msg["type"] == "quick_note"
        assert note_msg["payload"]["title"] == "Buy milk"

        # Kill switch PC -> Phone
        kill_res = client.post("/api/kill", json={"reason": "Esc pressed"})
        assert kill_res.status_code == 200
        assert kill_res.json()["sent_to_phone"] is True
        kill_msg = phone_ws.receive_json()
        assert kill_msg["type"] == "kill_switch"


def test_http_fallback_timeline_sync(client: TestClient) -> None:
    token = client.get("/api/pairing/qr").json()["payload"]["token"]

    bad = client.post("/api/timeline/sync", json={"transcript": "no auth"})
    assert bad.status_code == 401

    good = client.post(
        "/api/timeline/sync",
        headers={"Authorization": f"Bearer {token}"},
        json={
            "source": "phone",
            "transcript": "Set alarm for 7 AM",
            "status": "completed",
            "ai_tier": "LOCAL_RULE",
            "spoken_reply": "Alarm set for 7:00 AM",
        },
    )
    assert good.status_code == 200
    items = client.get("/api/timeline").json()["items"]
    assert any(i["transcript"] == "Set alarm for 7 AM" for i in items)


def test_ota_apk_latest_and_token_gated_download(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    rel_dir = tmp_path / "releases"
    rel_dir.mkdir()
    apk_file = rel_dir / "SideKick-v1.1.0.apk"
    apk_file.write_bytes(b"FAKE-APK-BYTES")
    (rel_dir / "SideKick-update.json").write_text(
        json.dumps(
            {
                "version_code": 2,
                "version_name": "1.1.0",
                "filename": apk_file.name,
                "notes": "Test OTA update",
            }
        ),
        encoding="utf-8",
    )
    monkeypatch.setenv("SIDEKICK_RELEASE_DIR", str(rel_dir))
    monkeypatch.setenv("SIDEKICK_DATA_DIR", str(tmp_path))
    app = create_app(data_dir=tmp_path)
    tc = TestClient(app)

    meta = tc.get("/api/apk/latest")
    assert meta.status_code == 200
    assert meta.json()["available"] is True
    assert meta.json()["version_code"] == 2
    assert meta.json()["version_name"] == "1.1.0"

    assert tc.get("/api/apk/download").status_code == 401
    token = tc.get("/api/pairing/qr").json()["payload"]["token"]
    dl = tc.get(f"/api/apk/download?token={token}")
    assert dl.status_code == 200
    assert dl.content == b"FAKE-APK-BYTES"


def test_tier0_local_rule_and_timeline_delete_clear(client: TestClient) -> None:
    cmd = client.post("/api/command", json={"transcript": "Set alarm for 7:30 am", "dry_run": False})
    assert cmd.status_code == 200
    evt = cmd.json()["event"]
    assert evt["ai_tier"] == "LOCAL_RULE"
    assert evt["plan_json"]["steps"][0]["action"] == "create_alarm"
    assert evt["plan_json"]["steps"][0]["hour"] == 7
    assert evt["plan_json"]["steps"][0]["minute"] == 30

    evt_id = evt["id"]
    del_one = client.delete(f"/api/timeline/{evt_id}")
    assert del_one.status_code == 200

    client.post("/api/command", json={"transcript": "Open Spotify", "dry_run": False})
    clear_res = client.delete("/api/timeline")
    assert clear_res.status_code == 200
    assert client.get("/api/timeline").json()["items"] == []


def test_diagnostics_endpoint(client: TestClient) -> None:
    res = client.post("/api/diagnostics/test")
    assert res.status_code == 200
    checks = res.json()["checks"]
    ids = {c["id"] for c in checks}
    assert {"tier0", "phone_lan", "tier1", "tier2", "tier3", "mic"}.issubset(ids)


def test_status_preserves_secrets_and_models_catalog(client: TestClient) -> None:
    client.post("/api/secrets", json={"gemini_api_key": "test-gem-key"})
    st = client.get("/api/status").json()
    assert st["secrets"]["gemini_api_key_set"] is True
    assert "lan_model" in st
    assert "tier_availability" in st

    cat = client.get("/api/models/catalog").json()
    assert len(cat["items"]) >= 2


def test_dynamic_active_tier_skips_unavailable_laptop(client: TestClient, monkeypatch: pytest.MonkeyPatch) -> None:
    router = client.app.state.router
    monkeypatch.setattr(router, "_probe_ollama_models", lambda ep, timeout_s=1.0: (True, [], "ok"))
    client.post("/api/secrets", json={"gemini_api_key": "test-gem-key"})
    st = client.get("/api/status").json()
    assert st["tier_availability"]["LAPTOP"] is False
    assert st["tier_availability"]["CLOUD_1"] is True
    assert st["active_tier"] == "CLOUD_1"


def test_sanitize_plan_strips_extra_llm_keys_and_nulls() -> None:
    from backend.router import _sanitize_plan

    raw = {
        "schema_version": "1.0",
        "plan_id": "abc",
        "extra_root_key": "ignored",
        "spoken_reply": "Here is your answer.",
        "requires_confirmation": False,
        "confidence": 1.5,
        "steps": [
            {"action": "answer_only", "text": "All good", "unknown_field": 123},
            {"action": "create_alarm", "hour": "7", "minute": "30", "label": None},
        ],
    }
    clean = _sanitize_plan(raw, "CLOUD_1")
    valid, errs = validate_action_plan(clean)
    assert valid is True, errs
    assert clean["confidence"] == 1.0
    assert clean["ai_tier"] == "CLOUD_1"
    assert clean["steps"][1]["hour"] == 7
    assert clean["steps"][1]["minute"] == 30


def test_clipboard_history_list_push_and_delete(client: TestClient) -> None:
    r1 = client.post("/api/clipboard/push", json={"text": "First clipboard msg"})
    assert r1.status_code == 200
    r2 = client.post("/api/clipboard/push", json={"text": "Second clipboard msg"})
    assert r2.status_code == 200

    hist = client.get("/api/clipboard/history?refresh_win=false").json()["items"]
    assert len(hist) >= 2
    assert hist[0]["text"] == "Second clipboard msg"
    assert hist[1]["text"] == "First clipboard msg"

    del_res = client.delete(f"/api/clipboard/history/{hist[0]['id']}")
    assert del_res.status_code == 200
    hist2 = client.get("/api/clipboard/history?refresh_win=false").json()["items"]
    assert all(i["text"] != "Second clipboard msg" for i in hist2)


def test_kill_switch_aborts_active_events_and_mic(client: TestClient) -> None:
    from backend.models import TimelineEvent

    ev = TimelineEvent(source="pc", transcript="Pending test", status="pending", ai_tier="CLOUD_1")
    client.app.state.store.upsert_event(ev)

    kill_res = client.post("/api/kill", json={"reason": "test"})
    assert kill_res.status_code == 200
    data = kill_res.json()
    assert data["ok"] is True
    assert data["aborted_count"] >= 1
    assert "mic_aborted" in data

    items = client.get("/api/timeline").json()["items"]
    target = next(i for i in items if i["id"] == ev.id)
    assert target["status"] == "aborted"


def test_local_rule_alarm_dot_and_ampm() -> None:
    from backend.router import parse_local_rule

    p1 = parse_local_rule("set an alarm for 7.30 pm")
    assert p1 is not None
    assert p1["steps"][0]["action"] == "create_alarm"
    assert p1["steps"][0]["hour"] == 19
    assert p1["steps"][0]["minute"] == 30

    p2 = parse_local_rule("set an alarm at 12.15 a.m.")
    assert p2 is not None
    assert p2["steps"][0]["hour"] == 0
    assert p2["steps"][0]["minute"] == 15

    p3 = parse_local_rule("set alarm for 8 pm")
    assert p3 is not None
    assert p3["steps"][0]["hour"] == 20
    assert p3["steps"][0]["minute"] == 0


def test_local_rule_messenger_and_sms_separation() -> None:
    from backend.router import parse_local_rule

    p_msg = parse_local_rule("text buritoo on messenger and say hi")
    assert p_msg is not None
    assert p_msg["requires_confirmation"] is False
    step = p_msg["steps"][0]
    assert step["action"] == "send_app_message"
    assert step["app_name"] == "Messenger"
    assert step["recipient"] == "buritoo"
    assert step["message"] == "hi"
    assert step["auto_send"] is True
    ok, errs = validate_action_plan(p_msg)
    assert ok is True, errs

    p_sms = parse_local_rule("text Rafi and say hi")
    assert p_sms is not None
    assert p_sms["steps"][1]["action"] == "draft_sms"
    assert p_sms["steps"][1]["recipient_query"] == "Rafi"
    assert p_sms["steps"][1]["body"] == "hi"


def test_schema_accepts_send_app_message_and_in_app_search() -> None:
    plan = {
        "schema_version": "1.0",
        "plan_id": "plan-app-01",
        "ai_tier": "LOCAL_RULE",
        "spoken_reply": "Searching lofi beats on YouTube.",
        "requires_confirmation": False,
        "confidence": 0.95,
        "steps": [
            {"action": "in_app_search", "app_name": "YouTube", "query": "lofi beats", "play_first": False},
            {"action": "send_app_message", "app_name": "Instagram", "recipient": "alex", "message": "hey!", "auto_send": True},
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True, errors


def test_phone_kill_switch_cancels_pc_active_events(client: TestClient) -> None:
    from backend.models import TimelineEvent

    ev = TimelineEvent(source="pc", transcript="In-flight PC cmd", status="pending", ai_tier="CLOUD_1")
    client.app.state.store.upsert_event(ev)

    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    with client.websocket_connect(f"/ws/phone?token={token}") as phone_ws:
        phone_ws.receive_json()  # hello
        phone_ws.receive_json()  # ai_config_sync
        phone_ws.receive_json()  # automations_sync
        phone_ws.receive_json()  # pinned_sync
        phone_ws.receive_json()  # custom_rules_sync
        phone_ws.receive_json()  # pc_health
        phone_ws.receive_json()  # pc_media_status
        phone_ws.send_json({"type": "kill_switch", "payload": {"reason": "Phone Kill Switch", "source_device": "SM-A536E"}})
        # Round-trip HTTP call ensures handler has completed.
        items = client.get("/api/timeline").json()["items"]
        target = next(i for i in items if i["id"] == ev.id)
        assert target["status"] == "aborted"


def test_auto_mode_prefers_llm_with_rolling_context(client: TestClient, monkeypatch: pytest.MonkeyPatch) -> None:
    from backend.models import TimelineEvent

    router = client.app.state.router
    captured: dict[str, object] = {}

    # Seed a previous conversational turn.
    client.app.state.store.upsert_event(
        TimelineEvent(
            source="pc",
            transcript="set an alarm for 8 pm",
            status="completed",
            ai_tier="CLOUD_1",
            spoken_reply="Alarm set for 8:00 PM.",
        )
    )

    monkeypatch.setattr(router, "_probe_ollama_models", lambda ep, timeout_s=1.0: (False, [], "offline"))

    def fake_gemini(transcript: str, cancel_event=None, context=None):
        captured["transcript"] = transcript
        captured["context"] = context
        return (
            {
                "schema_version": "1.0",
                "plan_id": "ctx-1",
                "ai_tier": "CLOUD_1",
                "spoken_reply": "Updated alarm to 8:30 PM.",
                "requires_confirmation": False,
                "confidence": 0.96,
                "steps": [{"action": "create_alarm", "hour": 20, "minute": 30, "label": "SideKick Alarm"}],
            },
            None,
            "gemini-3.5-flash-lite",
        )

    monkeypatch.setattr(router, "_call_gemini", fake_gemini)

    res = client.post("/api/command", json={"transcript": "make it 8:30 instead", "dry_run": False})
    assert res.status_code == 200
    evt = res.json()["event"]
    # Confidence-gated escalation: contextual follow-up escalates straight to Cloud 1 with rolling history.
    assert evt["ai_tier"] == "CLOUD_1"
    ctx = captured["context"]
    assert isinstance(ctx, dict)
    assert any(t.get("content") == "set an alarm for 8 pm" for t in ctx.get("history", []))


def test_origin_side_safety_gate_cancel(client: TestClient) -> None:
    # Even when cancelling a pending/draft event explicitly, /cancel aborts it cleanly.
    from backend.models import TimelineEvent

    ev = TimelineEvent(
        source="pc",
        transcript="text buritoo on messenger and say hi",
        status="awaiting_confirmation",
        ai_tier="CLOUD_1",
        requires_confirmation=True,
    )
    client.app.state.store.upsert_event(ev)
    cancel_res = client.post(f"/api/command/{ev.id}/cancel")
    assert cancel_res.status_code == 200
    assert cancel_res.json()["event"]["status"] == "aborted"


def test_messages_never_require_confirmation() -> None:
    from backend.router import _sanitize_plan

    cleaned = _sanitize_plan(
        {
            "schema_version": "1.0",
            "plan_id": "no-confirm-1",
            "spoken_reply": "Sending hi to Irfan.",
            "requires_confirmation": True,
            "confidence": 0.95,
            "steps": [
                {
                    "action": "send_app_message",
                    "app_name": "Instagram",
                    "recipient": "Irfan",
                    "message": "hi",
                    "auto_send": True,
                }
            ],
        },
        "CLOUD_1",
    )
    assert cleaned["requires_confirmation"] is False


def test_schema_accepts_screen_task() -> None:
    plan = {
        "schema_version": "1.0",
        "plan_id": "screen-1",
        "ai_tier": "CLOUD_1",
        "spoken_reply": "Opening recent chats.",
        "requires_confirmation": False,
        "confidence": 0.92,
        "steps": [
            {
                "action": "screen_task",
                "app_name": "Instagram",
                "goal": "Open recent chats and find Irfan",
            }
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True, errors


def test_notification_mirror_and_quick_reply(client: TestClient) -> None:
    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    with client.websocket_connect(f"/ws/phone?token={token}") as phone_ws:
        phone_ws.receive_json()  # hello
        phone_ws.receive_json()  # ai_config_sync
        phone_ws.receive_json()  # automations_sync
        phone_ws.receive_json()  # pinned_sync
        phone_ws.receive_json()  # custom_rules_sync
        phone_ws.receive_json()  # pc_health
        phone_ws.receive_json()  # pc_media_status

        phone_ws.send_json(
            {
                "type": "notification_posted",
                "payload": {
                    "key": "notif-123",
                    "package_name": "com.facebook.orca",
                    "app_name": "Messenger",
                    "title": "Buritoo",
                    "text": "Are you free tonight?",
                    "ts": 1798000000000,
                    "can_reply": True,
                },
            }
        )
        items = client.get("/api/notifications").json()["items"]
        assert len(items) == 1
        assert items[0]["key"] == "notif-123"
        assert items[0]["title"] == "Buritoo"

        reply_res = client.post(
            "/api/notifications/reply",
            json={"key": "notif-123", "message": "Yes, on my way!", "app_name": "Messenger", "sender": "Buritoo"},
        )
        assert reply_res.status_code == 200
        assert reply_res.json()["delivered"] is True
        frame = phone_ws.receive_json()
        assert frame["type"] == "notification_reply"
        assert frame["payload"]["message"] == "Yes, on my way!"

        phone_ws.send_json({"type": "notification_removed", "payload": {"key": "notif-123"}})
        assert client.get("/api/notifications").json()["items"] == []


def test_schema_accepts_reply_notification_and_phone_control() -> None:
    plan = {
        "schema_version": "1.0",
        "plan_id": "plan-v130",
        "ai_tier": "CLOUD_1",
        "spoken_reply": "Replying and adjusting volume.",
        "requires_confirmation": True,
        "confidence": 0.95,
        "steps": [
            {"action": "reply_notification", "notification_key": "k1", "app_name": "Messenger", "sender": "Rafi", "message": "ok"},
            {"action": "phone_control", "command": "set_volume", "value": 40},
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True, errors


def test_schema_accepts_pc_control_and_open_pc_app() -> None:
    plan = {
        "schema_version": "1.0",
        "plan_id": "plan-v140",
        "ai_tier": "LOCAL_RULE",
        "spoken_reply": "Controlling PC.",
        "requires_confirmation": False,
        "confidence": 0.96,
        "steps": [
            {"action": "pc_control", "command": "set_volume", "value": 45},
            {"action": "open_pc_app", "app_name": "Chrome"},
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True, errors


def test_sleep_pc_requires_confirmation_while_messages_do_not() -> None:
    from backend.router import _sanitize_plan

    sleep_plan = _sanitize_plan(
        {
            "schema_version": "1.0",
            "plan_id": "s1",
            "spoken_reply": "Putting PC to sleep.",
            "requires_confirmation": False,
            "confidence": 0.95,
            "steps": [{"action": "pc_control", "command": "sleep_pc"}],
        },
        "CLOUD_1",
    )
    assert sleep_plan["requires_confirmation"] is True

    msg_plan = _sanitize_plan(
        {
            "schema_version": "1.0",
            "plan_id": "m1",
            "spoken_reply": "Sending message.",
            "requires_confirmation": True,
            "confidence": 0.95,
            "steps": [{"action": "send_app_message", "app_name": "Messenger", "recipient": "Rafi", "message": "yo"}],
        },
        "CLOUD_1",
    )
    assert msg_plan["requires_confirmation"] is False


def test_auto_otp_extraction_from_notification() -> None:
    from backend.ws_hub import extract_otp_code

    assert extract_otp_code("Google", "Your verification code is 482913") == "482913"
    assert extract_otp_code("Bank", "Use OTP 7742 to confirm your login. Valid in 2026.") == "7742"
    assert extract_otp_code("Messenger", "Meet me in 2026 or at 14:30") is None


def test_pc_control_endpoints_and_screenshot(client: TestClient) -> None:
    r = client.post("/api/pc/control", json={"command": "lock_pc"})
    assert r.status_code == 200
    assert r.json()["ok"] is True

    r_open = client.post("/api/pc/open", json={"app_name": "notepad"})
    assert r_open.status_code == 200
    assert "ok" in r_open.json()


def test_pc_brightness_schema_and_endpoint(client: TestClient) -> None:
    from backend.router import parse_local_rule

    plan = {
        "schema_version": "1.0",
        "plan_id": "bright-1",
        "ai_tier": "LOCAL_RULE",
        "spoken_reply": "Setting brightness to 60%.",
        "requires_confirmation": False,
        "confidence": 0.95,
        "steps": [
            {"action": "pc_control", "command": "set_brightness", "value": 60},
            {"action": "pc_control", "command": "brightness_up"},
            {"action": "pc_control", "command": "brightness_down"},
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True, errors

    rule = parse_local_rule("set pc brightness to 45%")
    assert rule is not None
    assert rule["steps"][0]["command"] == "set_brightness"
    assert rule["steps"][0]["value"] == 45

    g = client.get("/api/pc/brightness")
    assert g.status_code == 200
    assert g.json()["ok"] is True
    assert g.json()["brightness"] == 70

    s = client.post("/api/pc/control", json={"command": "set_brightness", "value": 55})
    assert s.status_code == 200
    assert s.json()["ok"] is True
    assert s.json()["value"] == 55


def test_sleep_privilege_helper_and_endpoint(client: TestClient) -> None:
    r = client.post("/api/pc/control", json={"command": "sleep_pc"})
    assert r.status_code == 200
    assert r.json()["ok"] is True
    assert r.json()["command"] == "sleep_pc"


def test_schema_accepts_automation_actions() -> None:
    plan = {
        "schema_version": "1.0",
        "plan_id": "auto-1",
        "ai_tier": "CLOUD_1",
        "spoken_reply": "Created automation.",
        "requires_confirmation": False,
        "confidence": 0.95,
        "steps": [
            {
                "action": "create_automation",
                "name": "Lock when away",
                "target": "pc",
                "trigger_type": "phone_disconnected",
                "trigger_config": {},
                "action_command": "lock my PC",
            },
            {"action": "run_automation", "name_or_id": "Lock when away"},
            {"action": "manage_automation", "op": "disable", "name_or_id": "Lock when away"},
        ],
    }
    valid, errors = validate_action_plan(plan)
    assert valid is True, errors


def test_automations_crud_and_run(client: TestClient) -> None:
    create = client.post(
        "/api/automations",
        json={
            "name": "Auto Lock",
            "target": "pc",
            "trigger_type": "phone_disconnected",
            "trigger_config": {},
            "action_command": "lock my PC",
            "action_steps": [{"action": "pc_control", "command": "lock_pc"}],
        },
    )
    assert create.status_code == 200
    rule = create.json()["item"]
    rule_id = rule["id"]
    assert rule["name"] == "Auto Lock"

    listed = client.get("/api/automations")
    assert listed.status_code == 200
    assert any(r["id"] == rule_id for r in listed.json()["items"])

    patched = client.patch(f"/api/automations/{rule_id}", json={"enabled": False})
    assert patched.status_code == 200
    assert patched.json()["item"]["enabled"] is False

    ran = client.post(f"/api/automations/{rule_id}/run")
    assert ran.status_code == 200
    assert ran.json()["ok"] is True
    assert ran.json()["rule"]["run_count"] == 1

    deleted = client.delete(f"/api/automations/{rule_id}")
    assert deleted.status_code == 200


def test_progress_notification_mirrored_without_toast(client: TestClient, monkeypatch) -> None:
    toasted: list[str] = []
    monkeypatch.setattr("backend.ws_hub.show_windows_toast", lambda title, body="", app_label="": toasted.append(title))

    qr = client.get("/api/pairing/qr").json()
    token = qr["payload"]["token"]
    with client.websocket_connect(f"/ws/phone?token={token}") as ws:
        ws.receive_json()  # hello
        ws.receive_json()  # ai_config_sync
        ws.receive_json()  # automations_sync
        ws.receive_json()  # pinned_sync
        ws.receive_json()  # pc_media_status
        ws.send_json(
            {
                "type": "notification_posted",
                "id": "n-prog-1",
                "payload": {
                    "key": "prog-backup-1",
                    "package_name": "com.whatsapp",
                    "app_name": "WhatsApp",
                    "title": "Backing up messages",
                    "text": "Uploading to Google Drive",
                    "ts": 1700000000000,
                    "can_reply": False,
                    "is_ongoing": True,
                    "is_progress": True,
                    "progress": 64,
                    "progress_max": 100,
                    "indeterminate": False,
                },
            }
        )
        import time

        time.sleep(0.2)

    assert toasted == []
    res = client.get("/api/notifications").json()
    items = res["items"]
    assert any(i["key"] == "prog-backup-1" and i["progress"] == 64 and i["progress_max"] == 100 for i in items)


def test_notification_threads_icons_and_reply_history(client: TestClient) -> None:
    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    with client.websocket_connect(f"/ws/phone?token={token}") as ws:
        ws.receive_json(); ws.receive_json(); ws.receive_json(); ws.receive_json(); ws.receive_json()
        ws.send_json({
            "type": "notification_posted",
            "payload": {
                "key": "chat-1",
                "package_name": "com.whatsapp",
                "app_name": "WhatsApp",
                "app_icon": "data:image/png;base64,AAAA",
                "title": "Rafi",
                "text": "First message",
                "ts": 1700000000001,
                "can_reply": True,
            },
        })
        ws.send_json({
            "type": "notification_posted",
            "payload": {
                "key": "chat-1",
                "package_name": "com.whatsapp",
                "app_name": "WhatsApp",
                "title": "Rafi",
                "text": "Second message",
                "ts": 1700000000002,
                "can_reply": True,
            },
        })
        import time; time.sleep(0.15)
        client.post("/api/notifications/reply", json={"key": "chat-1", "message": "On my way!", "app_name": "WhatsApp", "sender": "Rafi"})

    items = client.get("/api/notifications").json()["items"]
    chat = next(i for i in items if i["key"] == "chat-1")
    assert chat["app_icon"] == "data:image/png;base64,AAAA"
    texts = [m["text"] for m in chat["messages"]]
    assert "First message" in texts
    assert "Second message" in texts
    assert "On my way!" in texts


def test_file_transfer_and_image_clipboard_endpoints(client: TestClient) -> None:
    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    headers = {"Authorization": f"Bearer {token}"}

    # Upload file from phone
    up = client.post(
        "/api/files/upload-from-phone",
        headers=headers,
        files={"file": ("hello.txt", b"sidekick fast transfer", "text/plain")},
    )
    assert up.status_code == 200
    tid = up.json()["item"]["id"]

    listed = client.get("/api/files").json()["items"]
    assert any(i["id"] == tid and i["filename"] == "hello.txt" for i in listed)

    dl = client.get(f"/api/files/download/{tid}", headers=headers)
    assert dl.status_code == 200
    assert dl.content == b"sidekick fast transfer"

    rm = client.delete(f"/api/files/{tid}")
    assert rm.status_code == 200

    # Upload clipboard image from phone (1x1 PNG)
    png_bytes = bytes.fromhex(
        "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de"
        "0000000c4944415408d763f8cfc000000301010018dd8db00000000049454e44ae426082"
    )
    img_up = client.post(
        "/api/clipboard/from-phone-image",
        headers=headers,
        files={"file": ("shot.png", png_bytes, "image/png")},
    )
    assert img_up.status_code == 200
    img_id = img_up.json()["item"]["id"]
    img_dl = client.get(f"/api/clipboard/image/{img_id}")
    assert img_dl.status_code == 200
    assert img_dl.headers["content-type"].startswith("image/png")


def test_bidirectional_pinned_sync(client: TestClient) -> None:
    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    with client.websocket_connect(f"/ws/phone?token={token}") as ws:
        ws.receive_json(); ws.receive_json(); ws.receive_json(); ws.receive_json(); ws.receive_json()
        ws.send_json({
            "type": "pinned_sync",
            "payload": {
                "items": [
                    {"id": "pin-phone-1", "title": "Buy coffee", "body": "Espresso", "is_url": False, "source_device": "phone", "ts": 1700000001000}
                ]
            },
        })
        import time; time.sleep(0.15)

    pins = client.get("/api/pinned").json()["items"]
    assert any(p["id"] == "pin-phone-1" and p["title"] == "Buy coffee" for p in pins)
    del_res = client.delete("/api/pinned/pin-phone-1")
    assert del_res.status_code == 200
    assert not any(p["id"] == "pin-phone-1" for p in client.get("/api/pinned").json()["items"])


def test_confidence_gated_escalation_and_rule_cache(client: TestClient) -> None:
    from backend.router import _AMBIGUOUS_REF_RE, parse_local_rule

    clear = parse_local_rule("set alarm for 7:30 pm")
    assert clear is not None
    assert clear["confidence"] >= 0.85
    assert not _AMBIGUOUS_REF_RE.search("set alarm for 7:30 pm")
    assert _AMBIGUOUS_REF_RE.search("text him that I'm coming")

    # Auto-Promoted Rule Cache ("Pin as Local Rule")
    pin_res = client.post(
        "/api/rules/pin",
        json={
            "phrase": "movie night mode",
            "created_by": "pc",
            "plan_json": {
                "schema_version": "1.0",
                "plan_id": "pin-1",
                "ai_tier": "LOCAL_RULE",
                "spoken_reply": "Dimming PC brightness for movie night.",
                "requires_confirmation": False,
                "confidence": 0.99,
                "steps": [{"action": "pc_control", "command": "set_brightness", "value": 25}],
            },
        },
    )
    assert pin_res.status_code == 200
    rid = pin_res.json()["item"]["id"]

    rules = client.get("/api/rules").json()["items"]
    assert any(r["id"] == rid for r in rules)

    cmd_res = client.post("/api/command", json={"transcript": "Movie night mode!", "dry_run": True})
    assert cmd_res.status_code == 200
    assert cmd_res.json()["event"]["ai_tier"] == "LOCAL_RULE"

    del_res = client.delete(f"/api/rules/{rid}")
    assert del_res.status_code == 200


def test_queue_manager_ttl_and_health_and_wake_check(client: TestClient) -> None:
    store = client.app.state.store
    q = store.add_queued_command("open youtube", source="pc", reason="Phone offline", ttl_minutes=15)
    listed = client.get("/api/queue").json()["items"]
    assert any(i["id"] == q.id and i["status"] == "queued" for i in listed)

    rm = client.delete(f"/api/queue/{q.id}")
    assert rm.status_code == 200

    hm = client.get("/api/pc/health-metrics")
    assert hm.status_code == 200
    assert "ac_online" in hm.json()
    assert "ram_used_pct" in hm.json()

    st = client.get("/api/status").json()
    assert "quota" in st and "pc_health" in st and "last_tier" in st

    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    wk = client.post(
        "/api/voice/wake-check",
        headers={"Authorization": f"Bearer {token}"},
        files={"file": ("wake.wav", b"", "audio/wav")},
    )
    assert wk.status_code == 200
    assert wk.json()["matched"] is False


def test_messenger_chat_heads_filtered(client: TestClient) -> None:
    token = client.get("/api/pairing/qr").json()["payload"]["token"]
    with client.websocket_connect(f"/ws/phone?token={token}") as ws:
        ws.receive_json(); ws.receive_json(); ws.receive_json(); ws.receive_json(); ws.receive_json()
        ws.send_json({
            "type": "notification_snapshot",
            "payload": {
                "items": [
                    {
                        "key": "orca-head-1",
                        "package_name": "com.facebook.orca",
                        "app_name": "Messenger",
                        "title": "Chat heads active",
                        "text": "Start a conversation",
                        "ts": 1700000002000,
                        "can_reply": False,
                    },
                    {
                        "key": "orca-real-1",
                        "package_name": "com.facebook.orca",
                        "app_name": "Messenger",
                        "title": "Rafi",
                        "text": "Hey bro!",
                        "ts": 1700000002001,
                        "can_reply": True,
                    },
                ]
            },
        })
        ws.send_json({
            "type": "notification_posted",
            "payload": {
                "key": "orca-head-2",
                "package_name": "com.facebook.orca",
                "app_name": "Messenger",
                "title": "Chat heads active",
                "text": "1 conversation",
                "ts": 1700000002002,
                "can_reply": False,
            },
        })
        import time; time.sleep(0.15)

    keys = [i["key"] for i in client.get("/api/notifications").json()["items"]]
    assert "orca-head-1" not in keys
    assert "orca-head-2" not in keys
    assert "orca-real-1" in keys


def test_v170_endpoints_and_vpn_cgnat(client: TestClient, monkeypatch) -> None:
    from backend.pairing import _extract_cgnat_ip

    assert _extract_cgnat_ip(["192.168.1.114", "100.84.22.10"]) == "100.84.22.10"
    assert _extract_cgnat_ip(["192.168.1.114", "100.128.0.1"]) is None

    monkeypatch.setattr(
        "backend.main.ensure_ollama_running",
        lambda wait_s=4.5: {"ok": True, "started": False, "detail": "mock ok"},
    )
    ol = client.post("/api/ollama/start")
    assert ol.status_code == 200
    assert ol.json()["ok"] is True

    np = client.get("/api/pc/now-playing")
    assert np.status_code == 200
    assert "playing" in np.json()

    nph = client.post("/api/pc/notify-phone", json={"title": "Test", "body": "Hello", "app_name": "SideKick PC"})
    assert nph.status_code == 200
    assert nph.json()["ok"] is True

    st = client.patch("/api/settings", json={"mirror_pc_notifications": False, "wake_word_enabled": False})
    assert st.status_code == 200
    assert st.json()["mirror_pc_notifications"] is False
    assert st.json()["wake_word_enabled"] is False











