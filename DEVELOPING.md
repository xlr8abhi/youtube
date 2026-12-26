# Custom YouTube ReVanced — Development Log & Feature Map

Central tracker for the toolchain setup, applied patches, issues encountered, verified fixes, and upcoming custom UI features for our personalized YouTube Android build.

---

## 1. Current Working Baseline

| Component | Version / Path | Status |
| :--- | :--- | :--- |
| **Base Stock APK** | YouTube `20.40.45` (universal, `nodpi`, minAPI 28) | Ready |
| **Patch Source** | [revanced-patches](revanced-patches) (sparse checkout) | Builds cleanly (`332` tasks) |
| **Compiled Bundle** | `revanced-patches/patches/build/libs/patches-6.1.0.rvp` (1.8 MB) | Ready |
| **Patching Engine** | `revanced-cli-6.0.0-all.jar` (52 MB) | Ready |
| **Patched Output** | [youtube-patched.apk](youtube-patched.apk) | Installed & verified |
| **Auth / Services** | `GmsCore` (MicroG) — required for non-root login | Required |
| **JDK Used** | Android Studio JBR (`/snap/android-studio/256/jbr`) | Working |

### Verified Working Runtime Settings (In-App)
- **Spoof video streams:** **ON**
- **Default client:** **`visionOS`** *(fixes mid-playback cutoff and initial `Android VR` `LoadTask` NPE)*

---

## 2. Build & Patch Commands

### Rebuild `.rvp` bundle
```bash
cd ~/Projects/youtube/revanced-patches
JAVA_HOME=/snap/android-studio/256/jbr ./gradlew :patches:build
```

### Patch stock YouTube APK
```bash
cd ~/Projects/youtube
/snap/android-studio/256/jbr/bin/java -jar revanced-cli-6.0.0-all.jar patch \
  -p revanced-patches/patches/build/libs/patches-6.1.0.rvp \
  -b \
  -e "Enable Android debugging" \
  -o youtube-patched.apk \
  'com.google.android.youtube_20.40.45-1557278144_minAPI28(arm64-v8a,armeabi-v7a,x86,x86_64)(nodpi)_apkmirror.com.apk'
```

### Install to connected device
```bash
~/Android/Sdk/platform-tools/adb install -r ~/Projects/youtube/youtube-patched.apk
```

---

## 3. Issues Encountered & Verified Solutions

### Issue 1: `app.revanced.patches:1.0.0-dev.10` not found (HTTP 401)
- **Symptom:** Gradle failed to resolve `app.revanced.patches` from GitHub Packages (`maven.pkg.github.com/revanced/revanced-patches-gradle-plugin`) with `401 Unauthorized`, even though `~/.gradle/gradle.properties` had valid credentials (`curl` returned `302 → 200`).
- **Root Cause:** A **trailing space** at the end of `githubPackagesPassword` in `~/.gradle/gradle.properties` (length 41 instead of 40). Bash `source` stripped it, while Gradle's `Properties` parser kept it.
- **Fix:** Trimmed trailing whitespace in `~/.gradle/gradle.properties`. No Android Studio defaults were altered.

### Issue 2: `JAVA_HOME is not set` in shell
- **Symptom:** `./gradlew build` failed in terminal because OpenJDK is not installed via `apt`.
- **Fix:** Use Android Studio's bundled JetBrains Runtime (JBR) at `/snap/android-studio/256/jbr`.

### Issue 3: Sparse-checkout missing build dependencies
- **Symptom:** `:patches:compileKotlin` and project configuration failed due to missing folders omitted during the initial sparse checkout.
- **Fix:** Added the required paths to `git sparse-checkout`:
  - `patches/stub`
  - `patches/src/main/kotlin/app/revanced/util`
  - `patches/src/main/kotlin/app/revanced/patches/music/shared`

### Issue 4: `AddBrandLicensePatch` `NullPointerException` during patching
- **Symptom:** `revanced-cli patch` failed `addBrandLicensePatch` (`AddBrandLicensePatch.kt:18`) and cascaded failures to dependent patches (`Alternative thumbnails`, `Announcements`, etc.).
- **Root Cause:** `patches/src/main/resources/` was omitted from the sparse checkout.
- **Fix:** Added all of `patches/src/main/resources` via `git sparse-checkout add patches/src/main/resources`, rebuilt `:patches:build` (2s), and re-patched. All patches succeeded with zero `SEVERE` errors.

