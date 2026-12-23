package app.revanced.extension.youtube.patches;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.settings.Settings;
import app.revanced.extension.youtube.shared.PlayerType;

/**
 * Moves the watch-page channel/action bar strip (avatar, Subscribe, Like, Dislike, Share,
 * Download, More) from the recommendation list into the fixed slot below the bottom player.
 * <p>
 * Works by transferring the live Litho {@code ComponentTree} out of {@code watch_list}'s
 * {@code gee} (LithoView) item into a dedicated {@code gee} view pinned below the player,
 * while collapsing the original item in {@code watch_list} to height 0.
 */
@SuppressWarnings("unused")
public class BottomActionBarPatch {
    private static final int TOP_GAP_PX = 32;
    private static final int BOTTOM_GAP_PX = 16;
    private static final float STRIP_HEIGHT_DP = 48f;
    private static final float ACTION_BUTTON_WIDTH_DP = 41f;
    private static final int SUBSCRIBE_COLOR = 0xFFE1E1E1;
    private static final int SUBSCRIBED_COLOR = 0xFF888888;
    private static final String LITHO_VIEW_CLASS = "gee";
    private static final String WATCH_LIST_ID = "watch_list";
    private static final int PENDING_MAX_FRAMES = 30;

    private static WeakReference<View> anchor = new WeakReference<>(null);
    private static WeakReference<FrameLayout> slotRef = new WeakReference<>(null);
    private static WeakReference<View> slotLithoRef = new WeakReference<>(null);
    private static WeakReference<TextView> subscribeLabelRef = new WeakReference<>(null);
    private static WeakReference<ImageView> saveButtonRef = new WeakReference<>(null);
    private static WeakReference<ImageView> reportButtonRef = new WeakReference<>(null);
    private static WeakReference<View> moreButtonRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> watchListRef = new WeakReference<>(null);
    private static WeakReference<Object> activeTreeRef = new WeakReference<>(null);
    private static final Map<View, Integer> collapsedHeights = new WeakHashMap<>();

    private static int pendingAction; // 0=none, 1=save, 2=report, 3=unsubscribe, 4=confirm unsubscribe
    private static int pendingFrames;
    private static Set<View> existingWindows;
    private static WeakReference<View> hiddenSheetRef = new WeakReference<>(null);

    private static Field treeField;
    private static Method setTreeMethod;
    private static boolean lithoResolved;
    private static boolean observing;
    private static boolean transferring;
    private static int top;
    private static int cachedHeightPx;

    /** Called with the Activity decor view so the slot can attach to the root window. */
    public static void setAnchor(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        anchor = new WeakReference<>(decor);
        cachedHeightPx = dp(decor.getContext(), STRIP_HEIGHT_DP);
        decor.post(BottomActionBarPatch::update);
    }

    /** Space reserved below the bottom player for the top gap, action strip, and bottom gap. */
    public static int getHeight() {
        return TOP_GAP_PX + getStripHeight() + BOTTOM_GAP_PX;
    }

    private static int getStripHeight() {
        if (cachedHeightPx > 0) return cachedHeightPx;
        View view = anchor.get();
        if (view != null) {
            cachedHeightPx = dp(view.getContext(), STRIP_HEIGHT_DP);
            return cachedHeightPx;
        }
        Context context = Utils.getContext();
        if (context != null) {
            cachedHeightPx = dp(context, STRIP_HEIGHT_DP);
            return cachedHeightPx;
        }
        return 144;
    }

    /** Called with the y coordinate of the bottom edge of the player. */
    public static void showAt(int y) {
        top = y;
        Utils.runOnMainThread(BottomActionBarPatch::update);
    }

