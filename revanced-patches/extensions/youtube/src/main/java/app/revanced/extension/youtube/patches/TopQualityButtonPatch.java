package app.revanced.extension.youtube.patches;

import static app.revanced.extension.youtube.patches.VideoInformation.AUTOMATIC_VIDEO_QUALITY_VALUE;
import static app.revanced.extension.youtube.patches.VideoInformation.isPremiumVideoQuality;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.UnderlineSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.patches.VideoInformation.VideoQualityInterface;
import app.revanced.extension.youtube.patches.playback.quality.RememberVideoQualityPatch;
import app.revanced.extension.youtube.settings.Settings;
import app.revanced.extension.youtube.videoplayer.VideoQualityDialogButton;
import kotlin.Unit;

/**
 * Adds a direct video quality badge button (e.g. "720p", "1080p") in the top player control strip,
 * immediately to the left of the CC and Settings buttons: [ \/  ::filler  [720p]  CC  Setting ].
 */
@SuppressWarnings("unused")
public class TopQualityButtonPatch {
    private static final String BUTTON_TAG = "revanced_top_quality_button";
    private static final String COMMENTS_BUTTON_TAG = "revanced_top_comments_button";
    private static WeakReference<TextView> labelRef = new WeakReference<>(null);
    private static boolean observerRegistered;
    private static boolean reordering;

    /**
     * Injection point from {@code initializeTopControl}.
     */
    public static void initialize(View controlsView) {
        try {
            boolean showQuality = Settings.TOP_QUALITY_BUTTON.get();
            boolean showComments = Settings.BOTTOM_PLAYER.get();
            if (!showQuality && !showComments) return;
            if (controlsView == null) return;

            int containerId = Utils.getResourceIdentifier(
                    controlsView.getContext(), ResourceType.ID, "player_additional_view_container");
            if (containerId == 0) {
                Logger.printException(() -> "player_additional_view_container id not found");
                return;
            }

            View view = controlsView.findViewById(containerId);
            if (!(view instanceof ViewGroup container)) {
                Logger.printDebug(() -> "player_additional_view_container not found in top controls");
                return;
            }

            Context context = container.getContext();
            View commentsButton = container.findViewWithTag(COMMENTS_BUTTON_TAG);
            if (showComments && commentsButton == null) {
                commentsButton = CommentsBoxPatch.createOverlayButton(context);
                commentsButton.setTag(COMMENTS_BUTTON_TAG);
                container.addView(commentsButton, 0);
            }

            View qualityButton = container.findViewWithTag(BUTTON_TAG);
            if (showQuality && qualityButton == null) {
                qualityButton = createQualityButton(context);
                int index = commentsButton != null ? 1 : 0;
                container.addView(qualityButton, Math.min(index, container.getChildCount()));
            }

            final View finalComments = commentsButton;
            final View finalQuality = qualityButton;
            // Keep [comments, quality, CC, Settings] order if YouTube inserts views at index 0.
            container.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    if (reordering || child == finalComments || child == finalQuality) return;
                    reordering = true;
                    try {
                        int idx = 0;
                        if (finalComments != null && finalComments.getParent() == container) {
                            if (container.indexOfChild(finalComments) != idx) {
                                container.removeView(finalComments);
                                container.addView(finalComments, idx);
                            }
                            idx++;
                        }
                        if (finalQuality != null && finalQuality.getParent() == container) {
                            if (container.indexOfChild(finalQuality) != idx) {
                                container.removeView(finalQuality);
                                container.addView(finalQuality, idx);
                            }
                        }
                    } finally {
                        reordering = false;
                    }
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {
                }
            });

            if (showQuality) {
                if (!observerRegistered) {
                    observerRegistered = true;
                    VideoInformation.onQualityChange.addObserver((@Nullable VideoQualityInterface quality) -> {
                        updateLabel(quality);
                        return Unit.INSTANCE;
                    });
                }
                updateLabel(VideoInformation.getCurrentQuality());
            }
        } catch (Exception ex) {
            Logger.printException(() -> "TopQualityButtonPatch initialize failure", ex);
        }
    }

    private static FrameLayout createQualityButton(Context context) {
        FrameLayout wrapper = new FrameLayout(context);
        wrapper.setTag(BUTTON_TAG);
        wrapper.setContentDescription("Video quality");
        wrapper.setClickable(true);
        wrapper.setFocusable(true);

        int sizePx = dp(context, 48);
        LinearLayout.LayoutParams wrapperParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                sizePx
        );
        wrapperParams.gravity = Gravity.CENTER_VERTICAL;
        wrapper.setLayoutParams(wrapperParams);
        wrapper.setMinimumWidth(sizePx);
        wrapper.setPadding(dp(context, 4), 0, dp(context, 4), 0);

        TypedValue outValue = new TypedValue();
        if (context.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
            wrapper.setBackgroundResource(outValue.resourceId);
        }

        TextView label = new TextView(context);
        label.setTextColor(Color.WHITE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setSingleLine(true);
        label.setIncludeFontPadding(false);
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(context, 6), dp(context, 3), dp(context, 6), dp(context, 3));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x33000000);
        bg.setStroke(Math.max(1, dp(context, 1)), 0xCCFFFFFF);
        bg.setCornerRadius(dp(context, 4));
        label.setBackground(bg);

        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        wrapper.addView(label, labelParams);

        wrapper.setOnClickListener(v -> {
            try {
                VideoQualityDialogButton.showVideoQualityDialog(v.getContext());
            } catch (Exception ex) {
                Logger.printException(() -> "Top quality button click failure", ex);
            }
        });

        wrapper.setOnLongClickListener(v -> {
            try {
                VideoQualityInterface[] qualities = VideoInformation.getCurrentQualities();
                if (qualities == null) return true;
                int defaultResolution = RememberVideoQualityPatch.getDefaultQualityResolution();
                for (VideoQualityInterface quality : qualities) {
                    int resolution = quality.patch_getResolution();
                    if (resolution != AUTOMATIC_VIDEO_QUALITY_VALUE && resolution <= defaultResolution) {
                        VideoInformation.changeQuality(quality);
                        return true;
                    }
                }
                VideoQualityDialogButton.showVideoQualityDialog(v.getContext());
                return true;
            } catch (Exception ex) {
                Logger.printException(() -> "Top quality button long-click failure", ex);
                return false;
            }
        });

        labelRef = new WeakReference<>(label);
        return wrapper;
    }

    private static void updateLabel(@Nullable VideoQualityInterface quality) {
        try {
            Utils.runOnMainThreadNowOrLater(() -> {
                TextView label = labelRef.get();
                if (label == null) return;

                int resolution = quality == null
                        ? AUTOMATIC_VIDEO_QUALITY_VALUE
                        : quality.patch_getResolution();

                String text;
                if (resolution > 0) {
                    text = resolution + "p";
                } else {
                    text = "Auto";
                }

                if (quality != null && resolution > 0 && isPremiumVideoQuality(quality)) {
                    SpannableString spannable = new SpannableString(text);
                    spannable.setSpan(new UnderlineSpan(), 0, text.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    label.setText(spannable);
                } else {
                    label.setText(text);
                }
            });
        } catch (Exception ex) {
            Logger.printException(() -> "Top quality button updateLabel failure", ex);
        }
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