### Issue 5: Auth architecture decision — Browser Cookies vs. GmsCore
- **Decision:** Keep **GmsCore (MicroG)**.
- **Reason:** The official YouTube Android API requires Android OAuth2 bearer tokens tied to Google Play Services signature verification, not web browser cookies. On an unrooted device, GmsCore is required for account login.

### Issue 6: Video playback error (`There was a problem while playing`)
- **Symptom:**
  - With `Spoof video streams` **ON** + `Android VR`: immediate `NullPointerException` in ExoPlayer `LoadTask` (`ajiy.e` / `ainp.b`).
  - With `Spoof video streams` **OFF**: playback starts, then cuts off mid-video (unspoofed YouTube server-side cutoff).
- **Fix:** Keep **Spoof video streams** **ON** and set **Default client** to **`visionOS`**. Verified working.

### Issue 7: `run-as` failed — "package not debuggable"
- **Root Cause:** the `Enable Android debugging` patch is declared `use = false` (off by default), so it was never in the build.
- **Fix:** always pass `-e "Enable Android debugging"` to `revanced-cli patch`. See CONFIG.md §4b.

### Issue 8: `logcat` shows nothing from our extension code
- **Symptom:** `Log.d/Log.w` from injected extension code never appeared in `adb logcat`, although the code was running.
- **Workaround:** the device ROM filters it. Write diagnostics to a file in the app's private dir (`/data/data/<pkg>/files/…`) and read it with `run-as`.

### Issue 9: Upstream ReVanced `6.1.0` `LithoFilterPatch` broke buffer extraction on YouTube `20.40.45`
- **Symptom:** `BlockedChannelsFilter` received a zero-filled 2048-byte buffer instead of real card protobufs (`vid=null cid=null`), so channel IDs could never be resolved.
- **Root Cause:** `EXTRACT_IDENTIFIER_FROM_BUFFER` was declared `private static final boolean = false`, so javac/R8 constant-folded it to `false` and stripped the `identifierToBufferThread`/`identifierToBufferGlobal` lookup paths. Changing it to `volatile` shifted `<clinit>` from 6 to 7 instructions, causing `LithoFilterPatch.kt`'s hardcoded `removeInstructions(6)` to leave a stale `aput-object` (`VerifyError` crash on launch).
- **Fix:** Set `private static volatile boolean EXTRACT_IDENTIFIER_FROM_BUFFER = true;` in `LithoFilterPatch.java` (plus null/bounds guard in `setProtoBuffer(byte[])`), and updated `LithoFilterPatch.kt` to remove instructions up to `sput-object filters`, allocate `filters` in `v2`, populate via `v3`, and explicitly restore `v1 = 1` and `v3 = 0`.

### Issue 10: Image-poll community posts (`options_post_root.eml-fe`) slipped past `Hide community posts`
- **Symptom:** Image-poll cards appeared in watch-page recommendations even with `revanced_hide_community_posts=true`.
- **Root Cause:** YouTube `20.40.45` uses `options_post_root.eml-fe`, which is missing from ReVanced's hardcoded `communityPosts` blocklist in `LayoutComponentsFilter.java`.
- **Fix:** Built a strict **allowlist** (`WatchVideoOnlyFilter` / `WatchVideoOnlyPatch.kt`) instead of chasing template names: on `WATCH_WHILE_MAXIMIZED`, every top-level `CellType|` card is dropped unless it is an explicitly allowed regular video card (buffer-validated to exclude Shorts, playlists/mixes/podcasts, and storefront/movie lockups) or allowed watch-page UI chrome (plus `EngagementPanel.isDescription()` bypass for the Description panel).

### Issue 11: No "Don't recommend channel" on official artist channel videos
- **Symptom:** The menu item was missing for ♪ channels, and their cards could not be filtered.
- **Root Cause:** `extractChannelId` required a non-ID byte after the channel ID. These cards have no `/@handle` field, so the ID is followed by a field tag that is the ASCII digit `2`.
- **Fix:** Recognize the ID by its protobuf length byte (24) in front of it. Temporary `miss.log` logging removed.

