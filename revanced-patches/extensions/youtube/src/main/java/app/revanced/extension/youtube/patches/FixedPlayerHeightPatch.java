package app.revanced.extension.youtube.patches;

import java.lang.reflect.Field;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.youtube.settings.Settings;

/**
 * Locks the portrait watch-page Flexy player to a fixed 16:9 aspect ratio so vertical, square,
 * and ultrawide videos never resize the player height.
 */
@SuppressWarnings("unused")
public class FixedPlayerHeightPatch {
    private static final float ASPECT_16_9 = 16f / 9f;

    private static Field minAspectField;
    private static Field maxAspectField;
    private static boolean fieldsResolved;

    /**
     * Injection point at the start of {@code ond.L(float, boolean)}.
     */
    public static float overrideAspectRatio(float original) {
        if (!Settings.FIXED_PLAYER_HEIGHT.get()) return original;
        if (original <= 0f) return original;
        return ASPECT_16_9;
    }

    /**
     * Injection point at the end of {@code ond.Z()}.
     * Keeps Flexy's min ({@code W}) and max ({@code X}) aspect ratios locked to 16:9 so neither
     * video constraints nor scroll-shrinking can change the player height.
     */
    public static void lockFlexyBounds(Object flexy) {
        try {
            if (!Settings.FIXED_PLAYER_HEIGHT.get()) return;
            if (!fieldsResolved) {
                Class<?> clazz = flexy.getClass();
                minAspectField = clazz.getDeclaredField("W");
                maxAspectField = clazz.getDeclaredField("X");
                minAspectField.setAccessible(true);
                maxAspectField.setAccessible(true);
                fieldsResolved = true;
            }
            minAspectField.setFloat(flexy, ASPECT_16_9);
            maxAspectField.setFloat(flexy, ASPECT_16_9);
        } catch (Exception ex) {
            Logger.printException(() -> "lockFlexyBounds failure", ex);
        }
    }
}
