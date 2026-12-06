package io.github.russianranger.trasc;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.Objects;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Non-focusable lower screen. Only explicit Actions or Pack taps send client input. */
final class CompanionPresentation extends Presentation {
    private static final int INK = 0xff10191c, SHADE = 0xff192629, LINE = 0xff354344;
    private static final int GOLD = 0xffdbb974, IVORY = 0xfff1ead7, MUTED = 0xffb2c4bf;
    private static final int RED = 0xffef8077, BLUE = 0xff7dbbfa, GREEN = 0xff8fd3a2;
    private static final String[] PAGES = {"map", "status", "skills", "journal", "inventory", "actions"};
    private static final String[] LABELS = {"Map", "Status", "Skills", "Journal", "Pack", "Actions"};
    private static final String DASH = "—";
    private final File clientRoot;
    private final boolean persistentVitals;
    private final NumberFormat integer = NumberFormat.getIntegerInstance(Locale.US);
    private final NumberFormat points = NumberFormat.getNumberInstance(Locale.US);
    private final View[] pages = new View[PAGES.length];
    private final TextView[] tabs = new TextView[PAGES.length];
    private final Vital[] vitals = new Vital[3];
    private final float unit;
    private FrameLayout body;
    private LinearLayout strip;
    private TextView waiting, player, gold, weight, effects;
    private Entries skills, journal;
    private CompanionMapView map;
    private final CompanionActionsView.Host actionHost;
    private final CompanionInventoryView.Host itemHost;
    private CompanionInventoryView inventory;
    private CompanionActionsView actions;
    private TextView tracked;
    private long shownRevision = Long.MIN_VALUE, receivedAt;
    private boolean closed;
    private JSONObject latest;
    private int selected;