### Issue 12: Comments pill (since replaced) & bottom player shifted up 144px after minimize → expand or non-watch launch
- **Symptom:** After starting on a non-watch tab, minimizing to miniplayer → expanding, or sometimes switching apps, `next_gen_watch_container_layout` ended at `2248` (`panel.bottom = 2248`), leaving a `144px` empty strip below the comments pill.
- **Why inset / dimen workarounds failed:** `WindowInsets` (stable & system window bottom) reported `0`. On this device, `com.android.internal.systemui.navbar.gestural` overrides `android:dimen/navigation_bar_height` to `16.0dp` (`48px`) and `navigation_bar_frame_height` to `44.0dp` (`132px`), both smaller than the `144px` (`48dp`) gap.
- **Root Cause:** `bottom_bar_container` (`pivot_bar`, height `144px`) has an `OnLayoutChangeListener` (`Lips` → `Lipu.b`) that broadcasts `bottom - top` to size the watch container. When `HideNavigationBarPatch.hideBar()` ran `setVisibility(View.GONE)` after the bar had been laid out once at `144px`, `View.GONE` skipped re-layout, leaving the stale `144px` height behind so `Lipu.b` never received `0`.
- **Fix:** In `HideNavigationBarPatch.java`, set `bottom_bar_container`'s `LayoutParams.height = 0`. If its current height is `> 0`, keep it `INVISIBLE` for one layout pass (so `onLayoutChange` fires with height `0` and updates `Lipu.b`), then switch to `GONE` and remove the listener (guarded against duplicate listeners across tabs).

### Issue 13: Opening comments after their card scrolled out of the list
- **Symptom:** Tapping a custom comments control did nothing once the card was off screen, because Litho dismantles it.
- **Fix:** Show the `comment-item-section` engagement panel through the panel controller (`Laeot`) instead of clicking the card.

### Issue 14: Subscribed button only opens the notifications menu
- **Fix:** `BottomActionBarPatch` taps the real button, hides the menu window and picks `Unsubscribe` (and the confirmation, if one is shown). If the row is not found in time, the menu is made visible again.
- **Dark flash:** hiding the view does not hide the window's dimming, so `FLAG_DIM_BEHIND` is cleared as well.
- **Limit:** matches the English label `Unsubscribe`.

### Issue 15: Pulling down in the recommendations moved the list or started fullscreen
- **Symptom:** At the first recommended video, each downward swipe pushed the card a little lower.
- **Fix:** `BottomPlayerPatch` ignores watch-layout drags that start in the panel above the player and turns off the panel's nested scrolling; `BottomActionBarPatch.pinFirstVideo` keeps the first card at the top.
- **Verified:** repeated downward swipes leave the card in place. A fast fling back from far down was not tested.

### Issue 16: Action strip buttons and video title disappear (fix not verified)
- **Symptom:** Only the added buttons remain; avatar, Subscribe, Like, Share and title are gone.
- **Not reproduced** by plain scrolling.
- **Suspected cause:** the first-card pin scrolled the collapsed title and action items fully off screen, so they were not bound again for the next video.
- **Change:** the pin now leaves 1px of them in the list.

### Issue 17: Library search button stuck on other pages, or missing on Library
- **Likely cause:** the draw listener was registered once per process, so a recreated window never got one. The exact situation was not reproduced.
- **Fix:** the listener is tracked per window view. Verified after a fresh start only (shown on Library, hidden on a playlist page).

### Issue 18: Floating `Next:` playlist pill covered the recommendations
- **Fix:** `playlist_entry_point_container` is moved off screen (its visibility still tells whether a playlist is playing), and a strip button clicks it, or the panel's `close_button`.

### Issue 19: Filter chips and Home feed coming back
- Related-videos and search filter chips are hidden by default, while engagement-panel chips (comment sorting, transcript) stay (`LayoutComponentsFilter`, `WatchVideoOnlyFilter`).
- The Home feed is redirected to the start page even after the activity is recreated (`ChangeStartPagePatch`).
- These changes have not been verified separately.

### Open: "Made for Kids" videos
- With `visionOS` spoofing they stay buffering and never start. With spoofing off they start, but playback later fails with a playback error.
- YouTube also turns off the miniplayer for them and pauses playback. Neither is fixed.

