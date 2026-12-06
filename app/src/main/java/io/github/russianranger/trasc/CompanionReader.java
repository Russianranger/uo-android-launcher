package io.github.russianranger.trasc;

import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Private, one-way session mailbox. No game payload goes through the launcher WebView or logs. */
final class CompanionReader implements AutoCloseable {
    interface Listener { void update(JSONObject snapshot, String message); }
    private static final int LIMIT = 128 * 1024;
    private static final long STALE_MS = 4000;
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
    private static CompanionReader owner;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Path file, marker, status;
    private final String session;
    private final Listener listener;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final FileObserver observer;
    private volatile boolean closed;
    private ScheduledFuture<?> watchdog;
    private long lastSeen, seq;
    private boolean hasData;
    private String notice;

    @SuppressWarnings("deprecation") // The File overload requires API 29.
    CompanionReader(File run, String session, Listener listener) {
        this.listener = listener;
        this.session = session;
        file = run.toPath().resolve("companion.json");
        marker = run.toPath().resolve("companion.visible");
        status = run.toPath().resolve("status.json");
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

    static JSONObject read(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (SeekableByteChannel stream = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = stream.size();
            if (size < 2 || size > LIMIT) return null;
            ByteBuffer bytes = ByteBuffer.allocate((int) size);
            while (bytes.hasRemaining()) if (stream.read(bytes) <= 0) return null;
            return new JSONObject(new String(bytes.array(), StandardCharsets.UTF_8));
        } catch (Exception | StackOverflowError error) { return null; }
    }

    private boolean valid(JSONObject value) {
        return value != null && value.optInt("v") == 1 && session.equals(value.optString("session"))
                && value.optLong("seq") > 0 && value.opt("inGame") instanceof Boolean;
    }

    private void poll() {
        if (closed || owner != this) return;
        long now = SystemClock.elapsedRealtime();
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
        hasData = value != null;
        notice = message;
        main.removeCallbacksAndMessages(null);
        main.post(() -> { if (!closed) listener.update(value, message); });
    }

    @Override public void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        IO.execute(() -> {
            observer.stopWatching();
            if (watchdog != null) watchdog.cancel(false);
            if (owner == this) {
                owner = null;
                try { Files.deleteIfExists(marker); } catch (IOException ignored) { }
            }
        });
    }
}
