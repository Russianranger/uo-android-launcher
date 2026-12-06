package io.github.russianranger.trasc;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

import io.github.russianranger.trasc.CompanionInventory.Item;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** An inline touch sheet. The game keeps controller and keyboard focus.
 * Selection never queues a request, and late receipts never reissue one. */
final class CompanionItemView extends LinearLayout {
    private static final int INK = 0xff10191c, SHADE = 0xff192629, LINE = 0xff354344;
    private static final int GOLD = 0xffdbb974, IVORY = 0xfff1ead7, MUTED = 0xffb2c4bf;
    private static final int RED = 0xffef8077, GREEN = 0xff8fd3a2;
    private final CompanionInventoryView.Host host;
    private final CompanionInventoryArt art;
    private final CompanionInventory data;
    private final Item item;
    private final float unit;
    private final Runnable close;
    private final NumberFormat number = NumberFormat.getIntegerInstance(Locale.US);
    private final List<Long> destinations;
    private JSONObject latest;
    private long received, shown, pending;
    private int amount;
    private boolean disposed, finished;
    private final Runnable timeout = () -> result("timeout");

    CompanionItemView(Context context, CompanionInventoryArt art, float unit, CompanionInventoryView.Host host,
                      Item item, CompanionInventory data, JSONObject snapshot, long received, Runnable close) {
        super(context);
        this.art = art;
        this.unit = unit;
        this.host = host;
        this.item = item;
        this.data = data;
        this.close = close;
        latest = snapshot;
        this.received = received;
        destinations = data.destinations(item);
        amount = item.amount;
        setOrientation(VERTICAL);
        setBackgroundColor(INK);
        setPadding(u(8), u(4), u(8), u(5));
        menu();
    }

    void dispose() {
        disposed = true;
        latest = null;
        removeCallbacks(timeout);
        removeCallbacks(close);
    }

    void update(JSONObject snapshot) {
        if (disposed || finished) return;
        received = SystemClock.elapsedRealtime();
        latest = snapshot;
        if (pending > 0) {
            JSONObject reply = snapshot.optJSONObject("itemResult");
            if (reply != null && reply.optLong("id") == pending) result(reply.optString("status"));
            return;
        }
        JSONObject inv = snapshot.optJSONObject("inventory");
        if (inv == null || inv.optLong("revision", -1) != data.revision ||
                inv.optLong("packId") != data.packId) result("changed");
    }

    // The user already tapped Open in game on the current bag's header.
    void openInGame() {
        if (item.bag) request("use", 0, 1);
    }

    private void send(String action, long destination, int count) {
        // A second tap on the selected row or destination must not activate
        // a different control that just appeared under the user's finger.
        if (SystemClock.elapsedRealtime() - shown >= 240) request(action, destination, count);
    }

    private void request(String action, long destination, int count) {
        long now = SystemClock.elapsedRealtime();
        if (disposed || finished || pending > 0 || !isShown() || !isAttachedToWindow() ||
                getWindowVisibility() != VISIBLE) return;
        if (now - received >= 4000) { result("expired"); return; }
        pending = host.requestItem(latest, action, item.id, destination, count);
        if (pending <= 0) { result("unavailable"); return; }
        header("Waiting for the game", null);
        message("Request sent…", "You can close this panel while you wait.", MUTED);
        postDelayed(timeout, 4000);
    }

    private void result(String status) {
        if (disposed || finished) return;
        finished = true;
        removeCallbacks(timeout);
        header("Item actions", null);
        switch (status) {
            case "sent":
                message("Sent to the game", "Check the main screen for the result.", GREEN);
                postDelayed(close, 1400);
                break;
            case "changed": case "invalid":
                message("Your pack changed", "Select the item again.", GOLD);
                break;
            case "busy":
                message("Game busy", "Finish your current drag or target first.", GOLD);
                break;
            case "blocked":
                message("Action blocked", "Check the item and any occupied equipment slot.", GOLD);
                break;
            case "expired": case "unavailable":
                message("Action paused", "Return to the game and wait for a fresh update.", GOLD);
                break;
            case "timeout":
                message("No reply yet", "Check the game before trying again.", GOLD);
                break;
            default:
                message("Action failed", "Check the game before trying again.", RED);
        }
    }

