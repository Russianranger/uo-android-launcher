package io.github.russianranger.trasc;
import android.os.Looper;
import android.os.SystemClock;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=33,manifest=Config.NONE)
public class CompanionFeedTest {
    private static void await(BooleanSupplier condition) throws Exception {
        long limit = System.nanoTime()+3_500_000_000L;
        while(!condition.getAsBoolean()&&System.nanoTime()<limit) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(20);
        }
        assertTrue(condition.getAsBoolean());
    }
    @Test public void roundTrip() throws Exception {
        Path run=Files.createTempDirectory("companion-real"), marker=run.resolve("companion.visible"), data=run.resolve("companion.json");
        String session="a".repeat(32);
        AtomicReference<JSONObject> snapshot=new AtomicReference<>();
        AtomicReference<String> message=new AtomicReference<>("");
        var reader=new CompanionReader(run.toFile(),session,(s,m)->{snapshot.set(s);message.set(m);});
        var packet=new JSONObject().put("v",1).put("seq",3).put("session",session).put("inGame",true).put("playerId",1).put("hits",10);
        Files.writeString(data,packet.toString());
        reader.start();
        await(()->Files.exists(marker)&&marker.toFile().length()==32);
        assertEquals(session,Files.readString(marker));
        Files.writeString(data,packet.put("seq",4).put("session","b".repeat(32)).toString());
        Thread.sleep(1150);Shadows.shadowOf(Looper.getMainLooper()).idle();assertNull(snapshot.get());
        Files.writeString(data,packet.put("session",session).toString());
        await(()->snapshot.get()!=null);assertEquals(10,snapshot.get().getInt("hits"));
        Files.writeString(data,packet.put("seq",3).put("hits",1).toString());
        SystemClock.sleep(5200);await(()->snapshot.get()==null);assertTrue(message.get().contains("TazUO"));
        Files.writeString(data,packet.put("seq",5).put("hits",6).toString());await(()->snapshot.get()!=null);
        assertEquals(6,snapshot.get().getInt("hits"));
        Files.writeString(data,packet.put("seq",6).put("inGame",false).toString());
        await(()->snapshot.get()==null && message.get().contains("character"));
        reader.close();await(()->!Files.exists(marker));
        Files.writeString(data,"{".repeat(132000));assertNull(CompanionReader.read(data));
        Files.delete(data);Files.createSymbolicLink(data,marker);Files.writeString(marker,"{}");assertNull(CompanionReader.read(data));
        Files.delete(data);Files.delete(marker);Files.delete(run);
    }
}
