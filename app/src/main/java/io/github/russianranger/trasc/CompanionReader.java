package io.github.russianranger.trasc;

import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HashMap;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Private session snapshots and single-use Pack requests. No WebView or log payloads. */
final class CompanionReader implements AutoCloseable {
    interface Listener { void update(JSONObject snapshot, String message); }
    private static final int LIMIT = 128 * 1024;
    private static final long STALE_MS = 4000;
    private static final long ACTION_AGE_MS = 2500;
    private static final AtomicLong LAST_ID = new AtomicLong();
    // Serializing marker changes prevents a closing window from disabling a newly attached window.
    private static final ScheduledThreadPoolExecutor IO = new ScheduledThreadPoolExecutor(1, task -> {
        Thread t = new Thread(task, "Memento companion reader");
        t.setDaemon(true);
        return t;
    });
    static {
        IO.setRemoveOnCancelPolicy(true);
        IO.setKeepAliveTime(10, TimeUnit.SECONDS);
        IO.allowCoreThreadTimeOut(true);
    }
    private static volatile CompanionReader owner;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Path file, marker, status, mailbox;
    private final String session;
    private final Listener listener;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final FileObserver observer;
    private volatile boolean closed;
    private ScheduledFuture<?> watchdog;
    private long lastSeen, seq;
    private boolean hasData;
    private String notice;
    private JSONObject displayed;
    private long displayedAt;
    private final AtomicReference<ItemRequest> inFlight = new AtomicReference<>();
    private volatile JSONObject latest;

    @SuppressWarnings("deprecation") // The File overload requires API 29.
    CompanionReader(File run, String session, Listener listener) {
        this.listener = listener;
        this.session = session;
        file = run.toPath().resolve("companion.json");
        marker = run.toPath().resolve("companion.visible");
        status = run.toPath().resolve("status.json");
        mailbox = run.toPath().resolve("companion.item.json");
        observer = new FileObserver(run.getAbsolutePath(), FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
            @Override public void onEvent(int event, String name) {
                if ("companion.json".equals(name) && !closed && pending.compareAndSet(false, true)) {
                    IO.execute(() -> { pending.set(false); poll(); });
                }
            }
        };
    }

    void start() {
        IO.execute(() -> {
            if (closed) return;
            try {
                if (!sessionDirectory()) throw new IOException();
                JSONObject launch = read(status);
                JSONObject config = launch == null ? null : launch.optJSONObject("companion");
                if (config != null && !config.optBoolean("active")) {
                    deliver(null, config.optString("reason", "Second screen unavailable for this client."));
                    return;
                }
                // A resumed panel must wait for a fresh update, even after a quick character switch.
                JSONObject old = read(file);
                if (valid(old)) seq = old.optLong("seq");
                owner = this;
                Files.deleteIfExists(mailbox);
                observer.startWatching();
                Files.write(marker, session.getBytes(StandardCharsets.US_ASCII),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                lastSeen = SystemClock.elapsedRealtime();
                // Recover from missed directory notifications and blank a hung or stopped client.
                watchdog = IO.scheduleWithFixedDelay(this::poll, 1, 1, TimeUnit.SECONDS);
            } catch (IOException | RuntimeException error) {
                deliver(null, "Second screen could not start. Hide and show it to retry.");
            }
        });
    }

    private boolean sessionDirectory() {
        return Files.isDirectory(file.getParent(), LinkOption.NOFOLLOW_LINKS);
    }

    private static byte[] readBytes(Path path, int limit) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (SeekableByteChannel stream = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = stream.size();
            if (size < 2 || size > limit) return null;
            ByteBuffer bytes = ByteBuffer.allocate((int) size);
            while (bytes.hasRemaining()) if (stream.read(bytes) <= 0) return null;
            return bytes.array();
        }
    }

    static JSONObject read(Path path) {
        try {
            byte[] bytes = readBytes(path, LIMIT);
            return bytes == null ? null : new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception | StackOverflowError error) { return null; }
    }

    private boolean valid(JSONObject value) {
        return value != null && value.optInt("v") == 1 && session.equals(value.optString("session"))
                && value.optLong("seq") > 0 && value.opt("inGame") instanceof Boolean;
    }

