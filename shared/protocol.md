# SideKick LAN Sync & Pairing Protocol (v1)

The **Windows PC Companion** hosts the authoritative WebSocket server + HTTP fallback API (`0.0.0.0:18420`). The **Android app** runs a persistent foreground service (`dataSync`) that connects as a bidirectional client.

## 1. QR Code Pairing Payload

```json
{
  "v": 1,
  "host": "192.168.1.42",
  "port": 18420,
  "token": "<64-char hex secret>",
  "device": "Safin's RTX Laptop"
}
```

## 2. Authentication

- **WebSocket (`/ws/phone`):** Pass either header `Authorization: Bearer <token>` or query parameter `?token=<token>`. Unauthorized connections are immediately closed with code `4401`.
- **HTTP fallback (`/api/*`):** Phone sync endpoints accept `Authorization: Bearer <token>` (or `X-SideKick-Token: <token>`).
- **Desktop UI WebSocket (`/ws/ui`):** Localhost-only UI feed connecting the `pywebview` React frontend to the FastAPI backend.

## 3. Envelope Format

Every WebSocket frame is JSON:

```json
{
  "type": "timeline_upsert",
  "id": "uuid",
  "ts": 1797861000000,
  "payload": {}
}
```

## 4. Message Types

| Type | Direction | Payload |
| :--- | :--- | :--- |
| `hello` | Phone ↔ PC | `{ "device_name", "platform", "version", "battery_pct", "is_charging", "active_tier" }` |
| `ping` | PC → Phone | `{ "ts": 1797861000000 }` |
| `pong` | Phone → PC | `{ "ts": 1797861000000 }` (server computes RTT `latency_ms`) |
| `telemetry` | Phone → PC | `{ "device_name", "battery_pct", "is_charging", "network_type", "active_tier" }` |
| `timeline_upsert` | Both | Full `TimelineEvent` record (synced to SQLite on PC & Room on Android) |
| `command_dispatch` | PC → Phone | `{ "event_id", "transcript", "source", "dry_run", "ai_tier", "plan" }` |
| `clipboard_push` | Both | `{ "text", "source_device" }` |
| `quick_note` | Both | `{ "id", "title", "body", "is_url", "source_device" }` |
| `kill_switch` | Both | `{ "reason", "source_device" }` |
| `confirm_response` | Both | `{ "event_id", "approved": true, "selected_contact": null }` |
| `state_snapshot` | PC → UI | Full status + connected phone telemetry + routing settings |

## 5. mDNS Auto-Discovery

The PC backend advertises `_sidekick._tcp.local.` with TXT records `v=1` and `device=<pc_name>` so Android can recover automatically when the laptop's DHCP IP changes.

## 6. HTTP Fallback

If WebSocket cannot stay open, Android posts timeline events to `POST /api/timeline/sync` with `Authorization: Bearer <token>`.
