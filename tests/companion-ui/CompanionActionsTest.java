package io.github.russianranger.trasc;

import android.app.Activity;
import android.app.Presentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDisplayManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE, qualifiers = "w640dp-h360dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CompanionActionsTest {
    private ActivityController<Activity> activity;
    private Presentation window;
    private CompanionActionsView view;
    private final List<String> sent = new ArrayList<>();
    private List<ControllerInput.Layer> profile = ControllerInput.defaultLayers();
    private int active;
    private boolean accepted = true;
    private JSONObject player;
    private final CompanionActionsView.Host host = new CompanionActionsView.Host() {
        @Override public List<ControllerInput.Layer> layers() { return profile; }
        @Override public int activeLayer() { return active; }
        @Override public boolean tap(String action) { if (accepted) sent.add(action); return accepted; }
        @Override public String functionLabel(int n) {
            return n == 1 ? "Heal" : n == 2 ? "Open travel spellbook" : n == 8 ? "Backpack" : "";
        }
    };

    @Before public void start() throws Exception {
        activity = Robolectric.buildActivity(Activity.class).setup();
        int id = ShadowDisplayManager.addDisplay("w620dp-h540dp-land-xhdpi", 2);
        Display display = activity.get().getSystemService(DisplayManager.class).getDisplay(id);
        Shadows.shadowOf(display).setFlags(Display.FLAG_PRESENTATION);
        window = new Presentation(activity.get(), display, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        window.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        view = new CompanionActionsView(window.getContext(), host);
        window.setContentView(view);
        window.show();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        player = new JSONObject().put("playerId", 101).put("inGame", true);
        view.update(player);
        layout(null);
    }

    @After public void stop() {
        if (view != null) view.close();
        if (window != null) window.dismiss();
        activity.pause().stop().destroy();
    }

    private static View find(View v, String value) {
        if (v instanceof TextView && value.contentEquals(((TextView)v).getText())) return v;
        if (value.equals(v.getContentDescription())) return v;
        if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) {
            View match = find(g.getChildAt(i), value);
            if (match != null) return match;
        }
        return null;
    }

    private View button(String value) {
        View match = find(view, value);
        assertNotNull(value, match);
        while (!match.isClickable()) match = (View) match.getParent();
        return match;
    }

    private void layout(String name) throws Exception {
        // Leave room for persistent vitals and the page navigation.
        int w = 1240, h = 730;
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, w, h);
        String output = System.getProperty("companion.screenshots");
        if (name != null && output != null) {
            Bitmap picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(picture));
            File dir = new File(output);
            assertTrue(dir.isDirectory() || dir.mkdirs());
            try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
                assertTrue(picture.compress(Bitmap.CompressFormat.PNG, 100, out));
            }
            picture.recycle();
        }
    }

    @Test public void labelledKeysAndSingleTap() throws Exception {
        layout("actions-keys");
        for (int i = 1; i <= 12; i++) {
            View key = button("F" + i);
            assertFalse(key.isFocusable());
            Rect bounds = new Rect();
            assertTrue("Visible F" + i, key.getLocalVisibleRect(bounds));
            assertTrue("Clipped F" + i, bounds.height() >= key.getHeight() - 2);
            // A measured autosized TextView can still draw no glyphs on a second display.
            View label = find(key, "F" + i);
            Bitmap ink = Bitmap.createBitmap(label.getWidth(), label.getHeight(), Bitmap.Config.ARGB_8888);
            label.draw(new Canvas(ink));
            int pixels = 0;
            for (int y = 0; y < ink.getHeight(); y += 2)
                for (int x = 0; x < ink.getWidth(); x += 2)
                    if (ink.getPixel(x, y) != 0) pixels++;
            ink.recycle();
            assertTrue("No glyphs for F" + i, pixels > 20);
        }
        assertNotNull(find(view, "Open travel spellbook"));
        View heal = button("Heal");
        int[] location = new int[2];
        heal.getLocationInWindow(location);
        int[] origin = new int[2];
        view.getLocationInWindow(origin);
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{ MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP }) {
            MotionEvent e = MotionEvent.obtain(now, now + 12 * action, action,
                    location[0] - origin[0] + heal.getWidth()/2f, location[1] - origin[1] + heal.getHeight()/2f, 0);
            assertTrue(view.dispatchTouchEvent(e));
            e.recycle();
            if (action == MotionEvent.ACTION_DOWN) assertTrue(sent.isEmpty());
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(Collections.singletonList("F1"), sent);
        assertNotNull(find(view, "Sent F1"));
        heal.performClick();
        assertEquals(1, sent.size());
        SystemClock.sleep(230);
        accepted = false;
        button("F2").performClick();
        assertNotNull(find(view, "Input paused. Return to the game and try again."));
        assertEquals(1, sent.size());
    }

    @Test public void browseLayersWithoutSwitchingTheController() throws Exception {
        button("Show controller layers").performClick();
        layout("actions-main");
        assertNotNull(find(view, "Main"));
        button("Next layer").performClick();
        button("Next layer").performClick();
        layout("actions-spells");
        assertEquals(0, active);
        assertNotNull(find(view, "Spells"));
        button("X, Alt+1").performClick();
        assertEquals(Collections.singletonList("AltLeft+Digit1"), sent);
        active = 1;
        view.update(player);
        assertNotNull(find(view, "Spells"));
        button("Follow current controller layer").performClick();
        assertNotNull(find(view, "Hotbar 2"));
        SystemClock.sleep(250);
        button("A, F").performClick(); // inherited
        assertEquals(Arrays.asList("AltLeft+Digit1","KeyF"), sent);
        active = 3;
        button("X, 8").performClick(); // stale layer must not send either binding
        assertEquals(2, sent.size());
        assertNotNull(find(view, "Inventory"));
        assertNotNull(find(view, "X, Shift+B"));
        assertNull(find(view, "WheelUp"));
        button("Show function keys").performClick();
        assertNotNull(find(view, "Heal"));
    }

    @Test public void hiddenExpiredReplacedAndClosedActionsAreInert() throws Exception {
        View old = button("F3");
        view.setVisibility(View.GONE);
        old.performClick();
        view.setVisibility(View.VISIBLE);
        SystemClock.sleep(4050);
        old.performClick();
        view.update(player.put("playerId", 102));
        old.performClick();
        View current = button("F4");
        view.update(null);
        current.performClick();
        assertNull(find(view,"F4"));
        view.update(player);
        assertNotNull(find(view, "F4"));
        view.update(player.put("inGame", false));
        assertNull(find(view,"F4"));
        view.update(player.put("inGame", true));
        View last = button("F1");
        view.close();
        view.update(player);
        last.performClick();
        assertTrue(sent.isEmpty());
    }

    @Test public void safeKeyVocabularyAndEmptyProfile() throws Exception {
        for (String bad : new String[]{null,"","MouseLeft","ClientMenu","LayerNext","HoldLayer1","WheelUp",
                "PointerUp","ShiftLeft","ControlLeft","AltLeft","Inherit","F13","KeyA+KeyB","F1\nF2","F1;F2"}) {
            assertFalse(bad, CompanionActionsView.allowed(bad));
        }
        for (String valid : new String[]{"KeyA","F12","Digit0","Escape","ControlLeft+F2","ShiftLeft+KeyB","AltLeft+Tab"})
            assertTrue(valid, CompanionActionsView.allowed(valid));
        Map<String,String> map = ControllerInput.defaults();
        map.replaceAll((source, value) -> "None");
        profile = Collections.singletonList(new ControllerInput.Layer("Crafting", map));
        button("Show controller layers").performClick();
        layout("actions-empty");
        assertNotNull(find(view, "No keyboard assignments here.\nOpen Controller mappings in the game menu."));
        assertTrue(sent.isEmpty());
    }
}
