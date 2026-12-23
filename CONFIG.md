# Custom YouTube ReVanced — Project Architecture & Config Blueprint

Reference document explaining the **scaffold, toolchain, and technical mechanics** of how this project is built and how custom patches modify the official YouTube APK.

> For the living tracker of applied patches, bugs, fixes, and feature status, see [DEVELOPING.md](DEVELOPING.md).

---

## 1. Directory Layout

```text
~/Projects/youtube/
├── README.md                          # High-level project goal & rationale
├── DEVELOPING.md                      # Living dev log, feature map, issues & fixes
├── CONFIG.md                          # This file — static architecture & mechanics
├── revanced-cli-6.0.0-all.jar         # Patcher CLI engine (unpacks, patches, signs APK)
├── com.google.android.youtube_*.apk   # Unmodified stock YouTube 20.40.45 base APK
├── youtube-patched.apk                # Final signed APK installed on device
└── revanced-patches/                  # Active Gradle workspace (open THIS in Android Studio)
    ├── settings.gradle.kts            # Declares plugin repo (githubPackages) & :patches:stub
    ├── patches/
    │   ├── build/libs/
    │   │   └── patches-6.1.0.rvp      # Compiled patch bundle consumed by revanced-cli
    │   ├── stub/                      # Compile-time stubs required by Gradle
    │   └── src/main/
    │       ├── kotlin/app/revanced/
    │       │   ├── util/              # Shared patcher helpers (fingerprints, XML, resources)
    │       │   └── patches/
    │       │       ├── music/shared/  # Shared helper imported by YouTube Shorts patch
    │       │       ├── shared/        # Cross-app patches (GmsCore, branding, settings, litho)
    │       │       └── youtube/       # All YouTube patches (custom UI goes in layout/custom/)
    │       └── resources/             # Icons, XML, strings & license bundled into patches.rvp
    └── extensions/
        ├── shared/                    # Shared runtime Java/Kotlin helpers injected into DEX
        └── youtube/                   # YouTube runtime helpers injected into target APK DEX
```

---

## 2. Environment & Toolchain Wiring

| Piece | Path / Value | Role |
| :--- | :--- | :--- |
| **Android Studio Project** | `~/Projects/youtube/revanced-patches/` | Where patches & extensions are edited |
| **JDK (JBR)** | `/snap/android-studio/256/jbr` | Runs Gradle and `revanced-cli` (no system OpenJDK) |
| **Android SDK** | `~/Android/Sdk` | Provides Platform 34 & `platform-tools/adb` |
| **GitHub Packages Auth** | `~/.gradle/gradle.properties` | `githubPackagesUsername` & `githubPackagesPassword` (no trailing spaces!) |
| **APK Verification Flag** | `-b` (`--bypass-verification`) | Required by `revanced-cli` v6 for locally built `.rvp` bundles |
| **Non-Root Auth** | `GmsCore` (MicroG) on phone | Replaces Play Services OAuth signature check for modified APKs |

### Why Sparse Checkout Needs Specific Extra Folders
The repo was sparse-checked-out for YouTube only, so Gradle and `revanced-cli` additionally require:
- `patches/stub` — declared in `settings.gradle.kts`
- `patches/src/main/kotlin/app/revanced/util` — imported across YouTube patches
- `patches/src/main/kotlin/app/revanced/patches/music/shared` — imported by `HideShortsComponentsPatch`
- `patches/src/main/resources` — bundled resource files copied into the APK at patch time

---

## 3. How the Two Halves of a Patch Work

YouTube is closed-source, so every custom feature is split across two layers:

1. **Patch Layer (`patches/.../youtube/layout/custom/`) — Build Time (Kotlin)**
   - Runs inside `revanced-cli` when repacking the stock APK.
   - **Resource Patches (`resourcePatch`)**: Modify `res/layout/*.xml`, dimensions, margins, gravities, or styles via `document("res/layout/...")`.
   - **Bytecode Patches (`bytecodePatch`)**: Locate target methods inside obfuscated DEX using **fingerprints**, then inject Smali instructions that call our runtime helper methods.

2. **Extension Layer (`extensions/youtube/`) — Runtime (Java / Kotlin)**
   - Compiled into DEX and merged inside the patched YouTube APK.
   - Holds normal, readable Java/Kotlin logic (view repositioning, `LayoutParams` overrides, touch/drag listeners, custom settings toggles).
   - Called from the hooks injected by the Patch Layer.

---

## 4. End-to-End Modification Loop

