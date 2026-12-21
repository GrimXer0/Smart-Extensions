# Smart Extensions

Official extension repository and catalog for [**Smart**](https://github.com/GrimXer0/Smart) — Android & Wear OS Automation Studio.

- **Official Catalog URL** *(built into Smart by default)*:
  `https://raw.githubusercontent.com/GrimXer0/Smart-Extensions/main/index.json`
- **Full Developer Specification**: [Smart Extension API v1 Docs](https://github.com/GrimXer0/Smart/blob/main/docs/EXTENSION_API.md)

---

## Installing Extensions in Smart

1. Open **Smart → Add-ons → Browse** (tap **Refresh** to fetch the latest catalog).
2. Tap **Install** (or **Update**) on any **JSON Pack** or **Headless Native APK**.
   - **JSON Packs** install in 1 tap with HTTPS + SHA-256 integrity verification and strict capability checks. Packs with shared credentials (Home Assistant, Discord, ntfy, Ollama) expose a **Configure** button on the **Installed** card where tokens/webhooks are encrypted at rest with Android Keystore (`AES-256-GCM`).
   - **Native APK Plugins** install as **headless plugins** (no launcher icon, no standalone UI) with APK signing-certificate verification, kernel-authenticated IPC (`caller_token` + `ExtensionBridgeProvider`), explicit-consent **Grant Permission**, and in-app **Test** diagnostics.
3. Use installed actions, triggers, states, and declared variables across Smart's **Flow Composer** and **Vault**.

---

## Official Catalog

Every extension is **versioned independently** and declares its own Smart Extension API (`minApiVersion: 1`) and Android SDK requirements.

| Extension | ID | Kind | Version | Requirements | Capabilities | Highlights |
| --- | --- | --- | --- | --- | --- | --- |
| **Pixel Buds Pro 2 Controller** | `pixel-buds-pro-2` | Headless APK | `v1.0.0` (`1`) | API `v1+` · Android `8.0+` | `BLUETOOTH`, `APK` | Headless Maestro + Fast Pair RFCOMM control (ANC / Aware / Adaptive / Off, Conversation Detection, In-Ear Detection, Head Gestures, Multipoint, Touch Controls, Volume EQ, Mono Audio, 5-Band EQ, declared Battery/ANC variables, Binder ContentProvider IPC, transport caching, in-app diagnostics) |
| **Pixel HiLight Controller** | `pixel-hilight` | Headless APK | `v1.0.0` (`1`) | API `v1+` · Android `12+` (Pixel 11 Pro) | `SHIZUKU`, `APK` | Headless Shizuku `UserService` controlling the Pixel 11 Pro rear 8-LED HiLight array via `ILightsManager`: Solid colors, 13 animated patterns, Flash Alerts, 0–100% Progress Gauge, Per-LED Custom Arrays, Pixel 11 safe double-black-write clear, declared `{{hilight_*}}` variables, and live diagnostics |
| **Pixel Tweaks Pack** | `pixel-tweaks` | JSON Pack | `v1.1.0` (`2`) | API `v1+` · Android `12+` | `SHIZUKU` | 17 Pixel-exclusive controls with On/Off/Toggle support: Charging Optimization (Adaptive / 80% Limit / Off), Comfort View (Pixel 10+), Quick Tap (toggle, action & stronger taps), Lock Screen Clock Styles (10 faces), Double-Line Clock, Flip to Shhh, Screen Attention, Screen Protector Mode, Adaptive Connectivity, Adaptive Tone, Color Profile, Live Caption, Flip Camera Double-Twist, Glanceable Hub, Open Now Playing History |
| **Power User Tweaks** | `power-user-tweaks` | JSON Pack | `v1.1.0` (`2`) | API `v1+` · Android `8.0+` | `SHIZUKU` | Universal Android tweaks with On/Off/Toggle support: Refresh Rate, Animation Scale, Stay Awake While Charging, Show Taps, Private DNS, Freeze/Unfreeze App, Force-Stop App, Set Default Launcher |
| **Home Assistant** | `home-assistant` | JSON Pack | `v1.0.0` (`1`) | API `v1+` | `HTTP` | Call HA services & read entity states into `{{ha_state}}` with shared encrypted `config` (`base_url` + Keystore-encrypted Long-Lived Access Token) |
| **Discord Webhook** | `discord-webhook` | JSON Pack | `v1.0.0` (`1`) | API `v1+` | `HTTP` | Post `{{variable}}`-templated messages using a Keystore-encrypted shared webhook URL |
| **ntfy Push Alerts** | `ntfy-push` | JSON Pack | `v1.0.0` (`1`) | API `v1+` | `HTTP` | Push alerts to `ntfy.sh` or self-hosted servers with shared server URL & optional encrypted Bearer token |
| **Ollama / Local LLM** | `ollama-prompt` | JSON Pack | `v1.0.0` (`1`) | API `v1+` | `HTTP` | Prompt a local Ollama server with Smart `{{variables}}` into `{{ollama_reply}}` using a shared server URL |

---

## Versioning & Security Policy

- **Independent per-extension versions**: Each extension tracks its own `version` (SemVer) and monotonically increasing `versionCode` in both its manifest and [index.json](index.json). Updating one extension never bumps unrelated extensions.
- **Per-extension APK release tags**: Native APK extensions publish releases tagged `<extension-id>-v<version>` (for example, [`pixel-buds-pro-2-v1.0.0`](https://github.com/GrimXer0/Smart-Extensions/releases/tag/pixel-buds-pro-2-v1.0.0)).
- **Integrity & Signing**: Every official entry includes an exact `sha256` checksum, and official Native APKs pin their signing certificate (`signerSha256`).

---

## Repository Layout

```text
.
├── index.json                                # Master HTTPS catalog read by Smart
├── packs/                                    # 1-tap JSON extension packs
│   ├── pixel-tweaks.json
│   ├── power-user-tweaks.json
│   ├── home-assistant.json
│   ├── discord-webhook.json
│   ├── ntfy-push.json
│   └── ollama-prompt.json
└── extensions/                               # Source code for headless Native APK plugins
    ├── pixel-buds-pro-2/
    │   └── app/src/main/
    │       ├── AndroidManifest.xml           # Headless manifest (no MAIN/LAUNCHER)
    │       ├── res/raw/smart_extension_manifest.json
    │       └── java/com/diy/automations/ext/pixelbuds/
    └── pixel-hilight/
        └── app/src/main/
            ├── AndroidManifest.xml           # Headless Shizuku UserService manifest
            ├── aidl/com/diy/automations/ext/hilight/IHiLightController.aidl
            ├── res/raw/smart_extension_manifest.json
            └── java/com/diy/automations/ext/hilight/
```

---

## Building Native Extensions Locally

### Pixel Buds Pro 2 Controller
Requires **JDK 21** and **Android SDK 37**.

```bash
cd extensions/pixel-buds-pro-2
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

Before releasing an update:
1. Bump `versionCode` and `versionName` in `extensions/pixel-buds-pro-2/app/build.gradle.kts`, `res/raw/smart_extension_manifest.json`, and `index.json`.
2. Verify signature and compute exact SHA-256 + signing certificate SHA-256:
   ```bash
   apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
   sha256sum app/build/outputs/apk/release/app-release.apk
   ```
3. Update `sha256`, `signerSha256`, and `downloadUrl` in `index.json`, push to `main`, and upload `smart-ext-pixel-buds-pro-2.apk` to GitHub Release `pixel-buds-pro-2-v<version>`.

---

## Hosting a Third-Party Extension Repo

Serve any HTTPS `index.json` (GitHub raw, Pages, self-hosted) and add it in **Smart → Add-ons → Repos → + Add Repo**. See [Smart Extension API v1 Docs](https://github.com/GrimXer0/Smart/blob/main/docs/EXTENSION_API.md) for the complete schema, IPC contracts, and security checklist.
