package io.github.russianranger.trasc;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Touch shortcuts share the host's input routing. No key is held by this view. */
final class CompanionActionsView extends LinearLayout {
    interface Host {
        List<ControllerInput.Layer> layers();
        int activeLayer();
        boolean tap(String action);
        default String functionLabel(int number) { return ""; } // F1 through F12
    }

    private static final int INK = 0xff10191c, SHADE = 0xff192629, LINE = 0xff354344;
    private static final int GOLD = 0xffdbb974, IVORY = 0xfff1ead7, MUTED = 0xffb2c4bf;
    private static final int GREEN = 0xff8fd3a2, RED = 0xffef8077;
    private static final String[] FIRST = {"X","Y","B","A","DpadUp","DpadRight","DpadDown","DpadLeft"};
    private static final int STALE_MS = 4000;
    private final Host host;
    private final float unit;
    private final LinearLayout header, rows;
    private final ScrollView scroll;
    private final TextView note;
    private final Runnable resetNote = this::hint;
    private List<ControllerInput.Layer> shownLayers = Collections.emptyList();
    private long player, seenAt, lastTap;
    private int layer, drawnLayer = -1;
    private boolean closed, functions = true, following = true;
    private String lastAction;

    CompanionActionsView(Context context, Host host) {
        super(context);
        this.host = host;
        DisplayMetrics m = getResources().getDisplayMetrics();
        unit = Math.min(m.widthPixels / 400f, m.heightPixels / 344f);
        setOrientation(VERTICAL);
        setBackgroundColor(INK);
        setPadding(u(5), u(2), u(5), 0);
        header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        addView(header, MATCH_PARENT, u(42));
        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(true);
        rows = new LinearLayout(context);
        rows.setOrientation(VERTICAL);
        scroll.addView(rows, MATCH_PARENT, WRAP_CONTENT);
        addView(scroll, new LayoutParams(MATCH_PARENT, 0, 1));
        note = text("", 12, MUTED, false);
        note.setGravity(Gravity.CENTER);
        addView(note, MATCH_PARENT, u(22));
    }

    // Accept the controller editor's keyboard vocabulary only. No click, movement
    // vector, layer control, bare modifier, arbitrary text or command sequence.
    static boolean allowed(String action) {
        if (action == null || !ControllerInput.ACTIONS.contains(action)) return false;
        String key = action.substring(action.lastIndexOf('+') + 1);
        return !key.equals("ControlLeft") && !key.equals("ShiftLeft") &&
                !key.equals("AltLeft") && DisplayInput.symbol(key) != 0;
    }

    void update(JSONObject snapshot) {
        if (closed) return;
        long id = snapshot != null && snapshot.optBoolean("inGame") ? snapshot.optLong("playerId") : 0;
        if (id <= 0 || host == null) { clear(); return; }
        if (player != id) {
            clear();
            player = id;
            seenAt = SystemClock.elapsedRealtime();
            render();
            return;
        }
        seenAt = SystemClock.elapsedRealtime();
        if (!functions && mappingChanged()) render();
    }

    void clear() {
        removeCallbacks(resetNote);
        player = 0;
        functions = following = true;
        lastAction = null;
        shownLayers = Collections.emptyList();
        drawnLayer = -1;
        rows.removeAllViews();
        header.removeAllViews();
        note.setText("");
    }

    void close() { closed = true; clear(); }

    private boolean mappingChanged() {
        return !shownLayers.equals(host.layers()) || (following && drawnLayer != host.activeLayer());
    }

    private void render() {
        removeCallbacks(resetNote);
        header.removeAllViews();
        rows.removeAllViews();
        scroll.scrollTo(0, 0);
        if (functions) {
            TextView title = text("Function keys", 17, IVORY, true);
            title.setTypeface(Typeface.SERIF, Typeface.BOLD);
            title.setPadding(u(7), 0, 0, 0);
            title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            header.addView(title, new LayoutParams(0, MATCH_PARENT, 1));
            nav("Controller  ›", "Show controller layers", 126, () -> {
                functions = false;
                following = true;
                render();
            });
            for (int n = 1; n <= 12; n++) {
                String name = host.functionLabel(n);
                card("F" + n, name == null ? "" : name.trim());
            }
        } else {
            shownLayers = new ArrayList<>(host.layers());
            if (shownLayers.isEmpty()) {
                header.addView(text("Controller", 17, IVORY, true), new LayoutParams(0, MATCH_PARENT, 1));
                drawnLayer = -1;
            } else {
                if (following) layer = host.activeLayer();
                if (layer < 0 || layer >= shownLayers.size()) layer = 0;
                drawnLayer = layer;
                if (shownLayers.size() > 1) nav("‹", "Previous layer", 44, () -> browse(-1));
                LinearLayout heading = column();
                heading.addView(text(shownLayers.get(layer).name, 15, IVORY, true));
                heading.addView(text(following ? "Following controller" : "Tap to follow controller",
                        11, following ? GREEN : GOLD, false));
                touch(heading, INK, "Follow current controller layer", () -> { following = true; render(); });
                header.addView(heading, new LayoutParams(0, MATCH_PARENT, 1));
                if (shownLayers.size() > 1) nav("›", "Next layer", 44, () -> browse(1));
                List<String> order = new ArrayList<>(ControllerInput.SOURCES);
                for (String key : FIRST) { order.remove(key); binding(key); }
                for (String key : order) binding(key);
            }
            nav("F1–12", "Show function keys", 77, () -> { functions = true; render(); });
            if (rows.getChildCount() == 0) {
                TextView empty = text("No keyboard assignments here.\nOpen Controller mappings in the game menu.", 14, MUTED, false);
                empty.setMaxLines(3);
                rows.addView(empty, new LayoutParams(MATCH_PARENT, 0, 1));
            }
        }
        hint();
    }

