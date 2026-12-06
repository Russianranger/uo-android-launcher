package io.github.russianranger.trasc;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33, manifest=Config.NONE, qualifiers="w620dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CompanionInventoryTest {
    static final long PACK = 4000000000L, BAG = 4000000001L;
    Activity context;
    ActivityController<Activity> activity;
    CompanionInventoryView view;
    JSONObject snapshot, inv;
    JSONArray items;
    int width = 1240, height = 739;

    @Before public void setUp() throws Exception {
        activity = Robolectric.buildActivity(Activity.class).setup();
        context = activity.get();
        context.setTheme(android.R.style.Theme_Material_NoActionBar);
        CompanionInventory.prefs(context).edit().clear().commit();
        view = new CompanionInventoryView(context);
        context.setContentView(view, new ViewGroup.LayoutParams(width,height));
        items = new JSONArray();
        inv = new JSONObject().put("packId", PACK).put("items", items).put("loaded", true)
                .put("partial", false).put("revision", 2);
        snapshot = new JSONObject().put("inGame", true).put("playerId", 27).put("name", "Ari")
                .put("weight", 171).put("weightMax", 315).put("inventory", inv);
    }
    @After public void after() { view.close(); activity.pause().stop().destroy(); }

    private JSONObject add(long id, long parent, String name, int graphic, int amount) throws Exception {
        JSONObject o = new JSONObject().put("id", id).put("parent", parent).put("name", name)
                .put("amount", amount).put("graphic", graphic).put("hue", 0).put("layer", "")
                .put("bag", false).put("loaded", false);
        items.put(o);
        return o;
    }

    private void layout() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }

    private void update() throws Exception {
        inv.put("revision", inv.getLong("revision") + 2);
        view.update(snapshot);
        layout();
    }

    private void shot(String name) throws Exception {
        String out = System.getProperty("companion.screenshots");
        if (out == null) return;
        File dir = new File(out);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        try (FileOutputStream stream = new FileOutputStream(new File(dir, "inventory-" + name + ".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
        bitmap.recycle();
    }

    private View find(View root, String value) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (value.contentEquals(root instanceof TextView ? ((TextView)root).getText() : "")
                || value.equals(root.getContentDescription())) return root;
        if (root instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) {
            View v = find(g.getChildAt(i), value);
            if (v != null) return v;
        }
        return null;
    }
    private View visible(String value) {
        View result = find(view, value);
        assertNotNull("Expected " + value, result);
        return result;
    }
    private void absent(String value) { assertNull(value, find(view, value)); }
    private void tap(String value) {
        View target = visible(value);
        assertFalse(target.isFocusable());
        int x = target.getWidth()/2, y = target.getHeight()/2;
        for (View v = target; v != view; v = (View)v.getParent()) {
            x += v.getLeft() - ((View)v.getParent()).getScrollX();
            y += v.getTop() - ((View)v.getParent()).getScrollY();
        }
        assertTrue("Touch inside view " + value + " at " + x + ", " + y, x > 0 && x < width && y > 0 && y < height);
        long now = android.os.SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(now, now + action * 30L, action, x, y, 0);
            assertTrue("Handled " + value, view.dispatchTouchEvent(event));
            event.recycle();
        }
        layout();
    }
    @Test public void navigationAndGearFollowChanges() throws Exception {
        JSONObject bag = add(BAG, PACK, "Reagent pouch", 3702, 1).put("bag", true).put("loaded", true);
        add(900, BAG, "Travel kit", 3703, 1).put("bag", true);
        add(901, 900, "Recall scroll", 8001, 2);
        add(902, BAG, "Mandrake root", 3974, 6);
        add(903, PACK, "Bandages", 3617, 25);
        add(904, PACK, "Gold", 3821, 3096);
        add(905, PACK, "Torches", 3940, 5);
        add(906, 27, "Traveling cloak", 3595, 1).put("layer", "Cloak");
        update();
        visible("Reagent pouch"); visible("2 items  ›"); visible("× 3,096"); visible("171 / 315");
        absent("Mandrake root"); absent("Traveling cloak"); shot("pack");
        tap("Browse Reagent pouch");
        visible("Mandrake root"); absent("Bandages"); shot("bag");
        tap("Browse Travel kit"); visible("Recall scroll"); absent("Mandrake root");
        tap("Back from Travel kit"); visible("Mandrake root");
        tap("Equipped"); visible("Traveling cloak"); visible("Cloak"); absent("Bandages"); shot("gear");
        tap("Backpack"); visible("Mandrake root");
        bag.put("parent", 901);
        update(); // The open bag left the backpack and no longer has a reachable parent.
        absent("Mandrake root"); visible("Bandages"); visible("Partial list");
    }
    @Test public void trackedStacksRespectHueCharacterAndVisibility() throws Exception {
        add(BAG, PACK, "First aid", 3702, 1).put("bag", true).put("loaded", true);
        JSONObject main = add(12, PACK, "Bandages", 3617, 15);
        JSONObject child = add(13, BAG, "Folded bandages", 3617, 7);
        add(14, BAG, "Dyed bandages", 3617, 88).put("hue", 30);
        add(15, 27, "Equipment", 3617, 100).put("layer", "Ring");
        update();
        tap("Track Bandages");
        assertEquals("Bandages 22", CompanionInventoryView.trackedSummary(context, snapshot));
        tap("Tracked"); visible("Bandages"); visible("22"); shot("tracked");
        child.put("amount", 4); update(); visible("19");
        main.put("graphic", 123); child.put("graphic", 888);
        update(); visible("0");
        inv.put("partial", true); update(); visible("?");
        main.put("graphic", 3617); update(); visible("≥15");
        assertEquals("Bandages ≥15", CompanionInventoryView.trackedSummary(context, snapshot));
        view.close();
        view = new CompanionInventoryView(context);
        context.setContentView(view, new ViewGroup.LayoutParams(width,height));
        update(); tap("Tracked"); visible("≥15");
        snapshot.put("playerId", 28); update(); tap("Tracked");
        absent("Bandages"); assertEquals("", CompanionInventoryView.trackedSummary(context, snapshot));
        snapshot.put("playerId", 27).put("name", "New realm"); update(); tap("Tracked"); absent("Bandages");
        snapshot.put("name", "Ari"); update(); tap("Tracked"); visible("Bandages");
        tap("Untrack Bandages"); absent("Bandages");
        assertEquals("", CompanionInventoryView.trackedSummary(context, snapshot));
    }
    @Test public void unknownIsNotEmptyAndLogoutClearsTheView() throws Exception {
        inv.put("loaded", false); update(); visible("Open your backpack in game to see its contents.");
        inv.put("loaded", true); update(); visible("Your backpack is empty.");
        inv.put("packId", 0); update(); visible("Waiting for your backpack. Open it in game.");
        inv.put("packId", PACK);
        JSONObject bag = add(BAG, PACK, "Private pouch", 3702, 1).put("bag", true);
        add(99, PACK, "Bandages", 3617, 7);
        update(); tap("Track Bandages");
        assertEquals("Bandages ≥7", CompanionInventoryView.trackedSummary(context, snapshot));
        tap("Browse Private pouch"); visible("Open this bag in game to see its contents.");
        bag.put("loaded", true); update(); visible("This bag is empty.");
        snapshot.put("inventory", JSONObject.NULL); update();
        absent("Private pouch"); absent("This bag is empty."); visible("Waiting for inventory data…");
        snapshot.put("inventory", inv); update(); visible("Private pouch");
        snapshot.put("inGame", false); update(); absent("Private pouch"); absent("171 / 315");
        assertEquals("", CompanionInventoryView.trackedSummary(context, snapshot));
    }
    @Test public void narrowViewAndScrollOnUnchangedSnapshots() throws Exception {
        width = 1080;
        view.getLayoutParams().width = width;
        view.requestLayout();
        for (int i=0; i<120; i++) add(100+i, PACK, "Row " + (i+100), 3000+i, 1);
        update();
        View tab = visible("Tracked");
        assertTrue(tab.getWidth() > 110); assertTrue(tab.getRight() <= width);
        ListView list = (ListView)((ViewGroup)view.getChildAt(3)).getChildAt(1);
        list.setSelectionFromTop(27, -4); layout();
        int before = list.getFirstVisiblePosition();
        assertTrue("First visible row " + before, before > 10);
        snapshot.put("weight", 298); view.update(snapshot); layout();
        visible("298 / 315"); assertEquals(before, list.getFirstVisiblePosition());
        update(); assertEquals(before, list.getFirstVisiblePosition());
        shot("narrow");
    }
    @Test public void onlyReachableContentsCount() throws Exception {
        add(4, PACK, "Pearl", 3914, 2);
        add(5, 5, "Bad loop", 3914, 99).put("bag",true);
        add(6, 7, "Other bag", 3914, 44);
        add(4, PACK, "Duplicate", 3914, 7);
        add(8, 27, "Ring", 3914, 5).put("layer","Ring");
        update(); tap("Track Pearl"); tap("Tracked"); visible("≥2");
        assertEquals("Pearl ≥2", CompanionInventoryView.trackedSummary(context, snapshot));
    }
}
