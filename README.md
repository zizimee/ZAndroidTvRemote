# OmniRemote TV (`v2.3.0` / Package: `com.don.omniremotetv`)

Global Universal Wi-Fi Smart TV Remote Controller for Android.

## Complete Package Structure (`v2.3.0`)
- `.github/workflows/main.yml`: Automated GitHub Actions CI workflow building both `app-debug.apk` and Play Store `app-release.aab`.
- `app/src/main/java/com/don/omniremotetv/`:
  - `MainActivity.kt`: Compose Dark UI, reactive Pro/Rewarded state, `DisposableEffect` AdView lifecycle, In-App Review trigger (15th press), and built-in Privacy Policy dialog.
  - `UniversalTvClient.kt`: Unified multi-platform engine supporting Android TV & Fire TV (TLS 6466/6467), Samsung Tizen (WSS 8002 token + WS 8001), LG webOS (SSAP 3000 + Pointer Input Socket), Roku (ECP 8060), and 4x auto-reconnect.
  - `MultiProtocolDiscoveryManager.kt`: Simultaneous mDNS (`_androidtvremote2._tcp.`, `_googlecast._tcp.`, `_webostv._tcp.`) and SSDP multicast discovery.
  - `MonetizationManager.kt`: Hybrid monetization (First-pairing grace period, 180s cooldown interstitial, 3/month rewarded 24h unlock, Google Play Billing v6 Lifetime Pro & Annual Pass).
  - `CertificateManager.kt`, `ProtobufCodec.kt`, `TelemetryLogger.kt`, `TvModels.kt`: Core security, binary framing, diagnostics, and multi-platform key mappings.
- `store_assets/`:
  - `app_icon_512x512.png`: Exact 512x512 Google Play high-res icon (RGB PNG, no transparency).
  - `feature_graphic_1024x500.png`: Exact 1024x500 Google Play feature banner (RGB PNG).
- `PRIVACY_POLICY.md`: Google Play Console compliant Privacy Policy.
- `STORE_METADATA_ASO.md`: Policy-safe ASO title, short description, full description, and compatible Wi-Fi TV brand overview (Sony, TCL, Hisense, Samsung, LG, Philips, Chromecast).
