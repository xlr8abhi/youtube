package app.revanced.extension.youtube.videoplayer;

import android.graphics.Color;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.patches.ClipRecordPatch;

@SuppressWarnings("unused")
public class ClipRecordButton {
    private static final int RECORDING_TINT = 0xFFFF0033;
    @Nullable
    private static PlayerControlButton instance;
    private static WeakReference<ImageView> buttonViewRef = new WeakReference<>(null);

    /**
     * Injection point.
     */
    public static void initializeButton(View controlsView) {
        try {
            ClipRecordPatch.setRootView(controlsView.getRootView());
            View rawBtn = Utils.getChildViewByResourceName(controlsView, "revanced_clip_record_button");
            if (rawBtn instanceof ImageView iv) {
                buttonViewRef = new WeakReference<>(iv);
            }
            instance = new PlayerControlButton(
                    controlsView,
                    "revanced_clip_record_button",
                    null,
                    () -> true,
                    ClipRecordPatch::toggleRecording,
                    null
            );
            refreshTint();
        } catch (Exception ex) {
            Logger.printException(() -> "ClipRecordButton initializeButton failure", ex);
        }
    }

    public static void refreshTint() {
        ImageView iv = buttonViewRef.get();
        if (iv == null) return;
        iv.setColorFilter(ClipRecordPatch.isRecording() ? RECORDING_TINT : Color.WHITE);
    }

    /**
     * Injection point.
     */
    public static void setVisibilityNegatedImmediate() {
        if (instance != null) instance.setVisibilityNegatedImmediate();
    }

    /**
     * Injection point.
     */
    public static void setVisibilityImmediate(boolean visible) {
        if (instance != null) instance.setVisibilityImmediate(visible);
    }

    /**
     * Injection point.
     */
    public static void setVisibility(boolean visible, boolean animated) {
        if (instance != null) instance.setVisibility(visible, animated);
    }
}
