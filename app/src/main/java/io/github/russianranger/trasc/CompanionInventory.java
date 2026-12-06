package io.github.russianranger.trasc;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A bounded view of the client snapshot. Only count descendants of the current
 * backpack. Equipment, unrelated containers and disconnected/cyclic rows cannot
 * inflate totals or appear among move destinations. */
final class CompanionInventory {
    private static final int MAX_ROWS = 256;
    static final int MAX_TRACKED = 24;
    private static final String PREFS = "thor-inventory-v1";
    private static final Comparator<Item> ORDER = Comparator
            .comparing((Item i) -> !i.bag)
            .thenComparing(i -> i.name, String.CASE_INSENSITIVE_ORDER)
            .thenComparingLong(i -> i.id);

    static final class Item {
        final long id, parent, key;
        final int graphic, hue, amount;
        final String name, layer;
        final boolean bag, loaded, wearable;

        /** The backpack is the root of the item tree and has no row of its own. */
        Item(long packId) {
            id = packId;
            parent = 0; key = -1;
            graphic = hue = 0; amount = 1;
            name = "Backpack"; layer = "";
            bag = true; loaded = wearable = false;
        }

        Item(JSONObject row) {
            id = row.optLong("id");
            parent = row.optLong("parent");
            graphic = row.optInt("graphic", -1);
            hue = row.optInt("hue", 0);
            key = graphic > 0 && graphic <= 65535 && hue >= 0 && hue <= 65535
                    ? ((long)graphic << 16) | hue : -1;
            name = label(row, "name", "Unknown item");
            layer = label(row, "layer", "");
            amount = Math.max(1, row.optInt("amount", 1));
            bag = row.optBoolean("bag");
            loaded = row.optBoolean("loaded");
            wearable = row.optBoolean("wearable");
        }

        private static String label(JSONObject row, String key, String fallback) {
            String s = row.isNull(key) ? "" : row.optString(key).trim();
            if (s.isEmpty()) return fallback;
            return s.length() > 80 ? s.substring(0, Character.isHighSurrogate(s.charAt(79)) ? 79 : 80) : s;
        }
    }

    final long packId, revision;
    final boolean loaded;
    boolean partial, incomplete;
    final List<Item> equipped = new ArrayList<>();
    final Map<Long, Item> bags = new LinkedHashMap<>();
    private final Map<Long, List<Item>> contents = new HashMap<>();
    private final Map<Long, Long> totals = new HashMap<>();

    CompanionInventory(JSONObject data, long playerId) {
        packId = data.optLong("packId");
        revision = data.optLong("revision", -1);
        loaded = data.optBoolean("loaded");
        JSONArray rows = data.optJSONArray("items");
        partial = data.optBoolean("partial") || rows == null || rows.length() > MAX_ROWS;
        Set<Long> ids = new HashSet<>();
        int packed = 0;
        for (int i = 0; rows != null && i < Math.min(rows.length(), MAX_ROWS); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) { partial = true; continue; }
            Item item = new Item(row);
            if (item.id <= 0 || item.id > 0xffffffffL || item.id == packId ||
                    item.id == playerId || !ids.add(item.id)) { partial = true; continue; }
            if (!item.layer.isEmpty()) {
                if (item.parent == playerId) equipped.add(item);
                else partial = true;
            } else {
                contents.computeIfAbsent(item.parent, k -> new ArrayList<>()).add(item);
                packed++;
            }
        }

        ArrayDeque<Long> pending = new ArrayDeque<>();
        if (packId > 0) pending.add(packId);
        int seen = 0;
        while (!pending.isEmpty()) {
            List<Item> children = contents.get(pending.removeFirst());
            if (children == null) continue;
            children.sort(ORDER);
            for (Item item : children) {
                seen++;
                if (item.key >= 0) totals.merge(item.key, (long)item.amount, Long::sum);
                if (item.bag) {
                    bags.put(item.id, item);
                    pending.addLast(item.id);
                    if (!item.loaded && !contents.containsKey(item.id)) incomplete = true;
                }
            }
        }
        partial |= seen != packed;
        incomplete |= partial || packId <= 0 || (!loaded && seen == 0);
    }

    List<Item> children(long container) {
        return contents.getOrDefault(container, Collections.emptyList());
    }

    /** Only own containers are eligible. Exclude the current location and
     * the complete subtree of a selected bag, including unopened children. */
    List<Long> destinations(Item item) {
        List<Long> result = new ArrayList<>();
        if (packId <= 0 || item.id == packId || !item.layer.isEmpty()) return result;
        if (packId != item.parent) result.add(packId);
        for (Item bag : bags.values()) {
            if (bag.id == item.parent) continue;
            Item ancestor = bag;
            while (ancestor != null && ancestor.id != item.id) ancestor = bags.get(ancestor.parent);
            if (ancestor == null) result.add(bag.id);
        }
        return result;
    }

    String bagName(long id) {
        Item bag = bags.get(id);
        if (bag == null) return "Backpack";
        // Two visually identical pouches can be side by side. Keep their
        // identifiers stable even when the client reorders its item list.
        for (Item other : bags.values()) {
            if ("Backpack".equalsIgnoreCase(bag.name) || (other != bag && other.name.equalsIgnoreCase(bag.name)))
                return bag.name + " · #" + Long.toHexString(id);
        }
        return bag.name;
    }

    String total(Item item) {
        long n = totals.getOrDefault(item.key, 0L);
        if (incomplete && n == 0) return "?";
        return (incomplete ? "≥" : "") + n;
    }

    // Track appearance rather than serial numbers. Splitting/merging stacks and
    // changing labels after a tooltip loads must not break an existing pin.
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String identity(JSONObject snapshot) {
        String value = snapshot.optLong("playerId") + "\n" + snapshot.optString("name", "");
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    static LinkedHashMap<Long, Item> readPins(Context context, String character) {
        LinkedHashMap<Long, Item> pins = new LinkedHashMap<>();
        String saved = prefs(context).getString(character, null);
        if (saved == null || saved.length() > 32768) return pins;
        try {
            JSONArray values = new JSONArray(saved);
            for (int i = 0; i < Math.min(values.length(), MAX_TRACKED); i++) {
                Item item = new Item(values.getJSONObject(i));
                if (item.key >= 0) pins.put(item.key, item);
            }
        } catch (JSONException invalid) { pins.clear(); }
        return pins;
    }

    static void writePins(Context context, String character, Map<Long, Item> pins) {
        SharedPreferences.Editor edit = prefs(context).edit();
        if (pins.isEmpty()) { edit.remove(character).apply(); return; }
        JSONArray rows = new JSONArray();
        try {
            for (Item item : pins.values()) {
                rows.put(new JSONObject().put("name", item.name)
                        .put("graphic", item.graphic).put("hue", item.hue));
            }
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        edit.putString(character, rows.toString()).apply();
    }
}
