package io.github.russianranger.trasc;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;

import java.io.*;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.util.concurrent.*;

/** Touch-only companion map. No requests to the game, world renderer or network. */
final class CompanionMapView extends LinearLayout {
    private static final int INK = 0xff10191c, GOLD = 0xffdbb974, IVORY = 0xfff1ead7;
    private static final String OPEN_MAP = "Open the in-game World Map once\nto load this area.";
    private final File clientRoot;
    private final float unit;
    private final Handler ui = new Handler(Looper.getMainLooper());
    // The latest facet wins even if a slow decode is still running.
    private final ThreadPoolExecutor decoder = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), r -> new Thread(r, "memento-companion-map"),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final MapCanvas canvas;
    private final TextView message, location;
    private final Button minus, plus, center;
    private int facet = -1, x = -1, y = -1;
    private String token = "", player = "";
    private boolean closed, loading;
    private volatile int generation;
    private long retryAt;

    CompanionMapView(Context context, File clientRoot) {
        super(context);
        this.clientRoot = clientRoot;
        // Match the dashboard's physical proportions even with a different lower-screen DPI override.
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        unit = Math.min(metrics.widthPixels / 400f, metrics.heightPixels / 344f);
        setOrientation(VERTICAL);
        setBackgroundColor(INK);
        FrameLayout area = new FrameLayout(context);
        canvas = new MapCanvas(context);
        area.addView(canvas, new FrameLayout.LayoutParams(-1, -1));
        message = new TextView(context);
        message.setGravity(Gravity.CENTER);
        message.setTextColor(IVORY);
        message.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(16));
        message.setPadding(u(8), 0, u(8), 0);
        area.addView(message, new FrameLayout.LayoutParams(-1, -1));
        addView(area, new LayoutParams(-1, 0, 1));
        LinearLayout footer = new LinearLayout(context);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(u(8), u(3), u(3), u(3));
        footer.setBackgroundColor(0xff18262b);
        location = new TextView(context);
        location.setTextColor(GOLD);
        location.setTypeface(Typeface.DEFAULT_BOLD);
        location.setMaxLines(2);
        location.setGravity(Gravity.CENTER_VERTICAL);
        location.setAutoSizeTextTypeUniformWithConfiguration(u(10), u(15), 1, TypedValue.COMPLEX_UNIT_PX);
        footer.addView(location, new LayoutParams(0, u(48), 1));
        minus = action(footer, "−", "Zoom out", 46, v -> canvas.zoom(0.5f));
        plus = action(footer, "+", "Zoom in", 46, v -> canvas.zoom(2));
        center = action(footer, "Recenter", "Recenter and follow player", 86, v -> recenter());
        addView(footer, new LayoutParams(-1, -2));
        clear();
    }

    private int u(int value) { return Math.max(1, Math.round(value * unit)); }

    private Button action(LinearLayout row, String label, String description, int width, OnClickListener click) {
        Button b = new Button(getContext());
        b.setText(label);
        b.setContentDescription(description);
        b.setFocusable(false);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setTextColor(IVORY);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(label.length() == 1 ? 22 : 14));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff22333a);
        background.setStroke(u(1), 0xff846d47);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55dbb974), background, null));
        b.setOnClickListener(click);
        LayoutParams layout = new LayoutParams(u(width), u(46));
        layout.leftMargin = u(3);
        row.addView(b, layout);
        return b;
    }

    private void status(String text) {
        boolean ready = text == null;
        message.setVisibility(ready ? GONE : VISIBLE);
        if (!ready) message.setText(text);
        for (Button button : new Button[]{minus, plus, center}) {
            button.setEnabled(ready);
            button.setAlpha(ready ? 1f : 0.4f);
        }
    }

    /** Called on the UI thread, only while the map tab is selected. */
    void update(JSONObject snapshot) {
        if (closed) return;
        if (snapshot == null || !snapshot.optBoolean("inGame")) { clear(); return; }
        int map = snapshot.optInt("map", -1), px = snapshot.optInt("x", -1), py = snapshot.optInt("y", -1);
        if (map < 0 || map >= 127 || px < 0 || py < 0 || px > 65535 || py > 65535) {
            clear();
            return;
        }
        String next = snapshot.optString("mapPath", "");
        if (!CompanionMapCache.matches(map, next)) next = "";
        String id = snapshot.optString("playerId", "");
        if (map != facet || !next.equals(token) || !player.equals(id)) {
            resetMap();
            x = y = -1;
            player = id;
            token = next;
            facet = map;
            status(token.isEmpty() ? OPEN_MAP : "Loading map…");
        }
        if (px != x || py != y) {
            x = px;
            y = py;
            location.setText("Map " + facet + "  ·  " + x + ", " + y);
            if (canvas.camera != null) {
                if (canvas.camera.image.contains(x, y)) canvas.movePlayer();
                else {
                    resetMap();
                    retryAt = SystemClock.uptimeMillis() + 15000;
                    status(OPEN_MAP);
                }
            }
        }
        if (!token.isEmpty() && canvas.camera == null && !loading && SystemClock.uptimeMillis() >= retryAt) {
            loading = true;
            int revision = generation;
            String path = token;
            decoder.execute(() -> load(revision, map, path));
        }
    }

    private void load(int revision, int map, String path) {
        if (generation != revision) return;
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            JSONObject metadata = new JSONObject(CompanionMapCache.manifest(clientRoot));
            if (metadata.getInt("format") != 1) throw new IOException("Unknown import format");
            String executable = metadata.getString("executable");
            try (SeekableByteChannel source = CompanionMapCache.openPng(clientRoot, executable, map, path)) {
                CompanionMapCache.Size size = CompanionMapCache.inspect(source);
                if (generation != revision) return;
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = size.sample;
                options.inScaled = false;
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap bitmap = BitmapFactory.decodeStream(Channels.newInputStream(source), null, options);
                if (bitmap == null) throw new IOException("Could not decode map");
                int limit = CompanionMapCache.DECODE_SIDE;
                if (bitmap.getWidth() > limit || bitmap.getHeight() > limit || bitmap.getAllocationByteCount() > limit * limit * 4) {
                    bitmap.recycle();
                    throw new IOException("Map exceeded decode limit");
                }
                ui.post(() -> display(revision, bitmap, size));
            }
        } catch (Exception | OutOfMemoryError error) {
            // Optional map art must never prevent the player from using coordinates or the main game.
            ui.post(() -> display(revision, null, null));
        }
    }

    private void display(int revision, Bitmap bitmap, CompanionMapCache.Size size) {
        if (closed || generation != revision || !loading) {
            if (bitmap != null) bitmap.recycle(); // Never handed to RenderThread.
            return;
        }
        loading = false;
        if (bitmap == null || !size.contains(x, y)) {
            if (bitmap != null) bitmap.recycle();
            retryAt = SystemClock.uptimeMillis() + 15000;
            status(OPEN_MAP);
            return;
        }
        canvas.bitmap = bitmap;
        canvas.camera = new CompanionMapCamera(size);
        canvas.camera.resize(canvas.getWidth(), canvas.getHeight());
        canvas.movePlayer();
        status(null);
    }

    void recenter() {
        if (canvas.camera != null) {
            canvas.camera.recenter();
            canvas.invalidate();
        }
    }

    private void resetMap() {
        generation++;
        decoder.getQueue().clear();
        loading = false;
        retryAt = 0;
        canvas.camera = null;
        // A previously displayed bitmap may still be in a hardware display list.
        canvas.bitmap = null;
        canvas.invalidate();
    }

    void clear() {
        resetMap();
        facet = x = y = -1;
        player = token = "";
        location.setText("Map");
        status("Waiting for your position…");
    }

    void close() {
        closed = true;
        clear();
        decoder.shutdownNow();
    }

    private final class MapCanvas extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF bounds = new RectF();
        private final ScaleGestureDetector pinch;
        private final GestureDetector drag;
        private Bitmap bitmap;
        private CompanionMapCamera camera;

        MapCanvas(Context context) {
            super(context);
            setContentDescription("World map. Drag to pan or pinch to zoom.");
            pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    if (camera == null) return false;
                    camera.zoom(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                    invalidate();
                    return true;
                }
            });
            pinch.setQuickScaleEnabled(false);
            drag = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent event) { return true; }
                @Override public boolean onScroll(MotionEvent first, MotionEvent last, float dx, float dy) {
                    if (camera == null || pinch.isInProgress() || last.getPointerCount() != 1) return false;
                    camera.pan(dx, dy);
                    invalidate();
                    return true;
                }
                @Override public boolean onDoubleTap(MotionEvent tap) {
                    recenter();
                    return true;
                }
            });
            drag.setIsLongpressEnabled(false);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (camera == null) return false;
            pinch.onTouchEvent(event);
            drag.onTouchEvent(event);
            return true;
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            if (camera != null) camera.resize(w, h);
        }

        void zoom(float factor) {
            if (camera == null) return;
            camera.zoom(factor, getWidth() / 2f, getHeight() / 2f);
            invalidate();
        }

        void movePlayer() {
            camera.movePlayer(x, y);
            invalidate();
        }

        @Override protected void onDraw(Canvas drawing) {
            if (camera == null || bitmap == null) return;
            bounds.set(camera.left(), camera.top(), camera.right(), camera.bottom());
            drawing.drawBitmap(bitmap, null, bounds, paint);
            float mx = camera.markerX(), my = camera.markerY();
            paint.setColor(0xff071013);
            drawing.drawCircle(mx, my, u(10), paint);
            paint.setColor(0xffffe7a9);
            drawing.drawCircle(mx, my, u(8), paint);
            paint.setColor(0xffaf3026);
            drawing.drawCircle(mx, my, u(5), paint);
        }
    }
}