### Open: 360° videos play as flat video
- No drag or motion control. ReVanced's side-effect notes say only the `Android VR` and `Android Reel` spoof clients support 360° mode, and `visionOS` does not. Not reproduced or confirmed by switching clients.

### Layout-rect map for the watch page (portrait, WxH, YT 20.40.45)
`opq` fields: `c`=C() player content `[0,120][W,727]`, `d`=A() player `[0,120][W,728]`, `e`=x() panel `[0,728][W,H]`, `z`=z() `[0,H][W,H]`, `f/g/i` (y, B, kT) empty. Decompiled with jadx 1.5.7 (`~/tools/jadx`).

---

## 3b. Active Work: "Bottom player" patch (one-handed mode)

> Read CONFIG.md §4b first (how to patch/install/edit prefs over ADB, `-e "Enable Android debugging"` is mandatory).

### What we are building
Move the **watch-page video player to the bottom of the screen**, just above the gesture/navigation bar, and give the space above it to the info/comments/recommendations panel. Goal: the user's thumb reaches the player controls without stretching to the top of a tall phone.

### Files (all custom code; ReVanced originals untouched except one line, see below)
| File | Role |
| :--- | :--- |
| `revanced-patches/patches/src/main/kotlin/app/revanced/patches/youtube/layout/custom/BottomPlayerPatch.kt` | Bytecode patch "Bottom player" (YT 20.40.45 only). Hooks `Laeot;-><init>`, `opq.h()`, `osv.h()`, `osx.h()`, and `osu.h()`. |
| `.../layout/custom/Fingerprints.kt` | `watchLayoutRectsUpdateMethod` (`Lopq;->h()V`), `engagementPanelRectMethod` (`Losv;->h(Lopv;)Landroid/graphics/Rect;`), `engagementPanelChildRectMethod` (`Losx;->h(Lopv;)Landroid/graphics/Rect;`), `engagementPanelSheetRectMethod` (`Losu;->h(Lopv;)Landroid/graphics/Rect;`). |
| `revanced-patches/extensions/youtube/src/main/java/app/revanced/extension/youtube/patches/BottomPlayerPatch.java` | Runtime logic: `adjustLayoutRects(Object)` (shifts the player above `BottomActionBarPatch.getHeight()`), `getEngagementPanelRect(Rect, Rect)`, `getEngagementPanelSheetRect(Rect, Rect, int)`. |
| `.../extension/youtube/patches/BottomActionBarPatch.java` | Moves the channel/action strip (Subscribe, Like, Share, etc.) out of the recommendation list into a fixed slot below the player. Hides Dislike, Ask and the overflow button, adds Save, Comments and (during a playlist) Playlist buttons, and unsubscribes directly. |
| `.../extension/youtube/patches/CommentsBoxPatch.java` | Comments icon on the action strip (grey when comments are off). Toggles the `comment-item-section` panel and hides the comments card from the list. |
| `.../extension/youtube/settings/Settings.java` | `BOTTOM_PLAYER` = `revanced_bottom_player` (default true, restart needed) and `HIDE_NAVIGATION_BAR`. |
| `.../patches/HideNavigationBarPatch.java` + 1 line in `NavigationBarPatch.navigationTabCreated` | Separate, **working** feature: hides whole bottom nav bar (`bottom_bar_container`) and zeroes its height across layout listeners (`Lips` → `Lipu.b`). |

Toggle without rebuild: set `revanced_bottom_player` true/false in `revanced_prefs.xml` (CONFIG.md §4b flow).

### How the patch works (the mechanism)
`NextGenWatchLayout` (`com.google.android.apps.youtube.app.watch.nextgenwatch.ui.NextGenWatchLayout`, class name is NOT obfuscated) positions the player and panels from a "layout rect" object. `oss.c()` always returns an `opq` wrapper holding 7 `Rect` fields copied from the real evaluator in `opq.h()` and then calls `U()` to notify listeners:
`c=C()` player content, `d=A()` player, `e=x()` panel below player, `f=y()`, `g=B()`, `h=z()`, `i=kT()`.

