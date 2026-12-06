package io.github.russianranger.trasc;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.hardware.display.DisplayManager;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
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
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE, qualifiers = "w640dp-h360dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CompanionUiTest {
    // Robolectric's second addDisplay argument sets the type. Set the presentation flag separately.
    private static final int TYPE_EXTERNAL = 2;
    private ActivityController<Activity> controller;
    private Activity activity;
    private DisplayManager manager;
    @Before public void start() {
        controller = Robolectric.buildActivity(Activity.class).setup();
        activity = controller.get();
        manager = activity.getSystemService(DisplayManager.class);
    }
    @After public void stop() {
        controller.pause().stop().destroy();
    }
    private Display panel() {
        int id = ShadowDisplayManager.addDisplay("w620dp-h540dp-land-xhdpi", TYPE_EXTERNAL);
        Display screen = manager.getDisplay(id);
        Shadows.shadowOf(screen).setFlags(Display.FLAG_PRESENTATION);

        return screen;
    }
    private static TextView find(View v, String text) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView && text.contentEquals(((TextView) v).getText())) return (TextView) v;
        if (v instanceof ViewGroup g) for (int i=0; i<g.getChildCount(); i++) {
            TextView match = find(g.getChildAt(i), text);
            if (match != null) return match;
        }
        return null;
    }
    private static void layout(View v, String name) throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        int exact = View.MeasureSpec.EXACTLY;
        v.measure(View.MeasureSpec.makeMeasureSpec(1240, exact), View.MeasureSpec.makeMeasureSpec(1080, exact));
        v.layout(0,0,1240,1080);
        Bitmap bitmap = Bitmap.createBitmap(1240,1080,Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        v.draw(canvas);
        String output = System.getProperty("companion.screenshots");
        if (output != null) {
            File directory = new File(output);
            assertTrue(directory.isDirectory() || directory.mkdirs());
            try (FileOutputStream out = new FileOutputStream(new File(directory, name + ".png"))) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
            }
        }
        bitmap.recycle();
    }
    @Test public void tabsReadCurrentCharacterAndClearOnStaleData() throws Exception {
        Display screen = panel();
        CompanionPresentation p = new CompanionPresentation(activity,screen,new File("."),"map",false);
        p.show();
        try {
            View view = p.getWindow().getDecorView();
            int flags = p.getWindow().getAttributes().flags;
            assertTrue((flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
            assertEquals(0, flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            JSONArray skills = new JSONArray();
            for(String name : new String[]{"Alchemy","Animal Lore","Animal Taming","Anatomy","Archery","Blacksmithing","Evaluating Intelligence","Item Identification"}) {
                skills.put(new JSONObject().put("name",name).put("base",67.2).put("value",68.3).put("cap",100).put("gain",0.1));
            }
            skills.getJSONObject(1).put("gain", JSONObject.NULL);
            skills.getJSONObject(2).put("gain", -0.3);
            JSONObject snapshot = new JSONObject().put("inGame",true).put("playerId",128).put("name","Cassidy")
                .put("hits",63).put("hitsMax",100).put("mana",87).put("manaMax",92).put("stamina",55).put("staminaMax",88)
                .put("weight",136).put("weightMax",280).put("gold",10160).put("map",1).put("x",1234).put("y",4567)
                .put("buffs",new JSONArray("[{name:'Agility'},{name:'Bless'}]")).put("skills",skills)
                .put("journal",new JSONArray("[{name:'Guard',text:'Welcome to Britain!',time:'13:02:05'},{name:'',text:'You put the fish in your backpack.',time:'13:02:13'}]"));
            p.update(snapshot, null);
            layout(view,"map");
            assertNull(find(view,"Health"));
            assertTrue(find(view,"Status").performClick());
            layout(view,"status");
            for(String value : new String[]{"Health","63 / 100","10,160","136 / 280","Agility\nBless"}) assertNotNull(value,find(view,value));
            assertTrue(find(view,"Skills").performClick());
            layout(view,"skills");
            for(String value : new String[]{"Alchemy","67.2","68.3","100.0","+0.1","—","-0.3"}) assertNotNull(value,find(view,value));
            assertTrue(find(view,"Journal").performClick());
            layout(view,"journal");
            assertNotNull(find(view,"Welcome to Britain!"));
            p.update(null,"Awaiting a fresh update");
            layout(view,"stale");
            assertNotNull(find(view,"Awaiting a fresh update"));
            assertNull(find(view,"Welcome to Britain!"));
            assertNull(find(view,"Health"));
            p.update(snapshot.put("playerId",130).put("journal",new JSONArray()),null);
            layout(view,"empty");
            assertNull(find(view,"Welcome to Britain!"));
            assertNotNull(find(view,"New journal entries will appear here."));
        } finally {
            p.close();
            p.dismiss();
        }
    }
    @Test public void persistentVitalsAlsoAppearOnNonStatusPages() throws Exception {
        CompanionPresentation p = new CompanionPresentation(activity, panel(), new File("."), "skills", true);
        p.show();
        try {
            View view = p.getWindow().getDecorView();
            p.update(new JSONObject().put("inGame", true).put("playerId", 10)
                    .put("hits", 53).put("hitsMax", 77), null);
            layout(view, "vitals");
            assertNotNull(find(view, "53 / 77"));
            assertEquals("skills", p.page());
            assertTrue(find(view, "Journal").performClick());
            assertNotNull(find(view, "53 / 77"));
            p.update(new JSONObject().put("inGame", false), null);
            assertNull(find(view, "53 / 77"));
            assertNotNull(find(view, "Waiting for your character…"));
        } finally {
            p.close();
            p.dismiss();
        }
    }

    @Test public void hotplug() {
        ClientRuntime runtime = new ClientRuntime();
        Button toggle = new Button(activity);
        CompanionDisplays displays = new CompanionDisplays(activity, runtime, toggle);
        displays.resume();
        assertEquals(0, CompanionReader.alive);
        int external = ShadowDisplayManager.addDisplay("w960dp-h540dp-land-xhdpi", TYPE_EXTERNAL);
        Shadows.shadowOf(manager.getDisplay(external)).setFlags(Display.FLAG_PRESENTATION);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0, CompanionReader.alive);
        Display screen = panel();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, CompanionReader.alive);
        toggle.performClick();
        assertEquals(0, CompanionReader.alive);
        displays.pause();
        displays.resume();
        assertEquals(0, CompanionReader.alive);
        toggle.performClick();
        assertEquals(1, CompanionReader.alive);
        displays.pause();
        assertEquals(0, CompanionReader.alive);
        displays.resume();
        assertEquals(1, CompanionReader.alive);
        // Finish pending framework relayouts before the simulated display disappears.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        ShadowDisplayManager.removeDisplay(screen.getDisplayId());
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0, CompanionReader.alive);
        ShadowDisplayManager.removeDisplay(external);
        displays.pause();
    }

    @Test public void failureAndAmbiguity() throws Exception {
        ClientRuntime runtime = new ClientRuntime();
        Button toggle = new Button(activity);
        CompanionDisplays displays = new CompanionDisplays(activity, runtime, toggle);
        Display first = panel();
        Display second = panel();
        displays.resume();
        assertEquals(0, CompanionReader.alive);
        ShadowDisplayManager.removeDisplay(second.getDisplayId());
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, CompanionReader.alive);
        Shadows.shadowOf(first).setState(Display.STATE_OFF);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0, CompanionReader.alive);
        Shadows.shadowOf(first).setState(Display.STATE_ON);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, CompanionReader.alive);
        JSONObject config = new JSONObject().put("active", false).put("reason", "Enable Smooth world loading.");
        String status = displays.clientStatus(new JSONObject().put("companion", config));
        assertTrue(status.contains("Enable Smooth world loading."));
        assertEquals(0, CompanionReader.alive);
        assertFalse(toggle.isEnabled());
        displays.pause();
        displays.resume();
        assertEquals(0, CompanionReader.alive);
        displays.pause();
    }

    @Test public void launchOptInAndExit() {
        ClientRuntime runtime = new ClientRuntime();
        runtime.companionEnabled = false;
        Button toggle = new Button(activity);
        CompanionDisplays displays = new CompanionDisplays(activity, runtime, toggle);
        panel();
        displays.resume();
        assertEquals(0, CompanionReader.alive);
        runtime.companionEnabled = true;
        displays.resume();
        assertEquals(1, CompanionReader.alive);
        runtime.alive = false;
        displays.clientStatus(null);
        assertEquals(0, CompanionReader.alive);
        assertFalse(toggle.isEnabled());
        displays.pause();
    }

    public static final class GameHost extends Activity implements CompanionActionsView.Host, CompanionInventoryView.Host {
        long itemTaps;
        public long requestItem(JSONObject frame, String action, long id, long destination, int amount) {
            if (!companion.canRequestItem(frame)) return 0;
            return ++itemTaps;
        }
        String lastKey;
        CompanionPresentation companion;
        public java.util.List<ControllerInput.Layer> layers() { return ControllerInput.defaultLayers(); }
        public int activeLayer() { return 0; }
        public String functionLabel(int n) { return n == 1 ? "Open spellbook" : ""; }
        public boolean tap(String key) {
            if (!companion.canTap()) return false;
            lastKey = key;
            return true;
        }
    }

    @Test public void trackedTotalsAndActionsFollowTheLiveCharacter() throws Exception {
        ActivityController<GameHost> game = Robolectric.buildActivity(GameHost.class).setup();
        GameHost host = game.get();
        CompanionPresentation p = host.companion = new CompanionPresentation(host, panel(), new File("."), "inventory", true);
        p.show();
        try {
            View view = p.getWindow().getDecorView();
            JSONObject row = new JSONObject("{id:902,parent:901,name:'Bandages',amount:42,graphic:3617}");
            JSONObject pack = new JSONObject("{packId:901,loaded:true,revision:1}").put("items",new JSONArray().put(row));
            JSONObject snapshot = new JSONObject("{inGame:true,playerId:123,name:'Ada',hits:61,hitsMax:100," +
                    "mana:51,manaMax:60,stamina:88,staminaMax:100,weight:152,weightMax:280}").put("inventory",pack);
            p.update(snapshot, null);
            layout(view, "pack");
            assertNotNull(find(view,"Bandages"));
            assertFalse(p.canTap());
            java.util.ArrayList<View> buttons = new java.util.ArrayList<>();
            view.findViewsWithText(buttons, "Track Bandages", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1, buttons.size());
            assertTrue(buttons.get(0).performClick());
            assertTrue(find(view,"Map").performClick());
            layout(view, "tracked-map");
            assertNotNull(find(view,"Bandages 42"));
            assertTrue(find(view,"Status").performClick());
            row.put("amount", 35);
            pack.put("revision", 2);
            p.update(snapshot, null);
            layout(view, "tracked-status");
            assertNotNull(find(view, "Bandages 35"));
            assertTrue(find(view,"Actions").performClick());
            layout(view, "actions");
            assertNotNull(find(view, "Open spellbook"));
            assertNull(find(view, "Bandages 35"));
            assertTrue(p.canTap());
            View key = (View)find(view, "F1").getParent();
            assertTrue(key.performClick());
            assertEquals("F1", host.lastKey);
            host.lastKey = null;
            assertTrue(find(view, "Map").performClick());
            assertFalse(p.canTap());
            key.performClick();
            assertNull(host.lastKey);
            p.update(new JSONObject(snapshot.toString()).put("playerId", 127), null);
            assertNull(find(view, "Bandages 35"));
            assertTrue(find(view, "Actions").performClick());
            assertTrue(p.canTap());
            p.update(null, "No recent update");
            assertFalse(p.canTap());
            assertNull(find(view, "F1"));
        } finally {
            p.close();
            p.dismiss();
            game.pause().stop().destroy();
        }
    }

    @Test public void restoredCaptionsAreOptionalBoundedText() {
        assertEquals(0, CompanionLabels.read(null).length);
        JSONArray raw = new JSONArray().put(" \u202eOpen\nbook\r ").put(42).put(JSONObject.NULL)
                .put("a".repeat(21) + "📚").put("b".repeat(20) + "📚 more");
        for (int i = 5; i < 15; i++) raw.put("Key " + i);
        String[] labels = CompanionLabels.read(raw);
        assertEquals(12, labels.length);
        assertEquals("Openbook", labels[0]);
        assertEquals("", labels[1]);
        assertEquals("", labels[2]);
        assertEquals("a".repeat(21), labels[3]);
        assertEquals("b".repeat(20) + "📚", labels[4]);
        assertEquals("Key 11", labels[11]);
    }

    @Test public void packActionsRequireTheCurrentVisibleGameAndDismissOnNavigation() throws Exception {
        ActivityController<GameHost> game = Robolectric.buildActivity(GameHost.class).setup();
        GameHost host = game.get();
        CompanionPresentation p = host.companion = new CompanionPresentation(host, panel(), new File("."), "inventory", true);
        p.show();
        try {
            View view = p.getWindow().getDecorView();
            JSONObject snapshot = new JSONObject("{inGame:true,playerId:34,name:'Iris',itemActions:true,seq:2," +
                    "inventory:{packId:901,loaded:true,revision:256,items:[" +
                    "{id:902,parent:901,name:'Bandages',amount:42,graphic:3617}]}}");
            p.update(snapshot, null);
            layout(view,"pack-controls");
            assertTrue(p.canRequestItem(snapshot));
            assertFalse(p.canRequestItem(new JSONObject(snapshot.toString())));
            java.util.ArrayList<View> actions = new java.util.ArrayList<>();
            view.findViewsWithText(actions, "Actions for Bandages", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1, actions.size());
            assertTrue(actions.get(0).performClick());
            layout(view,"item-actions");
            View use = (View)find(view,"Use item").getParent();
            assertTrue(find(view,"Map").performClick());
            assertFalse(p.canRequestItem(snapshot));
            assertTrue(find(view,"Pack").performClick());
            layout(view,"pack-return");
            assertNull(find(view, "Use item"));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3100));
            assertFalse(p.canRequestItem(snapshot));
            use.performClick();
            assertEquals(0, host.itemTaps);
            p.update(new JSONObject(snapshot.toString()).put("itemActions",false), null);
            layout(view,"pack-passive");
            actions.clear();
            view.findViewsWithText(actions, "Actions for Bandages", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertTrue(actions.isEmpty());
            assertNotNull(find(view,"Bandages"));
            p.update(snapshot, null);
            assertTrue(p.canRequestItem(snapshot));
            p.update(null, "Waiting for your character…");
            assertFalse(p.canRequestItem(snapshot));
        } finally {
            p.close();
            p.dismiss();
            game.pause().stop().destroy();
        }
    }
}
