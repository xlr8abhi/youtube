package app.revanced.extension.youtube.patches;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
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
    private static final int BOTTOM_GAP_PX = 0;
    private static final float STRIP_HEIGHT_DP = 38f;
    private static final float INNER_STRIP_HEIGHT_DP = 48f;
    private static final float DEFAULT_TITLE_HEIGHT_DP = 44f;
    private static final float INNER_TITLE_HEIGHT_DP = 75f;
    private static final float TITLE_TOP_CROP_DP = 20f;
    private static final int TITLE_ROW_GAP_TRIM_PX = 26;
    private static final float ACTION_BUTTON_WIDTH_DP = 41f;
    private static final int SUBSCRIBE_COLOR = 0xFFE1E1E1;
    private static final int SUBSCRIBED_COLOR = 0xFF888888;
    private static final String LITHO_VIEW_CLASS = "gee";
    private static final String WATCH_LIST_ID = "watch_list";
    private static final String DESCRIPTION_PANEL_ID = "video-description-ep-identifier";
    private static final int PENDING_MAX_FRAMES = 30;

    private static WeakReference<View> anchor = new WeakReference<>(null);
    private static WeakReference<FrameLayout> slotRef = new WeakReference<>(null);
    private static WeakReference<View> slotLithoRef = new WeakReference<>(null);
    private static WeakReference<FrameLayout> titleSlotRef = new WeakReference<>(null);
    private static WeakReference<View> titleLithoRef = new WeakReference<>(null);
    private static WeakReference<TextView> subscribeLabelRef = new WeakReference<>(null);
    private static WeakReference<ImageView> saveButtonRef = new WeakReference<>(null);
    private static WeakReference<ImageView> commentsButtonRef = new WeakReference<>(null);
    private static WeakReference<ImageView> playlistButtonRef = new WeakReference<>(null);
    private static WeakReference<View> moreButtonRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> watchListRef = new WeakReference<>(null);
    private static WeakReference<Object> activeTreeRef = new WeakReference<>(null);
    private static WeakReference<Object> activeTitleTreeRef = new WeakReference<>(null);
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
    private static int cachedTitleHeightPx;
    private static boolean playlistOpenedByUser;
    private static boolean wasPlaylistPanelOpen;
    private static long lastPlaylistAutoCloseMs;

    /** Called with the Activity decor view so the slot can attach to the root window. */
    public static void setAnchor(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        anchor = new WeakReference<>(decor);
        cachedHeightPx = dp(decor.getContext(), STRIP_HEIGHT_DP);
        if (cachedTitleHeightPx <= 0) {
            cachedTitleHeightPx = dp(decor.getContext(), DEFAULT_TITLE_HEIGHT_DP);
        }
        decor.post(BottomActionBarPatch::update);
    }

    /** Space reserved below the bottom player for the gaps, action strip, and video title rect. */
    public static int getHeight() {
        return TOP_GAP_PX + getStripHeight() + BOTTOM_GAP_PX + getTitleHeight();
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

    private static int getTitleHeight() {
        if (cachedTitleHeightPx > 0) return cachedTitleHeightPx;
        View view = anchor.get();
        if (view != null) {
            cachedTitleHeightPx = dp(view.getContext(), DEFAULT_TITLE_HEIGHT_DP);
            return cachedTitleHeightPx;
        }
        Context context = Utils.getContext();
        if (context != null) {
            cachedTitleHeightPx = dp(context, DEFAULT_TITLE_HEIGHT_DP);
            return cachedTitleHeightPx;
        }
        return 225;
    }

    /** Opens the Report menu via the hidden More actions sheet (called from top player controls). */
    public static void triggerReport() {
        FrameLayout slot = slotRef.get();
        if (slot == null) return;
        View slotLitho = slotLithoRef.get();
        if (slotLitho instanceof ViewGroup vg) {
            View moreBtn = findMoreButton(vg);
            if (moreBtn != null) {
                moreButtonRef = new WeakReference<>(moreBtn);
            }
        }
        triggerMoreSheetAction(slot, 2);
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
            int titleHeight = getTitleHeight();
            FrameLayout slot = slotRef.get();
            if (slot == null || slot.getParent() != root) {
                slot = new FrameLayout(root.getContext());
                slot.setBackgroundColor(Color.BLACK);
                slot.setClipChildren(true);
                root.addView(slot);
                slotRef = new WeakReference<>(slot);
                slotLithoRef = new WeakReference<>(null);
                subscribeLabelRef = new WeakReference<>(null);
                saveButtonRef = new WeakReference<>(null);
                commentsButtonRef = new WeakReference<>(null);
                playlistButtonRef = new WeakReference<>(null);
                attachSlotStylizer(slot);
            }

            FrameLayout titleSlot = titleSlotRef.get();
            if (titleSlot == null || titleSlot.getParent() != root) {
                titleSlot = new TitleSlotFrameLayout(root.getContext());
                titleSlot.setBackgroundColor(Color.BLACK);
                titleSlot.setClipChildren(true);
                root.addView(titleSlot);
                titleSlotRef = new WeakReference<>(titleSlot);
                titleLithoRef = new WeakReference<>(null);
                attachTitleSlotStylizer(titleSlot);
            }

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, stripHeight);
            params.topMargin = top + TOP_GAP_PX;
            slot.setLayoutParams(params);

            FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, titleHeight);
            titleParams.topMargin = top + TOP_GAP_PX + stripHeight + BOTTOM_GAP_PX;
            titleSlot.setLayoutParams(titleParams);

            boolean visible = PlayerType.getCurrent() == PlayerType.WATCH_WHILE_MAXIMIZED;
            slot.setVisibility(visible ? View.VISIBLE : View.GONE);
            titleSlot.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible) {
                if (slot.getAlpha() != 1f) slot.setAlpha(1f);
                if (titleSlot.getAlpha() != 1f) titleSlot.setAlpha(1f);
                int childCount = root.getChildCount();
                if (childCount >= 2 && root.getChildAt(childCount - 1) != titleSlot) {
                    slot.bringToFront();
                    titleSlot.bringToFront();
                }
                attachWatchListHook(root);
                scanWatchList();
            } else {
                playlistOpenedByUser = false;
                wasPlaylistPanelOpen = false;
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
        disableTopPullHandling(watchList);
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
                    enforceWatchListTopGuard(watchList);
                    scanWatchList();
                    pinFirstVideo(watchList);
                }
                return true;
            }
        });
    }

    /** Re-enforces top-pull disabling in case YouTube resets RecyclerView or layout manager state. */
    private static void enforceWatchListTopGuard(ViewGroup watchList) {
        if (watchList.getOverScrollMode() != View.OVER_SCROLL_NEVER) {
            watchList.setOverScrollMode(View.OVER_SCROLL_NEVER);
        }
        if (watchList.isNestedScrollingEnabled()) {
            watchList.setNestedScrollingEnabled(false);
        }
        clearOverScrollListeners(watchList);
    }

    /**
     * Clears {@code OverScrollLinearLayoutManager.c} (listener set) on {@code watch_list} so
     * pulling down past the top never notifies {@code FlexyBehavior.f}, even independently of
     * {@code NestedScrolling}.
     */
    private static void clearOverScrollListeners(ViewGroup watchList) {
        try {
            Field lmField = watchList.getClass().getField("l");
            Object lm = lmField.get(watchList);
            if (lm == null || !lm.getClass().getName().endsWith("OverScrollLinearLayoutManager")) {
                return;
            }
            Field listenersField = lm.getClass().getField("c");
            Object listeners = listenersField.get(lm);
            if (listeners instanceof Set<?> set && !set.isEmpty()) {
                set.clear();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Prevents pulling/overscrolling down at the very top of {@code watch_list} from triggering
     * {@code WatchPanelBehavior}/{@code WatchOverscrollBehavior}/{@code OverScrollLinearLayoutManager}
     * or pull-to-refresh, which breaks the inverted bottom-player watch layout. Normal list
     * scrolling and taps remain intact.
     */
    private static void disableTopPullHandling(ViewGroup watchList) {
        enforceWatchListTopGuard(watchList);

        for (android.view.ViewParent p = watchList.getParent(); p != null; p = p.getParent()) {
            if (p.getClass().getName().contains("SwipeRefreshLayout")
                    && p instanceof View refreshView) {
                refreshView.setEnabled(false);
            }
        }

        final int touchSlop = android.view.ViewConfiguration.get(watchList.getContext())
                .getScaledTouchSlop();
        final float[] startY = new float[1];
        final float[] lastY = new float[1];
        final boolean[] sawDown = new boolean[1];
        final boolean[] blockingDown = new boolean[1];

        watchList.setOnTouchListener((v, event) -> {
            if (!Settings.BOTTOM_PLAYER.get()
                    || PlayerType.getCurrent() != PlayerType.WATCH_WHILE_MAXIMIZED) {
                return false;
            }
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN -> {
                    sawDown[0] = true;
                    blockingDown[0] = false;
                    startY[0] = event.getRawY();
                    lastY[0] = event.getRawY();
                    if (!v.canScrollVertically(-1) && v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                case android.view.MotionEvent.ACTION_MOVE -> {
                    float rawY = event.getRawY();
                    if (!sawDown[0]) {
                        sawDown[0] = true;
                        startY[0] = rawY;
                        lastY[0] = rawY;
                        return false;
                    }
                    float dyFromStart = rawY - startY[0];
                    float dyStep = rawY - lastY[0];
                    lastY[0] = rawY;

                    if (blockingDown[0]) {
                        if (dyStep < -touchSlop) {
                            blockingDown[0] = false;
                            return false;
                        }
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                    if (isAtFirstVideo(watchList) && dyFromStart > 0 && dyStep > 0) {
                        blockingDown[0] = true;
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                }
                case android.view.MotionEvent.ACTION_UP,
                     android.view.MotionEvent.ACTION_CANCEL -> {
                    sawDown[0] = false;
                    blockingDown[0] = false;
                }
            }
            return false;
        });
    }

    /**
     * Keeps the first video card from sitting below the top edge of the list. Hidden items
     * above it leave room to scroll, so any such gap is scrolled away before it is drawn.
     */
    private static void pinFirstVideo(ViewGroup watchList) {
        int minCardHeight = dp(watchList.getContext(), 80f);
        for (int i = 0; i < watchList.getChildCount(); i++) {
            View child = watchList.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getHeight() >= minCardHeight
                    && !collapsedHeights.containsKey(child)) {
                // One pixel stays, so the zero-height title and action items remain bound.
                int top = child.getTop();
                if (top >= 0 && top != 1) watchList.scrollBy(0, top - 1);
                return;
            }
        }
    }

    /**
     * Returns true when {@code watch_list} is at the very first recommendation video card,
     * including when {@code canScrollVertically(-1)} still reports true solely because the
     * hidden {@code related_chip_cloud_container} (153px) or collapsed header items sit above it.
     */
    private static boolean isAtFirstVideo(ViewGroup watchList) {
        if (!watchList.canScrollVertically(-1)) return true;

        boolean sawTopHeader = false;
        int minCardHeight = dp(watchList.getContext(), 80f);
        int maxHeaderHeight = dp(watchList.getContext(), 20f);
        int chipCloudId = Utils.getResourceIdentifier(
                watchList.getContext(), ResourceType.ID, "related_chip_cloud_container");
        for (int i = 0; i < watchList.getChildCount(); i++) {
            View child = watchList.getChildAt(i);
            if (child.getId() == chipCloudId
                    || collapsedHeights.containsKey(child)
                    || (child.getVisibility() == View.VISIBLE && child.getHeight() <= maxHeaderHeight)) {
                sawTopHeader = true;
                continue;
            }
            if (child.getVisibility() == View.VISIBLE && child.getHeight() >= minCardHeight) {
                return sawTopHeader && child.getTop() >= -2;
            }
        }
        return false;
    }

    private static void scanWatchList() {
        if (transferring) return;
        ViewGroup watchList = watchListRef.get();
        FrameLayout slot = slotRef.get();
        FrameLayout titleSlot = titleSlotRef.get();
        if (watchList == null || slot == null || titleSlot == null) return;

        Object activeTree = activeTreeRef.get();
        Object activeTitleTree = activeTitleTreeRef.get();
        int count = watchList.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = watchList.getChildAt(i);
            if (!isLithoView(child)) continue;

            Object tree = getTree(child);
            boolean matchAction = (activeTree != null && tree == activeTree)
                    || (tree != null && isActionBarView(child));
            boolean matchTitle = !matchAction
                    && ((activeTitleTree != null && tree == activeTitleTree)
                    || (tree != null && isTitleHeaderView(child)));

            if (matchAction) {
                transferToSlot(child, tree, slot);
                collapse(child);
            } else if (matchTitle) {
                transferToTitleSlot(child, tree, titleSlot);
                collapse(child);
            } else if (tree != null) {
                // Only restore once Litho binds a different tree (keep emptied shells collapsed).
                restoreIfCollapsed(child);
            }
        }
    }

    private static void transferToTitleSlot(View listLitho, Object tree, FrameLayout titleSlot) {
        if (tree == null) return;
        View titleLitho = titleLithoRef.get();
        if (titleLitho == null || titleLitho.getParent() != titleSlot
                || titleLitho.getContext() != listLitho.getContext()) {
            titleLitho = newLithoView(listLitho, listLitho.getContext());
            if (titleLitho == null) return;
            titleSlot.removeAllViews();
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(titleSlot.getContext(), INNER_TITLE_HEIGHT_DP),
                    Gravity.TOP
            );
            titleLitho.setTranslationY(-dp(titleSlot.getContext(), TITLE_TOP_CROP_DP));
            titleSlot.addView(titleLitho, lp);
            titleLithoRef = new WeakReference<>(titleLitho);
        }

        if (getTree(titleLitho) == tree) return;

        transferring = true;
        try {
            // gee.M() detaches tree from listLitho after validating context match.
            setTree(titleLitho, tree);
            activeTitleTreeRef = new WeakReference<>(tree);
        } finally {
            transferring = false;
        }
        styleTitleSlot(titleSlot);
    }

    private static void attachTitleSlotStylizer(FrameLayout titleSlot) {
        titleSlot.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (titleSlotRef.get() != titleSlot) {
                    titleSlot.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
                if (titleSlot.getVisibility() == View.VISIBLE) {
                    styleTitleSlot(titleSlot);
                }
                return true;
            }
        });
    }

    /** Pulls the @channel / views / likes metadata row up closer to the video title. */
    private static void styleTitleSlot(FrameLayout titleSlot) {
        try {
            View titleLitho = titleLithoRef.get();
            if (!(titleLitho instanceof ViewGroup vg)) return;

            int count = vg.getChildCount();
            if (count < 2) return;

            int minTop = Integer.MAX_VALUE;
            int titleBottom = Integer.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                View child = vg.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0f) continue;
                if (child.getHeight() <= 0 || child.getBottom() <= 0) continue;
                // Identify the topmost visible row (the video title itself).
                if (child.getTop() < minTop) {
                    minTop = child.getTop();
                    titleBottom = child.getBottom();
                }
            }
            if (titleBottom == Integer.MAX_VALUE) return;

            int threshold = titleBottom - dp(titleSlot.getContext(), 4f);
            for (int i = 0; i < count; i++) {
                View child = vg.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0f) continue;
                if (child.getTop() >= threshold) {
                    float targetTy = -TITLE_ROW_GAP_TRIM_PX;
                    if (Math.abs(child.getTranslationY() - targetTy) > 0.5f) {
                        child.setTranslationY(targetTy);
                    }
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "BottomActionBarPatch styleTitleSlot failure", ex);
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
                    dp(slot.getContext(), INNER_STRIP_HEIGHT_DP),
                    Gravity.CENTER_VERTICAL
            );
            slot.addView(slotLitho, lp);
            slotLithoRef = new WeakReference<>(slotLitho);
            subscribeLabelRef = new WeakReference<>(null);
            saveButtonRef = new WeakReference<>(null);
            commentsButtonRef = new WeakReference<>(null);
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
                    hidePlaylistPill(slot);
                    enforcePlaylistDefaultClosed(slot.getRootView());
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

        ImageView commentsBtn = commentsButtonRef.get();
        if (commentsBtn == null || commentsBtn.getParent() != slot) {
            commentsBtn = CommentsBoxPatch.createStripButton(context);
            FrameLayout.LayoutParams commentsParams = new FrameLayout.LayoutParams(
                    btnWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL);
            slot.addView(commentsBtn, commentsParams);
            commentsButtonRef = new WeakReference<>(commentsBtn);
        }

        ImageView playlistBtn = playlistButtonRef.get();
        if (playlistBtn == null || playlistBtn.getParent() != slot) {
            playlistBtn = createInlineIconButton(context, "yt_outline_list_play_arrow_white_24",
                    "Playlist", v -> togglePlaylist(v.getRootView()));
            playlistBtn.setVisibility(View.GONE);
            slot.addView(playlistBtn, new FrameLayout.LayoutParams(
                    btnWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL));
            playlistButtonRef = new WeakReference<>(playlistBtn);
        }
    }

    private static View findById(View scope, String name) {
        int id = Utils.getResourceIdentifier(scope.getContext(), ResourceType.ID, name);
        return id == 0 ? null : scope.findViewById(id);
    }

    /**
     * Moves the floating "Next" playlist pill off screen. Its visibility is left alone,
     * because that still says whether a playlist is playing.
     */
    private static void hidePlaylistPill(View slot) {
        View pill = findById(slot.getRootView(), "playlist_entry_point_container");
        if (pill != null && pill.getTranslationY() != 10000f) pill.setTranslationY(10000f);
    }

    /** The open playlist panel, or null. */
    private static View findPlaylistPanel(View root) {
        View item = findById(root, "playlist_panel_video_item");
        if (item == null || !item.isShown()) return null;
        int panelId = Utils.getResourceIdentifier(root.getContext(), ResourceType.ID, "engagement_panel");
        for (android.view.ViewParent p = item.getParent(); p instanceof View view; p = p.getParent()) {
            if (view.getId() == panelId) return view;
        }
        return null;
    }

    private static void enforcePlaylistDefaultClosed(View root) {
        View panel = findPlaylistPanel(root);
        if (panel != null) {
            wasPlaylistPanelOpen = true;
            if (!playlistOpenedByUser) {
                long now = SystemClock.uptimeMillis();
                if (now - lastPlaylistAutoCloseMs > 250L) {
                    View close = findById(panel, "close_button");
                    if (close != null) {
                        lastPlaylistAutoCloseMs = now;
                        close.performClick();
                    }
                }
            }
        } else if (wasPlaylistPanelOpen) {
            wasPlaylistPanelOpen = false;
            playlistOpenedByUser = false;
        }
    }

    private static void togglePlaylist(View root) {
        View panel = findPlaylistPanel(root);
        if (panel != null) {
            playlistOpenedByUser = false;
            View close = findById(panel, "close_button");
            if (close != null) close.performClick();
        } else {
            playlistOpenedByUser = true;
            wasPlaylistPanelOpen = false;
            View entry = findById(root, "playlist_entry_point_container");
            if (entry != null) entry.performClick();
        }
    }

    /**
     * Title/metadata container that lets taps pass through to YouTube's Litho view to open the
     * description drawer, and intercepts taps when the description drawer is already open to
     * close it.
     */
    private static final class TitleSlotFrameLayout extends FrameLayout {
        private final int touchSlop;
        private float downX;
        private float downY;
        private boolean interceptingClose;

        TitleSlotFrameLayout(Context context) {
            super(context);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
                    && CommentsBoxPatch.isPanelOpen(DESCRIPTION_PANEL_ID)) {
                interceptingClose = true;
                downX = ev.getX();
                downY = ev.getY();
                return true;
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!interceptingClose) {
                return super.onTouchEvent(ev);
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    return true;
                case MotionEvent.ACTION_UP:
                    interceptingClose = false;
                    if (Math.hypot(ev.getX() - downX, ev.getY() - downY) <= touchSlop) {
                        CommentsBoxPatch.closePanelIfOpen(DESCRIPTION_PANEL_ID);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    interceptingClose = false;
                    return true;
                default:
                    return true;
            }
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
            if (v.isClickable() && subtreeSubscribeState(v) != 0) {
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

    /** Checks the view and its descendants (multi-collaborator buttons put "Subscribe" on a child). */
    private static int subtreeSubscribeState(View root) {
        int self = subscribeState(root);
        if (self != 0) return self;
        if (!(root instanceof ViewGroup vg)) return 0;
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        for (int i = 0; i < vg.getChildCount(); i++) {
            stack.push(vg.getChildAt(i));
        }
        while (!stack.isEmpty()) {
            View v = stack.pop();
            int state = subscribeState(v);
            if (state != 0) return state;
            if (v instanceof ViewGroup childGroup) {
                for (int i = 0; i < childGroup.getChildCount(); i++) {
                    stack.push(childGroup.getChildAt(i));
                }
            }
        }
        return 0;
    }

    /** Returns -1 for "Subscribe", +1 for "Subscribed", 0 if not a subscribe button. */
    private static int subscribeState(View v) {
        int state = subscribeStateText(v.getContentDescription());
        if (state != 0) return state;
        // Litho sometimes exposes "Subscribe" only via AccessibilityNodeInfo (e.g. multi-collab videos).
        if (v.getClass().getName().endsWith("ComponentHost")) {
            try {
                AccessibilityNodeInfo info = v.createAccessibilityNodeInfo();
                if (info != null) {
                    state = subscribeStateText(info.getContentDescription());
                    if (state != 0) return state;
                    return subscribeStateText(info.getText());
                }
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static int subscribeStateText(CharSequence desc) {
        if (desc == null || desc.length() == 0) return 0;
        String lower = desc.toString().toLowerCase();
        if (lower.contains("subscribers")) return 0;
        if (lower.contains("unsubscribe")
                || lower.contains("subscribed")
                || lower.startsWith("current setting")
                || lower.startsWith("manage subscription")
                || lower.contains("personalised notification")
                || lower.contains("personalized notification")) {
            return 1;
        }
        if (lower.contains("subscribe")
                || lower.startsWith("subscri")) {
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

        int state = subtreeSubscribeState(subscribeBtn);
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
                    if (subtreeSubscribeState(btn) > 0) {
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
                        || lower.equals("more actions")
                        // YouTube's own comments button duplicates ours.
                        || lower.equals("view comments")
                        || lower.startsWith("download")) {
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
        ImageView commentsBtn = commentsButtonRef.get();
        if (saveBtn != null) saveBtn.setVisibility(hasMore ? View.VISIBLE : View.GONE);
        // Always keep the comments icon visible on the strip (white or muted disabled color).
        if (commentsBtn != null) commentsBtn.setVisibility(View.VISIBLE);

        // First mark hidden vs visible and locate Share & Like slots.
        boolean[] hidden = new boolean[count];
        int shareIdx = -1;
        int likeIdx = -1;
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
                if (shareIdx < 0 && subtreeContainsDesc(child, "share", true)) {
                    shareIdx = i;
                } else if (likeIdx < 0 && subtreeContainsDesc(child, "like this video", false)) {
                    likeIdx = i;
                }
            }
        }

        // Pack right-to-left: [Like] [Comments] [Download/other...] [Save] [Share]
        // (swaps Comments and Share compared to the old [Like] [Share] [Download] [Save] [Comments]).
        int btnWidth = dp(slot.getContext(), ACTION_BUTTON_WIDTH_DP);
        int slotWidth = slot.getWidth();
        int[] slotLoc = new int[2];
        int[] rowLoc = new int[2];
        slot.getLocationInWindow(slotLoc);
        actionRow.getLocationInWindow(rowLoc);
        int rowRightInSlot = (rowLoc[0] - slotLoc[0]) + rowRight;

        int cursorRight = rowRight;
        if (shareIdx >= 0) {
            View shareChild = actionRow.getChildAt(shareIdx);
            int w = shareChild.getWidth();
            if (w > 0) {
                setTranslationX(shareChild, (cursorRight - w) - shareChild.getLeft());
                cursorRight -= w;
            }
        }
        if (saveBtn != null && hasMore) {
            int saveRightMargin = Math.max(0, (slotWidth - rowRightInSlot) + (rowRight - cursorRight));
            setRightMargin(saveBtn, saveRightMargin);
            cursorRight -= btnWidth;
        }
        for (int i = count - 1; i >= 0; i--) {
            if (hidden[i] || i == shareIdx || i == likeIdx) continue;
            View child = actionRow.getChildAt(i);
            int w = child.getWidth();
            if (w <= 0) continue;
            setTranslationX(child, (cursorRight - w) - child.getLeft());
            cursorRight -= w;
        }
        if (commentsBtn != null) {
            int commentsRightMargin = Math.max(0, (slotWidth - rowRightInSlot) + (rowRight - cursorRight));
            setRightMargin(commentsBtn, commentsRightMargin);
            cursorRight -= btnWidth;
        }
        if (likeIdx >= 0) {
            View likeChild = actionRow.getChildAt(likeIdx);
            int w = likeChild.getWidth();
            if (w > 0) {
                setTranslationX(likeChild, (cursorRight - w) - likeChild.getLeft());
                cursorRight -= w;
            }
        }
        ImageView playlistBtn = playlistButtonRef.get();
        if (playlistBtn != null) {
            View root = slot.getRootView();
            View bar = findById(root, "playlist_entry_point_bar");
            boolean playlist = (bar != null && bar.getHeight() > 0 && bar.isShown())
                    || findPlaylistPanel(root) != null;
            int visibility = playlist ? View.VISIBLE : View.GONE;
            if (playlistBtn.getVisibility() != visibility) playlistBtn.setVisibility(visibility);
            setRightMargin(playlistBtn,
                    Math.max(0, (slotWidth - rowRightInSlot) + (rowRight - cursorRight)));
        }
    }

    private static void setTranslationX(View view, float targetTx) {
        if (Math.abs(view.getTranslationX() - targetTx) > 0.5f) {
            view.setTranslationX(targetTx);
        }
    }

    private static void setRightMargin(View view, int rightMargin) {
        if (view.getLayoutParams() instanceof FrameLayout.LayoutParams lp
                && lp.rightMargin != rightMargin) {
            lp.rightMargin = rightMargin;
            view.setLayoutParams(lp);
        }
    }

    private static boolean subtreeContainsDesc(View root, String target, boolean exact) {
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            CharSequence desc = v.getContentDescription();
            if (desc != null && desc.length() > 0) {
                String lower = desc.toString().toLowerCase();
                if (exact ? lower.equals(target) : lower.contains(target)) {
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
     * Identifies the watch-page channel/action strip item in {@code watch_list}.
     * Matches either (Like + Dislike/Share) — which handles multi-collaborator videos whose
     * subscribe button wording/layout differs — or (Subscribe + any video action).
     */
    private static boolean isActionBarView(View root) {
        boolean hasSubscribe = false;
        boolean hasLike = false;
        boolean hasDislike = false;
        boolean hasShare = false;

        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (!hasSubscribe && subscribeState(v) != 0) {
                hasSubscribe = true;
            }
            CharSequence desc = v.getContentDescription();
            if (desc != null && desc.length() > 0) {
                String lower = desc.toString().toLowerCase();
                if (!hasLike && lower.contains("like this video")) {
                    hasLike = true;
                } else if (!hasDislike && (lower.equals("dislike this video")
                        || lower.equals("remove dislike"))) {
                    hasDislike = true;
                } else if (!hasShare && lower.equals("share")) {
                    hasShare = true;
                }
            }
            if ((hasLike && (hasDislike || hasShare))
                    || (hasSubscribe && (hasLike || hasDislike || hasShare))) {
                return true;
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    stack.push(vg.getChildAt(i));
                }
            }
        }
        return false;
    }

    /**
     * Identifies the watch-page video title/channel/views header row in {@code watch_list}.
     * Matches compact rows (<= 180dp) carrying view/like/more metadata without recommendation
     * card markers ("action menu", "go to channel", middle-dot separator) or action-strip buttons.
     */
    private static boolean isTitleHeaderView(View root) {
        int height = root.getHeight();
        if (height > dp(root.getContext(), 180f)) return false;

        boolean hasMetadata = false;
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (v.getContentDescription() != null) {
                String lower = v.getContentDescription().toString().toLowerCase();
                if (isDisallowedTitleMarker(lower)) return false;
                if (isTitleMetadataMarker(lower)) hasMetadata = true;
            }
            if (v instanceof TextView tv && tv.getText() != null) {
                String lower = tv.getText().toString().toLowerCase();
                if (isDisallowedTitleMarker(lower)) return false;
                if (isTitleMetadataMarker(lower)) hasMetadata = true;
            }
            if (v.getClass().getName().endsWith("ComponentHost")) {
                try {
                    AccessibilityNodeInfo info = v.createAccessibilityNodeInfo();
                    if (info != null) {
                        if (info.getContentDescription() != null) {
                            String lower = info.getContentDescription().toString().toLowerCase();
                            if (isDisallowedTitleMarker(lower)) return false;
                            if (isTitleMetadataMarker(lower)) hasMetadata = true;
                        }
                        if (info.getText() != null) {
                            String lower = info.getText().toString().toLowerCase();
                            if (isDisallowedTitleMarker(lower)) return false;
                            if (isTitleMetadataMarker(lower)) hasMetadata = true;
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
        return hasMetadata;
    }

    private static boolean isDisallowedTitleMarker(String lower) {
        return lower.equals("action menu")
                || lower.startsWith("go to channel")
                || lower.contains("like this video")
                || lower.equals("dislike this video")
                || lower.equals("remove dislike")
                || lower.contains(" · ");
    }

    private static boolean isTitleMetadataMarker(String lower) {
        return lower.contains(" views")
                || lower.contains(" watching")
                || lower.contains(" likes")
                || lower.endsWith(" more");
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
