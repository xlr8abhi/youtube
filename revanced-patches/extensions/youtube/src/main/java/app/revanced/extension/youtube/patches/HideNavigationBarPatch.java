package app.revanced.extension.youtube.patches;

import android.view.View;
import android.view.ViewParent;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.settings.Settings;

/**
 * Custom: hides the whole bottom navigation bar (`bottom_bar_container` > `pivot_bar`),
 * everywhere. Called from {@link NavigationBarPatch#navigationTabCreated}.
 */
@SuppressWarnings("unused")
public class HideNavigationBarPatch {
    private static final String BAR_ID_NAME = "bottom_bar_container";

    public static void hideBar(View tabView) {
        try {
            if (!Settings.HIDE_NAVIGATION_BAR.get()) return;

            // The tab may not be attached yet, so look for the bar once it is.
            tabView.post(() -> {
                final int barId = Utils.getResourceIdentifier(ResourceType.ID, BAR_ID_NAME);
                ViewParent parent = tabView.getParent();
                while (parent instanceof View) {
                    View view = (View) parent;
                    if (view.getId() == barId) {
                        view.setVisibility(View.GONE);
                        return;
                    }
                    parent = view.getParent();
                }
            });
        } catch (Exception ex) {
            Logger.printException(() -> "hideBar failure", ex);
        }
    }
}