    CompanionPresentation(Activity host, Display display, File clientRoot, String page, boolean persistentVitals) {
        super(host, display, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        this.clientRoot = clientRoot;
        this.actionHost = host instanceof CompanionActionsView.Host ? (CompanionActionsView.Host)host : null;
        this.itemHost = host instanceof CompanionInventoryView.Host ? (CompanionInventoryView.Host)host : null;
        CompanionInventoryView.preload(getContext());
        this.persistentVitals = persistentVitals;
        for (int i = 0; i < PAGES.length; i++) if (PAGES[i].equals(page)) selected = i;
        // The Thor can run its panels at different logical densities. Size against the
        // presentation's own bounds so the small physical screen keeps usable touch targets.
        DisplayMetrics metrics = getContext().getResources().getDisplayMetrics();
        unit = Math.min(metrics.widthPixels / 400f, metrics.heightPixels / 344f);
        points.setMinimumFractionDigits(1);
        points.setMaximumFractionDigits(1);
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setBackgroundDrawable(new ColorDrawable(INK));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout root = column();
        root.setBackgroundColor(INK);
        strip = row();
        strip.setBackgroundColor(SHADE);
        strip.setPadding(u(8), u(5), u(8), u(6));
        vitals[0] = new Vital("Health", "hits", RED);
        vitals[1] = new Vital("Mana", "mana", BLUE);
        vitals[2] = new Vital("Stamina", "stamina", GREEN);
        root.addView(strip, MATCH_PARENT, WRAP_CONTENT);
        tracked = text(13, GOLD, true);
        tracked.setPadding(u(7), 0, u(7), 0);
        tracked.setSingleLine();
        tracked.setEllipsize(TextUtils.TruncateAt.END);
        tracked.setGravity(Gravity.CENTER);
        tracked.setBackgroundColor(SHADE);
        tracked.setVisibility(View.GONE);
        tracked.setAutoSizeTextTypeUniformWithConfiguration(u(10), u(13), 1, TypedValue.COMPLEX_UNIT_PX);
        root.addView(tracked, MATCH_PARENT, u(24));
        body = new FrameLayout(getContext());
        waiting = text(16, MUTED, false);
        waiting.setGravity(Gravity.CENTER);
        waiting.setPadding(u(22), u(12), u(22), u(12));
        body.addView(waiting, MATCH_PARENT, MATCH_PARENT);
        root.addView(body, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        root.addView(rule(), MATCH_PARENT, u(1));
        LinearLayout navigation = row();
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            TextView tab = text(13, GOLD, true);
            tab.setPadding(u(2), 0, u(2), 0);
            tab.setSingleLine();
            tab.setAutoSizeTextTypeUniformWithConfiguration(u(10), u(13), 1, TypedValue.COMPLEX_UNIT_PX);
            tab.setGravity(Gravity.CENTER);
            tab.setTypeface(Typeface.SERIF, Typeface.BOLD);
            tab.setText(LABELS[i]);
            tab.setOnClickListener(v -> select(index));
            navigation.addView(tab, part(1, u(50)));
            tabs[i] = tab;
        }
        root.addView(navigation, MATCH_PARENT, WRAP_CONTENT);
        setContentView(root);
        select(selected);
        update(null, "Waiting for your character…");
    }

    @Override protected void onStart() {
        super.onStart();
        getWindow().setLayout(MATCH_PARENT, MATCH_PARENT);
    }

    String page() { return PAGES[selected]; }

    private boolean acceptsInput(String requestedPage, long maxAge) {
        return !closed && isShowing() && getDisplay().isValid() && getDisplay().getState() == Display.STATE_ON &&
                requestedPage.equals(page()) && latest != null && latest.optLong("playerId") > 0 &&
                SystemClock.elapsedRealtime() - receivedAt < maxAge;
    }

    boolean canTap() { return acceptsInput("actions", 4000); }

    boolean canRequestItem(JSONObject snapshot) {
        return acceptsInput("inventory", 3000) && latest == snapshot && latest.optBoolean("itemActions");
    }

    void close() {
        closed = true;
        if (actions != null) actions.close();
        if (inventory != null) inventory.close();
        if (map != null) map.close();
        map = null;
        latest = null;
    }

    private void select(int index) {
        if (closed) return;
        if (selected != index) {
            shownRevision = Long.MIN_VALUE;
            if (actions != null && "actions".equals(page())) actions.clear();
            if (inventory != null && "inventory".equals(page())) inventory.hideActions();
        }
        selected = index;
        for (int i = 0; i < tabs.length; i++) {
            boolean active = i == selected;
            tabs[i].setSelected(active);
            tabs[i].setTextColor(active ? INK : GOLD);
            tabs[i].setBackground(new RippleDrawable(ColorStateList.valueOf(0x448c713f),
                    new ColorDrawable(active ? GOLD : SHADE), null));
            if (pages[i] != null) pages[i].setVisibility(active && latest != null ? View.VISIBLE : View.GONE);
        }
        if (latest != null) render();
    }

    void update(JSONObject snapshot, String message) {
        if (closed) return;
        if (snapshot == null || !snapshot.optBoolean("inGame")) {
            if (latest != null) clearPlayer();
            strip.setVisibility(View.GONE);
            set(waiting, TextUtils.isEmpty(message) ? "Waiting for your character…" : message);
            waiting.setVisibility(View.VISIBLE);
            return;
        }
        if (latest != null && (!Objects.equals(latest.opt("playerId"), snapshot.opt("playerId")) ||
                !Objects.equals(latest.opt("name"), snapshot.opt("name")))) clearPlayer();
        receivedAt = SystemClock.elapsedRealtime();
        latest = snapshot;
        waiting.setVisibility(View.GONE);
        render();
    }

    private void clearPlayer() {
        latest = null;
        shownRevision = Long.MIN_VALUE;
        tracked.setVisibility(View.GONE);
        tracked.setText("");
        if (inventory != null) inventory.clear();
        if (actions != null) actions.clear();
        if (map != null) map.clear();
        if (skills != null) skills.replace(null);
        if (journal != null) journal.replace(null);
        for (View page : pages) if (page != null) page.setVisibility(View.GONE);
    }

    private void updateTracked() {
        if (selected > 1) {
            tracked.setVisibility(View.GONE);
            return;
        }
        JSONObject pack = latest.optJSONObject("inventory");
        long revision = pack == null ? -1 : pack.optLong("revision", -2);
        if (revision != -2 && revision == shownRevision) return;
        shownRevision = revision;
        String value = CompanionInventoryView.trackedSummary(getContext(), latest);
        set(tracked, value);
        tracked.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void render() {
        updateTracked();
        boolean showVitals = persistentVitals || selected == 1;
        strip.setVisibility(showVitals ? View.VISIBLE : View.GONE);
        if (showVitals) for (Vital vital : vitals) vital.update(latest);
        if (pages[selected] == null) {
            switch (selected) {
                case 0: pages[0] = map = new CompanionMapView(getContext(), clientRoot); break;
                case 1: pages[1] = statusPage(); break;
                case 2: pages[2] = entriesPage(skills = new Entries(false)); break;
                case 3: pages[3] = entriesPage(journal = new Entries(true)); break;
                case 4: pages[4] = inventory = new CompanionInventoryView(getContext(), clientRoot, itemHost); break;
                case 5: pages[5] = actions = new CompanionActionsView(getContext(), actionHost); break;
            }
            body.addView(pages[selected], MATCH_PARENT, MATCH_PARENT);
        }
        pages[selected].setVisibility(View.VISIBLE);
        switch (selected) {
            case 0: map.update(latest); break;
            case 1: updateStatus(); break;
            case 2: skills.replace(latest.optJSONArray("skills")); break;
            case 3: journal.replace(latest.optJSONArray("journal")); break;
            case 4: inventory.update(latest); break;
            case 5: actions.update(latest); break;
        }
    }

    private final class Vital {
        private final String key;
        private final TextView value;
        private final ProgressBar bar;
        Vital(String title, String key, int color) {
            this.key = key;
            LinearLayout cell = column();
            cell.setPadding(u(6), 0, u(6), 0);
            TextView label = text(13, color, true);
            label.setText(title);
            cell.addView(label);
            value = text(18, IVORY, true);
            value.setSingleLine();
            value.setAutoSizeTextTypeUniformWithConfiguration(u(11), u(18), 1, TypedValue.COMPLEX_UNIT_PX);
            cell.addView(value, MATCH_PARENT, u(24));
            bar = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
            bar.setProgressTintList(ColorStateList.valueOf(color));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
            bar.setIndeterminate(false);
            bar.setPadding(0, 0, 0, 0);
            cell.addView(bar, MATCH_PARENT, u(8));
            strip.addView(cell, part(1, WRAP_CONTENT));
        }

        void update(JSONObject snapshot) {
            int current = snapshot.optInt(key, -1), max = snapshot.optInt(key + "Max", -1);
            set(value, number(current) + " / " + number(max));
            bar.setMax(Math.max(1, max));
            bar.setProgress(max > 0 ? Math.max(0, current) : 0);
        }
    }

    private View statusPage() {
        ScrollView scroll = new ScrollView(getContext());
        LinearLayout content = column();
        content.setPadding(u(15), u(10), u(15), u(12));
        player = text(22, IVORY, true);
        player.setTypeface(Typeface.SERIF, Typeface.BOLD);
        content.addView(player);
        LinearLayout wealth = row();
        wealth.setPadding(0, u(9), 0, u(11));
        gold = stat(wealth, "Gold");
        weight = stat(wealth, "Weight");
        content.addView(wealth);
        content.addView(rule(), MATCH_PARENT, u(1));
        TextView heading = text(14, GOLD, true);
        heading.setText("Active effects");
        heading.setPadding(0, u(10), 0, u(4));
        content.addView(heading);
        effects = text(16, IVORY, false);
        effects.setLineSpacing(u(5), 1f);
        content.addView(effects);
        scroll.addView(content);
        return scroll;
    }

    private TextView stat(LinearLayout parent, String label) {
        LinearLayout group = column();
        TextView title = text(14, GOLD, true);
        title.setText(label);
        group.addView(title);
        TextView value = text(19, IVORY, true);
        group.addView(value);
        parent.addView(group, part(1, WRAP_CONTENT));
        return value;
    }

    private void updateStatus() {
        set(player, readable(latest, "name", "Adventurer"));
        set(gold, number(latest.optLong("gold", -1)));
        set(weight, number(latest.optLong("weight", -1)) + " / " + number(latest.optLong("weightMax", -1)));
        JSONArray buffs = latest.optJSONArray("buffs");
        StringBuilder names = new StringBuilder();
        if (buffs != null) for (int i = 0; i < buffs.length(); i++) {
            JSONObject buff = buffs.optJSONObject(i);
            if (buff == null) continue;
            if (names.length() > 0) names.append('\n');
            names.append(readable(buff, "name", "Effect " + buff.optString("id")));
        }
        set(effects, names.length() == 0 ? "No active effects" : names.toString());
    }

    private View entriesPage(Entries adapter) {
        LinearLayout content = column();
        if (!adapter.messages) {
            LinearLayout heading = skillRow(true);
            heading.setBackgroundColor(SHADE);
            content.addView(heading, MATCH_PARENT, WRAP_CONTENT);
        }
        FrameLayout container = new FrameLayout(getContext());
        TextView empty = text(15, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setText(adapter.messages ? "New journal entries will appear here." : "Waiting for skill data…");
        container.addView(empty, MATCH_PARENT, MATCH_PARENT);
        ListView list = new ListView(getContext());
        list.setDivider(new ColorDrawable(LINE));
        list.setDividerHeight(u(1));
        list.setEmptyView(empty);
        if (adapter.messages) {
            list.setStackFromBottom(true);
            list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        }
        list.setAdapter(adapter);
        container.addView(list, MATCH_PARENT, MATCH_PARENT);
        content.addView(container, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        return content;
    }

    private LinearLayout skillRow(boolean heading) {
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(u(11), u(7), u(11), u(7));
        String[] titles = {"Skill", "Base", "Now", "Cap", "Gain"};
        for (int i = 0; i < titles.length; i++) {
            TextView field = text(heading ? 13 : 15, heading ? GOLD : i == 2 ? IVORY : MUTED, heading || i == 2);
            if (heading) field.setText(titles[i]);
            if (i > 0) field.setGravity(Gravity.END);
            row.addView(field, part(i == 0 ? 40 : 15, WRAP_CONTENT));
        }
        return row;
    }

    private LinearLayout journalRow() {
        LinearLayout row = column();
        row.setPadding(u(12), u(7), u(12), u(8));
        LinearLayout byline = row();
        TextView speaker = text(13, GOLD, true);
        speaker.setSingleLine();
        speaker.setEllipsize(TextUtils.TruncateAt.END);
        byline.addView(speaker, part(1, WRAP_CONTENT));
        byline.addView(text(13, MUTED, false), WRAP_CONTENT, WRAP_CONTENT);
        row.addView(byline);
        row.addView(text(16, IVORY, false));
        return row;
    }

    /** Only bind visible rows. Changes in position or vitals must not reset a scrolled list. */
    private final class Entries extends BaseAdapter {
        private final boolean messages;
        private final String[] fields;
        private JSONArray data;

        Entries(boolean messages) {
            this.messages = messages;
            fields = messages ? new String[]{"time", "name", "text"}
                    : new String[]{"id", "name", "base", "value", "cap", "gain"};
        }

        void replace(JSONArray next) {
            if (sameRows(next)) return;
            data = next;
            notifyDataSetChanged();
        }

        private boolean sameRows(JSONArray next) {
            if (data == next) return true;
            if (next == null || data == null || next.length() != data.length()) return false;
            for (int i = 0; i < next.length(); i++) {
                JSONObject a = getItem(i), b = next.optJSONObject(i);
                if (a == null || b == null) return false;
                for (String key : fields) if (!Objects.equals(a.opt(key), b.opt(key))) return false;
            }
            return true;
        }

        @Override public int getCount() { return data == null ? 0 : data.length(); }
        @Override public JSONObject getItem(int i) { return data.optJSONObject(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View recycled, ViewGroup parent) {
            LinearLayout row = (LinearLayout) recycled;
            if (row == null) row = messages ? journalRow() : skillRow(false);
            JSONObject item = getItem(i);
            if (item == null) item = new JSONObject();
            if (messages) {
                LinearLayout byline = (LinearLayout) row.getChildAt(0);
                set((TextView) byline.getChildAt(0), readable(item, "name", "Journal"));
                set((TextView) byline.getChildAt(1), readable(item, "time", ""));
                set((TextView) row.getChildAt(1), readable(item, "text", ""));
            } else {
                set((TextView) row.getChildAt(0), readable(item, "name", "Skill " + item.optString("id")));
                for (int j = 1; j < 5; j++) {
                    TextView field = (TextView) row.getChildAt(j);
                    double value = item.optDouble(fields[j + 1], Double.NaN);
                    if (j == 4) field.setTextColor(value > 0 ? GREEN : value < 0 ? RED : MUTED);
                    set(field, Double.isFinite(value) ? (j == 4 && value > 0 ? "+" : "") + points.format(value) : DASH);
                }
            }
            return row;
        }
    }

    private String number(long value) { return value < 0 ? DASH : integer.format(value); }
    private int u(int size) { return Math.max(1, Math.round(size * unit)); }
    private static String readable(JSONObject item, String key, String fallback) {
        String value = item.isNull(key) ? "" : item.optString(key, "").trim();
        return value.isEmpty() ? fallback : value;
    }
    private static void set(TextView label, String value) {
        if (!TextUtils.equals(label.getText(), value)) label.setText(value);
    }
    private TextView text(int size, int color, boolean bold) {
        TextView label = new TextView(getContext());
        label.setTextColor(color);
        label.setIncludeFontPadding(false);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(size));
        if (bold) label.setTypeface(Typeface.DEFAULT_BOLD);
        return label;
    }
    private View rule() {
        View line = new View(getContext());
        line.setBackgroundColor(LINE);
        return line;
    }
    private LinearLayout column() {
        LinearLayout container = row();
        container.setOrientation(LinearLayout.VERTICAL);
        return container;
    }
    private LinearLayout row() { return new LinearLayout(getContext()); }
    private static LinearLayout.LayoutParams part(int weight, int height) {
        return new LinearLayout.LayoutParams(0, height, weight);
    }
}
