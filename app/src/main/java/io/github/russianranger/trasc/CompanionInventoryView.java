package io.github.russianranger.trasc;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import io.github.russianranger.trasc.CompanionInventory.Item;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Browsing and stars are local. Only explicit actions on the item
 * sheet or Open in game can issue a request to the running client. */
final class CompanionInventoryView extends LinearLayout {
    interface Host {
        long requestItem(JSONObject snapshot, String action, long itemId, long destination, int amount);
    }

    private final Host host;
    private CompanionItemView sheet;
    private JSONObject latest;
    private boolean interactive;
    private long received;

    private static final int INK = 0xff10191c, SHADE = 0xff192629, LINE = 0xff354344;
    private static final int GOLD = 0xffdbb974, IVORY = 0xfff1ead7, MUTED = 0xffb2c4bf;
    private static final int RED = 0xffef8077, GREEN = 0xff8fd3a2;
    private static final int PACK = 0, GEAR = 1, TRACKED = 2;
    private final float unit;
    private final NumberFormat number = NumberFormat.getIntegerInstance(Locale.US);
    private final CompanionInventoryArt art;
    private final TextView[] modes = new TextView[3];
    private final TextView weight, title, hint, empty, open;
    private final LinearLayout trail;
    private final ListView list;
    private final Rows adapter = new Rows();
    private final ArrayList<Step> path = new ArrayList<>();
    private LinkedHashMap<Long,Item> pins = new LinkedHashMap<>();
    private List<Item> rows = Collections.emptyList();
    private CompanionInventory data;
    private String character = "";
    private long player;
    private String playerName;
    private int mode = PACK;

    static void preload(Context context) {
        // Android starts loading this small local file on its preferences worker.
        CompanionInventory.prefs(context);
    }

    static String trackedSummary(Context context, JSONObject snapshot) {
        if (snapshot == null || !snapshot.optBoolean("inGame") || snapshot.optLong("playerId") <= 0) return "";
        LinkedHashMap<Long, Item> pins = CompanionInventory.readPins(context, CompanionInventory.identity(snapshot));
        if (pins.isEmpty()) return "";
        JSONObject source = snapshot.optJSONObject("inventory");
        if (source == null) return "";
        CompanionInventory inventory = new CompanionInventory(source, snapshot.optLong("playerId"));
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (Item pin : pins.values()) {
            if (shown++ == 3) break;
            if (out.length() > 0) out.append("  ·  ");
            String name = pin.name;
            if (name.codePointCount(0, name.length()) > 12) name = name.substring(0, name.offsetByCodePoints(0, 11)) + "…";
            out.append(name).append(' ').append(inventory.total(pin));
        }
        return out.toString();
    }

    CompanionInventoryView(Context context) { this(context, null); }

    CompanionInventoryView(Context context, File clientRoot) { this(context, clientRoot, null); }

    CompanionInventoryView(Context context, File clientRoot, Host host) {
        super(context);
        this.host = host;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        unit = Math.min(metrics.widthPixels / 400f, metrics.heightPixels / 344f);
        art = clientRoot == null ? null : new CompanionInventoryArt(clientRoot);
        setOrientation(VERTICAL);
        setBackgroundColor(INK);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);

        LinearLayout top = new LinearLayout(context);
        top.setBackgroundColor(SHADE);
        String[] labels = {"Backpack", "Equipped", "Tracked"};
        for (int i = 0; i < labels.length; i++) {
            int tab = i;
            TextView button = modes[i] = text(14, GOLD, true);
            button.setText(labels[i]);
            button.setGravity(Gravity.CENTER);
            button.setOnClickListener(v -> select(tab));
            button.setFocusable(false);
            top.addView(button, new LayoutParams(0, MATCH_PARENT, 1f));
        }
        LinearLayout load = new LinearLayout(context);
        load.setOrientation(VERTICAL);
        load.setGravity(Gravity.CENTER);
        load.setPadding(u(4), 0, u(4), 0);
        TextView label = text(11, MUTED, false);
        label.setText("Weight");
        label.setGravity(Gravity.CENTER);
        load.addView(label, MATCH_PARENT, WRAP_CONTENT);
        weight = text(14, IVORY, true);
        weight.setGravity(Gravity.CENTER);
        weight.setAutoSizeTextTypeUniformWithConfiguration(u(10), u(14), 1, TypedValue.COMPLEX_UNIT_PX);
        load.addView(weight, MATCH_PARENT, u(19));
        top.addView(load, new LayoutParams(0, MATCH_PARENT, 1.18f));
        addView(top, MATCH_PARENT, u(43));

