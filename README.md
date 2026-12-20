# Smart Extensions

Official extension repository for [Smart](https://github.com/GrimXer0/Smart).

- **Catalog index**: `https://raw.githubusercontent.com/GrimXer0/Smart-Extensions/main/index.json`

## Versioning Policy

Every extension in this repository is **versioned independently**:
- Each extension tracks its own semantic `version` and monotonically increasing `versionCode` in its manifest and in `index.json`. Updating one extension does **not** bump any other extension's version.
- Native APK extensions publish their own GitHub Releases tagged `<extension-id>-v<version>` (for example, `pixel-buds-pro-2-v1.1.0`).

## Smart Extension API Versions

Extensions declare compatibility using `minApiVersion` (Smart Extension API), optional `maxApiVersion`, and optional `minAndroidSdk` (Android SDK level):

| API Version | Capabilities |
| --- | --- |
| **API v1** | 1-tap JSON packs (`HTTP`, `SHELL`, `INTENT`) and native APK `ACTION_EXECUTE` ordered-broadcast IPC |
| **API v2** | Headless native plugins (no launcher icon), in-app `ACTION_REQUEST_PERMISSIONS` + silent Shizuku/Root `pm grant`, declared `permissions`, `__diagnostics` IPC, custom icons, and API/Android SDK compatibility gating |

## Extensions

### Native Headless APK Plugins
- **`pixel-buds-pro-2`** (`v1.1.0`, API v2+, Android 8.0+) — Headless Pixel Buds Pro / Pro 2 Controller via Google's Maestro & Fast Pair RFCOMM protocols (ANC / Aware / Adaptive / Off, Conversation Detection, In-Ear Detection, Head Gestures, Multipoint, Touch Controls, Volume EQ, Mono Audio, 5-Band EQ, Battery variables, and in-app diagnostics).

### 1-Tap JSON Extension Packs
- **`pixel-tweaks`** (`v1.2.0`, API v1+, Android 12+) — 17 Pixel-exclusive controls (Charging Optimization, Comfort View, Quick Tap, Lock Screen Clock Styles, Double-Line Clock, Flip to Shhh, Screen Attention, Screen Protector Mode, Adaptive Connectivity, Adaptive Tone, Display Color Profile, Live Caption, Flip Camera Double-Twist, Glanceable Hub, Now Playing History).
- **`power-user-tweaks`** (`v1.0.1`, API v1+, Android 8.0+) — Universal Android Shizuku tweaks (Refresh Rate, Animation Scale, Stay Awake While Charging, Show Taps, Private DNS, Freeze/Unfreeze App, Force-Stop App, Set Default Launcher).
- **`home-assistant`** (`v1.0.1`, API v1+) — Call HA Service & Read Entity State.
- **`discord-webhook`** (`v1.0.1`, API v1+) — Send Discord Webhook Messages.
- **`ntfy-push`** (`v1.0.1`, API v1+) — Push Notifications via ntfy.sh.
- **`ollama-prompt`** (`v1.0.1`, API v1+) — Ask Ollama / Local LLM.
