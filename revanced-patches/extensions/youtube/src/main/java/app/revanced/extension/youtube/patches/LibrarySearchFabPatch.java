package app.revanced.extension.youtube.patches;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.settings.Settings;
import app.revanced.extension.youtube.shared.PlayerType;

/**
 * Shows a floating search button (FAB) on the Library ("You") page when the toolbar search
 * button is hidden via {@link Settings#HIDE_TOOLBAR_SEARCH_BUTTON}.
 */
@SuppressWarnings("unused")
public class LibrarySearchFabPatch {
    private static final String SEARCH_ACTION = "com.google.android.youtube.action.open.search";
    private static final float FAB_SIZE_DP = 56f;
    private static final float MARGIN_END_DP = 20f;
    private static final float MARGIN_BOTTOM_DP = 24f;
    private static final int EXTRA_BOTTOM_OFFSET_PX = 470;
    private static final int EXTRA_END_OFFSET_PX = 160;
    private static final float MINIPLAYER_CLEARANCE_DP = 112f;

    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static WeakReference<View> fabRef = new WeakReference<>(null);
    private static WeakReference<View> listenedDecorRef = new WeakReference<>(null);
    private static boolean observingPlayer;
    private static boolean lastLibraryVisible;

    public static void setAnchor(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        activityRef = new WeakReference<>(activity);
        View decor = activity.getWindow().getDecorView();
        decor.post(() -> {
            ensureFab(activity, decor);
            attachListeners(decor);
            updateVisibility(decor);
        });
    }

    private static void ensureFab(Activity activity, View decor) {
        if (!(decor instanceof ViewGroup root)) return;
        View existing = fabRef.get();
        if (existing != null && existing.getParent() == root) return;

        Context context = root.getContext();
        int size = dp(context, FAB_SIZE_DP);

        ImageView fab = new ImageView(context);
        fab.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        fab.setContentDescription("Search YouTube");
        fab.setElevation(dp(context, 6f));
        int pad = dp(context, 16f);
        fab.setPadding(pad, pad, pad, pad);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFF282828);
        bg.setStroke(Math.max(1, dp(context, 1f)), 0x33FFFFFF);
        fab.setBackground(bg);

        int iconId = Utils.getResourceIdentifier(context, ResourceType.DRAWABLE, "yt_outline_search_black_24");
        if (iconId != 0) {
            Drawable icon = context.getDrawable(iconId);
            if (icon != null) {
                icon = icon.mutate();
                icon.setTint(Color.WHITE);
                fab.setImageDrawable(icon);
            }
        }

