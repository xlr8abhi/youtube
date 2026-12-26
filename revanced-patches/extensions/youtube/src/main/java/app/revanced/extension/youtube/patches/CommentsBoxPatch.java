package app.revanced.extension.youtube.patches;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.youtube.settings.Settings;

/**
 * Comments icon button shown on the pinned bottom action bar strip (replacing Report).
 * Always visible: white when comments are enabled, muted disabled color when comments are off.
 * Tapping toggles the comments panel. Also hides the comments card from the recommendation list.
 */
@SuppressWarnings("unused")
public class CommentsBoxPatch {
    private static final String COMMENTS_PANEL_ID = "comment-item-section";
    private static final String DISABLED = "Comments disabled";
    private static final int ENABLED_COLOR = Color.WHITE;
    private static final int DISABLED_COLOR = 0xFF717171;
    private static final Pattern VIDEO_ID =
            Pattern.compile("metadata-carousel-index-entity-([A-Za-z0-9_-]{11})");
    private static final Map<String, String> labels = new ConcurrentHashMap<>();
    private static final Runnable REFRESH = new Runnable() {
        @Override
        public void run() {
            ImageView view = buttonRef.get();
            if (view == null || !view.isAttachedToWindow()) return;
            refreshButton();
            view.postDelayed(this, 500);
        }
    };

    private static WeakReference<ImageView> buttonRef = new WeakReference<>(null);
    private static WeakReference<CommentIconDrawable> iconRef = new WeakReference<>(null);
    private static final Map<Object, Boolean> panelControllers = new WeakHashMap<>();

    /**
     * Creates the icon-only comments button placed at the right end of the pinned bottom
     * action bar strip (replacing Report). Always visible regardless of disabled state.
     */
    public static ImageView createStripButton(Context context) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setContentDescription("Comments");
        view.setClickable(true);
        view.setFocusable(true);
        int pad = dp(metrics, 8.5f);
        view.setPadding(pad, 0, pad, 0);

        TypedValue outValue = new TypedValue();
        if (context.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
            view.setBackgroundResource(outValue.resourceId);
        }