    private void message(String title, String detail, int color) {
        LinearLayout block = column();
        block.setGravity(Gravity.CENTER);
        TextView line = text(title, 20, color, true);
        line.setGravity(Gravity.CENTER);
        block.addView(line, MATCH_PARENT, u(33));
        TextView note = text(detail, 14, MUTED, false);
        note.setMaxLines(2);
        note.setGravity(Gravity.CENTER);
        block.addView(note, MATCH_PARENT, u(44));
        addView(block, new LayoutParams(MATCH_PARENT, 0, 1));
    }

    private void header(String subtitle, Runnable back) {
        shown = SystemClock.elapsedRealtime();
        removeAllViews();
        LinearLayout row = row();
        if (back != null) row.addView(button("‹", "Back", back), u(42), u(42));
        else row.addView(icon(item), u(42), u(42));
        LinearLayout details = column();
        details.setPadding(u(8), 0, u(5), 0);
        TextView heading = text(item.bag && item.layer.isEmpty() ? data.bagName(item.id) : item.name, 17, IVORY, true);
        heading.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        details.addView(heading, MATCH_PARENT, u(23));
        details.addView(text(subtitle, 12, MUTED, false), MATCH_PARENT, u(18));
        row.addView(details, new LayoutParams(0, WRAP_CONTENT, 1));
        String exit = pending > 0 || finished ? "Close" : "Cancel";
        row.addView(button(exit, exit, close), u(74), u(42));
        addView(row, MATCH_PARENT, u(49));
        View line = new View(getContext());
        line.setBackgroundColor(LINE);
        addView(line, MATCH_PARENT, u(1));
    }

    private void menu() {
        boolean equipped = !item.layer.isEmpty();
        String location = equipped ? "Equipped · " + item.layer : data.bagName(item.parent);
        header(location + (item.amount > 1 ? "  × " + number.format(item.amount) : ""), null);
        option(item.bag ? "Open in game" : "Use item", item.bag ? "Show contents" : "Activate in game",
                () -> send("use", 0, 1));
        if (equipped && data.packId > 0)
            option("Unequip", "Return to backpack", () -> send("unequip", data.packId, 1));
        if (!equipped && item.wearable && !item.bag)
            option("Equip", "Wear or wield", () -> send("equip", 0, 1));
        if (!destinations.isEmpty()) option("Move", "Choose a bag  ›", this::choose);
    }

    private void option(String name, String hint, Runnable tap) {
        LinearLayout row = row();
        row.setPadding(u(13), 0, u(13), 0);
        row.addView(text(name, 17, GOLD, true), new LayoutParams(0, MATCH_PARENT, 1));
        TextView note = text(hint, 13, MUTED, false);
        note.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(note, new LayoutParams(0, MATCH_PARENT, 1.15f));
        action(row, name, tap);
        LayoutParams params = new LayoutParams(MATCH_PARENT, 0, 1);
        params.topMargin = u(5);
        addView(row, params);
    }

