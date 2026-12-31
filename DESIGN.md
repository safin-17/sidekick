---
name: "SideKick Design System — Liquid Glass"
description: "Dark-first Apple Liquid Glass design system uniting Android Jetpack Compose (Material 3) and Windows Desktop (React + Tailwind) with layered translucent glass, specular rim highlights, floating capsule chrome, and tinted glass AI-tier badges."
---

## Overview

SideKick is a dark-first personal voice agent suite engineered for clarity under pressure. Inspired by Apple's **Liquid Glass** aesthetic (iOS 26 / macOS Tahoe), both Android and Windows PC interfaces float translucent, light-catching glass surfaces over a deep atmospheric midnight-sapphire canvas.

Every surface communicates three things at a glance: where the device is connected, which AI brain is handling the request, and how to approve or halt any action safely. Luminous specular rim highlights, floating capsule navigation chrome, and translucent tinted glass pill badges keep pairing state and 6-tier AI fallback routing unmistakable across platforms.

## Colors

SideKick is dark-first (`#070B12` abyssal midnight base with a `#0D1B2A` → `#091520` atmospheric mesh canvas underneath). Rather than flat gray, translucent glass layers refract the deep oceanic backdrop with crisp `1px` specular inner-top highlights.

- **Primary (`#7DD3FC` dark / `#006591` light):** Luminous ice-cyan for active voice controls, primary Liquid Glass orb, and `[Laptop]` routing highlights.
- **Connection States (Translucent Tinted Glass Pills):**
  - **Connected — LAN 14ms (`status-lan` `#4ADE80`):** Emerald-tinted glass pill with a live pulsing dot for low-latency local network pairing.
  - **Cloud Fallback Active (`status-cloud` `#FBBF24`):** Amber-tinted glass pill when LAN is unreachable and requests route to cloud tiers.
  - **Offline / Stop (`status-offline` `#DC2626`):** Crimson-tinted glass for disconnected states and the global **Stop / Kill Switch** (`Esc` on PC).
- **6-Tier AI Brain Badge Grammar (Translucent Tinted Glass Pills):** Every command, card, and timeline entry pairs its text label with a translucent tinted glass pill (`rounded-full`, tinted fill + `1px` specular border):
  - `[Local Rule]` (`tier-local-rule` `#CBD5E1`): Cool silver-slate glass for instant deterministic Tier 0 rules.
  - `[Laptop]` (`tier-laptop` `#7DD3FC`): Ice-cyan glass for Tier 1 Home Laptop LAN (RTX inference).
  - `[Cloud 1]` (`tier-cloud-one` `#C4B5FD`): Lavender-violet glass for Tier 2 Primary Free Cloud.
  - `[Cloud 2]` (`tier-cloud-two` `#FDBA74`): Warm amber-orange glass for Tier 3 Secondary Free Cloud.
  - `[Phone Local AI]` (`tier-phone-local` `#6EE7B7`): Mint-emerald glass for Tier 4 on-device quantized `.litertlm` inference.
  - `[Queued]` (`tier-queued` `#FDE047`): Soft gold glass for Tier 5 Offline Queue pending sync.

