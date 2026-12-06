package io.github.russianranger.trasc;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.*;
import android.widget.*;

import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.file.*;
import javax.imageio.ImageIO;
import java.util.Comparator;
import java.util.concurrent.*;
import org.json.JSONObject;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.robolectric.Shadows.shadowOf;
@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=33,qualifiers="land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CompanionMapAndroidTest {
    static final String token = "Data/Client/map1_0123456789abcdef0123456789abcdef.png";
    static final String exe = "nested/TazUO.exe";
    CompanionMapView view;
    Path root, png;
    JSONObject snapshot;
    @Before public void init() throws Exception {
        root = Files.createTempDirectory("memento-map-robo");
        png = root.resolve("nested").resolve(token);
        Files.createDirectories(png.getParent());
        Files.createFile(root.resolve(exe));
        Files.writeString(root.resolve("memento-client.json"),new JSONObject().put("format",1).put("executable",exe).toString());
        Application app=RuntimeEnvironment.getApplication();
        app.setTheme(android.R.style.Theme_Material_NoActionBar);
        view = new CompanionMapView(app,root.toFile());
        view.measure(View.MeasureSpec.makeMeasureSpec(1240,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(730,View.MeasureSpec.EXACTLY));
        view.layout(0,0,1240,730);
        snapshot = new JSONObject().put("inGame",true).put("map",1).put("x",1800).put("y",2100).put("playerId",2211).put("mapPath", token);
    }
    @After public void clean() throws Exception {
        if(view!=null)view.close();
        if(root!=null)try(var walk=Files.walk(root)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
    }
    static Object field(Object host,String name) throws Exception {
        Field f=host.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(host);
    }
    void waitForDecode() throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while((boolean)field(view,"loading") && System.nanoTime()<deadline){
            Thread.sleep(10);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertFalse("map loading timed out", (boolean)field(view,"loading"));
    }
    void touch(View map, long base, long t, int action, float... coords) {
        int n=coords.length/2;
        MotionEvent.PointerProperties[] ps=new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] cs=new MotionEvent.PointerCoords[n];
        for(int i=0;i<n;i++){
            ps[i]=new MotionEvent.PointerProperties();ps[i].id=i;ps[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            cs[i]=new MotionEvent.PointerCoords();cs[i].x=coords[i*2];cs[i].y=coords[i*2+1];cs[i].pressure=1;
        }
        MotionEvent e=MotionEvent.obtain(base,base+t,action,n,ps,cs,0,0,1,1,1,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        assertTrue(map.dispatchTouchEvent(e));e.recycle();
    }
    @Test public void imageFollowsPlayerAndInvalidatesOnFacetChange() throws Exception {
        ImageIO.write(new BufferedImage(7170,4098,BufferedImage.TYPE_BYTE_INDEXED),"png",png.toFile());
        view.update(snapshot);
        waitForDecode();
        View map=(View)field(view,"canvas");
        Bitmap bitmap=(Bitmap)field(map,"bitmap");
        assertNotNull("expected decoded map, status=" + ((TextView)field(view,"message")).getText(),bitmap);
        System.out.println("Decoded bitmap: "+bitmap.getWidth()+"x"+bitmap.getHeight()+" "+bitmap.getAllocationByteCount()+" bytes, view "+map.getWidth()+" x "+map.getHeight());
        assertTrue(bitmap.getWidth()<=2048 && bitmap.getHeight()<=2048);
        CompanionMapCamera camera=(CompanionMapCamera)field(map,"camera");
        assertEquals(620f,camera.markerX(),.05f);
        assertEquals(map.getHeight()/2f,camera.markerY(),.05f);
        Bitmap screen=Bitmap.createBitmap(1240,730,Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(screen));
        assertEquals(0xffaf3026,screen.getPixel(620,map.getHeight()/2));
        float original=camera.right()-camera.left();
        ((Button)field(view,"plus")).performClick();
        assertTrue(camera.right()-camera.left()>original);
        ((Button)field(view,"minus")).performClick();
        assertEquals(original,camera.right()-camera.left(),.05f);
        long base=android.os.SystemClock.uptimeMillis();
        touch(map,base,0,MotionEvent.ACTION_DOWN,620,300);
        touch(map,base,20,MotionEvent.ACTION_MOVE,520,220);
        touch(map,base,40,MotionEvent.ACTION_UP,520,220);
        assertTrue("Drag pans map",camera.markerX()<600);
        touch(map,base,500,MotionEvent.ACTION_DOWN,520,300);
        touch(map,base,550,MotionEvent.ACTION_POINTER_DOWN | (1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),520,300,720,300);
        touch(map,base,570,MotionEvent.ACTION_MOVE,460,300,780,300);
        touch(map,base,590,MotionEvent.ACTION_MOVE,380,300,860,300);
        touch(map,base,600,MotionEvent.ACTION_MOVE,300,300,940,300);
        touch(map,base,608,MotionEvent.ACTION_MOVE,220,300,1020,300);
        touch(map,base,615,MotionEvent.ACTION_MOVE,120,300,1120,300);
        touch(map,base,620,MotionEvent.ACTION_POINTER_UP | (1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),120,300,1120,300);
        touch(map,base,640,MotionEvent.ACTION_UP,120,300);
        assertTrue("Pinch zooms in",camera.right()-camera.left()>original);

        ((Button)field(view,"center")).performClick();
        assertEquals(620,camera.markerX(),.1);
        view.update(snapshot.put("x",1950));
        assertSame(bitmap,field(map,"bitmap"));
        assertEquals(620,camera.markerX(),.1);
        view.update(snapshot.put("map",2));
        assertNull(field(map,"bitmap"));
        assertTrue(((TextView)field(view,"location")).getText().toString().contains("1950"));
        assertFalse(((Button)field(view,"center")).isEnabled());
        view.update(snapshot.put("inGame",false));
        assertEquals("Map",((TextView)field(view,"location")).getText());
    }
    @Test public void ignoresOldAndPartialMapAfterLogout() throws Exception {
        Files.writeString(png,"partial PNG");
        view.update(snapshot);waitForDecode();
        View map=(View)field(view,"canvas");
        assertNull(field(map,"bitmap"));
        view.clear();
        ImageIO.write(new BufferedImage(4100,2300,BufferedImage.TYPE_BYTE_INDEXED),"png",png.toFile());
        view.update(snapshot);
        view.clear();view.close();
        assertTrue(((ThreadPoolExecutor)field(view,"decoder")).awaitTermination(10, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(field(map,"bitmap"));
        assertNull(field(map,"camera"));
        assertEquals("Map",((TextView)field(view,"location")).getText());
    }
}
