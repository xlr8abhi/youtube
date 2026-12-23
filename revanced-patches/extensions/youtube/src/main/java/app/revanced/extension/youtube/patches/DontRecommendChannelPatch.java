package app.revanced.extension.youtube.patches;

import android.content.Context;
import android.graphics.drawable.Drawable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.patches.litho.BlockedChannelsFilter;
import app.revanced.extension.youtube.settings.Settings;

/**
 * Adds a client-side "Don't recommend channel" entry to YouTube's video 3-dot bottom sheet
 * ({@code anqd}). When tapped, persists the channel ID to {@link Settings#BLOCKED_CHANNEL_IDS}
 * so {@link BlockedChannelsFilter} hides all videos from that channel across recommendations,
 * Home, Search, and Subscriptions.
 */
@SuppressWarnings("unused")
public class DontRecommendChannelPatch {
    private static final String MENU_ITEM_TITLE = "Don't recommend channel";
    private static final Map<Object, String> ITEM_TO_CHANNEL =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static boolean resolved;
    private static Field menuRendererField;
    private static Field menuItemsField;
    private static Field itemTitleField;
    private static Field itemIconField;
    private static Field itemRunnableField;
    private static Constructor<?> menuItemCtor;
    private static Method toByteArrayMethod;
    private static Method dismissMethod;

    /**
     * Injection point in {@code anqd.be()}, after the menu item list ({@code anqd.ak}) is built.
     */
    @SuppressWarnings("unchecked")
    public static void maybeAddMenuItem(Object fragment) {
        try {
            if (!Settings.DONT_RECOMMEND_CHANNEL.get()) return;
            if (fragment == null) return;
            if (!resolveFields(fragment)) return;

            Object menuRenderer = menuRendererField.get(fragment);
            Object itemsObj = menuItemsField.get(fragment);
            if (menuRenderer == null || !(itemsObj instanceof List<?> rawList)) return;
            List<Object> items = (List<Object>) rawList;

            // Avoid duplicate if the server already supplied "Don't recommend channel".
            int insertIndex = items.size();
            for (int i = 0; i < items.size(); i++) {
                Object existing = items.get(i);
                if (existing == null) continue;
                Object titleObj = itemTitleField.get(existing);
                String title = titleObj != null ? titleObj.toString().toLowerCase() : "";
                if (title.contains("don't recommend")) {
                    return;
                }
                if (title.equals("not interested")) {
                    insertIndex = i + 1;
                } else if (title.equals("report") && insertIndex == items.size()) {
                    insertIndex = i;
                }
            }

            byte[] menuBytes = (byte[]) toByteArrayMethod.invoke(menuRenderer);
            String channelId = BlockedChannelsFilter.findChannelForMenuBytes(menuBytes);
            if (channelId == null || BlockedChannelsFilter.isChannelBlocked(channelId)) return;

            Object newItem = menuItemCtor.newInstance(MENU_ITEM_TITLE);

            Context context = Utils.getContext();
            if (context != null) {
                int iconId = Utils.getResourceIdentifier(
                        context, ResourceType.DRAWABLE, "yt_outline_person_minus_black_24");
                if (iconId != 0) {
                    Drawable icon = context.getDrawable(iconId);
                    if (icon != null) {
                        icon = icon.mutate();
                        icon.setTint(Utils.getAppForegroundColor());
                        itemIconField.set(newItem, icon);
                    }
                }
            }

            itemRunnableField.set(newItem, (Runnable) () -> handleBlock(fragment, channelId));
            ITEM_TO_CHANNEL.put(newItem, channelId);

            items.add(insertIndex, newItem);
        } catch (Exception ex) {
            Logger.printException(() -> "DontRecommendChannelPatch maybeAddMenuItem failure", ex);
        }
    }

    /**
     * Injection point at the start of {@code anqd.aS(wub)}.
     *
     * @return {@code true} if the click was handled by this patch.
     */
    public static boolean handleMenuClick(Object fragment, Object menuItem) {
        if (menuItem == null) return false;
        String channelId = ITEM_TO_CHANNEL.remove(menuItem);
        if (channelId == null) return false;

        handleBlock(fragment, channelId);
        return true;
    }

    private static void handleBlock(Object fragment, String channelId) {
        try {
            BlockedChannelsFilter.blockChannel(channelId);
            Utils.showToastShort("Won't recommend this channel");
            if (fragment != null && dismissMethod != null) {
                dismissMethod.invoke(fragment);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "DontRecommendChannelPatch handleBlock failure", ex);
        }
    }

    private static synchronized boolean resolveFields(Object fragment) {
        if (resolved) return true;
        try {
            Class<?> fragClass = fragment.getClass();
            menuRendererField = fragClass.getDeclaredField("aj");
            menuRendererField.setAccessible(true);

            menuItemsField = fragClass.getDeclaredField("ak");
            menuItemsField.setAccessible(true);

            Class<?> menuItemClass = Class.forName("anpw");
            menuItemCtor = menuItemClass.getDeclaredConstructor(String.class);
            menuItemCtor.setAccessible(true);

            itemRunnableField = menuItemClass.getDeclaredField("j");
            itemRunnableField.setAccessible(true);

            Class<?> baseItemClass = menuItemClass.getSuperclass(); // wuc
            itemTitleField = baseItemClass.getDeclaredField("c");
            itemTitleField.setAccessible(true);
            itemIconField = baseItemClass.getDeclaredField("e");
            itemIconField.setAccessible(true);

            Class<?> messageLiteClass = Class.forName("com.google.protobuf.MessageLite");
            toByteArrayMethod = messageLiteClass.getMethod("toByteArray");

            dismissMethod = fragClass.getMethod("bn");

            resolved = true;
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "DontRecommendChannelPatch resolveFields failure", ex);
            return false;
        }
    }
}