        CommentIconDrawable iconDrawable = new CommentIconDrawable(metrics, ENABLED_COLOR);
        view.setImageDrawable(iconDrawable);
        view.setOnClickListener(v -> openComments());

        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.removeCallbacks(REFRESH);
                v.post(REFRESH);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeCallbacks(REFRESH);
            }
        });

        buttonRef = new WeakReference<>(view);
        iconRef = new WeakReference<>(iconDrawable);
        refreshButton();
        return view;
    }

    /** Injection point. Called at the end of the engagement panel controller constructor. */
    public static void addPanelController(Object controller) {
        panelControllers.put(controller, true);
        try {
            // Field "c" is the activity. Its window hosts the pinned action bar & Library search FAB.
            Activity activity = (Activity) field(controller, "c");
            BottomActionBarPatch.setAnchor(activity);
            LibrarySearchFabPatch.setAnchor(activity);
        } catch (Exception ex) {
            Logger.printException(() -> "CommentsBoxPatch window failure", ex);
        }
    }

    /**
     * Reads the comment count from the card shown above the recommendations.
     *
     * @return true if the card must be hidden from the list, which includes the "Ask" card
     *         that takes its place when comments are disabled.
     */
    public static boolean onCarousel(byte[] buffer) {
        if (buffer == null || !Settings.BOTTOM_PLAYER.get()) return false;
        // ISO-8859-1 keeps one character per byte.
        String data = new String(buffer, StandardCharsets.ISO_8859_1);
        Matcher video = VIDEO_ID.matcher(data);
        if (!video.find()) return false;
        String videoId = video.group(1);

        if (!data.contains(COMMENTS_PANEL_ID)) {
            // The card of this video has no comments entry.
            labels.put(videoId, DISABLED);
        } else {
            String label = "";
            // Protobuf: string "Comments" (length 8), then field 2 with the count.
            int title = data.indexOf("\u0008Comments\u0012");
            if (title >= 0) {
                int start = title + 11;
                int length = start <= data.length() ? data.charAt(start - 1) : 0;
                if (length > 0 && start + length <= data.length()) {
                    label = new String(buffer, start, length, StandardCharsets.UTF_8);
                }
            }
            labels.put(videoId, label);
        }

        Utils.runOnMainThreadNowOrLater(CommentsBoxPatch::refreshButton);
        return true;
    }

    private static void refreshButton() {
        CommentIconDrawable icon = iconRef.get();
        if (icon == null) return;

        String raw = labels.get(VideoInformation.getVideoId());
        icon.setColor(DISABLED.equals(raw) ? DISABLED_COLOR : ENABLED_COLOR);
    }

    /** Returns true if the comments engagement panel is currently open on any controller. */
    public static boolean isCommentsPanelOpen() {
        return isPanelOpen(COMMENTS_PANEL_ID);
    }

    /** Returns true if the given engagement panel is currently open on any controller. */
    public static boolean isPanelOpen(String panelId) {
        try {
            ArrayList<Object> controllers;
            synchronized (panelControllers) {
                controllers = new ArrayList<>(panelControllers.keySet());
            }
            for (Object controller : controllers) {
                if (isPanelOpen(controller, panelId)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Closes the given engagement panel if it is currently open on any controller. */
    public static boolean closePanelIfOpen(String panelId) {
        try {
            ArrayList<Object> controllers;
            synchronized (panelControllers) {
                controllers = new ArrayList<>(panelControllers.keySet());
            }
            for (Object controller : controllers) {
                if (isPanelOpen(controller, panelId)) {
                    controller.getClass().getMethod("O", String.class)
                            .invoke(controller, panelId);
                    return true;
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "CommentsBoxPatch closePanelIfOpen failure", ex);
        }
        return false;
    }

    private static boolean isPanelOpen(Object controller, String panelId) throws Exception {
        Method isOpen = controller.getClass().getMethod("I", String.class);
        return Boolean.TRUE.equals(isOpen.invoke(controller, panelId));
    }

    /**
     * Toggles the comments panel by its identifier: closes it if open (including when a child
     * panel such as replies is above it), otherwise opens it the same way a "show engagement
     * panel" command of YouTube does. Names are those of YouTube 20.40.45.
     */
    private static void openComments() {
        try {
            if (closePanelIfOpen(COMMENTS_PANEL_ID)) return;
            ArrayList<Object> controllers;
            synchronized (panelControllers) {
                controllers = new ArrayList<>(panelControllers.keySet());
            }
            for (Object controller : controllers) {
                Map<?, ?> panels = (Map<?, ?>) field(field(controller, "a"), "a");
                if (panels.containsKey(COMMENTS_PANEL_ID) && show(controller, COMMENTS_PANEL_ID)) return;
            }
            Utils.showToastShort(DISABLED);
        } catch (Exception ex) {
            Logger.printException(() -> "CommentsBoxPatch open failure", ex);
        }
    }

    private static boolean show(Object controller, String panelId) throws Exception {
        ClassLoader loader = controller.getClass().getClassLoader();
        Class<?> commandClass = Class.forName("avfw", false, loader);
        Class<?> endpointClass = Class.forName("bdgg", true, loader);

        // Endpoint message: field "d" is the panel identifier, bit 1 of "c" marks it as set.
        Object endpointBuilder = invoke(staticField(endpointClass, "a"), "toBuilder");
        invoke(endpointBuilder, "copyOnWrite");
        Object endpoint = field(endpointBuilder, "instance");
        findField(endpointClass, "d").set(endpoint, panelId);
        findField(endpointClass, "c").setInt(endpoint, 1);

        Object commandBuilder = invoke(staticField(commandClass, "a"), "toBuilder");
        Object extension = staticField(endpointClass, "b");
        for (Method method : commandBuilder.getClass().getMethods()) {
            Class<?>[] types = method.getParameterTypes();
            if (method.getName().equals("e") && types.length == 2 && types[0].isInstance(extension)) {
                method.invoke(commandBuilder, extension, invoke(endpointBuilder, "build"));
                Object command = invoke(commandBuilder, "build");
                for (Method showMethod : controller.getClass().getDeclaredMethods()) {
                    Class<?>[] parameters = showMethod.getParameterTypes();
                    if (showMethod.getName().equals("d") && parameters.length == 2
                            && parameters[0] == commandClass) {
                        return showMethod.invoke(controller, command, null) != null;
                    }
                }
            }
        }
        throw new NoSuchMethodException("show panel");
    }

    private static int dp(DisplayMetrics metrics, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, metrics));
    }

    /** Outlined speech-bubble icon matching the action strip icon style. */
    private static final class CommentIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF body = new RectF();
        private final int size;
        private final float stroke;
        private final float radius;
        private final float tailHeight;
        private final float tailWidth;

        CommentIconDrawable(DisplayMetrics metrics, int color) {
            size = dp(metrics, 20f);
            stroke = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.7f, metrics);
            radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3.0f, metrics);
            tailHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3.5f, metrics);
            tailWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4.0f, metrics);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public int getIntrinsicWidth() {
            return size;
        }

        @Override
        public int getIntrinsicHeight() {
            return size;
        }

        void setColor(int color) {
            if (paint.getColor() != color) {
                paint.setColor(color);
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            float half = stroke / 2f;
            float left = getBounds().left + half;
            float top = getBounds().top + half;
            float right = getBounds().right - half;
            float bottom = getBounds().bottom - half - tailHeight;

            body.set(left, top, right, bottom);
            float tailLeft = left + radius + stroke;
            float tailTipX = tailLeft;
            float tailTipY = getBounds().bottom - half;
            float tailRight = tailLeft + tailWidth;

            path.reset();
            path.moveTo(left + radius, top);
            path.lineTo(right - radius, top);
            path.quadTo(right, top, right, top + radius);
            path.lineTo(right, bottom - radius);
            path.quadTo(right, bottom, right - radius, bottom);
            path.lineTo(tailRight, bottom);
            path.lineTo(tailTipX, tailTipY);
            path.lineTo(tailLeft, bottom);
            path.lineTo(left + radius, bottom);
            path.quadTo(left, bottom, left, bottom - radius);
            path.lineTo(left, top + radius);
            path.quadTo(left, top, left + radius, top);
            path.close();

            canvas.drawPath(path, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object field(Object target, String name) throws Exception {
        return findField(target.getClass(), name).get(target);
    }

    private static Object staticField(Class<?> type, String name) throws Exception {
        return findField(type, name).get(null);
    }

    private static Object invoke(Object target, String name) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Method method = c.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(target);
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(name);
    }
}