    private void browse(int delta) {
        following = false;
        layer = (layer + delta + shownLayers.size()) % shownLayers.size();
        render();
    }

    private void binding(String source) {
        String action = shownLayers.get(layer).bindings.get(source);
        if ("Inherit".equals(action)) action = shownLayers.get(0).bindings.get(source);
        if (allowed(action)) card(action, sourceName(source));
    }

    private void card(String action, String caption) {
        LinearLayout row = rows.getChildCount() == 0 ? null : (LinearLayout) rows.getChildAt(rows.getChildCount() - 1);
        if (row == null || row.getChildCount() == 4) {
            row = new LinearLayout(getContext());
            row.setBaselineAligned(false);
            row.setWeightSum(4);
            row.setMinimumHeight(u(52));
            rows.addView(row, new LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1));
        }
        String label = keyName(action);
        LinearLayout tile = column();
        tile.setPadding(u(3), u(2), u(3), u(2));
        tile.addView(text(label, caption.isEmpty() ? 21 : 16, GOLD, true), MATCH_PARENT, u(caption.isEmpty() ? 28 : 21));
        if (!caption.isEmpty()) {
            TextView name = text(caption, 12, IVORY, false);
            name.setMaxLines(2);
            tile.addView(name, MATCH_PARENT, u(25));
        }
        touch(tile, SHADE, caption.isEmpty() ? label : caption + ", " + label, () -> activate(action, label));
        LayoutParams params = new LayoutParams(0, MATCH_PARENT, 1);
        params.setMargins(u(2), u(2), u(2), u(2));
        row.addView(tile, params);
    }

    private void activate(String action, String label) {
        long now = SystemClock.elapsedRealtime();
        if (!allowed(action)) return;
        if (!functions && mappingChanged()) {
            render();
            feedback("Controller changed. Tap the new key.", GOLD);
            return;
        }
        if (lastAction != null && now - lastTap < (action.equals(lastAction) ? 220 : 95)) return;
        lastTap = now;
        lastAction = action;
        if (host.tap(action)) feedback("Sent " + label, GREEN);
        else feedback("Input paused. Return to the game and try again.", RED);
    }

    private void hint() {
        note.setTextColor(MUTED);
        note.setText(functions ? "Bind keys in TazUO · Name them in Client options" :
                "Tap a key to send it · Browsing keeps your controller layer");
    }

    private void feedback(String message, int color) {
        removeCallbacks(resetNote);
        note.setTextColor(color);
        note.setText(message);
        postDelayed(resetNote, 1400);
    }

    private void touch(View target, int color, String description, Runnable onTap) {
        target.setBackground(new RippleDrawable(ColorStateList.valueOf(0x557f713f), new ColorDrawable(color), null));
        target.setContentDescription(description);
        target.setOnClickListener(v -> {
            if (closed || player == 0 || !isAttachedToWindow() || !v.isShown() ||
                    getWindowVisibility() != VISIBLE || SystemClock.elapsedRealtime() - seenAt >= STALE_MS) return;
            onTap.run();
        });
        target.setFocusable(false);
    }

    private void nav(String label, String description, int width, Runnable onTap) {
        TextView button = text(label, label.length() == 1 ? 24 : 14, GOLD, true);
        touch(button, LINE, description, onTap);
        LayoutParams params = new LayoutParams(u(width), MATCH_PARENT);
        params.setMargins(u(2), u(2), u(2), u(2));
        header.addView(button, params);
    }

    private static String sourceName(String source) {
        if (source.startsWith("Dpad")) return "D-pad " + source.substring(4);
        if (source.equals("L3") || source.equals("R3")) return source;
        return ControllerInput.sourceLabel(source);
    }

    private static String keyName(String action) {
        return action.replace("ShiftLeft+", "Shift+").replace("ControlLeft+", "Ctrl+")
                .replace("AltLeft+", "Alt+").replace("Digit", "").replace("Key", "")
                .replace("Arrow", "").replace("Escape", "Esc");
    }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(getContext());
        v.setOrientation(VERTICAL);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView v = new TextView(getContext());
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        v.setGravity(Gravity.CENTER);
        v.setMaxLines(1);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setTypeface(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(size));
        v.setAutoSizeTextTypeUniformWithConfiguration(u(10), Math.max(u(10)+1, u(size)), 1, TypedValue.COMPLEX_UNIT_PX);
        v.setText(value);
        return v;
    }

    private int u(int value) { return Math.max(1, Math.round(unit * value)); }
}