    private static boolean serial(long n) { return n > 0 && n < 0xffffffffL; }

    private static final class ItemRequest {
        final long id, requestedAt, frameAt, player, seq, revision, item, destination, pack;
        final String action;
        final int amount;
        final JSONObject selected, target;

        ItemRequest(JSONObject frame, long frameAt, String action, long item, long destination, int amount) {
            requestedAt = SystemClock.elapsedRealtime();
            id = LAST_ID.updateAndGet(n -> Math.max(n + 1, requestedAt));
            this.frameAt = frameAt;
            player = frame.optLong("playerId");
            seq = frame.optLong("seq");
            JSONObject inventory = frame.optJSONObject("inventory");
            pack = inventory.optLong("packId");
            revision = inventory.optLong("revision");
            this.item = item;
            this.destination = destination;
            this.action = action;
            this.amount = amount;
            JSONArray items = inventory.optJSONArray("items");
            selected = find(items, item);
            target = find(items, destination);
        }

        private static JSONObject find(JSONArray rows, long id) {
            if (rows == null || rows.length() > 192) return null;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && row.optLong("id") == id) return row;
            }
            return null;
        }

        private static boolean unchanged(JSONObject from, JSONObject to) {
            if (from == null || to == null) return false;
            return from == to || (from.optLong("parent") == to.optLong("parent") &&
                    from.optInt("graphic") == to.optInt("graphic") && from.optInt("hue") == to.optInt("hue") &&
                    from.optInt("amount") == to.optInt("amount") && from.optString("layer").equals(to.optString("layer")));
        }

        byte[] encode(String session) throws JSONException {
            return new JSONObject().put("v", 1).put("session", session).put("seq", seq).put("id", id)
                    .put("playerId", player).put("revision", revision).put("itemId", item)
                    .put("action", action).put("destination", destination).put("amount", amount)
                    .toString().getBytes(StandardCharsets.UTF_8);
        }

        // The client performs the final check against live game objects. On Android,
        // allow only the character's visible equipment and reachable backpack tree.
        boolean matches(JSONObject frame) {
            if (!frame.optBoolean("inGame") || !Boolean.TRUE.equals(frame.opt("itemActions")) ||
                    frame.optLong("seq") < seq || frame.optLong("playerId") != player) return false;
            JSONObject inventory = frame.optJSONObject("inventory");
            if (!serial(player) || !serial(pack) || !serial(item) || item == player || revision <= 0 ||
                    inventory == null || inventory.optLong("revision") != revision || inventory.optLong("packId") != pack)
                return false;
            if (item == pack) return action.equals("use") && destination == 0 && amount == 1;
            JSONArray items = inventory.optJSONArray("items");
            if (items == null || items.length() > 192) return false;
            HashMap<Long, JSONObject> rows = new HashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject row = items.optJSONObject(i);
                if (row == null || rows.put(row.optLong("id"), row) != null) return false;
            }
            JSONObject row = rows.get(item);
            if (!unchanged(selected, row) || amount < 1 || amount > 65535 || amount > row.optInt("amount") ||
                    "Mount".equals(row.optString("layer"))) return false;
            boolean equipped = !row.optString("layer", "").isEmpty();
            long parent = row.optLong("parent");
            if (equipped ? parent != player : !inPack(rows, parent)) return false;
            switch (action) {
                case "use": return destination == 0 && amount == 1;
                case "equip": return !equipped && row.optBoolean("wearable") && destination == 0 && amount == 1;
                case "unequip": return equipped && destination == pack && amount == 1;
                case "move": return !equipped && serial(destination) && parent != destination &&
                        (destination == pack || unchanged(target, rows.get(destination))) && inPack(rows, destination);
                default: return false;
            }
        }

        private boolean inPack(HashMap<Long, JSONObject> rows, long id) {
            for (int n = 0; n <= rows.size(); n++) {
                if (id == pack) return true;
                JSONObject bag = rows.get(id);
                if (id == item || bag == null || !bag.optBoolean("bag")) return false;
                id = bag.optLong("parent");
            }
            return false;
        }
    }

    // Called on the UI thread. A positive id confirms queuing only. The matching
    // itemResult in a later frame is the client's receipt, even after it takes the file.
    long requestItem(JSONObject snapshot, String action, long itemId, long destination, int amount) {
        if (closed || owner != this || snapshot == null || snapshot != displayed || action == null ||
                snapshot.optJSONObject("inventory") == null || inFlight.get() != null ||
                SystemClock.elapsedRealtime() - displayedAt >= ACTION_AGE_MS) return 0;
        ItemRequest request = new ItemRequest(snapshot, displayedAt, action, itemId, destination, amount);
        JSONObject current = latest;
        if (!request.matches(snapshot) || current == null || (current != snapshot && !request.matches(current)) ||
                !inFlight.compareAndSet(null, request)) return 0;
        IO.execute(() -> publish(request));
        return request.id;
    }

    private void publish(ItemRequest request) {
        if (closed || owner != this || inFlight.get() != request || !sessionDirectory()) return;
        Path temporary = null;
        try {
            temporary = Files.createTempFile(file.getParent(), "companion.item.", ".tmp");
            Files.write(temporary, request.encode(session), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            JSONObject current = read(file);
            byte[] visible = readBytes(marker, 32);
            if (!valid(current) || current.optLong("seq") < seq || !request.matches(current) ||
                    visible == null || !session.equals(new String(visible, StandardCharsets.US_ASCII)) ||
                    Files.exists(mailbox, LinkOption.NOFOLLOW_LINKS) || closed ||
                    SystemClock.elapsedRealtime() - request.frameAt >= ACTION_AGE_MS) return;
            Files.move(temporary, mailbox, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
        } catch (IOException | RuntimeException | JSONException ignored) {
            // No retry. A late replay could use an item after the player switched views.
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    private void clearRequest() {
        if (owner != this) return;
        try { if (sessionDirectory()) Files.deleteIfExists(mailbox); } catch (IOException ignored) { }
        inFlight.set(null);
    }

    private void poll() {
        if (closed || owner != this) return;
        long now = SystemClock.elapsedRealtime();
        ItemRequest request = inFlight.get();
        if (request != null && now - request.requestedAt >= STALE_MS) clearRequest();
        if (!sessionDirectory()) { deliver(null, "Waiting for TazUO updates…"); return; }
        JSONObject value = read(file);
        if (valid(value) && value.optLong("seq") > seq) {
            lastSeen = now;
            seq = value.optLong("seq");
            if (value.optBoolean("inGame") && value.has("playerId"))
                deliver(value, "");
            else deliver(null, "Waiting for your character…");
        } else if (now - lastSeen >= STALE_MS) {
            JSONObject state = read(status);
            JSONObject config = state == null ? null : state.optJSONObject("companion");
            if (config != null && !config.optBoolean("active"))
                deliver(null, config.optString("reason", "Second screen unavailable for this client."));
            else deliver(null, "Waiting for TazUO updates…");
        }
    }

    private void deliver(JSONObject value, String message) {
        if (closed || (value == null && !hasData && message.equals(notice))) return;
        latest = value;
        ItemRequest request = inFlight.get();
        if (request != null) {
            JSONObject result = value == null ? null : value.optJSONObject("itemResult");
            if (value == null || value.optLong("playerId") != request.player ||
                    (result != null && result.optLong("id") == request.id)) clearRequest();
        }
        hasData = value != null;
        notice = message;
        main.removeCallbacksAndMessages(null);
        long arrived = SystemClock.elapsedRealtime();
        main.post(() -> {
            if (closed) return;
            displayed = value;
            displayedAt = arrived;
            listener.update(value, message);
        });
    }

    @Override public void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        IO.execute(() -> {
            observer.stopWatching();
            if (watchdog != null) watchdog.cancel(false);
            if (owner == this) {
                clearRequest();
                owner = null;
                try { if (sessionDirectory()) Files.deleteIfExists(marker); } catch (IOException ignored) { }
            }
        });
    }
}