1. **Player & watch panel (`opq.h()`):** insert `invoke-static {p0}, BottomPlayerPatch->adjustLayoutRects(Object)V` right before the `U()` call in `opq.h()`. The extension shifts `c`/`d` down so the player's bottom = `e.bottom - BottomActionBarPatch.getHeight()`, calls `BottomActionBarPatch.showAt(newBottom)`, and sets `e` to the area above the player. Only acts on the plain portrait watch page; leaves fullscreen/landscape/miniplayer alone.
2. **Comments button (`CommentsBoxPatch` + `Laeot`):** `WatchVideoOnlyFilter` passes `video_metadata_carousel` to `onCarousel`, which stores the comment count (or disabled state) and hides the in-feed card. Tapping the button closes the `comment-item-section` panel if `Laeot.I` reports it open (`Laeot.O`), otherwise dispatches the show-engagement-panel command. Disabled comments show the icon alone, in grey.
3. **Engagement panel wrapper & child (`osv.h(opv)` / `osx.h(opv)`):** stock YouTube computed `Rect(x.left, max(0, A.top), x.right, x.bottom)` in `osv.h()` and `Rect(0, x.top - max(0, A.top), x.width(), x.bottom)` in `osx.h()`, assuming the player `A` sits above panel `x`. In bottom-player mode (`A.top >= x.bottom`), `osv.h()` collapsed `engagement_panel_wrapper` to height `0` (causing the black screen above the player on playlist videos) and `osx.h()` inverted the top to a negative coordinate. `getEngagementPanelRect(x, A)` returns `new Rect(x)` instead.
4. **Engagement panel sheet offset (`osu.h(opv)`):** stock YouTube sets `osu.c = player.height()` (608px) so the inner `engagement_panel` sheet starts below the top player inside a full-screen wrapper. In bottom-player mode, the wrapper already sits above the player, so `getEngagementPanelSheetRect(x, A, osu.c)` subtracts `player.height()` (clamped to `>= 0`, preserving any extra downward drag offset) so the sheet fills `[0,120][W,1568]` flush above the bottom player.

### Status of the feature
- **Verified on device (2026-12-23 / 2026-12-24):**
  - Plain video watch page (player at bottom, controls aligned).
  - Playlist video default open (playlist panel fills `[0,120][W,1568]` flush above the bottom player, zero black gap, controls working).
  - Closing the playlist panel (info and recommendations above the bottom player; the `Next:` pill is now hidden, see Issue 18).
  - Reopening the playlist panel from the action strip (no black screen).
  - Comments engagement panel (fills space above bottom player with `Comment...` input box resting cleanly above it).
  - The 144px bottom gap after miniplayer expand or app switch is gone (Issue 12 fix, verified with the earlier comments pill).
  - Direct unsubscribe from the action strip, without the dark flash (Issue 14).
  - Comments panel opens and closes on tap (verified with the earlier comments pill).
  - Temporary debug code (`dbg()`, `onWatchLayout()`, `inspectPanels()`) removed from source and `files/bottomplayer.log` deleted from device.
- NOT TESTED: landscape rotation, Shorts, seeking via gestures.

### Tooling notes
- **jadx 1.5.7** at `~/tools/jadx/bin/jadx` (run with `JAVA_HOME=/snap/android-studio/256/jbr`). Decompile one class: `jadx --no-res --single-class defpackage.opq --single-class-output out.java classesN.dex` (obfuscated classes live under `defpackage.`; try each `classesN.dex`, extracted from the stock APK into the scratchpad `dex/` folder; `NextGenWatchLayout` is in `classes4.dex`). Heavy methods may show "decompiled incorrectly"; fall back to `dexdump -d` (`~/Android/Sdk/build-tools/36.0.0/dexdump`).
- Fast watch-page open for testing: `adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/_DrNFrrr_vk" -p app.revanced.android.youtube`
- Test device loop: `adb install -r`, `am force-stop`, `monkey -p app.revanced.android.youtube -c android.intent.category.LAUNCHER 1`, then open the test URL or `input tap` to navigate.
- `uiautomator dump` bounds can disagree with what is drawn; trust screenshots (`adb exec-out screencap -p`) for visual truth.

### Other things done in this session (all working, details in §5)
Start page set to Library (prefs), related-videos filter chips hidden (prefs, built-in setting), whole bottom navigation bar hidden (custom, `HideNavigationBarPatch`), `Enable Android debugging` patch always included so `run-as` works.

---

## 4. Applied Base Patches (Stock ReVanced `6.1.0`)

