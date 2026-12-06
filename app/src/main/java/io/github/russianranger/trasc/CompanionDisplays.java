package io.github.russianranger.trasc;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.widget.Button;

import org.json.JSONObject;

/** Owns the lower window and its feed. All lifecycle and display callbacks run on the UI thread. */
final class CompanionDisplays implements DisplayManager.DisplayListener {
    private static final String TAG = "MementoCompanion";
    private final Activity host;
    private final ClientRuntime runtime;
    private final DisplayManager manager;
    private final Button toggle;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reconcile = this::refresh;
    private boolean resumed, listening, hidden, blocked;
    private String page;
    private CompanionPresentation panel;
    private CompanionReader reader;

    CompanionDisplays(Activity host, ClientRuntime runtime, Button toggle) {
        this.host = host;
        this.runtime = runtime;
        this.toggle = toggle;
        manager = host.getSystemService(DisplayManager.class);
        page = runtime.companionPage;
        toggle.setOnClickListener(v -> {
            hidden = panel != null;
            refresh();
        });
    }

    private boolean attached() {
        return resumed && !hidden && !blocked && panel != null && reader != null &&
                runtime.companionEnabled && !host.isFinishing() && !host.isDestroyed();
    }

    boolean canTap() { return attached() && panel.canTap(); }

    long requestItem(JSONObject snapshot, String action, long itemId, long destination, int amount) {
        if (!attached() || !panel.canRequestItem(snapshot)) return 0;
        return reader.requestItem(snapshot, action, itemId, destination, amount);
    }

    void resume() {
        resumed = true;
        refresh();
    }

    void pause() {
        resumed = false;
        stop();
    }

    // Use the activity's existing status refresh. Do not poll the session directory on the UI thread.
    String clientStatus(JSONObject launch) {
        boolean stopped = !runtime.alive() || (launch != null && launch.has("error"));
        JSONObject config = launch == null ? null : launch.optJSONObject("companion");
        if (!stopped && (config == null || config.optBoolean("active"))) return "";
        if (!blocked) {
            blocked = true;
            stop();
            toggle.setEnabled(false);
            toggle.setText("Second screen unavailable");
        }
        return stopped ? "" : "\nSecond screen · " + config.optString("reason",
                "Use the supported TazUO client with Smooth world loading enabled.");
    }

    private void stop() {
        main.removeCallbacks(reconcile);
        if (listening) {
            manager.unregisterDisplayListener(this);
            listening = false;
        }
        detach();
    }

    // Use physical mode, not Android's density-scaled window or a boot-specific display ID.
    // Never send game information to an arbitrary presentation device such as USB-C glasses.
    static boolean thorMode(int width, int height) {
        return Math.max(width, height) == 1240 && Math.min(width, height) == 1080;
    }

    @SuppressWarnings("deprecation") // The decor may not yet be attached during the first onResume.
    private Display findPanel() {
        Display game = host.getWindow().getDecorView().getDisplay();
        if (game == null) game = host.getWindowManager().getDefaultDisplay();
        if (game == null) return null;
        Display candidate = null;
        for (Display d : manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (!d.isValid() || d.getState() != Display.STATE_ON ||
                    d.getDisplayId() == game.getDisplayId() || d.getDisplayId() == Display.DEFAULT_DISPLAY ||
                    (d.getFlags() & Display.FLAG_PRESENTATION) == 0) continue;
            Display.Mode mode = d.getMode();
            if (!thorMode(mode.getPhysicalWidth(), mode.getPhysicalHeight())) continue;
            if (candidate != null) return null; // Ambiguous. Wait for a single eligible panel.
            candidate = d;
        }
        return candidate;
    }

    private void refresh() {
        main.removeCallbacks(reconcile);
        if (blocked) return;
        if (!resumed || hidden || !runtime.companionEnabled || !runtime.alive() ||
                host.isFinishing() || host.isDestroyed() || manager == null) {
            stop();
            toggle.setText("Show second screen");
            return;
        }
        try {
            if (!listening) {
                manager.registerDisplayListener(this, main);
                listening = true;
            }
            Display target = findPanel();
            if (target != null && panel != null && panel.isShowing() &&
                    target.getDisplayId() == panel.getDisplay().getDisplayId()) return;
            detach();
            if (target == null) {
                toggle.setText("No Thor screen · Retry");
                return;
            }

            CompanionPresentation window = new CompanionPresentation(host, target, runtime.client,
                    page, runtime.companionVitals);
            panel = window;
            window.setOnDismissListener(dialog -> {
                // Android may dismiss on a policy or display change before our display listener.
                if (panel == window) {
                    detach();
                    toggle.setText("Show second screen");
                }
            });
            window.show();
            if (!window.isShowing()) {
                detach();
                toggle.setText("Show second screen");
                return;
            }
            reader = new CompanionReader(runtime.run, runtime.companionSession, (snapshot, message) -> {
                if (panel != window || !resumed || !window.isShowing()) return;
                try {
                    window.update(snapshot, message);
                } catch (RuntimeException failure) {
                    unavailable(failure);
                }
            });
            reader.start();
            toggle.setText("Hide second screen");
        } catch (RuntimeException failure) {
            // Includes InvalidDisplayException and vendor permission policies. Keep the game intact.
            unavailable(failure);
        }
    }

    private void unavailable(RuntimeException failure) {
        Log.w(TAG, "Lower display unavailable: " + failure.getClass().getSimpleName());
        detach();
        toggle.setText("Second screen unavailable · Retry");
    }

    private void detach() {
        CompanionPresentation old = panel;
        panel = null;
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (old == null) return;
        page = old.page();
        old.close();
        if (old.isShowing()) {
            try { old.dismiss(); }
            catch (IllegalArgumentException removed) {
                Log.w(TAG, "Lower window was already removed");
            }
        }
    }

    private void displayChanged() {
        if (!resumed || hidden) return;
        main.removeCallbacks(reconcile);
        // Let framework display and presentation callbacks settle before choosing a replacement.
        main.post(reconcile);
    }

    @Override public void onDisplayAdded(int displayId) { displayChanged(); }
    @Override public void onDisplayChanged(int displayId) { displayChanged(); }
    @Override public void onDisplayRemoved(int displayId) {
        if (panel != null && panel.getDisplay().getDisplayId() == displayId) detach();
        displayChanged();
    }
}