        fab.setOnClickListener(v -> openSearch());

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                size, size, Gravity.END | Gravity.BOTTOM);
        params.rightMargin = dp(context, MARGIN_END_DP) + EXTRA_END_OFFSET_PX;
        params.bottomMargin = dp(context, MARGIN_BOTTOM_DP) + EXTRA_BOTTOM_OFFSET_PX;
        fab.setVisibility(View.GONE);
        root.addView(fab, params);
        fabRef = new WeakReference<>(fab);
    }

    private static void attachListeners(View decor) {
        if (!observingPlayer) {
            observingPlayer = true;
            PlayerType.getOnChange().addObserver((PlayerType type) -> {
                Activity a = activityRef.get();
                if (a != null && a.getWindow() != null) {
                    updateVisibility(a.getWindow().getDecorView());
                }
                return null;
            });
        }
        // Tracked per window view: a recreated activity needs its own listener.
        if (listenedDecorRef.get() == decor) return;
        listenedDecorRef = new WeakReference<>(decor);
        decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                View fab = fabRef.get();
                if (fab == null || fab.getParent() != decor) {
                    decor.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
                updateVisibility(decor);
                return true;
            }
        });
    }

    private static void updateVisibility(View decor) {
        try {
            View fab = fabRef.get();
            if (fab == null) return;

            if (!Settings.HIDE_TOOLBAR_SEARCH_BUTTON.get()) {
                if (fab.getVisibility() != View.GONE) fab.setVisibility(View.GONE);
                return;
            }

            PlayerType playerType = PlayerType.getCurrent();
            boolean playerBlocking = playerType == PlayerType.WATCH_WHILE_MAXIMIZED
                    || playerType == PlayerType.WATCH_WHILE_FULLSCREEN
                    || playerType == PlayerType.WATCH_WHILE_PICTURE_IN_PICTURE;
            if (playerBlocking) {
                if (fab.getVisibility() != View.GONE) fab.setVisibility(View.GONE);
                return;
            }

            boolean hasBackButton = hasNavigateUpButton(decor);
            boolean hasLibraryMarker = containsLibraryMarker(decor);
            if (hasBackButton) {
                lastLibraryVisible = false;
            } else if (hasLibraryMarker) {
                lastLibraryVisible = true;
            }

            boolean show = !hasBackButton && lastLibraryVisible;
            int targetVisibility = show ? View.VISIBLE : View.GONE;
            if (fab.getVisibility() != targetVisibility) {
                fab.setVisibility(targetVisibility);
            }

            if (show && fab.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
                boolean miniplayer = playerType == PlayerType.WATCH_WHILE_MINIMIZED;
                int targetBottom = dp(decor.getContext(),
                        miniplayer ? MARGIN_BOTTOM_DP + MINIPLAYER_CLEARANCE_DP : MARGIN_BOTTOM_DP)
                        + EXTRA_BOTTOM_OFFSET_PX;
                if (lp.bottomMargin != targetBottom) {
                    lp.bottomMargin = targetBottom;
                    fab.setLayoutParams(lp);
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "LibrarySearchFabPatch updateVisibility failure", ex);
        }
    }

    private static boolean hasNavigateUpButton(View root) {
        ArrayDeque<View> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (v.getVisibility() != View.VISIBLE) continue;
            CharSequence desc = v.getContentDescription();
            if (desc != null && desc.length() > 0) {
                String lower = desc.toString().toLowerCase();
                if (lower.equals("navigate up") || lower.equals("back")) {
                    return true;
                }
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return false;
    }

    private static boolean containsLibraryMarker(View root) {
        int contentId = Utils.getResourceIdentifier(
                root.getContext(), ResourceType.ID, "pane_fragment_contents");
        View scope = contentId != 0 ? root.findViewById(contentId) : root;
        if (scope == null) scope = root;

        ArrayDeque<View> stack = new ArrayDeque<>();
        stack.push(scope);
        int visited = 0;
        while (!stack.isEmpty() && visited < 400) {
            View v = stack.pop();
            if (v.getVisibility() != View.VISIBLE) continue;
            visited++;

            if (matchesLibraryText(v.getContentDescription())) return true;
            if (v instanceof TextView tv && matchesLibraryText(tv.getText())) return true;
            // Litho labels are often exposed only through AccessibilityNodeInfo.
            if (v.getClass().getName().endsWith("ComponentHost")) {
                try {
                    AccessibilityNodeInfo info = v.createAccessibilityNodeInfo();
                    if (info != null) {
                        if (matchesLibraryText(info.getContentDescription())
                                || matchesLibraryText(info.getText())) {
                            return true;
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return false;
    }

    private static boolean matchesLibraryText(CharSequence seq) {
        if (seq == null || seq.length() == 0) return false;
        String lower = seq.toString().trim().toLowerCase();
        return lower.equals("switch account")
                || lower.equals("google account")
                || lower.startsWith("view channel")
                || lower.equals("your videos")
                || lower.equals("time watched");
    }

    private static void openSearch() {
        try {
            Activity activity = activityRef.get();
            if (activity == null) return;
            Intent intent = new Intent(SEARCH_ACTION);
            // Target Shell$HomeActivity explicitly so Custom Branding aliases don't trigger a chooser.
            intent.setClassName(activity.getPackageName(),
                    "com.google.android.youtube.app.honeycomb.Shell$HomeActivity");
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            activity.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "LibrarySearchFabPatch openSearch failure", ex);
        }
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
