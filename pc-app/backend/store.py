from __future__ import annotations

import json
import sqlite3
import threading
from pathlib import Path
from typing import Any

from .models import AutomationRule, PinnedItem, TimelineEvent, now_ms


class SideKickStore:
    def __init__(self, db_path: Path) -> None:
        self.db_path = db_path
        self._lock = threading.Lock()
        self._init_db()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
        conn.row_factory = sqlite3.Row
        return conn

    def _init_db(self) -> None:
        with self._lock:
            conn = self._connect()
            try:
                conn.executescript(
                    """
                    CREATE TABLE IF NOT EXISTS timeline_events (
                        id TEXT PRIMARY KEY,
                        ts INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        transcript TEXT NOT NULL,
                        status TEXT NOT NULL,
                        ai_tier TEXT NOT NULL,
                        spoken_reply TEXT NOT NULL DEFAULT '',
                        steps_status_json TEXT NOT NULL DEFAULT '[]',
                        plan_json TEXT,
                        requires_confirmation INTEGER NOT NULL DEFAULT 0,
                        dry_run INTEGER NOT NULL DEFAULT 0
                    );

                    CREATE TABLE IF NOT EXISTS paired_devices (
                        device_name TEXT PRIMARY KEY,
                        platform TEXT NOT NULL,
                        last_seen_ts INTEGER NOT NULL,
                        battery_pct INTEGER,
                        is_charging INTEGER NOT NULL DEFAULT 0
                    );

                    CREATE TABLE IF NOT EXISTS pinned_items (
                        id TEXT PRIMARY KEY,
                        title TEXT NOT NULL,
                        body TEXT NOT NULL DEFAULT '',
                        is_url INTEGER NOT NULL DEFAULT 0,
                        source_device TEXT NOT NULL,
                        ts INTEGER NOT NULL
                    );

                    CREATE TABLE IF NOT EXISTS clipboard_history (
                        id TEXT PRIMARY KEY,
                        text TEXT NOT NULL,
                        source TEXT NOT NULL DEFAULT 'windows',
                        ts INTEGER NOT NULL,
                        item_type TEXT NOT NULL DEFAULT 'text',
                        image_path TEXT
                    );

                    CREATE TABLE IF NOT EXISTS file_transfers (
                        id TEXT PRIMARY KEY,
                        filename TEXT NOT NULL,
                        size_bytes INTEGER NOT NULL DEFAULT 0,
                        mime_type TEXT NOT NULL DEFAULT 'application/octet-stream',
                        direction TEXT NOT NULL DEFAULT 'pc_to_phone',
                        file_path TEXT NOT NULL,
                        ts INTEGER NOT NULL
                    );

                    CREATE TABLE IF NOT EXISTS automations (
                        id TEXT PRIMARY KEY,
                        name TEXT NOT NULL,
                        enabled INTEGER NOT NULL DEFAULT 1,
                        target TEXT NOT NULL DEFAULT 'pc',
                        trigger_type TEXT NOT NULL DEFAULT 'manual',
                        trigger_config_json TEXT NOT NULL DEFAULT '{}',
                        action_command TEXT NOT NULL DEFAULT '',
                        action_steps_json TEXT NOT NULL DEFAULT '[]',
                        created_by TEXT NOT NULL DEFAULT 'pc',
                        last_run_ts INTEGER,
                        run_count INTEGER NOT NULL DEFAULT 0,
                        created_ts INTEGER NOT NULL
                    );
                    """
                )
                cols = {r[1] for r in conn.execute("PRAGMA table_info(clipboard_history)").fetchall()}
                if "item_type" not in cols:
                    conn.execute("ALTER TABLE clipboard_history ADD COLUMN item_type TEXT NOT NULL DEFAULT 'text'")
                if "image_path" not in cols:
                    conn.execute("ALTER TABLE clipboard_history ADD COLUMN image_path TEXT")
                conn.commit()
            finally:
                conn.close()

    def upsert_event(self, event: TimelineEvent) -> TimelineEvent:
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT INTO timeline_events (
                        id, ts, source, transcript, status, ai_tier, spoken_reply,
                        steps_status_json, plan_json, requires_confirmation, dry_run
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        ts = excluded.ts,
                        source = excluded.source,
                        transcript = excluded.transcript,
                        status = excluded.status,
                        ai_tier = excluded.ai_tier,
                        spoken_reply = excluded.spoken_reply,
                        steps_status_json = excluded.steps_status_json,
                        plan_json = excluded.plan_json,
                        requires_confirmation = excluded.requires_confirmation,
                        dry_run = excluded.dry_run
                    """,
                    (
                        event.id,
                        event.ts,
                        event.source,
                        event.transcript,
                        event.status,
                        event.ai_tier,
                        event.spoken_reply,
                        json.dumps(event.steps_status),
                        json.dumps(event.plan_json) if event.plan_json is not None else None,
                        1 if event.requires_confirmation else 0,
                        1 if event.dry_run else 0,
                    ),
                )
                conn.commit()
            finally:
                conn.close()
        return event

    def list_events(self, limit: int = 100) -> list[TimelineEvent]:
        with self._lock:
            conn = self._connect()
            try:
                rows = conn.execute(
                    "SELECT * FROM timeline_events ORDER BY ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            finally:
                conn.close()

        items: list[TimelineEvent] = []
        for row in rows:
            items.append(
                TimelineEvent(
                    id=row["id"],
                    ts=row["ts"],
                    source=row["source"],
                    transcript=row["transcript"],
                    status=row["status"],
                    ai_tier=row["ai_tier"],
                    spoken_reply=row["spoken_reply"],
                    steps_status=json.loads(row["steps_status_json"] or "[]"),
                    plan_json=json.loads(row["plan_json"]) if row["plan_json"] else None,
                    requires_confirmation=bool(row["requires_confirmation"]),
                    dry_run=bool(row["dry_run"]),
                )
            )
        return items

    def get_event(self, event_id: str) -> TimelineEvent | None:
        with self._lock:
            conn = self._connect()
            try:
                row = conn.execute(
                    "SELECT * FROM timeline_events WHERE id = ?",
                    (event_id,),
                ).fetchone()
            finally:
                conn.close()
        if not row:
            return None
        return TimelineEvent(
            id=row["id"],
            ts=row["ts"],
            source=row["source"],
            transcript=row["transcript"],
            status=row["status"],
            ai_tier=row["ai_tier"],
            spoken_reply=row["spoken_reply"],
            steps_status=json.loads(row["steps_status_json"] or "[]"),
            plan_json=json.loads(row["plan_json"]) if row["plan_json"] else None,
            requires_confirmation=bool(row["requires_confirmation"]),
            dry_run=bool(row["dry_run"]),
        )

    def delete_event(self, event_id: str) -> bool:
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute("DELETE FROM timeline_events WHERE id = ?", (event_id,))
                conn.commit()
                return cur.rowcount > 0
            finally:
                conn.close()

    def clear_events(self) -> int:
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute("DELETE FROM timeline_events")
                conn.commit()
                return cur.rowcount
            finally:
                conn.close()

    def abort_active_events(self) -> int:
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute(
                    """
                    UPDATE timeline_events
                    SET status = 'aborted', spoken_reply = 'Aborted via Stop / Kill Switch.'
                    WHERE status IN ('pending', 'awaiting_confirmation', 'running')
                    """
                )
                cols = {r[1] for r in conn.execute("PRAGMA table_info(clipboard_history)").fetchall()}
                if "item_type" not in cols:
                    conn.execute("ALTER TABLE clipboard_history ADD COLUMN item_type TEXT NOT NULL DEFAULT 'text'")
                if "image_path" not in cols:
                    conn.execute("ALTER TABLE clipboard_history ADD COLUMN image_path TEXT")
                conn.commit()
                return cur.rowcount
            finally:
                conn.close()

    def upsert_device(
        self,
        device_name: str,
        platform: str = "android",
        battery_pct: int | None = None,
        is_charging: bool = False,
    ) -> None:
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT INTO paired_devices (device_name, platform, last_seen_ts, battery_pct, is_charging)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(device_name) DO UPDATE SET
                        platform = excluded.platform,
                        last_seen_ts = excluded.last_seen_ts,
                        battery_pct = COALESCE(excluded.battery_pct, paired_devices.battery_pct),
                        is_charging = excluded.is_charging
                    """,
                    (device_name, platform, now_ms(), battery_pct, 1 if is_charging else 0),
                )
                conn.commit()
            finally:
                conn.close()

    def get_last_device(self) -> dict[str, Any] | None:
        with self._lock:
            conn = self._connect()
            try:
                row = conn.execute(
                    "SELECT * FROM paired_devices ORDER BY last_seen_ts DESC LIMIT 1"
                ).fetchone()
            finally:
                conn.close()
        if not row:
            return None
        return {
            "device_name": row["device_name"],
            "platform": row["platform"],
            "last_seen_ts": row["last_seen_ts"],
            "battery_pct": row["battery_pct"],
            "is_charging": bool(row["is_charging"]),
        }

    def upsert_pinned(self, item: PinnedItem) -> PinnedItem:
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT INTO pinned_items (id, title, body, is_url, source_device, ts)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        title = excluded.title,
                        body = excluded.body,
                        is_url = excluded.is_url,
                        source_device = excluded.source_device,
                        ts = excluded.ts
                    """,
                    (item.id, item.title, item.body, 1 if item.is_url else 0, item.source_device, item.ts),
                )
                conn.commit()
            finally:
                conn.close()
        return item

    def list_pinned(self, limit: int = 50) -> list[PinnedItem]:
        with self._lock:
            conn = self._connect()
            try:
                rows = conn.execute(
                    "SELECT * FROM pinned_items ORDER BY ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            finally:
                conn.close()
        return [
            PinnedItem(
                id=row["id"],
                title=row["title"],
                body=row["body"],
                is_url=bool(row["is_url"]),
                source_device=row["source_device"],
                ts=row["ts"],
            )
            for row in rows
        ]

    def delete_pinned(self, item_id: str) -> bool:
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute("DELETE FROM pinned_items WHERE id = ?", (item_id,))
                conn.commit()
                return cur.rowcount > 0
            finally:
                conn.close()

    def add_clipboard_item(self, text: str, source: str = "windows", ts: int | None = None) -> dict[str, Any] | None:
        cleaned = text.strip()
        if not cleaned:
            return None
        import uuid

        timestamp = ts if ts is not None else now_ms()
        with self._lock:
            conn = self._connect()
            try:
                existing = conn.execute(
                    "SELECT id FROM clipboard_history WHERE text = ? ORDER BY ts DESC LIMIT 1",
                    (cleaned,),
                ).fetchone()
                if existing:
                    item_id = existing["id"]
                    conn.execute(
                        "UPDATE clipboard_history SET source = ?, ts = ? WHERE id = ?",
                        (source, timestamp, item_id),
                    )
                else:
                    item_id = str(uuid.uuid4())
                    conn.execute(
                        "INSERT INTO clipboard_history (id, text, source, ts) VALUES (?, ?, ?, ?)",
                        (item_id, cleaned, source, timestamp),
                    )
                # Keep at most 60 recent items.
                conn.execute(
                    """
                    DELETE FROM clipboard_history
                    WHERE id NOT IN (
                        SELECT id FROM clipboard_history ORDER BY ts DESC LIMIT 60
                    )
                    """
                )
                cols = {r[1] for r in conn.execute("PRAGMA table_info(clipboard_history)").fetchall()}
                if "item_type" not in cols:
                    conn.execute("ALTER TABLE clipboard_history ADD COLUMN item_type TEXT NOT NULL DEFAULT 'text'")
                if "image_path" not in cols:
                    conn.execute("ALTER TABLE clipboard_history ADD COLUMN image_path TEXT")
                conn.commit()
            finally:
                conn.close()
        return {"id": item_id, "text": cleaned, "source": source, "ts": timestamp}

    def add_clipboard_image(
        self,
        image_path: str,
        label: str = "Image / Screenshot",
        source: str = "windows",
        ts: int | None = None,
        item_id: str | None = None,
    ) -> dict[str, Any]:
        import uuid

        timestamp = ts if ts is not None else now_ms()
        rid = item_id or str(uuid.uuid4())
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO clipboard_history (id, text, source, ts, item_type, image_path)
                    VALUES (?, ?, ?, ?, 'image', ?)
                    """,
                    (rid, label, source, timestamp, image_path),
                )
                conn.commit()
            finally:
                conn.close()
        return {
            "id": rid,
            "text": label,
            "source": source,
            "ts": timestamp,
            "item_type": "image",
            "image_path": image_path,
            "image_url": f"/api/clipboard/image/{rid}",
        }

    def get_clipboard_item(self, item_id: str) -> dict[str, Any] | None:
        with self._lock:
            conn = self._connect()
            try:
                row = conn.execute(
                    "SELECT id, text, source, ts, item_type, image_path FROM clipboard_history WHERE id = ?",
                    (item_id,),
                ).fetchone()
            finally:
                conn.close()
        if not row:
            return None
        itype = row["item_type"] or "text"
        return {
            "id": row["id"],
            "text": row["text"],
            "source": row["source"],
            "ts": row["ts"],
            "item_type": itype,
            "image_path": row["image_path"],
            "image_url": f"/api/clipboard/image/{row['id']}" if itype == "image" else None,
        }

    def list_clipboard_items(self, limit: int = 50) -> list[dict[str, Any]]:
        with self._lock:
            conn = self._connect()
            try:
                rows = conn.execute(
                    "SELECT id, text, source, ts, item_type, image_path FROM clipboard_history ORDER BY ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            finally:
                conn.close()
        out = []
        for row in rows:
            itype = row["item_type"] or "text"
            out.append(
                {
                    "id": row["id"],
                    "text": row["text"],
                    "source": row["source"],
                    "ts": row["ts"],
                    "item_type": itype,
                    "image_url": f"/api/clipboard/image/{row['id']}" if itype == "image" else None,
                }
            )
        return out

    def delete_clipboard_item(self, item_id: str) -> bool:
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute("DELETE FROM clipboard_history WHERE id = ?", (item_id,))
                conn.commit()
                return cur.rowcount > 0
            finally:
                conn.close()

    def add_file_transfer(
        self,
        filename: str,
        size_bytes: int,
        mime_type: str,
        direction: str,
        file_path: str,
        transfer_id: str | None = None,
        ts: int | None = None,
    ) -> dict[str, Any]:
        import uuid

        tid = transfer_id or str(uuid.uuid4())
        timestamp = ts if ts is not None else now_ms()
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO file_transfers (id, filename, size_bytes, mime_type, direction, file_path, ts)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (tid, filename, size_bytes, mime_type, direction, file_path, timestamp),
                )
                conn.commit()
            finally:
                conn.close()
        return {
            "id": tid,
            "filename": filename,
            "size_bytes": size_bytes,
            "mime_type": mime_type,
            "direction": direction,
            "file_path": file_path,
            "ts": timestamp,
        }

    def list_file_transfers(self, limit: int = 40) -> list[dict[str, Any]]:
        with self._lock:
            conn = self._connect()
            try:
                rows = conn.execute(
                    "SELECT id, filename, size_bytes, mime_type, direction, file_path, ts FROM file_transfers ORDER BY ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            finally:
                conn.close()
        return [
            {
                "id": r["id"],
                "filename": r["filename"],
                "size_bytes": int(r["size_bytes"] or 0),
                "mime_type": r["mime_type"],
                "direction": r["direction"],
                "ts": int(r["ts"]),
            }
            for r in rows
        ]

    def get_file_transfer(self, transfer_id: str) -> dict[str, Any] | None:
        with self._lock:
            conn = self._connect()
            try:
                r = conn.execute(
                    "SELECT id, filename, size_bytes, mime_type, direction, file_path, ts FROM file_transfers WHERE id = ?",
                    (transfer_id,),
                ).fetchone()
            finally:
                conn.close()
        if not r:
            return None
        return {
            "id": r["id"],
            "filename": r["filename"],
            "size_bytes": int(r["size_bytes"] or 0),
            "mime_type": r["mime_type"],
            "direction": r["direction"],
            "file_path": r["file_path"],
            "ts": int(r["ts"]),
        }

    def delete_file_transfer(self, transfer_id: str) -> dict[str, Any] | None:
        existing = self.get_file_transfer(transfer_id)
        if not existing:
            return None
        with self._lock:
            conn = self._connect()
            try:
                conn.execute("DELETE FROM file_transfers WHERE id = ?", (transfer_id,))
                conn.commit()
            finally:
                conn.close()
        return existing

    def _row_to_automation(self, row: sqlite3.Row) -> AutomationRule:
        return AutomationRule(
            id=row["id"],
            name=row["name"],
            enabled=bool(row["enabled"]),
            target=row["target"],
            trigger_type=row["trigger_type"],
            trigger_config=json.loads(row["trigger_config_json"] or "{}"),
            action_command=row["action_command"],
            action_steps=json.loads(row["action_steps_json"] or "[]"),
            created_by=row["created_by"],
            last_run_ts=row["last_run_ts"],
            run_count=int(row["run_count"] or 0),
            created_ts=int(row["created_ts"]),
        )

    def upsert_automation(self, rule: AutomationRule) -> AutomationRule:
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT INTO automations (
                        id, name, enabled, target, trigger_type, trigger_config_json,
                        action_command, action_steps_json, created_by, last_run_ts, run_count, created_ts
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        name = excluded.name,
                        enabled = excluded.enabled,
                        target = excluded.target,
                        trigger_type = excluded.trigger_type,
                        trigger_config_json = excluded.trigger_config_json,
                        action_command = excluded.action_command,
                        action_steps_json = excluded.action_steps_json,
                        created_by = excluded.created_by,
                        last_run_ts = COALESCE(excluded.last_run_ts, automations.last_run_ts),
                        run_count = MAX(excluded.run_count, automations.run_count)
                    """,
                    (
                        rule.id,
                        rule.name,
                        1 if rule.enabled else 0,
                        rule.target,
                        rule.trigger_type,
                        json.dumps(rule.trigger_config or {}),
                        rule.action_command,
                        json.dumps(rule.action_steps or []),
                        rule.created_by,
                        rule.last_run_ts,
                        rule.run_count,
                        rule.created_ts,
                    ),
                )
                conn.commit()
            finally:
                conn.close()
        return rule

    def list_automations(self, limit: int = 100) -> list[AutomationRule]:
        with self._lock:
            conn = self._connect()
            try:
                rows = conn.execute(
                    "SELECT * FROM automations ORDER BY created_ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            finally:
                conn.close()
        return [self._row_to_automation(row) for row in rows]

    def get_automation(self, rule_id: str) -> AutomationRule | None:
        with self._lock:
            conn = self._connect()
            try:
                row = conn.execute("SELECT * FROM automations WHERE id = ?", (rule_id,)).fetchone()
            finally:
                conn.close()
        return self._row_to_automation(row) if row else None

    def find_automation(self, name_or_id: str) -> AutomationRule | None:
        q = name_or_id.strip()
        if not q:
            return None
        exact_id = self.get_automation(q)
        if exact_id:
            return exact_id
        q_low = q.lower()
        rules = self.list_automations(limit=200)
        for r in rules:
            if r.name.strip().lower() == q_low:
                return r
        for r in rules:
            if q_low in r.name.strip().lower():
                return r
        return None

    def delete_automation(self, rule_id: str) -> bool:
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute("DELETE FROM automations WHERE id = ?", (rule_id,))
                conn.commit()
                return cur.rowcount > 0
            finally:
                conn.close()

    def mark_automation_run(self, rule_id: str, ts: int | None = None) -> AutomationRule | None:
        timestamp = ts if ts is not None else now_ms()
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    "UPDATE automations SET last_run_ts = ?, run_count = run_count + 1 WHERE id = ?",
                    (timestamp, rule_id),
                )
                conn.commit()
                row = conn.execute("SELECT * FROM automations WHERE id = ?", (rule_id,)).fetchone()
            finally:
                conn.close()
        return self._row_to_automation(row) if row else None