    private static void update() {
        try {
            if (!Settings.BOTTOM_PLAYER.get() || top <= 0) return;
            View view = anchor.get();
            if (view == null || !(view.getRootView() instanceof ViewGroup root)) return;

            if (!observing) {
                observing = true;
                PlayerType.getOnChange().addObserver((PlayerType type) -> {
                    update();
                    return null;
                });
            }

            int stripHeight = getStripHeight();
            FrameLayout slot = slotRef.get();
            if (slot == null || slot.getParent() != root) {
                slot = new FrameLayout(root.getContext());
                slot.setBackgroundColor(Color.BLACK);
                root.addView(slot);
                slotRef = new WeakReference<>(slot);
                slotLithoRef = new WeakReference<>(null);
                subscribeLabelRef = new WeakReference<>(null);
                saveButtonRef = new WeakReference<>(null);
                reportButtonRef = new WeakReference<>(null);
                attachSlotStylizer(slot);
            }

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, stripHeight);
            params.topMargin = top + TOP_GAP_PX;
            slot.setLayoutParams(params);
            boolean visible = PlayerType.getCurrent() == PlayerType.WATCH_WHILE_MAXIMIZED;
            slot.setVisibility(visible ? View.VISIBLE : View.GONE);

            if (visible) {
                attachWatchListHook(root);
                scanWatchList();
            }
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch update failure", ex);
        }
    }

    private static void attachWatchListHook(ViewGroup root) {
        int id = Utils.getResourceIdentifier(root.getContext(), ResourceType.ID, WATCH_LIST_ID);
        if (id == 0) return;
        View found = root.findViewById(id);
        if (!(found instanceof ViewGroup watchList)) return;
        if (watchListRef.get() == watchList) return;

        watchListRef = new WeakReference<>(watchList);
        watchList.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                // Handled in onPreDraw once Litho has bound/mounted the item.
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {
                restoreIfCollapsed(child);
            }
        });
        watchList.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (watchListRef.get() != watchList) {
                    watchList.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
                if (Settings.BOTTOM_PLAYER.get()
                        && PlayerType.getCurrent() == PlayerType.WATCH_WHILE_MAXIMIZED) {
                    scanWatchList();
                }
                return true;
            }
        });
    }

    private static void scanWatchList() {
        if (transferring) return;
        ViewGroup watchList = watchListRef.get();
        FrameLayout slot = slotRef.get();
        if (watchList == null || slot == null) return;

        Object activeTree = activeTreeRef.get();
        int count = watchList.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = watchList.getChildAt(i);
            if (!isLithoView(child)) continue;

            Object tree = getTree(child);
            boolean match = (activeTree != null && tree == activeTree)
                    || (tree != null && isActionBarView(child));

            if (match) {
                transferToSlot(child, tree, slot);
                collapse(child);
            } else {
                restoreIfCollapsed(child);
            }
        }
    }

    private static void transferToSlot(View listLitho, Object tree, FrameLayout slot) {
        if (tree == null) return;
        View slotLitho = slotLithoRef.get();
        if (slotLitho == null || slotLitho.getParent() != slot
                || slotLitho.getContext() != listLitho.getContext()) {
            slotLitho = newLithoView(listLitho, listLitho.getContext());
            if (slotLitho == null) return;
            slot.removeAllViews();
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER_VERTICAL
            );
            slot.addView(slotLitho, lp);
            slotLithoRef = new WeakReference<>(slotLitho);
            subscribeLabelRef = new WeakReference<>(null);
            saveButtonRef = new WeakReference<>(null);
            reportButtonRef = new WeakReference<>(null);
            ensureInlineButtons(slot);
        }

        if (getTree(slotLitho) == tree) return;

        transferring = true;
        try {
            // gee.M() detaches tree from listLitho after validating context match.
            setTree(slotLitho, tree);
            activeTreeRef = new WeakReference<>(tree);
        } finally {
            transferring = false;
        }
        styleSlot(slot);
    }

    private static void attachSlotStylizer(FrameLayout slot) {
        slot.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (slotRef.get() != slot) {
                    slot.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
                if (slot.getVisibility() == View.VISIBLE) {
                    styleSlot(slot);
                }
                return true;
            }
        });
    }

    /**
     * Applies custom styling to the pinned action strip on every draw:
     * <ul>
     *   <li>Hides Dislike and Gemini/Ask buttons and right-aligns the remaining buttons.</li>
     *   <li>Replaces the Subscribe pill with plain red "Subscribe" / gray "Subscribed" text
     *       while keeping the real YouTube button clickable underneath.</li>
     * </ul>
     */
    private static void styleSlot(FrameLayout slot) {
        try {
            View slotLitho = slotLithoRef.get();
            if (!(slotLitho instanceof ViewGroup lithoGroup)) return;

            View subscribeBtn = findSubscribeButton(lithoGroup);
            updateSubscribeOverlay(slot, subscribeBtn);

            ViewGroup actionRow = findActionButtonRow(lithoGroup);
            if (actionRow != null) {
                hideAndPackActions(actionRow, slot);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch styleSlot failure", ex);
        }
    }

    private static void ensureInlineButtons(FrameLayout slot) {
        Context context = slot.getContext();
        int btnWidth = dp(context, ACTION_BUTTON_WIDTH_DP);

        ImageView saveBtn = saveButtonRef.get();
        if (saveBtn == null || saveBtn.getParent() != slot) {
            saveBtn = createInlineIconButton(context, "yt_outline_bookmark_black_24", "Save",
                    v -> triggerMoreSheetAction(slot, 1));
            FrameLayout.LayoutParams saveParams = new FrameLayout.LayoutParams(
                    btnWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL);
            saveParams.rightMargin = btnWidth;
            slot.addView(saveBtn, saveParams);
            saveButtonRef = new WeakReference<>(saveBtn);
        }

        ImageView reportBtn = reportButtonRef.get();
        if (reportBtn == null || reportBtn.getParent() != slot) {
            reportBtn = createInlineIconButton(context, "yt_outline_flag_black_24", "Report",
                    v -> triggerMoreSheetAction(slot, 2));
            FrameLayout.LayoutParams reportParams = new FrameLayout.LayoutParams(
                    btnWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL);
            slot.addView(reportBtn, reportParams);
            reportButtonRef = new WeakReference<>(reportBtn);
        }
    }

    private static ImageView createInlineIconButton(Context context, String drawableName,
                                                      String desc, View.OnClickListener listener) {
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setContentDescription(desc);
        view.setClickable(true);
        view.setFocusable(true);
        int pad = dp(context, 8.5f);
        view.setPadding(pad, 0, pad, 0);

        TypedValue outValue = new TypedValue();
        if (context.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
            view.setBackgroundResource(outValue.resourceId);
        }

        int iconId = Utils.getResourceIdentifier(context, ResourceType.DRAWABLE, drawableName);
        if (iconId != 0) {
            Drawable d = context.getDrawable(iconId);
            if (d != null) {
                d = d.mutate();
                d.setTint(Color.WHITE);
                view.setImageDrawable(d);
            }
        }
        view.setOnClickListener(listener);
        return view;
    }

    private static void triggerMoreSheetAction(FrameLayout slot, int action) {
        triggerSheetAction(slot, moreButtonRef.get(), action);
    }

    /** Clicks a button that opens a menu, then picks a row of that menu while it is hidden. */
    private static void triggerSheetAction(FrameLayout slot, View opener, int action) {
        try {
            if (opener == null || pendingAction != 0) return;

            List<View> before = getWindowManagerViews();
            Set<View> snapshot = Collections.newSetFromMap(new IdentityHashMap<>());
            snapshot.addAll(before);

            existingWindows = snapshot;
            hiddenSheetRef = new WeakReference<>(null);
            pendingAction = action;
            pendingFrames = 0;

            opener.performClick();
            slot.postOnAnimation(() -> pollForSheetAction(slot));
        } catch (Exception ex) {
            pendingAction = 0;
            Logger.printException(() -> "BottomActionBarPatch triggerMoreSheetAction failure", ex);
        }
    }

    private static void pollForSheetAction(FrameLayout slot) {
        int action = pendingAction;
        if (action == 0) return;

        try {
            View sheetRoot = hiddenSheetRef.get();
            if (sheetRoot == null) {
                List<View> current = getWindowManagerViews();
                for (int i = current.size() - 1; i >= 0; i--) {
                    View w = current.get(i);
                    if (existingWindows == null || !existingWindows.contains(w)) {
                        sheetRoot = w;
                        hiddenSheetRef = new WeakReference<>(w);
                        w.setAlpha(0f);
                        removeDim(w);
                        break;
                    }
                }
            }

            if (sheetRoot != null) {
                View target = findSheetMenuRow(sheetRoot, action);
                if (target != null) {
                    pendingAction = 0;
                    existingWindows = null;
                    hiddenSheetRef = new WeakReference<>(null);
                    if (action == 3) {
                        // YouTube may ask to confirm, so pick "Unsubscribe" there as well.
                        triggerSheetAction(slot, target, 4);
                    } else {
                        target.performClick();
                    }
                    return;
                }
            }

            pendingFrames++;
            if (pendingFrames < PENDING_MAX_FRAMES) {
                slot.postOnAnimation(() -> pollForSheetAction(slot));
            } else {
                // Safety: never leave an unmatched sheet hidden.
                if (sheetRoot != null) sheetRoot.setAlpha(1f);
                pendingAction = 0;
                existingWindows = null;
                hiddenSheetRef = new WeakReference<>(null);
            }
        } catch (Exception ex) {
            View sheetRoot = hiddenSheetRef.get();
            if (sheetRoot != null) sheetRoot.setAlpha(1f);
            pendingAction = 0;
            existingWindows = null;
            hiddenSheetRef = new WeakReference<>(null);
            Logger.printException(() -> "BottomActionBarPatch pollForSheetAction failure", ex);
        }
    }

    /** The dimming behind a dialog belongs to its window, so hiding the view does not hide it. */
    private static void removeDim(View window) {
        if (window.getLayoutParams() instanceof WindowManager.LayoutParams params) {
            params.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
            params.dimAmount = 0f;
            WindowManager manager = (WindowManager) window.getContext().getSystemService(Context.WINDOW_SERVICE);
            manager.updateViewLayout(window, params);
        }
    }

    private static View findSheetMenuRow(View root, int action) {
        int maxRowHeight = dp(root.getContext(), 120);
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (v.isClickable() && v.getHeight() > 0 && v.getHeight() <= maxRowHeight
                    && matchesSheetAction(v, action)) {
                return v;
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return null;
    }

    private static boolean matchesSheetAction(View row, int action) {
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(row);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (matchesTextOrDesc(v.getContentDescription(), action)) return true;
            if (v instanceof TextView tv && matchesTextOrDesc(tv.getText(), action)) return true;
            // Litho text/descriptions are often exposed only through AccessibilityNodeInfo.
            try {
                AccessibilityNodeInfo info = v.createAccessibilityNodeInfo();
                if (info != null) {
                    boolean matched = matchesTextOrDesc(info.getContentDescription(), action)
                            || matchesTextOrDesc(info.getText(), action);
                    if (matched) return true;
                }
            } catch (Exception ignored) {
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return false;
    }

    private static boolean matchesTextOrDesc(CharSequence seq, int action) {
        if (seq == null || seq.length() == 0) return false;
        String lower = seq.toString().trim().toLowerCase();
        if (action == 1) {
            return lower.equals("save")
                    || lower.equals("saved")
                    || lower.startsWith("save to")
                    || lower.startsWith("saved to");
        }
        if (action == 2) {
            return lower.equals("report") || lower.startsWith("report ");
        }
        if (action == 3 || action == 4) {
            return lower.equals("unsubscribe");
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<View> getWindowManagerViews() {
        try {
            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgClass.getMethod("getInstance").invoke(null);
            Field viewsField = wmgClass.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            Object views = viewsField.get(wmg);
            if (views instanceof List<?>) {
                return (List<View>) views;
            }
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch getWindowManagerViews failure", ex);
        }
        return Collections.emptyList();
    }

    private static View findSubscribeButton(ViewGroup root) {
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (v.isClickable()) {
                int state = subscribeState(v);
                if (state != 0) return v;
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return null;
    }

    /** Returns -1 for "Subscribe", +1 for "Subscribed", 0 if not a subscribe button. */
    private static int subscribeState(View v) {
        CharSequence desc = v.getContentDescription();
        if (desc == null || desc.length() == 0) return 0;
        String lower = desc.toString().toLowerCase();
        if (lower.contains("subscribers")) return 0;
        if (lower.contains("unsubscribe")
                || lower.startsWith("subscribed")
                || lower.equals("subscribed")
                || lower.startsWith("current setting")
                || lower.startsWith("manage subscription")) {
            return 1;
        }
        if (lower.startsWith("subscribe ") || lower.equals("subscribe")) {
            return -1;
        }
        return 0;
    }

    private static void updateSubscribeOverlay(FrameLayout slot, View subscribeBtn) {
        TextView overlay = subscribeLabelRef.get();
        if (subscribeBtn == null) {
            if (overlay != null) overlay.setVisibility(View.GONE);
            return;
        }

        int state = subscribeState(subscribeBtn);
        if (state == 0) {
            if (overlay != null) overlay.setVisibility(View.GONE);
            return;
        }

        // Hide the white/gray pill visuals while keeping clicks wired to the real button.
        if (subscribeBtn.getAlpha() != 0f) {
            subscribeBtn.setAlpha(0f);
        }

        if (overlay == null || overlay.getParent() != slot) {
            overlay = new TextView(slot.getContext());
            overlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            overlay.setTypeface(Typeface.DEFAULT_BOLD);
            overlay.setIncludeFontPadding(false);
            overlay.setSingleLine(true);
            overlay.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            // Forward taps from the full text width to the real Subscribe/Subscribed button
            // (which shrinks to a narrow bell icon when subscribed).
            overlay.setClickable(true);
            overlay.setFocusable(true);
            overlay.setOnClickListener(v -> {
                View slotLitho = slotLithoRef.get();
                if (slotLitho instanceof ViewGroup vg) {
                    View btn = findSubscribeButton(vg);
                    if (btn == null) return;
                    if (subscribeState(btn) > 0) {
                        // Subscribed: the button only opens the notifications menu.
                        triggerSheetAction(slot, btn, 3);
                    } else {
                        btn.performClick();
                    }
                }
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.START | Gravity.CENTER_VERTICAL
            );
            slot.addView(overlay, lp);
            subscribeLabelRef = new WeakReference<>(overlay);
        }

        String label = state > 0 ? "Subscribed" : "Subscribe";
        int color = state > 0 ? SUBSCRIBED_COLOR : SUBSCRIBE_COLOR;
        if (!label.contentEquals(overlay.getText())) overlay.setText(label);
        if (overlay.getCurrentTextColor() != color) overlay.setTextColor(color);
        overlay.setVisibility(View.VISIBLE);

        // Align the text directly over the real subscribe button's left edge.
        int[] slotLoc = new int[2];
        int[] btnLoc = new int[2];
        slot.getLocationInWindow(slotLoc);
        subscribeBtn.getLocationInWindow(btnLoc);
        int leftMargin = btnLoc[0] - slotLoc[0];
        if (leftMargin > 0 && overlay.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            if (lp.leftMargin != leftMargin) {
                lp.leftMargin = leftMargin;
                overlay.setLayoutParams(lp);
            }
        }
    }

    /** Finds the right-side ViewGroup whose direct children are the action buttons. */
    private static ViewGroup findActionButtonRow(ViewGroup root) {
        java.util.ArrayDeque<ViewGroup> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            ViewGroup vg = stack.pop();
            int count = vg.getChildCount();
            if (count >= 2) {
                int actionChildren = 0;
                for (int i = 0; i < count; i++) {
                    if (subtreeContainsAction(vg.getChildAt(i))) actionChildren++;
                }
                if (actionChildren >= 2) return vg;
            }
            for (int i = 0; i < count; i++) {
                View child = vg.getChildAt(i);
                if (child instanceof ViewGroup childGroup) stack.push(childGroup);
            }
        }
        return null;
    }

    private static boolean subtreeContainsAction(View root) {
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            CharSequence desc = v.getContentDescription();
            if (desc != null && desc.length() > 0) {
                String lower = desc.toString().toLowerCase();
                if (lower.contains("like this video")
                        || lower.equals("dislike this video")
                        || lower.equals("remove dislike")
                        || lower.equals("share")
                        || lower.equals("ask")
                        || lower.equals("gemini")
                        || lower.equals("download")
                        || lower.equals("more actions")) {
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

    private static boolean shouldHideAction(View root) {
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            CharSequence desc = v.getContentDescription();
            if (desc != null && desc.length() > 0) {
                String lower = desc.toString().toLowerCase();
                if (lower.equals("dislike this video")
                        || lower.equals("remove dislike")
                        || lower.equals("ask")
                        || lower.equals("gemini")
                        || lower.startsWith("ask ")
                        || lower.equals("more actions")) {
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

    private static View findMoreButton(View root) {
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (v.isClickable()) {
                CharSequence desc = v.getContentDescription();
                if (desc != null && desc.toString().equalsIgnoreCase("more actions")) {
                    return v;
                }
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return null;
    }

    private static void hideAndPackActions(ViewGroup actionRow, FrameLayout slot) {
        int count = actionRow.getChildCount();
        int rowRight = actionRow.getWidth();
        if (rowRight <= 0) return;

        ensureInlineButtons(slot);
        View moreBtn = findMoreButton(actionRow);
        if (moreBtn != null) {
            moreButtonRef = new WeakReference<>(moreBtn);
        }
        boolean hasMore = moreButtonRef.get() != null;
        ImageView saveBtn = saveButtonRef.get();
        ImageView reportBtn = reportButtonRef.get();
        if (saveBtn != null) saveBtn.setVisibility(hasMore ? View.VISIBLE : View.GONE);
        if (reportBtn != null) reportBtn.setVisibility(hasMore ? View.VISIBLE : View.GONE);

        // First mark hidden vs visible.
        boolean[] hidden = new boolean[count];
        for (int i = 0; i < count; i++) {
            View child = actionRow.getChildAt(i);
            hidden[i] = shouldHideAction(child);
            if (hidden[i]) {
                if (child.getVisibility() != View.GONE) child.setVisibility(View.GONE);
                if (child.getAlpha() != 0f) child.setAlpha(0f);
                child.setClickable(false);
                child.setEnabled(false);
            } else {
                if (child.getVisibility() != View.VISIBLE) child.setVisibility(View.VISIBLE);
                if (child.getAlpha() != 1f) child.setAlpha(1f);
                child.setEnabled(true);
            }
        }

        // Pack visible buttons flush to the left of our inline Save and Report buttons.
        int reservedRight = hasMore ? 2 * dp(slot.getContext(), ACTION_BUTTON_WIDTH_DP) : 0;
        int cursorRight = rowRight - reservedRight;
        for (int i = count - 1; i >= 0; i--) {
            if (hidden[i]) continue;
            View child = actionRow.getChildAt(i);
            int width = child.getWidth();
            if (width <= 0) continue;
            float targetTx = (cursorRight - width) - child.getLeft();
            if (Math.abs(child.getTranslationX() - targetTx) > 0.5f) {
                child.setTranslationX(targetTx);
            }
            cursorRight -= width;
        }
    }

    private static void collapse(View child) {
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp != null) {
            if (!collapsedHeights.containsKey(child)) {
                collapsedHeights.put(child, lp.height);
            }
            if (lp.height != 0) {
                lp.height = 0;
                child.setLayoutParams(lp);
            }
        }
        if (child.getVisibility() != View.GONE) {
            child.setVisibility(View.GONE);
        }
    }

    private static void restoreIfCollapsed(View child) {
        Integer saved = collapsedHeights.remove(child);
        if (saved == null) return;
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp != null && lp.height != saved) {
            lp.height = saved;
            child.setLayoutParams(lp);
        }
        if (child.getVisibility() != View.VISIBLE) {
            child.setVisibility(View.VISIBLE);
        }
    }

    /**
     * Identifies the watch-page channel/action strip item in {@code watch_list}:
     * contains a Subscribe/Unsubscribe/Manage subscriptions control AND a video action
     * control (Like or Share).
     */
    private static boolean isActionBarView(View root) {
        boolean hasSubscribe = false;
        boolean hasAction = false;

        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (!hasSubscribe && subscribeState(v) != 0) {
                hasSubscribe = true;
            } else if (!hasAction) {
                CharSequence desc = v.getContentDescription();
                if (desc != null && desc.length() > 0) {
                    String lower = desc.toString().toLowerCase();
                    if (lower.contains("like this video")
                            || lower.equals("dislike this video")
                            || lower.equals("remove dislike")
                            || lower.equals("share")) {
                        hasAction = true;
                    }
                }
            }
            if (hasSubscribe && hasAction) return true;
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return false;
    }

    private static boolean isLithoView(View view) {
        return view != null && LITHO_VIEW_CLASS.equals(view.getClass().getName());
    }

    private static void resolveLitho(Class<?> lithoClass) throws Exception {
        if (lithoResolved) return;
        treeField = lithoClass.getField("u");
        treeField.setAccessible(true);
        Class<?> componentTreeClass = treeField.getType();
        setTreeMethod = lithoClass.getMethod("L", componentTreeClass);
        lithoResolved = true;
    }

    private static Object getTree(View lithoView) {
        try {
            resolveLitho(lithoView.getClass());
            return treeField.get(lithoView);
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch getTree failure", ex);
            return null;
        }
    }

    private static void setTree(View lithoView, Object tree) {
        try {
            resolveLitho(lithoView.getClass());
            setTreeMethod.invoke(lithoView, tree);
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch setTree failure", ex);
        }
    }

    private static View newLithoView(View sample, Context context) {
        try {
            return (View) sample.getClass().getConstructor(Context.class).newInstance(context);
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch newLithoView failure", ex);
            return null;
        }
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
