# SideKick — Personal Voice Agent Suite

100% free, dual-platform personal voice assistant featuring a cohesive dark-first **Apple Liquid Glass** design language across:

- **`/android-app`**: Kotlin, Jetpack Compose, Material 3, Room, OkHttp WebSocket sync, CameraX + ML Kit QR scanner, and Android Keystore encryption.
- **`/pc-app`**: Python (FastAPI + WebSocket + SQLite + Edge WebView2 `pywebview`) backend with a React + TypeScript + Tailwind CSS desktop companion UI.
- **`/shared`**: Shared `action-schema.json` (JSON Schema Draft 2020-12) and `protocol.md` (QR pairing, WebSocket, mDNS, and HTTP fallback).
- **`/DESIGN.md`**: Approved Liquid Glass design tokens from Stitch project `661171552807195397`.

## Milestone Status

- [x] **Milestone 0:** Liquid Glass `DESIGN.md` & 4 dual-platform screen concepts in Stitch
- [x] **Milestone 1:** Monorepo scaffold, `shared/action-schema.json`, Liquid Glass Android & Windows PC app shells, QR code pairing, bidirectional LAN WebSocket sync (`Connected — LAN 14ms`), clipboard push, quick note/link send, and global Stop / Kill Switch (`Esc`)
- [ ] **Milestone 2:** 6-Tier Hybrid Inference Router (`[Local Rule]` → `[Laptop]` → `[Cloud 1]` → `[Cloud 2]` → `[Phone Local AI]` → `[Queued]`) + `faster-whisper` RTX CUDA STT + Android SpeechRecognizer
- [ ] **Milestone 3:** Full Android action execution, fuzzy contact picker, Safety Gate confirmation card, Jetpack Glance widgets, and LiteRT-LM on-device model manager

## Quick Start (Milestone 1)

### 1. Run the Windows PC Companion

Double-click **`D:\antigravityprojects\sidekick\SideKick.exe`** (no terminal window required), or rebuild it anytime with:

```powershell
cd D:\antigravityprojects\sidekick\pc-app
.\build_exe.ps1
```

Or run backend tests directly:

```powershell
cd D:\antigravityprojects\sidekick\pc-app
.\.venv\Scripts\pytest.exe tests\test_backend.py -v
```

#### Windows Firewall Rule (Allow Android LAN Sync on port 18420)

Run once in an elevated PowerShell window if your phone cannot reach the PC:

```powershell
New-NetFirewallRule -DisplayName "SideKick LAN Sync (TCP 18420)" -Direction Inbound -Protocol TCP -LocalPort 18420 -Action Allow -Profile Private
```

### 2. Build & Install the Android App

Install **`D:\antigravityprojects\sidekick\SideKick-v1.0.0.apk`** on your phone, or rebuild it anytime with:

```powershell
cd D:\antigravityprojects\sidekick\android-app
.\build_apk.ps1
```

Open **Settings → Scan PC QR Code**, and scan the QR code shown in SideKick Companion for Windows.

## Roadmap Configuration Notes (Milestones 2–3)

- **Ollama / LM Studio (Tier 1):** Point `http://<pc-ip>:11434/v1` (or `:1234/v1`) once the router is wired in Milestone 2.
- **Free Cloud API Keys (Tiers 2 & 3):** Gemini Flash-Lite + Groq/OpenRouter stored in Android Keystore / Windows Credential Manager.
- **On-Device Model (Tier 4):** `LiteRT-LM` (`com.google.ai.edge.litertlm:litertlm-android`) behind a clean `LocalLlmEngine` interface.
