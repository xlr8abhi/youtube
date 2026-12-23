package app.revanced.extension.youtube.patches.litho;

import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.StringTrieSearch;
import app.revanced.extension.shared.patches.litho.Filter;
import app.revanced.extension.shared.patches.litho.FilterGroup.StringFilterGroup;
import app.revanced.extension.youtube.settings.Settings;

/**
 * Tracks {@code videoId -> channelId} from rendered video cards and filters out any card
 * belonging to a channel in {@link Settings#BLOCKED_CHANNEL_IDS}.
 */
@SuppressWarnings("unused")
public final class BlockedChannelsFilter extends Filter {
    private static final int VIDEO_ID_LENGTH = 11;
    private static final int CHANNEL_ID_LENGTH = 24;
    private static final byte[] VI_PREFIX = "/vi/".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] VI_WEBP_PREFIX = "/vi_webp/".getBytes(StandardCharsets.US_ASCII);

    private static final int MAX_CACHE_SIZE = 512;
    private static final Map<String, String> VIDEO_TO_CHANNEL = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_CACHE_SIZE;
                }
            }
    );

    private static final Set<String> BLOCKED_CHANNELS = ConcurrentHashMap.newKeySet();
    private static volatile String lastLoadedRaw;

    private final StringFilterGroup videoCards;
    private final StringTrieSearch exceptions = new StringTrieSearch(
            "metadata.e",
            "thumbnail.e",
            "avatar.e",
            "overflow_button.e"
    );

    public BlockedChannelsFilter() {
        videoCards = new StringFilterGroup(
                null,
                "related_video_with_context.e",
                "home_video_with_context.e",
                "search_video_with_context.e",
                "video_with_context.e",
                "video_lockup_with_attachment.e",
                "compact_video.e",
                "video_card.e",
                "inline_shorts",
                "shorts_video_cell"
        );
        addPathCallbacks(videoCards);
    }

    @Override
    public boolean isFiltered(String identifier, String accessibility, String path, byte[] buffer,
                              StringFilterGroup matchedGroup, FilterContentType contentType, int contentIndex) {
        if (buffer == null || buffer.length == 0) return false;
        if (!Settings.DONT_RECOMMEND_CHANNEL.get()) return false;
        if (exceptions.matches(path)) return false;

        try {
            if (path.contains("horizontal_shelf")) return false;
            String videoId = extractVideoId(buffer);
            String channelId = extractChannelId(buffer);

            if (videoId != null && channelId != null) {
                VIDEO_TO_CHANNEL.put(videoId, channelId);
            }

            if (channelId != null) {
                ensureBlockedSetLoaded();
                return BLOCKED_CHANNELS.contains(channelId);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "BlockedChannelsFilter failure", ex);
        }
        return false;
    }

    /**
     * Scans a serialized {@code MenuRenderer} protobuf for any {@code videoId} previously seen
     * in {@link #VIDEO_TO_CHANNEL} and returns the corresponding {@code channelId}.
     * <p>
     * Checks exact 11-char tokens first, then 11-char sliding windows inside longer ASCII ID runs
     * because protobuf tag bytes immediately adjacent to {@code videoId} can be ASCII ID chars
     * (for example {@code Save to Watch Later} stores {@code <11-char-id>0} when the
     * {@code Download video} entry is absent, as on music and non-downloadable videos).
     */
    @Nullable
    public static String findChannelForMenuBytes(@Nullable byte[] menuBytes) {
        if (menuBytes == null || menuBytes.length < VIDEO_ID_LENGTH) return null;

        // Pass 1: exact 11-char ID-char tokens (fastest path).
        int i = 0;
        int n = menuBytes.length;
        while (i < n) {
            if (!isIdChar(menuBytes[i])) {
                i++;
                continue;
            }
            int start = i;
            while (i < n && isIdChar(menuBytes[i])) {
                i++;
            }
            if (i - start == VIDEO_ID_LENGTH) {
                String candidate = new String(menuBytes, start, VIDEO_ID_LENGTH, StandardCharsets.US_ASCII);
                String channelId = VIDEO_TO_CHANNEL.get(candidate);
                if (channelId != null) {
                    return channelId;
                }
            }
        }

        // Pass 2: 11-char sliding windows inside longer ID-char runs (e.g. "<videoId>0" in Watch Later).
        i = 0;
        while (i < n) {
            if (!isIdChar(menuBytes[i])) {
                i++;
                continue;
            }
            int start = i;
            while (i < n && isIdChar(menuBytes[i])) {
                i++;
            }
            int runLen = i - start;
            if (runLen > VIDEO_ID_LENGTH && runLen <= 64) {
                int lastStart = i - VIDEO_ID_LENGTH;
                for (int s = start; s <= lastStart; s++) {
                    String candidate = new String(menuBytes, s, VIDEO_ID_LENGTH, StandardCharsets.US_ASCII);
                    String channelId = VIDEO_TO_CHANNEL.get(candidate);
                    if (channelId != null) {
                        return channelId;
                    }
                }
            }
        }

        // Fallback: if the menu protobuf itself contains a channel ID directly.
        return extractChannelId(menuBytes);
    }

    public static void blockChannel(String channelId) {
        if (channelId == null || channelId.length() != CHANNEL_ID_LENGTH) return;
        ensureBlockedSetLoaded();
        if (!BLOCKED_CHANNELS.add(channelId)) return;

        StringBuilder sb = new StringBuilder();
        for (String id : BLOCKED_CHANNELS) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(id);
        }
        String serialized = sb.toString();
        lastLoadedRaw = serialized;
        Settings.BLOCKED_CHANNEL_IDS.save(serialized);
    }

    public static boolean isChannelBlocked(@Nullable String channelId) {
        if (channelId == null) return false;
        ensureBlockedSetLoaded();
        return BLOCKED_CHANNELS.contains(channelId);
    }

    private static synchronized void ensureBlockedSetLoaded() {
        String raw = Settings.BLOCKED_CHANNEL_IDS.get();
        if (raw == lastLoadedRaw) return;
        lastLoadedRaw = raw;
        BLOCKED_CHANNELS.clear();
        if (raw == null || raw.isEmpty()) return;
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.length() == CHANNEL_ID_LENGTH && trimmed.startsWith("UC")) {
                BLOCKED_CHANNELS.add(trimmed);
            }
        }
    }

    @Nullable
    private static String extractVideoId(byte[] buf) {
        String id = findAfterPrefix(buf, VI_PREFIX, VIDEO_ID_LENGTH);
        if (id != null) return id;
        return findAfterPrefix(buf, VI_WEBP_PREFIX, VIDEO_ID_LENGTH);
    }

    /**
     * Finds a channel ID stored as its own protobuf string field, recognized by the
     * length byte (24) in front of it. The byte after the ID cannot be used as a boundary:
     * cards of official artist channels have no "/@handle" field, so the ID is followed by
     * the tag of another field, which is the ASCII digit '2'.
     */
    @Nullable
    private static String extractChannelId(byte[] buf) {
        outer:
        for (int i = 1; i <= buf.length - CHANNEL_ID_LENGTH; i++) {
            if (buf[i - 1] != CHANNEL_ID_LENGTH || buf[i] != 'U' || buf[i + 1] != 'C') continue;
            for (int j = 2; j < CHANNEL_ID_LENGTH; j++) {
                if (!isIdChar(buf[i + j])) continue outer;
            }
            return new String(buf, i, CHANNEL_ID_LENGTH, StandardCharsets.US_ASCII);
        }
        return null;
    }

    @Nullable
    private static String findAfterPrefix(byte[] buf, byte[] prefix, int expectedLen) {
        int limit = buf.length - prefix.length - expectedLen;
        outer:
        for (int i = 0; i <= limit; i++) {
            for (int j = 0; j < prefix.length; j++) {
                if (buf[i + j] != prefix[j]) continue outer;
            }
            int start = i + prefix.length;
            for (int k = 0; k < expectedLen; k++) {
                if (!isIdChar(buf[start + k])) continue outer;
            }
            if (start + expectedLen < buf.length && isIdChar(buf[start + expectedLen])) {
                continue;
            }
            return new String(buf, start, expectedLen, StandardCharsets.US_ASCII);
        }
        return null;
    }

    private static boolean isIdChar(byte b) {
        return (b >= 'A' && b <= 'Z')
                || (b >= 'a' && b <= 'z')
                || (b >= '0' && b <= '9')
                || b == '-'
                || b == '_';
    }
}
