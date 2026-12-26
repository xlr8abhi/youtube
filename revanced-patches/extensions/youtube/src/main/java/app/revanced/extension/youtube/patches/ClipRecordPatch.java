package app.revanced.extension.youtube.patches;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaCodec;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.shared.spoof.requests.StreamingDataRequest;
import app.revanced.extension.youtube.shared.PlayerType;
import app.revanced.extension.youtube.videoplayer.ClipRecordButton;

/**
 * Records a video-time range {@code [startMs, endMs]} (capped at 3 minutes) of the currently
 * playing video and saves it as an MP4 clip into the device's Downloads directory.
 * <p>
 * Extraction and muxing begin in the background as soon as recording starts so saving on stop is
 * nearly instantaneous.
 */
@SuppressWarnings("unused")
public class ClipRecordPatch {
    public static final long MAX_CLIP_DURATION_MS = 3L * 60L * 1000L; // 3 minutes
    private static final long MIN_CLIP_DURATION_MS = 500L;
    private static final long TICK_INTERVAL_MS = 200L;
    private static final int MUX_BUFFER_SIZE = 1024 * 1024;

    private static volatile boolean recording;
    private static volatile long clipStartTimeMs;
    private static volatile String clipVideoId = "";
    private static volatile ActiveSession activeSession;
    private static WeakReference<View> rootViewRef = new WeakReference<>(null);
    private static WeakReference<TextView> pillRef = new WeakReference<>(null);

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!recording) return;

            String currentVideoId = VideoInformation.getVideoId();
            if (currentVideoId == null || !currentVideoId.equals(clipVideoId)) {
                cancelRecording("Clip recording cancelled (video changed)");
                return;
            }

            long currentTimeMs = VideoInformation.getVideoTime();
            long elapsedMs = currentTimeMs - clipStartTimeMs;
            if (elapsedMs < 0) {
                VideoInformation.seekTo(clipStartTimeMs);
                elapsedMs = 0;
            }

            ActiveSession session = activeSession;
            if (session != null) {
                session.advanceTarget(currentTimeMs * 1000L);
            }

            if (elapsedMs >= MAX_CLIP_DURATION_MS) {
                stopAndSave(clipStartTimeMs + MAX_CLIP_DURATION_MS);
                return;
            }

            updatePill(formatTimerText(elapsedMs), true);
            mainHandler.postDelayed(this, TICK_INTERVAL_MS);
        }
    };

    public static boolean isRecording() {
        return recording;
    }

    public static long getClipStartTimeMs() {
        return clipStartTimeMs;
    }

    public static void setRootView(@Nullable View rootView) {
        if (rootView != null) {
            rootViewRef = new WeakReference<>(rootView);
        }
    }

    public static void toggleRecording(@Nullable View sourceView) {
        if (sourceView != null) {
            setRootView(sourceView.getRootView());
        }
        if (recording) {
            stopAndSave(VideoInformation.getVideoTime());
        } else {
            startRecording();
        }
    }

    private static void startRecording() {
        String videoId = VideoInformation.getVideoId();
        long lengthMs = VideoInformation.getVideoLength();
        if (videoId == null || videoId.isEmpty() || lengthMs <= 0L) {
            Utils.showToastShort("Video not ready for clip recording");
            return;
        }
        long startMs = Math.max(0L, VideoInformation.getVideoTime());
        if (lengthMs - startMs < MIN_CLIP_DURATION_MS) {
            Utils.showToastShort("Near end of video");
            return;
        }
        View root = rootViewRef.get();
        Context context = root != null ? root.getContext() : Utils.getContext();
        if (context == null) {
            Utils.showToastShort("Unable to access context for clip recording");
            return;
        }

        clipVideoId = videoId;
        clipStartTimeMs = startMs;
        recording = true;
        ClipRecordButton.refreshTint();
        updatePill(formatTimerText(0L), true);

        ActiveSession session = new ActiveSession(context.getApplicationContext(), videoId, startMs * 1000L);
        activeSession = session;
        Utils.submitOnBackgroundThread(() -> {
            session.run();
            return null;
        });

        mainHandler.removeCallbacks(ticker);
        mainHandler.postDelayed(ticker, TICK_INTERVAL_MS);
    }

    private static void cancelRecording(String message) {
        recording = false;
        mainHandler.removeCallbacks(ticker);
        ActiveSession session = activeSession;
        activeSession = null;
        if (session != null) {
            session.cancel();
        }
        ClipRecordButton.refreshTint();
        hidePill();
        if (message != null) {
            Utils.showToastShort(message);
        }
    }

    private static void stopAndSave(long endTimeMs) {
        final long startMs = clipStartTimeMs;
        final long clampedEndMs = Math.min(endTimeMs, startMs + MAX_CLIP_DURATION_MS);
        final ActiveSession session = activeSession;
        activeSession = null;

        recording = false;
        mainHandler.removeCallbacks(ticker);
        ClipRecordButton.refreshTint();

        if (clampedEndMs - startMs < MIN_CLIP_DURATION_MS || session == null) {
            if (session != null) session.cancel();
            hidePill();
            Utils.showToastShort("Clip too short");
            return;
        }

        updatePill("Saving clip...", false);
        session.finish(clampedEndMs * 1000L, (savedName, errorMsg) -> Utils.runOnMainThread(() -> {
            if (!recording) {
                hidePill();
            }
            if (savedName != null) {
                Utils.showToastLong("Saved to Downloads: " + savedName);
            } else {
                Utils.showToastLong("Clip save failed: " + errorMsg);
            }
        }));
    }

    private interface SaveCallback {
        void onDone(@Nullable String savedFileName, @Nullable String errorMessage);
    }

    private static final class ActiveSession {
        private final Context context;
        private final String videoId;
        private final long startUs;
        private final Object lock = new Object();

        private volatile long targetEndUs;
        private volatile boolean finished;
        private volatile boolean cancelled;
        private SaveCallback callback;

        ActiveSession(Context context, String videoId, long startUs) {
            this.context = context;
            this.videoId = videoId;
            this.startUs = startUs;
            this.targetEndUs = startUs;
        }

        void advanceTarget(long currentUs) {
            synchronized (lock) {
                if (!finished && currentUs > targetEndUs) {
                    targetEndUs = currentUs;
                    lock.notifyAll();
                }
            }
        }

        void finish(long finalEndUs, SaveCallback cb) {
            synchronized (lock) {
                this.targetEndUs = Math.max(this.targetEndUs, finalEndUs);
                this.finished = true;
                this.callback = cb;
                lock.notifyAll();
            }
        }

        void cancel() {
            synchronized (lock) {
                this.cancelled = true;
                lock.notifyAll();
            }
        }

        void run() {
            File tempFile = null;
            MediaExtractor videoExtractor = new MediaExtractor();
            MediaExtractor audioExtractor = null;
            MediaMuxer muxer = null;
            boolean muxerStarted = false;
            String savedName = null;
            String errorMsg = null;

            try {
                String[] urls = StreamingDataRequest.getClipStreamUrls(videoId);
                if (urls == null || urls[0] == null) {
                    throw new IllegalStateException("Stream URLs unavailable for this video");
                }
                String videoUrl = urls[0];
                String audioUrl = urls.length > 1 ? urls[1] : null;
                if (cancelled) return;

                Future<MediaExtractor> audioSetupFuture = null;
                if (audioUrl != null) {
                    audioSetupFuture = Utils.submitOnBackgroundThread(() -> {
                        MediaExtractor ex = new MediaExtractor();
                        ex.setDataSource(new ChunkedHttpMediaDataSource(audioUrl));
                        return ex;
                    });
                }
                videoExtractor.setDataSource(new ChunkedHttpMediaDataSource(videoUrl));

                int videoSrcTrack = findTrack(videoExtractor, "video/");
                if (videoSrcTrack < 0) {
                    throw new IllegalStateException("No video track found in stream");
                }
                videoExtractor.selectTrack(videoSrcTrack);
                MediaFormat videoFormat = videoExtractor.getTrackFormat(videoSrcTrack);

                int audioSrcTrack = -1;
                MediaFormat audioFormat = null;
                if (audioSetupFuture != null) {
                    audioExtractor = audioSetupFuture.get();
                    audioSrcTrack = findTrack(audioExtractor, "audio/");
                    if (audioSrcTrack >= 0) {
                        audioExtractor.selectTrack(audioSrcTrack);
                        audioFormat = audioExtractor.getTrackFormat(audioSrcTrack);
                    }
                } else {
                    audioSrcTrack = findTrack(videoExtractor, "audio/");
                    if (audioSrcTrack >= 0) {
                        videoExtractor.selectTrack(audioSrcTrack);
                        audioFormat = videoExtractor.getTrackFormat(audioSrcTrack);
                    }
                }
                if (cancelled) return;

                tempFile = File.createTempFile("yt_clip_", ".mp4", context.getCacheDir());
                muxer = new MediaMuxer(tempFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                int muxVideoTrack = muxer.addTrack(videoFormat);
                int muxAudioTrack = audioFormat != null ? muxer.addTrack(audioFormat) : -1;
                muxer.start();
                muxerStarted = true;

                ByteBuffer buffer = ByteBuffer.allocate(MUX_BUFFER_SIZE);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

                videoExtractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long firstVideoPtsUs = -1L;
                int videoSamples = 0;
                boolean videoEos = false;
                boolean audioEos = audioExtractor == null || muxAudioTrack < 0;
                boolean audioSeeked = false;

                while (!cancelled) {
                    long limitUs;
                    boolean isDone;
                    synchronized (lock) {
                        limitUs = targetEndUs;
                        isDone = finished;
                    }

                    boolean progressed = false;

                    // Drain available video samples up to limitUs.
                    while (!videoEos && !cancelled) {
                        int trackIdx = videoExtractor.getSampleTrackIndex();
                        if (trackIdx < 0) {
                            videoEos = true;
                            break;
                        }
                        long sampleTime = videoExtractor.getSampleTime();
                        if (sampleTime < 0) {
                            videoEos = true;
                            break;
                        }
                        if (sampleTime > limitUs) {
                            break;
                        }
                        if (firstVideoPtsUs < 0) {
                            firstVideoPtsUs = sampleTime;
                        }
                        int sampleSize = videoExtractor.readSampleData(buffer, 0);
                        if (sampleSize < 0) {
                            videoEos = true;
                            break;
                        }
                        info.offset = 0;
                        info.size = sampleSize;
                        info.presentationTimeUs = Math.max(0L, sampleTime - firstVideoPtsUs);
                        info.flags = mapFlags(videoExtractor.getSampleFlags());

                        if (trackIdx == videoSrcTrack) {
                            muxer.writeSampleData(muxVideoTrack, buffer, info);
                            videoSamples++;
                        } else if (audioExtractor == null && trackIdx == audioSrcTrack && muxAudioTrack >= 0) {
                            muxer.writeSampleData(muxAudioTrack, buffer, info);
                        }
                        videoExtractor.advance();
                        progressed = true;
                    }

                    // Drain matching audio samples up to limitUs, aligned to firstVideoPtsUs.
                    if (!audioEos && audioExtractor != null && firstVideoPtsUs >= 0) {
                        if (!audioSeeked) {
                            audioExtractor.seekTo(firstVideoPtsUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                            audioSeeked = true;
                        }
                        while (!cancelled) {
                            int trackIdx = audioExtractor.getSampleTrackIndex();
                            if (trackIdx < 0) {
                                audioEos = true;
                                break;
                            }
                            long sampleTime = audioExtractor.getSampleTime();
                            if (sampleTime < 0) {
                                audioEos = true;
                                break;
                            }
                            // Skip audio frames before firstVideoPtsUs so A/V start at the exact same instant.
                            if (sampleTime < firstVideoPtsUs) {
                                audioExtractor.advance();
                                progressed = true;
                                continue;
                            }
                            if (sampleTime > limitUs) {
                                break;
                            }
                            int sampleSize = audioExtractor.readSampleData(buffer, 0);
                            if (sampleSize < 0) {
                                audioEos = true;
                                break;
                            }
                            info.offset = 0;
                            info.size = sampleSize;
                            info.presentationTimeUs = sampleTime - firstVideoPtsUs;
                            info.flags = mapFlags(audioExtractor.getSampleFlags());
                            muxer.writeSampleData(muxAudioTrack, buffer, info);
                            audioExtractor.advance();
                            progressed = true;
                        }
                    }

                    if (isDone) {
                        // All samples up to final targetEndUs have been drained.
                        if (!progressed || (videoEos && audioEos)) {
                            break;
                        }
                    } else if (!progressed) {
                        synchronized (lock) {
                            if (!finished && !cancelled && targetEndUs <= limitUs) {
                                lock.wait(120L);
                            }
                        }
                    }
                }

                if (cancelled) return;
                if (videoSamples == 0 || firstVideoPtsUs < 0) {
                    throw new IllegalStateException("No video samples extracted");
                }

                muxer.stop();
                muxerStarted = false;
                muxer.release();
                muxer = null;

                String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                String fileName = "YT_Clip_" + videoId + "_" + timestamp + ".mp4";
                writeFileToDownloads(context, tempFile, fileName);
                savedName = fileName;
            } catch (Exception ex) {
                Logger.printException(() -> "ClipRecordPatch save failure", ex);
                errorMsg = ex.getMessage() != null ? ex.getMessage() : "Failed to save clip";
            } finally {
                if (muxer != null) {
                    try {
                        if (muxerStarted) muxer.stop();
                    } catch (Exception ignored) {
                    }
                    try {
                        muxer.release();
                    } catch (Exception ignored) {
                    }
                }
                try {
                    videoExtractor.release();
                } catch (Exception ignored) {
                }
                if (audioExtractor != null) {
                    try {
                        audioExtractor.release();
                    } catch (Exception ignored) {
                    }
                }
                if (tempFile != null) {
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                }
            }

            SaveCallback cb;
            synchronized (lock) {
                cb = callback;
            }
            if (cb != null && !cancelled) {
                cb.onDone(savedName, errorMsg);
            }
        }
    }

    private static int findTrack(MediaExtractor extractor, String mimePrefix) {
        int count = extractor.getTrackCount();
        for (int i = 0; i < count; i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    private static int mapFlags(int extractorFlags) {
        int flags = 0;
        if ((extractorFlags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
        }
        return flags;
    }

    private static void writeFileToDownloads(Context context, File src, String fileName) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.Downloads.IS_PENDING, 1);

            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IllegalStateException("MediaStore insert returned null");
            }
            try (FileInputStream in = new FileInputStream(src);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("Cannot open Downloads stream");
                byte[] buf = new byte[16 * 1024];
                int len;
                while ((len = in.read(buf)) > 0) {
                    out.write(buf, 0, len);
                }
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
        } else {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("Cannot create Downloads directory");
            }
            File dst = new File(dir, fileName);
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16 * 1024];
                int len;
                while ((len = in.read(buf)) > 0) {
                    out.write(buf, 0, len);
                }
            }
        }
    }

    private static void updatePill(String text, boolean isRec) {
        View root = rootViewRef.get();
        if (!(root instanceof ViewGroup rootGroup)) return;

        TextView pill = pillRef.get();
        if (pill == null || pill.getParent() != rootGroup) {
            Context context = rootGroup.getContext();
            pill = new TextView(context);
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            int hPad = dp(context, 14f);
            int vPad = dp(context, 6f);
            pill.setPadding(hPad, vPad, hPad, vPad);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(context, 16f));
            bg.setColor(0xCC181818);
            bg.setStroke(Math.max(1, dp(context, 1f)), 0x66FF0033);
            pill.setBackground(bg);
            pill.setElevation(dp(context, 8f));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = computePillTopMargin(rootGroup, context);
            rootGroup.addView(pill, lp);
            pillRef = new WeakReference<>(pill);
        } else if (pill.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            int topMargin = computePillTopMargin(rootGroup, rootGroup.getContext());
            if (lp.topMargin != topMargin) {
                lp.topMargin = topMargin;
                pill.setLayoutParams(lp);
            }
        }

        pill.setText(text);
        if (pill.getBackground() instanceof GradientDrawable bg) {
            bg.setStroke(Math.max(1, dp(rootGroup.getContext(), 1f)),
                    isRec ? 0xCCFF0033 : 0x66FFFFFF);
        }
        if (pill.getVisibility() != View.VISIBLE) {
            pill.setVisibility(View.VISIBLE);
        }
        pill.bringToFront();
    }

    private static int computePillTopMargin(ViewGroup rootGroup, Context context) {
        boolean isFullscreen = PlayerType.getCurrent() == PlayerType.WATCH_WHILE_FULLSCREEN;
        int timeId = Utils.getResourceIdentifier(context, ResourceType.ID, "time_bar_current_time");
        View timeView = timeId != 0 ? rootGroup.findViewById(timeId) : null;
        if (timeView != null && timeView.getHeight() > 0) {
            int[] loc = new int[2];
            timeView.getLocationInWindow(loc);
            if (loc[1] > 0) {
                return Math.max(0, loc[1] - dp(context, 38f));
            }
        }

        int pvId = Utils.getResourceIdentifier(context, ResourceType.ID, "player_view");
        View pv = pvId != 0 ? rootGroup.findViewById(pvId) : null;
        if (pv != null && pv.isShown() && pv.getHeight() > 0) {
            int[] loc = new int[2];
            pv.getLocationInWindow(loc);
            int playerBottom = loc[1] + pv.getHeight();
            return Math.max(0, playerBottom - dp(context, isFullscreen ? 132f : 76f));
        }
        return dp(context, 20f);
    }

    private static void hidePill() {
        TextView pill = pillRef.get();
        if (pill != null && pill.getVisibility() != View.GONE) {
            pill.setVisibility(View.GONE);
        }
    }

    private static String formatTimerText(long elapsedMs) {
        long sec = Math.max(0L, elapsedMs / 1000L);
        return String.format(Locale.US, "\u25CF REC  %02d:%02d / 03:00", sec / 60L, sec % 60L);
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    /**
     * {@link MediaDataSource} backed by 1 MB HTTP Range requests and an in-memory LRU chunk cache.
     * Avoids Android MediaExtractor's slow un-ranged HTTP reads on googlevideo.com streams.
     */
    private static final class ChunkedHttpMediaDataSource extends MediaDataSource {
        private static final int CHUNK_SIZE = 1024 * 1024; // 1 MB
        private static final int MAX_CACHED_CHUNKS = 8;

        private final String url;
        private final Map<Long, byte[]> chunkCache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
                return size() > MAX_CACHED_CHUNKS;
            }
        };
        private long totalSize = -1L;
        private volatile boolean closed;

        ChunkedHttpMediaDataSource(String url) throws IOException {
            this.url = url;
            getOrFetchChunk(0L);
        }

        @Override
        public synchronized long getSize() throws IOException {
            if (totalSize < 0L) {
                getOrFetchChunk(0L);
            }
            return totalSize;
        }

        @Override
        public synchronized int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
            if (closed) return -1;
            if (size == 0) return 0;
            long total = getSize();
            if (total >= 0 && position >= total) return -1;

            int remaining = total >= 0 ? (int) Math.min(size, total - position) : size;
            int totalRead = 0;
            long pos = position;

            while (remaining > 0 && !closed) {
                long chunkIndex = pos / CHUNK_SIZE;
                int chunkOffset = (int) (pos % CHUNK_SIZE);
                byte[] chunk = getOrFetchChunk(chunkIndex);
                if (chunk == null || chunkOffset >= chunk.length) {
                    break;
                }
                int copyLen = Math.min(remaining, chunk.length - chunkOffset);
                System.arraycopy(chunk, chunkOffset, buffer, offset + totalRead, copyLen);
                totalRead += copyLen;
                pos += copyLen;
                remaining -= copyLen;
            }
            return totalRead > 0 ? totalRead : -1;
        }

        private byte[] getOrFetchChunk(long chunkIndex) throws IOException {
            byte[] cached = chunkCache.get(chunkIndex);
            if (cached != null) return cached;

            long start = chunkIndex * CHUNK_SIZE;
            long end = totalSize > 0 ? Math.min(start + CHUNK_SIZE - 1, totalSize - 1) : (start + CHUNK_SIZE - 1);
            if (totalSize > 0 && start >= totalSize) return null;

            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
            try {
                int code = conn.getResponseCode();
                if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + code + " reading stream range");
                }
                String contentRange = conn.getHeaderField("Content-Range");
                if (contentRange != null) {
                    int slash = contentRange.lastIndexOf('/');
                    if (slash >= 0) {
                        try {
                            totalSize = Long.parseLong(contentRange.substring(slash + 1).trim());
                        } catch (NumberFormatException ignored) {
                        }
                    }
                } else if (totalSize < 0 && code == HttpURLConnection.HTTP_OK) {
                    long len = conn.getContentLengthLong();
                    if (len > 0) totalSize = len;
                }

                ByteArrayOutputStream baos = new ByteArrayOutputStream(CHUNK_SIZE);
                try (InputStream in = conn.getInputStream()) {
                    byte[] tmp = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(tmp)) > 0) {
                        baos.write(tmp, 0, n);
                    }
                }
                byte[] data = baos.toByteArray();
                chunkCache.put(chunkIndex, data);
                return data;
            } finally {
                conn.disconnect();
            }
        }

        @Override
        public void close() {
            closed = true;
            synchronized (this) {
                chunkCache.clear();
            }
        }
    }
}
