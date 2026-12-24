package app.revanced.extension.youtube.patches.litho;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.patches.litho.Filter;
import app.revanced.extension.shared.patches.litho.FilterGroup.StringFilterGroup;
import app.revanced.extension.youtube.patches.CommentsBoxPatch;
import app.revanced.extension.youtube.settings.Settings;
import app.revanced.extension.youtube.shared.EngagementPanel;
import app.revanced.extension.youtube.shared.PlayerType;

/**
 * Strict allowlist filter for the watch-page recommendation list.
 * <p>
 * When the portrait watch player is maximized, every top-level {@code CellType|} Litho item
 * must be either an explicitly allowed regular video card (verified via its protobuf buffer
 * to exclude Shorts, playlists, mixes, podcasts, and storefront/movie cards) or explicitly
 * allowed watch-page UI chrome (metadata, action bar, comments, description, playlist panel).
 * Everything else — community posts, image polls ({@code options_post_root}), quizzes,
 * Shorts shelves, horizontal shelves, ads, promos, banners, and any future unknown card type
 * — is dropped unconditionally.
 */
@SuppressWarnings("unused")
public final class WatchVideoOnlyFilter extends Filter {
    private static final Set<String> ALLOWED_VIDEO_CARDS = Set.of(
            "video_lockup_with_attachment",
            "related_video_with_context",
            "compact_video",
            "video_with_context"
    );

    private static final Set<String> ALLOWED_CHROME_EXACT = Set.of(
            "video_metadata",
            "video_metadata_carousel",
            "compactify_video_action_bar",
            "video_action_bar",
            "scrollable_action_bar",
            "compact_channel_bar",
            "video_owner",
            "subscribe_button",
            "spacing_cell",
            "cell_divider",
            "quick_actions",
            "empty_state",
            "spinner",
            "loading_spinner"
    );

    private static final String[] ALLOWED_CHROME_PREFIXES = {
            "comment",
            "comments_",
            "channel_guidelines",
            "sponsorships_comments",
            "community_guidelines",
            "super_thanks",
            "slim_video_",
            "video_description",
            "structured_description",
            "expandable_metadata",
            "cell_expandable_metadata",
            "cell_description",
            "description_",
            "playlist_panel",
            "watch_playlist",
            "playlist_video",
            "playlist_header",
            "playlist_section",
            "transcript_",
            "chapters_",
            "macro_markers",
            "infocards_",
            "video_attributes",
            "media_lockup",
            "how_this_was_made",
            "course_progress",
            "hype_points",
            "engagement_panel",
            "player_overlay",
            "lock_mode_",
            "seek_edu_",
            "timely_actions_",
            "live_chat",
            "message_renderer",
            "error_"
    };

    private static final byte[] WATCH_URL_BYTES =
            "youtube.com/watch?v=".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] VI_BYTES =
            "/vi/".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] VI_WEBP_BYTES =
            "/vi_webp/".getBytes(StandardCharsets.US_ASCII);

    private static final byte[] ENGAGEMENT_PANEL_CHIP_BAR_MARKER =
            "EiZXQVRDSF9FTkdBR0VNRU5UX1BBTkVMX0ZJTFRFUl9DSElQX0JBUi"
                    .getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ENGAGEMENT_PANEL_CHIPS_ENTITY_MARKER =
            "engagement_panel_chips_bar_entity_id"
                    .getBytes(StandardCharsets.US_ASCII);

    private static final byte[][] DISALLOWED_VIDEO_BUFFER_MARKERS = {
            "/frame0.jpg".getBytes(StandardCharsets.US_ASCII),
            "/shorts/".getBytes(StandardCharsets.US_ASCII),
            "youtube.com/playlist?list=".getBytes(StandardCharsets.US_ASCII),
            "&list=".getBytes(StandardCharsets.US_ASCII),
            "FEstorefront".getBytes(StandardCharsets.US_ASCII)
    };

    public WatchVideoOnlyFilter() {
        addPathCallbacks(new StringFilterGroup(null, "CellType|"));
    }

    @Override
    public boolean isFiltered(String identifier, String accessibility, String path, byte[] buffer,
                              StringFilterGroup matchedGroup, FilterContentType contentType, int contentIndex) {
        // The comments card moves below the bottom player, so it is dropped from the list.
        if (extractBaseTemplateName(identifier).equals("video_metadata_carousel")
                && CommentsBoxPatch.onCarousel(buffer)) {
            return true;
        }
        if (!Settings.WATCH_VIDEO_ONLY.get()) return false;
        if (PlayerType.getCurrent() != PlayerType.WATCH_WHILE_MAXIMIZED) return false;
        if (EngagementPanel.isDescription()) return false;

        try {
            String baseName = extractBaseTemplateName(identifier);
            if (baseName.isEmpty()) return false;

            if (ALLOWED_VIDEO_CARDS.contains(baseName)) {
                return !isAllowedVideoBuffer(buffer);
            }

            if (baseName.equals("chip_bar")) {
                // Allow engagement-panel sort/tab chips (e.g. Comments Top/Newest, Transcript)
                // even when pre-rendered before the panel opens; block feed filter chip bars.
                if (isEngagementPanelChipBar(buffer)) {
                    return false;
                }
                return Settings.HIDE_FILTER_BAR_FEED_IN_RELATED_VIDEOS.get();
            }

            if (isAllowedChrome(baseName)) {
                return false;
            }

            // Not an explicitly allowed video card or watch-page chrome: drop it.
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "WatchVideoOnlyFilter failure", ex);
            return false;
        }
    }

    private static String extractBaseTemplateName(String identifier) {
        if (identifier == null || identifier.isEmpty()) return "";
        int end = identifier.indexOf('|');
        String name = end >= 0 ? identifier.substring(0, end) : identifier;
        int eml = name.indexOf(".e");
        if (eml > 0) {
            name = name.substring(0, eml);
        }
        return name;
    }

    private static boolean isAllowedChrome(String baseName) {
        if (ALLOWED_CHROME_EXACT.contains(baseName)) return true;
        for (String prefix : ALLOWED_CHROME_PREFIXES) {
            if (baseName.startsWith(prefix)) return true;
        }
        return false;
    }

    private static boolean isAllowedVideoBuffer(byte[] buffer) {
        if (buffer == null || buffer.length == 0) {
            // Avoid dropping real video cards if buffer lookup raced.
            return true;
        }

        for (byte[] marker : DISALLOWED_VIDEO_BUFFER_MARKERS) {
            if (containsBytes(buffer, marker)) return false;
        }

        return containsBytes(buffer, WATCH_URL_BYTES)
                || containsBytes(buffer, VI_BYTES)
                || containsBytes(buffer, VI_WEBP_BYTES);
    }

    public static boolean isEngagementPanelChipBar(byte[] buffer) {
        return buffer != null
                && (containsBytes(buffer, ENGAGEMENT_PANEL_CHIP_BAR_MARKER)
                || containsBytes(buffer, ENGAGEMENT_PANEL_CHIPS_ENTITY_MARKER));
    }

    private static boolean containsBytes(byte[] haystack, byte[] needle) {
        int limit = haystack.length - needle.length;
        outer:
        for (int i = 0; i <= limit; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }
}
