# Smart Extensions

Official extension repository and catalog for [**Smart**](https://github.com/GrimXer0/Smart) — Android & Wear OS Automation Studio.

- **Official Catalog URL** *(built into Smart by default)*:
  `https://raw.githubusercontent.com/GrimXer0/Smart-Extensions/main/index.json`
- **Full Developer Specification**: [Smart Extension API v2 Docs](https://github.com/GrimXer0/Smart/blob/main/docs/EXTENSION_API.md)

---

## Installing Extensions in Smart

1. Open **Smart → Add-ons → Browse** (tap **Refresh** to fetch the latest catalog).
2. Tap **Install** (or **Update**) on any **JSON Pack** or **Headless Native APK**.
   - **JSON Packs** install instantly in 1 tap with SHA-256 integrity verification.
   - **Native APK Plugins** install as **headless plugins** (no launcher icon, no app-drawer clutter). Manage permissions (**Grant Permission** — instant via Shizuku/Root or an in-place system dialog) and run built-in hardware checks (**Test**) directly from **Smart → Add-ons → Installed**.
3. Use installed actions inside any automation via the **Action Picker → Extensions** section.

---

## Official Catalog

Every extension is **versioned independently** and declares its own Smart Extension API and Android SDK requirements.

| Extension | ID | Kind | Version | Requirements | Capabilities | Highlights |
| --- | --- | --- | --- | --- | --- | --- |
| **Pixel Buds Pro 2 Controller** | `pixel-buds-pro-2` | Headless APK | `v1.1.0` (`4`) | API `v2+` · Android `8.0+` | `BLUETOOTH`, `APK` | ANC / Aware / Adaptive / Off, Conversation Detection, In-Ear Detection, Head Gestures, Multipoint, Touch Controls, Volume EQ, Mono Audio, 5-Band EQ, Battery variables (`buds_left_battery`, `buds_right_battery`, `buds_case_battery`, `buds_anc_mode`), in-app diagnostics (Maestro + Fast Pair RFCOMM) |
| **Pixel Tweaks Pack** | `pixel-tweaks` | JSON Pack | `v1.2.0` (`4`) | API `v1+` · Android `12+` | `SHIZUKU` | 17 Pixel-exclusive controls: Charging Optimization (Adaptive / 80% Limit / Off), Comfort View (Pixel 10+), Quick Tap (toggle, action & stronger taps), Lock Screen Clock Styles (10 faces), Double-Line Clock, Flip to Shhh, Screen Attention, Screen Protector Mode, Adaptive Connectivity, Adaptive Tone, Color Profile, Live Caption, Flip Camera Double-Twist, Glanceable Hub, Open Now Playing History |
| **Power User Tweaks** | `power-user-tweaks` | JSON Pack | `v1.0.1` (`2`) | API `v1+` · Android `8.0+` | `SHIZUKU` | Universal Android tweaks: Refresh Rate, Animation Scale, Stay Awake While Charging, Show Taps, Private DNS, Freeze/Unfreeze App, Force-Stop App, Set Default Launcher |
| **Home Assistant** | `home-assistant` | JSON Pack | `v1.0.1` (`2`) | API `v1+` | `HTTP` | Call any Home Assistant service (`domain/service`) and read entity state into Smart variables |
| **Discord Webhook** | `discord-webhook` | JSON Pack | `v1.0.1` (`2`) | API `v1+` | `HTTP` | Send automation alerts and templated `{{variable}}` messages to any Discord webhook |
| **ntfy Push Alerts** | `ntfy-push` | JSON Pack | `v1.0.1` (`2`) | API `v1+` | `HTTP` | Instant push notifications via `ntfy.sh` or self-hosted ntfy servers |
| **Ollama / Local LLM** | `ollama-prompt` | JSON Pack | `v1.0.1` (`2`) | API `v1+` | `HTTP` | Prompt a local Ollama server with Smart `{{variables}}` and store the response in a variable |

---

## Versioning & Release Policy

- **Independent per-extension versions**: Each extension tracks its own `version` (SemVer) and monotonically increasing `versionCode` in both its manifest and [index.json](index.json). Changing one extension never bumps unrelated extensions.
- **Per-extension APK release tags**: Native APK extensions publish releases tagged `<extension-id>-v<version>` (for example, [`pixel-buds-pro-2-v1.1.0`](https://github.com/GrimXer0/Smart-Extensions/releases/tag/pixel-buds-pro-2-v1.1.0)).
- **API & Android SDK compatibility**: Every entry specifies `minApiVersion` (Smart Extension API `v1` or `v2`), optional `maxApiVersion`, and optional `minAndroidSdk`. Smart automatically enforces these bounds before downloading, installing, or executing an extension.

| Smart Extension API | Supported Features |
| --- | --- |
| **API v1** | 1-tap JSON packs (`HTTP`, `SHELL`, `INTENT`), Smart `{{variables}}`, SHA-256 verification, and `NATIVE_APK` `ACTION_EXECUTE` IPC |
| **API v2** | Headless native plugins (no launcher icon), in-app `ACTION_REQUEST_PERMISSIONS` + automatic Shizuku/Root `pm grant`, declared `permissions`, `__diagnostics` IPC test dialog, custom icons, and API/SDK compatibility gating |

---

## Repository Layout

```text
.
├── index.json                                # Master catalog read by Smart
├── packs/                                    # 1-tap JSON extension packs
│   ├── pixel-tweaks.json
│   ├── power-user-tweaks.json
│   ├── home-assistant.json
│   ├── discord-webhook.json
│   ├── ntfy-push.json
│   └── ollama-prompt.json
└── extensions/                               # Source code for headless Native APK plugins
    └── pixel-buds-pro-2/
        └── app/
            └── src/main/
                ├── AndroidManifest.xml       # Headless manifest (no MAIN/LAUNCHER)
                ├── res/raw/smart_extension_manifest.json
                └── java/com/diy/automations/ext/pixelbuds/
                    ├── MaestroProtocol.kt    # Maestro HDLC/Pigweed + Fast Pair RFCOMM
                    ├── PixelBudsExtensionReceiver.kt
                    └── PermissionGrantActivity.kt
```

---

## Building Native Extensions Locally

### Pixel Buds Pro 2 Controller
Requires **JDK 21** and **Android SDK 37**.

```bash
cd extensions/pixel-buds-pro-2

# Run protocol & framing unit tests
./gradlew :app:testDebugUnitTest

# Build R8-minified release APK
./gradlew :app:assembleRelease
```

The signed release APK is emitted at:
`extensions/pixel-buds-pro-2/app/build/outputs/apk/release/app-release.apk`

Before publishing a release:
1. Bump `versionCode` and `versionName` in `extensions/pixel-buds-pro-2/app/build.gradle.kts`, `res/raw/smart_extension_manifest.json`, and `index.json`.
2. Verify signature and SHA-256:
   ```bash
   apksigner verify app-release.apk
   sha256sum app-release.apk
   ```
3. Update `sha256` and `downloadUrl` in `index.json`, push to `main`, and upload `smart-ext-pixel-buds-pro-2.apk` to GitHub Release `pixel-buds-pro-2-v<version>`.

---

## Creating Your Own Extension or Third-Party Repo

You can host your own extension catalog anywhere that serves raw HTTPS JSON (GitHub, Gist, Cloudflare Pages, self-hosted) and add it in **Smart → Add-ons → Repos → + Add Repo**.

1. Read the complete specification in [Smart Extension API Documentation](https://github.com/GrimXer0/Smart/blob/main/docs/EXTENSION_API.md).
2. Copy any file in [packs/](packs/) as a starting point for a JSON pack, or [extensions/pixel-buds-pro-2/](extensions/pixel-buds-pro-2/) as a reference headless Native APK plugin.
3. Validate JSON syntax and update exact `sha256` digests in your `index.json`:
   ```bash
   sha256sum packs/*.json
   ```