        trail = new LinearLayout(context);
        trail.setGravity(Gravity.CENTER_VERTICAL);
        trail.setPadding(u(11), 0, u(11), 0);
        title = text(13, GOLD, true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        hint = text(12, MUTED, false);
        hint.setGravity(Gravity.END);
        trail.addView(title, new LayoutParams(0, WRAP_CONTENT, 1));
        trail.addView(hint, WRAP_CONTENT, WRAP_CONTENT);
        open = text(13, GOLD, true);
        open.setText("Open in game");
        open.setGravity(Gravity.CENTER);
        open.setBackground(ripple(SHADE));
        open.setOnClickListener(v -> {
            if (mode != PACK || data == null || data.packId <= 0) return;
            Item bag = path.isEmpty() ? new Item(data.packId) : data.bags.get(path.get(path.size()-1).id);
            if (bag != null) showSheet(bag, true);
        });
        open.setFocusable(false);
        LayoutParams params = new LayoutParams(u(108), MATCH_PARENT);
        params.leftMargin = u(8);
        trail.addView(open, params);
        addView(trail, MATCH_PARENT, u(27));
        View rule = new View(context);
        rule.setBackgroundColor(LINE);
        addView(rule, MATCH_PARENT, u(1));

        FrameLayout content = new FrameLayout(context);
        empty = text(15, MUTED, false);
        empty.setSingleLine(false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(u(18), u(8), u(18), u(8));
        content.addView(empty, MATCH_PARENT, MATCH_PARENT);
        list = new ListView(context);
        list.setDivider(new ColorDrawable(LINE));
        list.setDividerHeight(u(1));
        list.setSelector(new ColorDrawable(0));
        list.setFocusable(false);
        list.setEmptyView(empty);
        list.setAdapter(adapter);
        content.addView(list, MATCH_PARENT, MATCH_PARENT);
        addView(content, new LayoutParams(MATCH_PARENT, 0, 1));
        clear();
    }

    /** Leaving the page cancels any unsubmitted selection and its callbacks.
     * An already dispatched item request is never retried. */
    void hideActions() {
        if (sheet == null) return;
        sheet.dispose();
        removeView(sheet);
        sheet = null;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).setVisibility(VISIBLE);
    }

    private void inspect(Item item) {
        if (mode == TRACKED || !rows.contains(item) || "Mount".equalsIgnoreCase(item.layer)) return;
        showSheet(item, false);
    }