All default YouTube patches succeeded cleanly, including:
- `GmsCore support`
- `Hide ads`
- `Hide Shorts components`
- `Hide layout components`
- `Alternative thumbnails`
- `Add more double tap to seek length options`
- `Disable auto captions`, `Disable fullscreen ambient mode`, `Disable haptic feedback`
- `Miniplayer`
- `Navigation bar`
- `Spoof video streams` *(configured to `visionOS`)*
- `Hide player overlay buttons`, `Hide player flyout menu items`, `Hide video action buttons`
- `Loop video`, `Copy video URL`, `Downloads`, `Exit fullscreen`, `Force original audio`, `Enable debugging`

---

## 5. Custom UI Feature Roadmap

| Feature | Status | Target Location | Notes |
| :--- | :--- | :--- | :--- |
| **Bottom Video Player (One-Handed Mode)** | **Working** | `patches/.../youtube/layout/custom/BottomPlayerPatch.kt` + `extensions/youtube/.../patches/BottomPlayerPatch.java` | Setting `revanced_bottom_player` (default ON). Details in **§3b**. Untested: landscape, Shorts. |
| **Pinned action strip below player** | **Working** | `extensions/youtube/.../patches/BottomActionBarPatch.java` | Follows `revanced_bottom_player`. Subscribe/Subscribed toggles directly. |
| **Playlist button on the action strip** | **Done & verified** | `BottomActionBarPatch.java` | Shown during a playlist, left of Like. Keeps the playlist drawer closed by default when a playlist video starts; pressing the icon toggles it, and the floating `Next:` pill is hidden. |
| **Title/metadata rect toggles Description** | **Done & verified** | `BottomActionBarPatch.java` + `CommentsBoxPatch.java` | `TitleSlotFrameLayout` passes taps through to open Description, and intercepts taps when `video-description-ep-identifier` is already open to close it via `CommentsBoxPatch.closePanelIfOpen`. |
| **Search FAB (Library & Search Results)** | **Done & verified** | `extensions/youtube/.../patches/LibrarySearchFabPatch.java` | Floating search button shown on Library and on video search results (`NavigationBar.isSearchBarActive()`) while `revanced_hide_toolbar_search_button` is on, at fixed offsets (`770px` bottom, `220px` end) without miniplayer jump. |
| **Portrait & Landscape Swipe Controls + Horizontal Seek** | **Done & verified** | `extensions/youtube/.../swipecontrols/` (`SwipeControlsConfigurationProvider.kt`, `SwipeZonesController.kt`, `BaseGestureController.kt`, `ClassicSwipeController.kt`, `PressToSwipeController.kt`, `SwipeControlsOverlayLayout.kt`) | Enables brightness/volume swipes in both `WATCH_WHILE_MAXIMIZED` and `WATCH_WHILE_FULLSCREEN` with window-relative `player_view` bounds, equal `1/3` zones (`Brightness \| Maximise \| Volume`, no portrait side dead zones), long-press disabled in classic mode, portrait overlays anchored under the player top, and pace-aware LTR/RTL horizontal slide-to-seek. |
| **Clip Record & Save to Downloads** | **Done & verified** | `extensions/youtube/.../patches/ClipRecordPatch.java` + `.../videoplayer/ClipRecordButton.java` + `extensions/shared/.../StreamingDataRequest.java` + `patches/.../CopyVideoURLPatch.kt` | Adds a scissors clip-record button before `Copy-video-url-with-timestamp` and `fullscreen_button`. Shows a `● REC  MM:SS / 03:00` pill between `\|< ▶ >\|` and the seekbar/timestamp row, enforces forward-only seeking with a 3-minute video-time cap, and extracts/muxes the 1080p/MP4+AAC stream in the background via `ChunkedHttpMediaDataSource` + `MediaExtractor` + `MediaMuxer` directly into `Downloads`. |
| **Comments button on the action strip** | **Working** | `CommentsBoxPatch.java` + `BottomActionBarPatch.java` | Replaced the icon and count in the player controls. |
| **Report button in player controls** | **Added, not verified** | `TopQualityButtonPatch.java` | Flag icon next to CC. |
| **Lock portrait orientation** | **Done & verified** | `patches/.../youtube/layout/custom/LockPortraitPatch.kt` + `extensions/youtube/.../patches/LockPortraitPatch.java` | Setting `revanced_lock_portrait` (default ON, no menu entry). Replaces the app's `setRequestedOrientation` calls and turns device-following requests into portrait. Explicit landscape (fullscreen button) is unchanged. |
| **Hide whole bottom navigation bar** | **Done & verified** | `extensions/youtube/.../patches/HideNavigationBarPatch.java` (called from `NavigationBarPatch.navigationTabCreated`) | Setting `revanced_hide_navigation_bar` (default ON). Hides `bottom_bar_container`, zeroes `LayoutParams.height`, and keeps it `INVISIBLE` for one layout pass when height `> 0` so `Lips` → `Lipu.b` receives `0` (fixes stale 144px watch-container gap). Start page set to `LIBRARY` via prefs. |
| **Top Quality Badge Button** | **Done & verified** | `patches/.../youtube/layout/custom/TopQualityButtonPatch.kt` + `extensions/youtube/.../patches/TopQualityButtonPatch.java` | Setting `revanced_top_quality_button` (default ON). Adds a live resolution badge (e.g. `720p`, `1080p`, `Auto`) to `player_additional_view_container` (`[ \/  [720p]  CC  [flag]  Setting ]`). Tapping opens `VideoQualityDialogButton.showVideoQualityDialog`. Long-press resets to default quality. |
| **Fixed Player Height (16:9)** | **Done & verified** | `patches/.../youtube/layout/custom/FixedPlayerHeightPatch.kt` + `extensions/youtube/.../patches/FixedPlayerHeightPatch.java` | Setting `revanced_fixed_player_height` (default ON). Hooks `ond.L(float, boolean)` and `ond.Z()` to lock Flexy's portrait watch-page aspect ratio and min/max bounds (`W`, `X`) to `16:9`, preventing vertical/square/ultrawide videos from resizing the player (verified on a vertical Short pillarboxed in the fixed 16:9 bottom player). |
| **Open Shorts in regular player** | Done (built-in) | prefs only | `revanced_shorts_player_type=REGULAR_PLAYER`. |
| **Hide Shorts in search & recommendations** | Done (built-in) | prefs only | All 5 `revanced_hide_shorts_{home,search,subscriptions,video_description,history}=true` (unconditional `ShortsFilter` fast path). |
| **Hide community posts** | Done (built-in) | prefs only | `revanced_hide_community_posts=true` (`LayoutComponentsFilter` covers text/image/poll/video/shared posts everywhere). |
| **Don't Recommend Channel (3-dot menu)** | **Done & verified** | `patches/.../youtube/layout/custom/DontRecommendChannelPatch.kt` + `extensions/youtube/.../patches/DontRecommendChannelPatch.java` + `extensions/youtube/.../patches/litho/BlockedChannelsFilter.java` | Setting `revanced_dont_recommend_channel` (default ON). Persists blocked `UC...` channel IDs in `revanced_blocked_channel_ids`. Hooks `anqd.be()` / `anqd.aS()` to add a native `"Don't recommend channel"` row below `"Not interested"` and filters blocked channels via Litho across recommendations, Home, Search, and Subscriptions. Debug logging removed. |
| **Watch Recommendations Video-Only (Allowlist)** | **Done & verified** | `patches/.../youtube/layout/custom/WatchVideoOnlyPatch.kt` + `extensions/youtube/.../patches/litho/WatchVideoOnlyFilter.java` | Setting `revanced_watch_video_only` (default ON). On `WATCH_WHILE_MAXIMIZED`, drops every top-level `CellType|` card except explicitly allowed regular video cards (buffer-verified to exclude Shorts, playlists, mixes, podcasts, and `FEstorefront`) and watch-page chrome (Comments, Description via `EngagementPanel.isDescription()` + `cell_description`/`description_`, playlist panel, metadata/action bar). Drops `options_post_root`, `images_post_root_slim`, all posts/polls/shelves/ads/unknown future card types. |
| **Hide filter chips in related videos** | Done (built-in) | prefs only | `revanced_hide_filter_bar_feed_in_related_videos=true`. |
| *Additional personalized UI tweaks* | Backlog | `patches/.../youtube/layout/custom/` | Add entries here as we implement them |
