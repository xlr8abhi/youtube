package app.revanced.extension.youtube.patches;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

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
import app.revanced.extension.youtube.shared.PlayerType;

/**
 * A box below the bottom player that shows the comment count and opens the comments panel.
 * It replaces the comments card of the recommendation list.
 */
@SuppressWarnings("unused")
public class CommentsBoxPatch {
    private static final int GAP = 12;
    private static final int PILL_HEIGHT = 123;
    /** Space taken below the player: the gap above the pill and the pill itself. */
    public static final int HEIGHT = GAP + PILL_HEIGHT;
    private static final String COMMENTS_PANEL_ID = "comment-item-section";
    private static final String DISABLED = "Comments disabled";
    private static final String DISABLED_LABEL = "Disabled";
    private static final int MUTED_COLOR = 0xFF717171;
    private static final Pattern VIDEO_ID =
            Pattern.compile("metadata-carousel-index-entity-([A-Za-z0-9_-]{11})");
    private static final Map<String, String> labels = new ConcurrentHashMap<>();
    private static final Runnable REFRESH = new Runnable() {
        @Override
        public void run() {
            LinearLayout view = box.get();
            if (view == null || view.getVisibility() != View.VISIBLE) return;
            refreshLabel(view);
            view.postDelayed(this, 500);
        }
    };
    private static final int MARGIN = 36;

    private static WeakReference<View> anchor = new WeakReference<>(null);
    private static WeakReference<LinearLayout> box = new WeakReference<>(null);
    private static WeakReference<TextView> labelView = new WeakReference<>(null);
    private static final Map<Object, Boolean> panelControllers = new WeakHashMap<>();
    private static int top;
    private static boolean observing;

    /** Called with the y coordinate of the bottom edge of the player. */
    public static void showAt(int y) {
        top = y;
        Utils.runOnMainThread(CommentsBoxPatch::update);
    }

    private static void update() {
        try {
            if (top <= 0) return;
            View view = anchor.get();
            if (view == null || !(view.getRootView() instanceof ViewGroup root)) return;

            if (!observing) {
                observing = true;
                PlayerType.getOnChange().addObserver((PlayerType type) -> {
                    update();
                    return null;
                });
            }

            LinearLayout current = box.get();
            if (current == null || current.getParent() != root) {
                DisplayMetrics metrics = root.getResources().getDisplayMetrics();
                int iconSize = dp(metrics, 18);
                int iconGap = dp(metrics, 8);

                current = new LinearLayout(root.getContext());
                current.setOrientation(LinearLayout.HORIZONTAL);
                current.setGravity(Gravity.CENTER);
                GradientDrawable background = new GradientDrawable();
                background.setColor(0xFF212121);
                background.setCornerRadius(PILL_HEIGHT / 2f);
                current.setBackground(background);
                current.setOnClickListener(v -> openComments());

                ImageView icon = new ImageView(root.getContext());
                icon.setImageDrawable(new CommentIconDrawable(metrics, MUTED_COLOR));
                icon.setContentDescription("Comments");
                current.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));

                TextView text = new TextView(root.getContext());
                text.setTextColor(MUTED_COLOR);
                text.setTextSize(15);
                text.setVisibility(View.GONE);
                LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                textParams.leftMargin = iconGap;
                current.addView(text, textParams);

                root.addView(current);
                box = new WeakReference<>(current);
                labelView = new WeakReference<>(text);
            }

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    root.getWidth() - 2 * MARGIN, PILL_HEIGHT);
            params.leftMargin = MARGIN;
            params.topMargin = top + GAP;
            current.setLayoutParams(params);
            current.setVisibility(PlayerType.getCurrent() == PlayerType.WATCH_WHILE_MAXIMIZED
                    ? View.VISIBLE : View.GONE);
            current.removeCallbacks(REFRESH);
            current.post(REFRESH);
        } catch (Exception ex) {
            Logger.printException(() -> "CommentsBoxPatch update failure", ex);
        }
    }

    /** Injection point. Called at the end of the engagement panel controller constructor. */
    public static void addPanelController(Object controller) {
        panelControllers.put(controller, true);
        try {
            // Field "c" is the activity. Its window holds the box.
            View decor = ((Activity) field(controller, "c")).getWindow().getDecorView();
            anchor = new WeakReference<>(decor);
            decor.post(CommentsBoxPatch::update);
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
            return true;
        }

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
        return true;
    }

    private static void refreshLabel(View container) {
        TextView view = labelView.get();
        if (view == null) return;
        String raw = labels.get(VideoInformation.getVideoId());
        String display = raw == null ? "" : (raw.equals(DISABLED) ? DISABLED_LABEL : raw);
        if (!display.contentEquals(view.getText())) view.setText(display);
        view.setTextColor(MUTED_COLOR);
        view.setVisibility(display.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static int dp(DisplayMetrics metrics, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, metrics));
    }

    /** Outlined speech-bubble icon matching the muted pill style. */
    private static final class CommentIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF body = new RectF();
        private final float stroke;
        private final float radius;
        private final float tailHeight;
        private final float tailWidth;

        CommentIconDrawable(DisplayMetrics metrics, int color) {
            stroke = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.6f, metrics);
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

    /**
     * Toggles the comments panel by its identifier: closes it if open (including when a child
     * panel such as replies is above it), otherwise opens it the same way a "show engagement
     * panel" command of YouTube does. Names are those of YouTube 20.40.45.
     */
    private static void openComments() {
        try {
            ArrayList<Object> controllers = new ArrayList<>(panelControllers.keySet());
            for (Object controller : controllers) {
                Method isOpen = controller.getClass().getMethod("I", String.class);
                if (Boolean.TRUE.equals(isOpen.invoke(controller, COMMENTS_PANEL_ID))) {
                    controller.getClass().getMethod("O", String.class)
                            .invoke(controller, COMMENTS_PANEL_ID);
                    return;
                }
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