    private void showSheet(Item item, boolean openNow) {
        if (!interactive || sheet != null || !isShown() || SystemClock.elapsedRealtime() - received >= 4000) return;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).setVisibility(GONE);
        sheet = new CompanionItemView(getContext(), art, unit, host, item, data, latest, received, this::hideActions);
        addView(sheet, MATCH_PARENT, MATCH_PARENT);
        if (openNow) sheet.openInGame();
    }

    void clear() {
        hideActions();
        interactive = false;
        latest = null;
        data = null;
        character = "";
        player = 0;
        playerName = null;
        path.clear();
        pins.clear();
        weight.setText("—");
        mode = PACK;
        if (art != null) art.clear();
        render(true);
    }

    void close() {
        clear();
        if (art != null) art.close();
    }

    void update(JSONObject snapshot) {
        if (snapshot == null || !snapshot.optBoolean("inGame") || snapshot.optLong("playerId") <= 0) {
            clear();
            return;
        }
        long id = snapshot.optLong("playerId");
        String name = snapshot.optString("name", "");
        boolean changedPlayer = player != id || !name.equals(playerName);
        if (changedPlayer) {
            clear();
            player = id;
            playerName = name;
            character = CompanionInventory.identity(snapshot);
            pins = CompanionInventory.readPins(getContext(), character);
        }
        int current = snapshot.optInt("weight", -1), max = snapshot.optInt("weightMax", -1);
        String load = (current < 0 ? "—" : number.format(current)) + " / " + (max <= 0 ? "—" : number.format(max));
        if (!TextUtils.equals(weight.getText(), load)) {
            weight.setText(load);
            weight.setTextColor(max > 0 && current >= max ? RED : IVORY);
        }
        latest = snapshot;
        received = SystemClock.elapsedRealtime();
        JSONObject source = snapshot.optJSONObject("inventory");
        boolean wasInteractive = interactive;
        interactive = source != null && host != null && Boolean.TRUE.equals(snapshot.opt("itemActions")) &&
                source.optLong("revision", -1) >= 0;
        if (!interactive) hideActions();
        else if (sheet != null) sheet.update(snapshot);
        if (source == null) {
            if (data != null || changedPlayer) {
                data = null;
                path.clear();
                render(true);
            }
            return;
        }
        // Avoid disturbing a scrolled list at the 5 Hz player-position cadence.
        if (data != null && data.revision >= 0 && data.revision == source.optLong("revision", -1) &&
                data.packId == source.optLong("packId") && data.partial == source.optBoolean("partial") &&
                data.loaded == source.optBoolean("loaded") && wasInteractive == interactive) return;
        boolean reset = data == null || data.packId != source.optLong("packId");
        data = new CompanionInventory(source, id);
        if (reset) path.clear();
        long parent = data.packId;
        for (int i = 0; i < path.size(); i++) {
            Item bag = data.bags.get(path.get(i).id);
            if (bag == null || bag.parent != parent) {
                path.subList(i, path.size()).clear();
                reset = true;
                break;
            }
            parent = bag.id;
        }
        render(reset);
    }

    private void select(int next) {
        if (next == mode && mode == PACK && !path.isEmpty()) path.clear();
        mode = next;
        render(true);
    }

    private final class Step {
        final long id;
        final int position, offset;
        Step(long id) {
            this.id = id;
            position = list.getFirstVisiblePosition();
            offset = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        }
    }

    private void back() {
        if (path.isEmpty() || mode != PACK) return;
        Step step = path.remove(path.size() - 1);
        render(false);
        list.setSelectionFromTop(step.position, step.offset);
    }

    private void toggle(Item item) {
        if (data == null || item == null || item.key < 0 || !rows.contains(item)) return;
        if (pins.remove(item.key) == null) {
            if (pins.size() >= CompanionInventory.MAX_TRACKED) {
                hint.setText("Unstar an item first");
                return;
            }
            pins.put(item.key, item);
        }
        CompanionInventory.writePins(getContext(), character, pins);
        render(false);
    }

    private void render(boolean reset) {
        for (int i = 0; i < modes.length; i++) {
            boolean selected = mode == i;
            if (modes[i].getBackground() != null && modes[i].isSelected() == selected) continue;
            modes[i].setSelected(selected);
            modes[i].setTextColor(selected ? GOLD : MUTED);
            modes[i].setBackground(ripple(selected ? 0xff303835 : SHADE));
        }
        Item current = mode == PACK && !path.isEmpty() ? data.bags.get(path.get(path.size()-1).id) : null;
        boolean nested = current != null;
        boolean canOpen = interactive && mode == PACK && data != null && data.packId > 0;
        trail.getLayoutParams().height = u(nested || canOpen ? 40 : 27);
        open.setVisibility(canOpen ? VISIBLE : GONE);
        trail.setOnClickListener(nested ? v -> back() : null);
        trail.setClickable(nested);
        trail.setFocusable(false);
        trail.setBackground(nested ? ripple(SHADE) : null);
        trail.setContentDescription(nested ? "Back from " + data.bagName(current.id) : null);
        rows = Collections.emptyList();
        if (data == null) {
            empty.setText("Waiting for inventory data…");
            title.setText("Inventory");
            hint.setText("");
        } else if (mode == TRACKED) {
            rows = new ArrayList<>(pins.values());
            title.setText("By art and color");
            hint.setText(data.incomplete ? "Known bags only · ≥ or ?" : "All known bags");
            empty.setText("Tap ☆ beside a backpack item to track its total across bags.");
        } else if (mode == GEAR) {
            rows = data.equipped;
            title.setText(rows.size() + " equipped");
            hint.setText(data.partial ? "Partial list" : "Slot");
            empty.setText(data.partial ? "No equipment in this partial list." : "No equipment reported.");
        } else {
            if (data.packId > 0) rows = data.children(nested ? current.id : data.packId);
            String count = rows.size() + (rows.size() == 1 ? " entry" : " entries");
            title.setText(nested ? "‹  " + data.bagName(current.id) : count);
            hint.setText(nested ? count + (data.partial ? " · partial" : "") :
                    data.partial ? "Partial list" : interactive ? "⋯ Actions" : "Tap ☆ to track");
            boolean loaded = nested ? current.loaded : data.loaded;
            if (data.packId <= 0) empty.setText("Waiting for your backpack. Open it in game.");
            else if (data.partial) empty.setText("No items in this part of the list.");
            else if (!loaded) empty.setText(interactive ? "Tap Open in game to load the contents." :
                    nested ? "Open this bag in game to see its contents." :
                    "Open your backpack in game to see its contents.");
            else empty.setText(nested ? "This bag is empty." : "Your backpack is empty.");
        }
        adapter.notifyDataSetChanged();
        if (reset) list.setSelection(0);
    }

    private final class Rows extends BaseAdapter {
        @Override public boolean hasStableIds() { return true; }
        @Override public int getCount() { return rows.size(); }
        @Override public Item getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) {
            Item item = getItem(i);
            return mode == TRACKED ? 0x100000000L + item.key : item.id;
        }
        @Override public View getView(int i, View recycled, ViewGroup parent) {
            Row row = recycled == null ? new Row() : (Row)recycled;
            row.bind(getItem(i));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        final LinearLayout body;
        final TextView name, amount, star, actions;
        final ImageView icon;
        Item item;

        Row() {
            super(CompanionInventoryView.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(u(42));
            body = new LinearLayout(getContext());
            body.setGravity(Gravity.CENTER_VERTICAL);
            body.setPadding(u(9), 0, u(6), 0);
            icon = new ImageView(getContext());
            icon.setBackgroundColor(SHADE);
            icon.setPadding(u(3), u(3), u(3), u(3));
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            body.addView(icon, u(33), u(33));
            name = text(15, IVORY, true);
            name.setSingleLine(false);
            name.setMaxLines(2);
            name.setPadding(u(9), u(4), u(6), u(4));
            body.addView(name, new LayoutParams(0, WRAP_CONTENT, 1f));
            amount = text(14, MUTED, true);
            amount.setMaxWidth(u(112));
            body.addView(amount, WRAP_CONTENT, WRAP_CONTENT);
            body.setMinimumHeight(u(42));
            body.setOnClickListener(v -> {
                if (item == null || !rows.contains(item)) return;
                if (mode != PACK || !item.bag) { inspect(item); return; }
                path.add(new Step(item.id));
                render(true);
            });
            body.setFocusable(false);
            addView(body, new LayoutParams(0, WRAP_CONTENT, 1f));
            actions = text(19, GOLD, true);
            actions.setText("⋯");
            actions.setGravity(Gravity.CENTER);
            actions.setBackground(ripple(INK));
            actions.setOnClickListener(v -> inspect(item));
            actions.setFocusable(false);
            addView(actions, u(42), u(42));
            star = text(22, GOLD, false);
            star.setGravity(Gravity.CENTER);
            star.setBackground(ripple(INK));
            star.setOnClickListener(v -> toggle(item));
            star.setFocusable(false);
            addView(star, u(43), u(42));
        }

        void bind(Item row) {
            item = row;
            boolean bag = mode == PACK && row.bag;
            boolean tracked = mode == TRACKED;
            boolean pinned = pins.containsKey(row.key);
            String label = bag ? data.bagName(row.id) : row.name;
            boolean annotated = !label.equals(row.name);
            name.setMaxLines(annotated ? 1 : 2);
            name.setEllipsize(annotated ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
            name.setText(label);
            name.setTextColor(bag ? GOLD : IVORY);
            boolean canAct = interactive && !tracked && !"mount".equalsIgnoreCase(row.layer);
            body.setClickable(bag || canAct);
            body.setBackground(bag || canAct ? ripple(INK) : null);
            body.setContentDescription(bag ? "Browse " + label : canAct ? "Inspect " + label : null);
            actions.setVisibility(canAct ? VISIBLE : GONE);
            actions.setContentDescription("Actions for " + label);
            star.setVisibility(mode != GEAR && row.key >= 0 ? VISIBLE : GONE);
            star.setText(pinned ? "★" : "☆");
            star.setTextColor(pinned ? GOLD : MUTED);
            star.setContentDescription((pinned ? "Untrack " : "Track ") + row.name);
            amount.setTextColor(tracked ? GREEN : bag ? GOLD : MUTED);
            if (tracked) {
                String total = data.total(row);
                amount.setText(total);
                if (total.equals("?") || total.startsWith("≥")) amount.setTextColor(GOLD);
                else if (total.equals("0")) amount.setTextColor(RED);
            } else if (bag) {
                int n = data.children(row.id).size();
                amount.setText((n == 0 && !row.loaded ? "View" : n + (n == 1 ? " item" : " items")) + "  ›");
            } else amount.setText(mode == GEAR ? row.layer : "× " + number.format(row.amount));
            Drawable fallback = new Symbol(row.bag, mode == GEAR);
            if (art == null) icon.setImageDrawable(fallback);
            else art.bind(icon, row.graphic, row.hue, fallback);
        }
    }

    /** Local silhouettes keep the list usable if client art is missing. */
    static final class Symbol extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final boolean bag, gear;
        Symbol(boolean bag, boolean gear) {
            this.bag = bag;
            this.gear = gear;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(bag ? GOLD : MUTED);
        }
        @Override public int getIntrinsicWidth() { return 24; }
        @Override public int getIntrinsicHeight() { return 24; }
        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
            path.rewind();
            if (bag) {
                path.moveTo(7,8); path.lineTo(9,4); path.lineTo(15,4); path.lineTo(17,8);
                canvas.drawPath(path,paint);
                canvas.drawRoundRect(4,8,20,21,3,3,paint);
                canvas.drawLine(4,13,20,13,paint);
                canvas.drawLine(12,12,12,16,paint);
            } else if (gear) {
                path.moveTo(12,3); path.lineTo(20,6); path.lineTo(19,15);
                path.quadTo(18,19,12,22); path.quadTo(6,19,5,15); path.lineTo(4,6); path.close();
                canvas.drawPath(path,paint);
            } else {
                path.moveTo(12,3); path.lineTo(21,12); path.lineTo(12,21); path.lineTo(3,12); path.close();
                canvas.drawPath(path, paint);
                canvas.drawLine(3,12,21,12,paint);
            }
            canvas.restore();
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private TextView text(int size, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setIncludeFontPadding(false);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(size));
        return view;
    }

    private static RippleDrawable ripple(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x448c713f), new ColorDrawable(color), null);
    }

    private int u(int size) { return Math.max(1, Math.round(size * unit)); }
}