    private void choose() {
        header("Select destination", this::menu);
        ListView list = new ListView(getContext());
        list.setDivider(new ColorDrawable(LINE));
        list.setDividerHeight(u(1));
        list.setSelector(new ColorDrawable(0));
        list.setFocusable(false);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return destinations.size(); }
            public Long getItem(int position) { return destinations.get(position); }
            public long getItemId(int position) { return getItem(position); }
            public View getView(int position, View recycled, ViewGroup parent) {
                long id = getItem(position);
                Item bag = data.bags.get(id);
                LinearLayout target = row();
                target.setMinimumHeight(u(48));
                target.setPadding(u(5), 0, u(10), 0);
                target.addView(icon(bag), u(35), u(35));
                LinearLayout label = column();
                label.setPadding(u(8), 0, u(6), 0);
                String name = data.bagName(id);
                TextView title = text(name, 15, IVORY, true);
                title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                label.addView(title, MATCH_PARENT, u(20));
                String origin = bag == null ? "Main pack" : "Inside " + data.bagName(bag.parent);
                label.addView(text(origin, 12, MUTED, false), MATCH_PARENT, u(17));
                target.addView(label, new LayoutParams(0, WRAP_CONTENT, 1));
                target.addView(text("›", 23, GOLD, true), WRAP_CONTENT, WRAP_CONTENT);
                action(target, "Move to " + name, () -> review(id));
                return target;
            }
        });
        addView(list, new LayoutParams(MATCH_PARENT, 0, 1));
    }

    private void review(long destination) {
        header("Review move", this::choose);
        LinearLayout target = row();
        target.addView(text("To   ", 14, MUTED, false), WRAP_CONTENT, MATCH_PARENT);
        TextView bag = text(data.bagName(destination), 16, IVORY, true);
        bag.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        target.addView(bag, new LayoutParams(0, MATCH_PARENT, 1));
        addView(target, new LayoutParams(MATCH_PARENT, 0, 1));
        TextView confirm = button("", "Confirm move", () -> send("move", destination, amount));
        confirm.setTextColor(INK);
        confirm.setBackground(ripple(GOLD));
        if (item.amount > 1) {
            SeekBar slider = new SeekBar(getContext());
            slider.setFocusable(false);
            slider.setMax(item.amount - 1);
            slider.setProgress(amount - 1);
            slider.setProgressTintList(ColorStateList.valueOf(GOLD));
            slider.setThumbTintList(ColorStateList.valueOf(GOLD));
            slider.setContentDescription("Quantity to move");
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    amount = progress + 1;
                    confirm.setText(moveLabel());
                }
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) {}
            });
            LinearLayout step = row();
            step.addView(button("−", "Decrease", () -> slider.incrementProgressBy(-1)), u(43), MATCH_PARENT);
            step.addView(slider, new LayoutParams(0, MATCH_PARENT, 1));
            step.addView(button("+", "Increase", () -> slider.incrementProgressBy(1)), u(43), MATCH_PARENT);
            addView(step, MATCH_PARENT, u(42));
            LinearLayout presets = row();
            preset(presets, "One", () -> slider.setProgress(0));
            preset(presets, "Half", () -> slider.setProgress(item.amount / 2 - 1));
            preset(presets, "All", () -> slider.setProgress(item.amount - 1));
            addView(presets, MATCH_PARENT, u(47));
        }
        confirm.setText(moveLabel());
        addView(confirm, MATCH_PARENT, u(44));
    }

    private String moveLabel() {
        return item.amount > 1 ? "Move " + number.format(amount) + " of " + number.format(item.amount) : "Move item";
    }

    private void preset(LinearLayout row, String name, Runnable action) {
        LayoutParams p = new LayoutParams(0, MATCH_PARENT, 1);
        p.setMargins(u(1), u(3), u(1), u(3));
        row.addView(button(name, name, action), p);
    }

    private ImageView icon(Item row) {
        ImageView icon = new ImageView(getContext());
        icon.setBackgroundColor(SHADE);
        icon.setPadding(u(4), u(4), u(4), u(4));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        CompanionInventoryView.Symbol fallback = new CompanionInventoryView.Symbol(
                row == null || row.bag, row != null && !row.layer.isEmpty());
        if (row == null || art == null) icon.setImageDrawable(fallback);
        else art.bind(icon, row.graphic, row.hue, fallback);
        return icon;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);
        return row;
    }

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(VERTICAL);
        return col;
    }

    private TextView text(String label, int size, int color, boolean bold) {
        TextView text = new TextView(getContext());
        text.setText(label);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setMaxLines(1);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setIncludeFontPadding(false);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(size));
        text.setGravity(Gravity.CENTER_VERTICAL);
        return text;
    }

    private TextView button(String label, String description, Runnable tap) {
        TextView button = text(label, 15, GOLD, true);
        button.setGravity(Gravity.CENTER);
        action(button, description, tap);
        return button;
    }

    private void action(View view, String description, Runnable tap) {
        view.setContentDescription(description);
        view.setBackground(ripple(SHADE));
        view.setOnClickListener(v -> {
            if (!disposed && isShown() && v.isShown() && v.isAttachedToWindow()) tap.run();
        });
        view.setFocusable(false);
    }

    private static RippleDrawable ripple(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x448c713f), new ColorDrawable(color), null);
    }

    private int u(int size) { return Math.max(1, Math.round(size * unit)); }
}
