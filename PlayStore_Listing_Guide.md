# OmniRemote TV — Global Play Store Launch & ASO Guide

## 1. Google Play Policy & Trademark Compliance
To avoid Impersonation / Trademark suspension on Google Play:
- **App Title (30 chars max):** `OmniRemote TV - Smart Control`
- **Short Description (80 chars max):** `Universal Wi-Fi TV remote & screen cast controller for Android TV, Roku & more.`
- **Important Rule:** Never use standalone brand names like "Samsung Remote" or "Android TV Official" as the primary title or copy official brand logos. Always use compatibility phrasing such as **"Remote for Android TV / Roku / Smart TVs"**.

## 2. Included v2.0 Global Features
- **100% English Global UI:** Designed for Tier-1/high-volume markets (US, UK, Brazil, India).
- **Multi-Protocol Discovery (`MultiProtocolDiscoveryManager.kt`):**
  - mDNS (`_androidtvremote2._tcp.`, `_googlecast._tcp.`, `_webostv._tcp.`)
  - SSDP UDP Multicast (`roku:ecp`, `samsung.com:device:RemoteControlReceiver`, `dial-multiscreen-org`)
- **Differentiators vs Stock Google Remote:**
  - **One-Touch OTT Launchers:** Instant deep-link buttons for Netflix, YouTube, Prime Video, and Disney+.
  - **Screen Mirroring (Cast) Shortcut:** Direct launch into system Cast/Mirroring settings.
  - **Auto-Reconnect & Quick Reconnect:** Automatically attempts 4 background reconnections if Wi-Fi drops, plus 1-tap Quick Reconnect on the home screen.
  - **Fast Keyboard & Tactile Haptics:** Instant text injection (`RemoteImeBatchEdit` / Roku `Lit_`) with crisp haptic feedback on every key press.
