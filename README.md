# Custom YouTube ReVanced (One-Handed & Personalized UI Build)

## Screenshots

| Bottom player | Comments above the player | Clip recording | Floating search button | Library search |
|:---:|:---:|:---:|:---:|:---:|
| <img src="screenshots/bottom-player.jpg" alt="Bottom player" width="180"> | <img src="screenshots/comments.jpg" alt="Comments above the player" width="180"> | <img src="screenshots/clip-recording.jpg" alt="Clip recording" width="180"> | <img src="screenshots/search-results.jpg" alt="Floating search button" width="180"> | <img src="screenshots/library-search.jpg" alt="Library search" width="180"> |

## Features

**One-handed layout**
* Video player at the bottom of the watch page, with a fixed height
* Action strip pinned below the player
* Comments opened from the player controls
* Portrait swipe and seek controls, and a portrait orientation lock
* Floating search button on Library and search results
* Navigation bar hidden

**Player and actions**
* Top quality button
* Clip recording, saved as MP4 to Downloads
* Playlist button, with the playlist closed by default
* Direct unsubscribe (matches the English label)

**Less clutter**
* Video-only watch recommendations
* Client-side "Don't recommend channel"
* YouTube's comments and download buttons removed from the action strip

See [DEVELOPING.md](DEVELOPING.md) for build commands, known issues and fixes.

---

## 1. What We Are Doing
We are building a **personalized, one-handed-friendly version of the official YouTube Android app** by combining ReVanced's existing open-source patches (ad-blocking, shorts disabled, SponsorBlock, background play etc.) with our own **custom Kotlin/Java UI patches**.

Specifically, our primary goal is to reshape YouTube's layout to match personal ergonomic preferences—starting with **repositioning the video player to the bottom of the screen** for effortless one-handed reachability, alongside other custom UI tweaks that stock ReVanced does not offer.

---

## 2. Why We Are Doing It This Way
* **Official YouTube is Closed-Source:** Google does not publish the Android Studio source code for YouTube, and decompiling the APK directly produces unreadable, obfuscated code that cannot be rebuilt cleanly.
* **Building From Scratch Takes Too Long:** Creating a native YouTube clone from zero (using Jetpack Compose + Media3 + stream extractors) requires rebuilding feeds, comments, auth, playlists, and player controls manually.
* **ReVanced Solves the Heavy Lifting:** By using ReVanced's patching engine, we get a 100% authentic, full-featured YouTube client immediately while retaining full control to inject our own UI layout modifications on top.

---

## 3. What Is "Express" About This Approach
Instead of building an app UI from scratch or maintaining a massive third-party fork, this workflow treats **stock YouTube as our base binary** and **`revanced-patches` as our active code workspace**:

1. **Zero App Boilerplate:** We never write video streaming, caching, or feed-parsing code—we reuse Google's official compiled YouTube APK directly.
2. **Sparse Checkout Workspace:** We cloned only the YouTube-specific folders (`patches/.../youtube` and `extensions/youtube`) from GitLab, keeping our local repository lightweight and fast.
3. **Rapid Patch-and-Run Loop:** We write targeted UI patches in Kotlin/XML, compile a `.rvp` bundle via Gradle, inject it into the stock APK using `revanced-cli`, and inspect/debug the live UI directly inside Android Studio (**Profile or Debug APK** + **Layout Inspector**).

---

## 4. Technical Architecture & How It Is Built

### Repository & Toolchain Stack
* **Patch Source (`revanced-patches`):** Local sparse-checked-out GitLab repository containing:
  * `patches/.../youtube/` — Kotlin bytecode and XML resource patches that locate specific classes/layouts inside the stock APK and rewrite them at build time.
  * `extensions/youtube/` — Java/Kotlin runtime code injected into the APK's DEX files to handle dynamic view positioning, listeners, and custom settings.
* **Patching Engine (`revanced-cli`):** Command-line tool that unpacks the stock YouTube APK, applies our compiled `.rvp` patch bundle, signs the output APK, and packages it for installation.
* **Auth & Services (`GmsCore`):** MicroG implementation enabling Google account login and push notifications on non-rooted devices and Android Studio emulators.
* **Inspection & Debugging (`Android Studio`):** Used to open the patched APK via **Profile or Debug APK**, inspect live view hierarchies using **Layout Inspector**, and monitor runtime behavior via **Logcat**.

### How Custom UI Changes (e.g., Bottom Player) Are Engineered
1. **Discovery (Layout Inspector):** Run the base patched YouTube APK on an Android Studio emulator and use Android Studio's **Layout Inspector** to identify the exact resource IDs and `ViewGroup` classes controlling the watch-page player container and comment/feed lists.
2. **Static Layout Overrides (Resource Patches):** Use ReVanced's XML DOM patcher (`document("res/layout/...")`) to modify layout constraints, margins, and gravities before the APK is repacked.
3. **Dynamic Runtime Positioning (Bytecode + Extension Hooks):** When YouTube calculates player coordinates or drag animations dynamically in code (e.g., `NextGenWatchLayout`), inject a hook into our custom Java/Kotlin helper inside `extensions/youtube` to override `LayoutParams` at runtime.

---

## 5. Project Workflow & Expectations

### Development Loop
```text
[Edit Custom Patch in Kotlin/Java]
               │
               ▼
      [./gradlew build]  ──► Generates custom patches.rvp
               │
               ▼
    [revanced-cli patch] ──► Injects patches into stock-youtube.apk
               │
               ▼
[Android Studio / ADB]   ──► Installs & debugs on Emulator / Phone
```

### Expectations & Guardrails
* **Version Lock:** Every ReVanced patch targets a specific stock YouTube APK version (e.g., `19.xx.xx` or `20.xx.xx`). Always match the stock APK version to the `@CompatiblePackages` annotation in the repo.
* **Iterative UI Tuning:** Moving core components like the video player affects mini-player transitions, fullscreen rotation, and gesture zones—expect to refine constraints iteratively using Layout Inspector.
* **Clean Separation:** Keep all custom UI patches organized in a dedicated package (e.g., `patches/.../youtube/layout/custom/`) so upstream ReVanced updates can be pulled cleanly without merge conflicts.


---

## Credits and License

`revanced-patches/` is a modified copy of [ReVanced Patches](https://gitlab.com/ReVanced/revanced-patches) by the ReVanced team and contributors, based on commit `015fe10a2` (v6.1.0). Their work is the foundation of this project. Their [README](revanced-patches/README.md) and [LICENSE](revanced-patches/LICENSE) are kept with the code.

Modifications (December 2026): custom YouTube patches for a bottom player, fixed player height, hiding the navigation bar, a top quality button, video-only watch recommendations and client-side "Don't recommend channel".

This project is licensed under the [GNU GPLv3](LICENSE), the same license as ReVanced Patches. It is not affiliated with or endorsed by ReVanced, YouTube or Google. No APKs are included.
