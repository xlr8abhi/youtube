package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.*
import app.revanced.patcher.patch.BytecodePatchContext
import com.android.tools.smali.dexlib2.AccessFlags

/**
 * `opq.h()` (obfuscated, YouTube 20.40.45): the layout-rect wrapper used by NextGenWatchLayout.
 * It copies the 7 layout [android.graphics.Rect]s (player, panel, ...) from the real layout state
 * into its own fields (mirroring them for RTL), then notifies every listener via `U()`.
 * Adjusting the rects right before `U()` re-positions everything that reads them.
 */
internal val BytecodePatchContext.watchLayoutRectsUpdateMethod by gettingFirstMethodDeclaratively {
    definingClass("Lopq;")
    name("h")
    accessFlags(AccessFlags.PRIVATE, AccessFlags.FINAL)
    returnType("V")
    parameterTypes()
}

/**
 * `osv.h(opv)` (obfuscated, YouTube 20.40.45): computes the engagement panel container rect as
 * `Rect(x.left, max(0, A.top), x.right, x.bottom)`, assuming the player `A` is above panel `x`.
 */
internal val BytecodePatchContext.engagementPanelRectMethod by gettingFirstMethodDeclaratively {
    definingClass("Losv;")
    name("h")
    accessFlags(AccessFlags.PUBLIC, AccessFlags.FINAL)
    returnType("Landroid/graphics/Rect;")
    parameterTypes("Lopv;")
}

/**
 * `osx.h(opv)` (obfuscated, YouTube 20.40.45): computes an engagement panel child rect using
 * `x.top - max(0, A.top)`, assuming the player `A` is above panel `x`.
 */
internal val BytecodePatchContext.engagementPanelChildRectMethod by gettingFirstMethodDeclaratively {
    definingClass("Losx;")
    name("h")
    accessFlags(AccessFlags.PUBLIC, AccessFlags.FINAL)
    returnType("Landroid/graphics/Rect;")
    parameterTypes("Lopv;")
}

/**
 * `osu.h(opv)` (obfuscated, YouTube 20.40.45): computes the inner engagement panel sheet rect
 * relative to `engagement_panel_wrapper`, using `osu.c` (= player height in normal top-player mode)
 * as its top offset so the sheet sits below the top player.
 */
internal val BytecodePatchContext.engagementPanelSheetRectMethod by gettingFirstMethodDeclaratively {
    definingClass("Losu;")
    name("h")
    accessFlags(AccessFlags.PUBLIC, AccessFlags.FINAL)
    returnType("Landroid/graphics/Rect;")
    parameterTypes("Lopv;")
}

/**
 * `ond.L(float, boolean)` (obfuscated, YouTube 20.40.45): sets Flexy's video aspect ratio (`ond.U`).
 */
internal val BytecodePatchContext.flexySetAspectRatioMethod by gettingFirstMethodDeclaratively {
    definingClass("Lond;")
    name("L")
    accessFlags(AccessFlags.FINAL)
    returnType("V")
    parameterTypes("F", "Z")
}

/**
 * `ond.Z()` (obfuscated, YouTube 20.40.45): recomputes Flexy's min/max aspect ratio bounds (`ond.W`, `ond.X`).
 */
internal val BytecodePatchContext.flexyUpdateAspectBoundsMethod by gettingFirstMethodDeclaratively {
    definingClass("Lond;")
    name("Z")
    accessFlags(AccessFlags.PRIVATE, AccessFlags.FINAL)
    returnType("V")
    parameterTypes()
}

/**
 * `WatchPanelBehavior.l(...)` (YouTube 20.40.45): CoordinatorLayout.Behavior.onStartNestedScroll
 * for the watch panel, delegating to `FlexyBehavior.l(...)`.
 */
internal val BytecodePatchContext.watchPanelOnStartNestedScrollMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/google/android/apps/youtube/app/watch/nextgenwatch/overscroll/WatchPanelBehavior;")
    name("l")
    returnType("Z")
    parameterTypes(
        "Landroidx/coordinatorlayout/widget/CoordinatorLayout;",
        "Landroid/view/View;",
        "Landroid/view/View;",
        "Landroid/view/View;",
        "I",
        "I",
    )
}

/**
 * `FlexyBehavior.l(...)` (YouTube 20.40.45): registers Flexy's overscroll listener on
 * `OverScrollLinearLayoutManager` and handles watch-panel nested scrolls/flings.
 */
internal val BytecodePatchContext.flexyOnStartNestedScrollMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/google/android/apps/youtube/app/watch/nextgenwatch/flexy/FlexyBehavior;")
    name("l")
    returnType("Z")
    parameterTypes(
        "Landroidx/coordinatorlayout/widget/CoordinatorLayout;",
        "Landroid/view/View;",
        "Landroid/view/View;",
        "Landroid/view/View;",
        "I",
        "I",
    )
}

/**
 * `NextGenWatchLayout.onInterceptTouchEvent(MotionEvent)` (YouTube 20.40.45): intercepts
 * vertical drags across the watch layout to enter fullscreen or minimize the player.
 */
internal val BytecodePatchContext.nextGenWatchOnInterceptTouchMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/google/android/apps/youtube/app/watch/nextgenwatch/ui/NextGenWatchLayout;")
    name("onInterceptTouchEvent")
    returnType("Z")
    parameterTypes("Landroid/view/MotionEvent;")
}

/**
 * `anqd.be()` (obfuscated, YouTube 20.40.45): builds the video/feed 3-dot bottom sheet menu items
 * (`anqd.ak`) from `MenuRenderer` (`anqd.aj`).
 */
internal val BytecodePatchContext.bottomSheetMenuBuildViewMethod by gettingFirstMethodDeclaratively {
    definingClass("Lanqd;")
    name("be")
    returnType("Lj$/util/Optional;")
    parameterTypes()
}

/**
 * `anqd.aS(wub)` (obfuscated, YouTube 20.40.45): handles clicks on bottom sheet menu items.
 */
internal val BytecodePatchContext.bottomSheetMenuItemClickMethod by gettingFirstMethodDeclaratively {
    definingClass("Lanqd;")
    name("aS")
    returnType("V")
    parameterTypes("Lwub;")
}