```yaml
colors:
  status-lan: "#4ADE80"
  on-status-lan: "#052E16"
  status-cloud: "#FBBF24"
  on-status-cloud: "#451A03"
  status-offline: "#DC2626"
  on-status-offline: "#FFFFFF"
  tier-local-rule: "#CBD5E1"
  on-tier-local-rule: "#0F172A"
  tier-laptop: "#7DD3FC"
  on-tier-laptop: "#082F49"
  tier-cloud-one: "#C4B5FD"
  on-tier-cloud-one: "#2E1065"
  tier-cloud-two: "#FDBA74"
  on-tier-cloud-two: "#431407"
  tier-phone-local: "#6EE7B7"
  on-tier-phone-local: "#022C22"
  tier-queued: "#FDE047"
  on-tier-queued: "#451A03"
  glass-surface: "#0F1824"
  glass-elevated: "#162233"
  glass-border: "#475569"
  light:
    primary: "#006591"
    on-primary: "#FFFFFF"
    primary-container: "#0EA5E9"
    on-primary-container: "#003751"
    secondary: "#3C627D"
    on-secondary: "#FFFFFF"
    secondary-container: "#B8DFFE"
    on-secondary-container: "#3D637D"
    tertiary: "#8A5100"
    on-tertiary: "#FFFFFF"
    tertiary-container: "#DE8712"
    on-tertiary-container: "#4D2B00"
    error: "#BA1A1A"
    on-error: "#FFFFFF"
    error-container: "#FFDAD6"
    on-error-container: "#93000A"
    background: "#F6FAFF"
    on-background: "#171C20"
    surface: "#F6FAFF"
    surface-container-low: "#F0F4FA"
    surface-container: "#EAEEF4"
    surface-container-high: "#E4E8EE"
    surface-container-highest: "#DEE3E9"
    on-surface: "#171C20"
    on-surface-variant: "#3E4850"
    outline: "#6B747D"
    outline-variant: "#BEC8D2"
  dark:
    primary: "#7DD3FC"
    on-primary: "#04283D"
    primary-container: "#0EA5E9"
    on-primary-container: "#003751"
    secondary: "#A5CBE9"
    on-secondary: "#04344C"
    secondary-container: "#1E3A52"
    on-secondary-container: "#BAE6FD"
    tertiary: "#FDBA74"
    on-tertiary: "#431407"
    tertiary-container: "#DE8712"
    on-tertiary-container: "#4D2B00"
    error: "#FCA5A5"
    on-error: "#450A0A"
    error-container: "#7F1D1D"
    on-error-container: "#FEE2E2"
    background: "#070B12"
    on-background: "#F1F5F9"
    surface: "#070B12"
    surface-container-lowest: "#05080E"
    surface-container-low: "#0D1520"
    surface-container: "#131D2B"
    surface-container-high: "#1C293B"
    surface-container-highest: "#26364D"
    on-surface: "#F1F5F9"
    on-surface-variant: "#CBD5E1"
    outline: "#94A3B8"
    outline-variant: "#334155"
```

## Typography

SideKick adopts an Apple-inspired geometric/neo-grotesk hierarchy: **Plus Jakarta Sans** for crisp, airy display and section headings, **Inter** for high-clarity UI controls and voice transcripts, and **JetBrains Mono** for tabular telemetry (`14ms`, `84%`, `~1.4 GB`), hotkeys (`Ctrl+Alt+Space`), and tinted glass AI tier badges (`[Laptop]`).

All numeric readouts, battery percentages, and timestamps use `tabular-nums`.

## Layout & Spacing

A strict `4px` base unit (`8px` primary rhythm) with generous breathing room around floating Liquid Glass capsules. Android (`390x844`) uses a floating bottom capsule tab bar; Windows Desktop (`1280x800`) uses a floating translucent left sidebar rail.

## Elevation & Depth

SideKick uses **Liquid Glass Refraction + Specular Rim Highlights**:

1. **Atmospheric Mesh Canvas (`#070B12`):** Deep midnight-sapphire radial gradients underneath so glass layers visibly refract light.
2. **Liquid Glass Cards (`backdrop-blur-2xl`):** Semi-transparent cool glass (`rgba(255,255,255,0.08)` top sheen fading into `rgba(16,26,40,0.55)`) with a bright `1px` inner-top specular highlight (`inset 0 1px 0 rgba(255,255,255,0.22)`) and soft edge catch.
3. **Floating Chrome & Tactile Orbs (`backdrop-blur-3xl`):** Floating Android capsule tab bar, Windows floating sidebar rail, Safety Gate modal card, and the luminous Liquid Glass Push-to-Talk orb carry stronger inner-top specular rims (`rgba(255,255,255,0.30)`) and soft optical depth.

## Shapes

Generous concentric squircle/capsule geometry: `sm: 8px`, `DEFAULT: 14px`, `md: 20px`, `lg: 26px`, `xl: 32px`, `full: 9999px`.
