package app.revanced.extension.youtube.patches;

import android.view.View;
import android.view.ViewGroup;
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
                        ViewGroup.LayoutParams lp = view.getLayoutParams();
                        if (lp != null && lp.height != 0) {
                            lp.height = 0;
                            view.setLayoutParams(lp);
                        }
                        if (view.getHeight() > 0) {
                            if (view.getVisibility() != View.INVISIBLE) {
                                // Keep INVISIBLE for one layout pass so layout listeners (e.g.
                                // Lipu / watch container sizing) receive height 0. View.GONE skips
                                // layout and leaves the stale 144px height behind.
                                view.setVisibility(View.INVISIBLE);
                                view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                                    @Override
                                    public void onLayoutChange(View v, int l, int t, int r, int b,
                                                               int ol, int ot, int or, int ob) {
                                        if (b - t == 0) {
                                            v.removeOnLayoutChangeListener(this);
                                            v.setVisibility(View.GONE);
                                        }
                                    }
                                });
                            }
                        } else {
                            view.setVisibility(View.GONE);
                        }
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