```text
0. Check if it already exists in revanced-patches
   (search patches/.../youtube/ & extensions/youtube/ first)
   • If it already exists → enable it on the connected device (no rebuild needed)
   • If it doesn't exist  → continue below
                │
                ▼
1. Inspect live UI on phone
   (Android Studio → Layout Inspector  OR  adb shell uiautomator dump)
                │
                ▼
2. Write / edit custom code in revanced-patches
   • Static XML tweaks      → patches/.../youtube/layout/custom/
   • Dynamic runtime tweaks → extensions/youtube/ + bytecode hook
                │
                ▼
3. Rebuild only the patches module (fast, ~2–5s incremental)
   JAVA_HOME=/snap/android-studio/256/jbr ./gradlew :patches:build
                │
                ▼
4. Re-patch stock YouTube 20.40.45 APK (~45s)
   java -jar revanced-cli-6.0.0-all.jar patch -p ...patches-6.1.0.rvp -b -e "Enable Android debugging" -o youtube-patched.apk <stock.apk>
   (the -e flag is required so `run-as` works — see §4b)
                │
                ▼
5. Install over Wireless ADB & test on device
   adb install -r youtube-patched.apk
```

### Applying Built-In Settings (Import/Export JSON vs. `Settings.java`)
When a requested feature already exists in ReVanced, the keys in the app's **Import/Export** JSON map directly to the `Setting` definitions in `revanced-patches` (without the `revanced_` prefix):
- **Key definitions & defaults:** `extensions/youtube/src/main/java/app/revanced/extension/youtube/settings/Settings.java`
- **Allowed enum values** (e.g., `change_start_page`, `spoof_video_streams_client_type`): the matching patch/enum class under `extensions/youtube/src/main/java/app/revanced/extension/youtube/patches/`.

Two ways to apply a built-in setting:
1. **Live on device (no rebuild):** Import a JSON snippet via ReVanced **Settings → Import/Export** (e.g., `{"change_start_page": "library", "spoof_video_streams_client_type": "visionos"}`).
2. **Baked into the APK (permanent default):** Update the default value in `Settings.java`, then rebuild `:patches:build` and re-patch so fresh installs start with that config.

---

## 4b. Chosen Workflow: Remote Settings via `run-as` (Option A)

**Goal:** the user touches the phone as little as possible. They say "I want feature X"; Claude does the rest over Wireless ADB.

**Decision:** build the APK with the **`Enable Android debugging`** patch so `run-as` can read/write the app's private prefs. (Options considered and not chosen: a custom "import JSON from file" patch, and driving the Import dialog with `input`/`uiautomator`.)

> The patch is declared `use = false` (off by default). It **must** be passed explicitly with `-e "Enable Android debugging"` on every patch run, or `run-as` fails with "package not debuggable".

### Per-request flow
1. **Search first** — grep `extensions/youtube/.../settings/Settings.java` and `patches/.../youtube/` for the feature (e.g. `start_page`). Read allowed values from the enum/patch class.
2. **Exists →** apply live, no rebuild (below). **Doesn't exist →** write a custom patch in `layout/custom/`, rebuild, re-patch (with `-e "Enable Android debugging"`), `adb install -r`.
3. **Verify** — read the prefs back and/or screenshot / `uiautomator dump`, then report to the user.

### Applying a built-in setting live
Settings live in `/data/data/app.revanced.android.youtube/shared_prefs/revanced_prefs.xml`. Enums are stored by **enum name** (e.g. `SUBSCRIPTIONS`), booleans as `<boolean>`.

```bash
ADB=~/Android/Sdk/platform-tools/adb; P=app.revanced.android.youtube; F=shared_prefs/revanced_prefs.xml
$ADB shell am force-stop $P                      # MUST stop first: app caches prefs in memory and rewrites them on exit
$ADB shell "run-as $P cat $F" > prefs.xml        # pull
sed -i 's|\(name="revanced_change_start_page">\)[A-Z_]*|\1SUBSCRIPTIONS|' prefs.xml   # edit
$ADB shell "run-as $P sh -c 'cat > $F'" < prefs.xml                                  # push
$ADB shell monkey -p $P -c android.intent.category.LAUNCHER 1                        # relaunch
```
- A new key that isn't in the file yet must be inserted as a new `<string>`/`<boolean>` line before `</map>`.
- Settings with `rebootNeeded` (the `true` flag in `Settings.java`) take effect only after the force-stop + relaunch above, which this flow always does.
- Reinstalling with `adb install -r` keeps settings and the signed-in account (same signing key).

### Verified
- `run-as app.revanced.android.youtube` works on the installed build.
- `revanced_change_start_page` set `LIBRARY` → `SUBSCRIPTIONS`, persisted across relaunch. Then `SUBSCRIPTIONS` → `NOTIFICATIONS` repeated with no reinstall; the app opened on the Notifications page (UI dump confirmed). Valid values: see `StartPage` enum in `ChangeStartPagePatch.java`.

---

## 5. Design Guardrails

- **Version Lock:** Patches are pinned to YouTube `20.40.45`. Do not swap the base APK unless updating fingerprints and `@compatibleWith`.
- **Keep Custom Code Isolated:** Place all personal UI patches under `patches/src/main/kotlin/app/revanced/patches/youtube/layout/custom/` so upstream ReVanced changes stay clean.
- **Keep Settings Clean:** Do not modify Android Studio global defaults or commit `~/.gradle/gradle.properties`.
- **No Root / No Cookie Auth:** The official YouTube Android API requires OAuth2 bearer tokens verified by package signature. On unrooted devices, `GmsCore` is mandatory for login.
