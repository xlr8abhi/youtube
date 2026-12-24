package app.revanced.extension.youtube.patches;

import android.graphics.Rect;
import android.view.MotionEvent;

import java.lang.reflect.Field;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.youtube.settings.Settings;
import app.revanced.extension.youtube.shared.PlayerType;

/**
 * One-handed mode: moves the watch page player to the bottom of the screen, just above the
 * comments pill, and gives the recommendations/comments panel the space above it.
 * <p>
 * Hooked into the (obfuscated) layout-rect wrapper {@code opq.h()} of YouTube 20.40.45.
 * It holds 7 Rect fields filled from the real layout state, right before listeners are notified:
 * c=C() (player content), d=A() (player), e=x() (panel below the player), f=y(), g=B(),
 * h=z(), i=kT(). Measured on a WxH portrait watch page:
 * A=[0,120][W,728], x=[0,728][W,H].
 */
@SuppressWarnings("unused")
public class BottomPlayerPatch {
    private static Field playerContentField;
    private static Field playerField;
    private static Field panelField;
    private static boolean fieldsResolved;
    private static volatile Rect lastPanelRect;
    private static boolean blockingWatchPanelDrag;

    /** Returns true when portrait bottom-player watch mode is active. */
    public static boolean isBottomPlayerActive() {
        return Settings.BOTTOM_PLAYER.get()
                && PlayerType.getCurrent() == PlayerType.WATCH_WHILE_MAXIMIZED;
    }

    /**
     * Prevents {@code NextGenWatchLayout.onInterceptTouchEvent} from hijacking gestures that
     * start inside the recommendations panel above the bottom player (e.g. pulling down at the
     * top of {@code watch_list}, which erroneously triggers portrait fullscreen).
     * Gestures starting on the bottom video player itself are left untouched.
     */
    public static boolean shouldIgnoreWatchDrag(MotionEvent event) {
        if (!isBottomPlayerActive() || event == null) {
            blockingWatchPanelDrag = false;
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            Rect panel = lastPanelRect;
            blockingWatchPanelDrag = panel != null
                    && panel.contains(Math.round(event.getX()), Math.round(event.getY()));
        }
        boolean block = blockingWatchPanelDrag;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            blockingWatchPanelDrag = false;
        }
        return block;
    }

    /**
     * Injection point. Called with the {@code opq} instance just before listeners are notified.
     */
    public static void adjustLayoutRects(Object layoutRects) {
        try {
            if (!Settings.BOTTOM_PLAYER.get()) return;

            if (!fieldsResolved) {
                Class<?> clazz = layoutRects.getClass();
                playerContentField = clazz.getDeclaredField("c");
                playerField = clazz.getDeclaredField("d");
                panelField = clazz.getDeclaredField("e");
                playerContentField.setAccessible(true);
                playerField.setAccessible(true);
                panelField.setAccessible(true);
                fieldsResolved = true;
            }

            Rect content = (Rect) playerContentField.get(layoutRects);
            Rect player = (Rect) playerField.get(layoutRects);
            Rect panel = (Rect) panelField.get(layoutRects);

            // Only the normal portrait watch page: player directly above a full-width panel
            // that reaches the bottom of the screen. Fullscreen, landscape, miniplayer and
            // drag states have a different shape and are left untouched.
            if (player.height() <= 0 || panel.height() <= 0) return;
            if (panel.top != player.bottom || panel.width() != player.width()) return;
            if (player.width() >= panel.bottom) return; // landscape

            final int playerHeight = player.height();
            final int originalTop = player.top;
            // The pinned action bar strip sits on the screen edge below the player.
            final int newBottom = panel.bottom - BottomActionBarPatch.getHeight();
            final int newTop = newBottom - playerHeight;
            if (newTop <= originalTop) return; // Not enough room.

            final int dy = newTop - player.top;
            player.offset(0, dy);
            content.offset(0, dy);

            panel.top = originalTop;
            panel.bottom = newTop;
            lastPanelRect = new Rect(panel);
            BottomActionBarPatch.showAt(newBottom);
        } catch (Exception ex) {
            Logger.printException(() -> "adjustLayoutRects failure", ex);
        }
    }

    /**
     * Injection point for {@code osv.h(opv)} and {@code osx.h(opv)}.
     * <p>
     * Stock YouTube computes the engagement panel container rect as
     * {@code Rect(panel.left, max(0, player.top), panel.right, panel.bottom)}, assuming the player
     * sits above the panel. In bottom-player mode, {@code player.top >= panel.bottom}, which
     * collapses the engagement panel (e.g. playlist queue) to height 0 and causes a black area
     * above the player. Return the shifted panel rect instead so the engagement panel fills the
     * area above the bottom player.
     */
    public static Rect getEngagementPanelRect(Rect panel, Rect player) {
        if (!Settings.BOTTOM_PLAYER.get()) return null;
        if (panel == null || player == null) return null;
        if (panel.height() <= 0 || player.height() <= 0) return null;
        if (player.top < panel.bottom) return null;
        if (panel.width() != player.width() || player.width() >= player.bottom) return null;

        return new Rect(panel);
    }

    /**
     * Injection point for {@code osu.h(opv)}.
     * <p>
     * In stock top-player mode, {@code engagement_panel_wrapper} covers the whole screen including
     * the player, so {@code osu.c} equals {@code player.height()} to push the inner sheet below
     * the player. In bottom-player mode, {@code engagement_panel_wrapper} already sits above the
     * player, so subtracting {@code player.height()} aligns the sheet flush at the top (while
     * preserving any extra downward drag offset).
     */
    public static Rect getEngagementPanelSheetRect(Rect panel, Rect player, int topOffset) {
        if (!Settings.BOTTOM_PLAYER.get()) return null;
        if (panel == null || player == null) return null;
        if (panel.height() <= 0 || player.height() <= 0) return null;
        if (player.top < panel.bottom) return null;
        if (panel.width() != player.width() || player.width() >= player.bottom) return null;

        int adjustedTop = Math.max(0, topOffset - player.height());
        return new Rect(0, adjustedTop, panel.width(), panel.height() + adjustedTop);
    }
}
