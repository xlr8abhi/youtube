package app.revanced.extension.youtube.patches;

import android.app.Activity;
import android.content.pm.ActivityInfo;

import app.revanced.extension.youtube.settings.Settings;

/**
 * Keeps the app in portrait when the device is rotated. Explicit landscape requests,
 * such as the fullscreen button, are left as they are.
 */
@SuppressWarnings("unused")
public class LockPortraitPatch {

    /** Injection point. */
    public static void onCreate(Activity activity) {
        if (Settings.LOCK_PORTRAIT.get()) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
    }

    /** Injection point. Replaces {@link Activity#setRequestedOrientation(int)}. */
    public static void setRequestedOrientation(Activity activity, int orientation) {
        if (Settings.LOCK_PORTRAIT.get() && followsDevice(orientation)) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        }
        activity.setRequestedOrientation(orientation);
    }

    private static boolean followsDevice(int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                || orientation == ActivityInfo.SCREEN_ORIENTATION_USER
                || orientation == ActivityInfo.SCREEN_ORIENTATION_BEHIND
                || orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR
                || orientation == ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                || orientation == ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
    }
}
