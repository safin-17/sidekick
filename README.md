# SideKick — Free Dual-Platform Personal Voice Agent

A **100% free, privacy-first personal voice assistant** featuring a cohesive dark-first **Apple Liquid Glass** design language across **Android (Kotlin + Jetpack Compose)** and **Windows PC (Python + FastAPI + Edge WebView2 + React/Tailwind)**.

- **`./android-app`**: Kotlin, Jetpack Compose, Material 3, Room, OkHttp WebSocket sync, CameraX + ML Kit QR scanner, Jetpack Glance home-screen widgets, Share Sheet (`Send to PC`), and silent `AudioRecord` wake-word support.
- **`./pc-app`**: Python 3.12 (FastAPI + WebSocket + SQLite + `pywebview` Edge WebView2 + `faster-whisper`) backend with a React + TypeScript + Tailwind CSS desktop companion UI.
- **`./shared`**: Single shared Draft 2020-12 JSON Schema (`action-schema.json`) and sync contract (`protocol.md`) enforced identically across Python and Kotlin.
- **`./DESIGN.md`**: Dark-first Apple Liquid Glass design tokens.

## Architecture

```mermaid
flowchart LR
    U["Voice / Text Input"] --> R{"6-Tier Router"}
    R -->|"Pinned / clear <5ms"| T0["Local Rule"]
    R -->|"AC + online (1.2s probe / 6s)"| T1["Laptop (Ollama RTX CUDA)"]
    R -->|"Auto-fallback (5.5s)"| T2["Cloud 1 (Gemini Flash-Lite)"]
    R -->|"Auto-fallback (5.5s)"| T3["Cloud 2 (Groq / Cerebras)"]
    R -->|"Offline phone fallback"| T4["Phone Local AI (MediaPipe)"]
    R -->|"15-min TTL queue"| T5["Queued"]

    T0 & T1 & T2 & T3 & T4 <-->|"WS + mDNS + NetBird/Tailscale VPN"| SYNC["PC <-> Phone Bridge"]
```

## Milestone Status

- [x] **Milestone 0:** Liquid Glass `DESIGN.md` & dual-platform UI design system
- [x] **Milestone 1:** Monorepo, `shared/action-schema.json`, QR pairing, LAN WebSocket sync, mDNS rediscovery, LAN OTA updater, clipboard & file transfer, global `Esc` Kill Switch
- [x] **Milestone 2:** Confidence-gated 6-tier router, aggressive latency budgets, Auto-Promoted Rule Cache (**Pin as Local Rule**), daily Cloud quota meter, active-window & clipboard context injection, pre-flight PC health check (AC/battery/RAM), Offline Queue Manager (15-min TTL)
- [x] **Milestone 3:** Tiered Safety Gate (optional message confirmation), silent `AudioRecord` wake word (`"Hey SideKick"`, zero system chimes), 60Hz multi-touch **Glass Trackpad** (`SendInput` + acceleration + 2-finger scroll), Live **Now Playing** strip, PC↔Phone notification mirroring, bidirectional automations, Android Share Sheet, Jetpack Glance widgets, and Quick Settings tile

## Quick Start

### 1. Windows PC Companion

Run `.\SideKick.exe` (single fast-boot desktop launcher, no console window), or build from source:

```powershell
cd .\pc-app
.\build_exe.ps1
```

Run backend tests:

```powershell
cd .\pc-app
.\.venv\Scripts\pytest.exe tests\test_backend.py -v
```

#### Windows Firewall Rule (Allow Android LAN Sync on TCP 18420)

Run once in an elevated PowerShell prompt if your phone cannot reach the PC on home Wi-Fi:

```powershell
New-NetFirewallRule -DisplayName "SideKick LAN Sync (TCP 18420)" -Direction Inbound -Protocol TCP -LocalPort 18420 -Action Allow -Profile Private
```

### 2. Android App

Install the latest signed release APK (`.\SideKick-v1.8.0.apk` or from **GitHub Releases**), or rebuild from source:

```powershell
cd .\android-app
.\build_apk.ps1
```

Open **Settings → Scan PC QR Code** to pair over Wi-Fi.

### 3. Away from Home Wi-Fi (Free VPN)

Install **NetBird** ([netbird.io](https://netbird.io)) or **Tailscale** ([tailscale.com/download](https://tailscale.com/download)) on both your PC and phone using the same account. SideKick automatically detects your `100.64.0.0/10` VPN IP and fails over between `LAN` and `REMOTE` automatically.

## Privacy & Permissions

| Data / Credential | Where It Lives | Leaves Device? |
| --- | --- | --- |
| Pairing token & API keys | Android Keystore (AES-256-GCM) / Windows Credential Manager | Never (synced encrypted over your own LAN/VPN only) |
| Timeline, rules, automations, clipboard history | Local SQLite (PC) & Room (Android) | Never |
| Tier 0 (`Local Rule`) & Tier 1 (`Laptop Ollama`) | 100% local on your hardware | Never |
| Tier 4 (`Phone Local AI`) | 100% on-device MediaPipe `.task` model | Never |
| Tiers 2–3 (`Cloud 1` Gemini / `Cloud 2` Groq or Cerebras) | Sent only when higher tiers escalate or local tiers are offline | Only during those calls |

> **Why permissions are requested:** Microphone for Push-to-Talk & optional silent wake word, Camera for QR pairing, Contacts for SMS/message lookup, Notification Listener for PC↔Phone mirroring & quick-reply, and optional Accessibility for in-app social messaging.
