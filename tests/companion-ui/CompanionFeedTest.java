package io.github.russianranger.trasc;
import android.os.Looper;
import android.os.SystemClock;
import java.nio.file.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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


    private static final long PACK=1073741824L, BAG=PACK+1, ITEM=PACK+2, GEAR=PACK+3, HAT=PACK+4;
    private static final class Feed implements AutoCloseable {
        final Path dir, marker, data, command;
        final String session="b".repeat(32);
        final AtomicReference<JSONObject> shown=new AtomicReference<>();
        final CompanionReader reader;
        final JSONObject frame;
        long seq;
        Feed() throws Exception {
            dir=Files.createTempDirectory("memento-item");
            marker=dir.resolve("companion.visible");
            data=dir.resolve("companion.json");
            command=dir.resolve("companion.item.json");
            frame=new JSONObject("{v:1,inGame:true,playerId:123,itemActions:true,inventory:{revision:256,packId:1073741824,items:["+
                    "{id:1073741825,parent:1073741824,amount:1,bag:true},"+
                    "{id:1073741826,parent:1073741824,amount:32,name:'Bandages',graphic:3617},"+
                    "{id:1073741827,parent:123,amount:1,layer:'Cloak'},"+
                    "{id:1073741828,parent:1073741825,amount:1,wearable:true},"+
                    "{id:1073741829,parent:1073741825,amount:1,bag:true},"+
                    "{id:1073741830,parent:777,amount:5},"+
                    "{id:1073741831,parent:123,amount:1,layer:'Mount'}]}}").put("session",session);
            Files.writeString(command, "left over from another attachment");
            reader=new CompanionReader(dir.toFile(),session,(s,m)->shown.set(s));
            reader.start();
            await(()->Files.isRegularFile(marker)&&marker.toFile().length()==32);
            assertFalse(Files.exists(command));
            update();
        }
        void update() throws Exception {
            Path temp=dir.resolve("new");
            Files.writeString(temp,frame.put("seq",++seq).toString());
            Files.move(temp,data,StandardCopyOption.ATOMIC_MOVE);
            if (!frame.getBoolean("inGame")) await(()->shown.get()==null);
            else await(()->shown.get()!=null && shown.get().optLong("seq")==seq);
        }
        long queue(String action,long item,long dest,int count) {
            return reader.requestItem(shown.get(),action,item,dest,count);
        }
        long publish(String action,long item,long dest,int count) throws Exception {
            long id=queue(action,item,dest,count);
            assertTrue("Queue "+action, id>0);
            await(()->Files.exists(command));
            JSONObject result=CompanionReader.read(command);
            assertNotNull(result);
            assertEquals(10,result.length());
            assertEquals(1,result.getInt("v"));
            assertEquals(session,result.getString("session"));
            assertEquals(seq,result.getLong("seq"));
            assertEquals(id,result.getLong("id"));
            assertEquals(123,result.getLong("playerId"));
            assertEquals(256,result.getLong("revision"));
            assertEquals(action,result.getString("action"));
            assertEquals(item,result.getLong("itemId"));
            assertEquals(dest,result.getLong("destination"));
            assertEquals(count,result.getInt("amount"));
            return id;
        }
        void ack(long id) throws Exception {
            frame.put("itemResult",new JSONObject().put("id",id).put("status","sent"));
            update();
        }
        @Override public void close() throws Exception {
            reader.close();
            await(()->!Files.exists(marker,LinkOption.NOFOLLOW_LINKS));
            assertFalse(Files.exists(command,LinkOption.NOFOLLOW_LINKS));
            try (var files=Files.list(dir)) {
                for (Path path:files.toList()) Files.delete(path);
            }
            Files.delete(dir);
        }
    }

    @Test public void oneRequestAtATimeUntilMatchingReceipt() throws Exception {
        try (Feed feed=new Feed()) {
            long id=feed.publish("move",ITEM,BAG,7);
            Files.delete(feed.command); // Client claims it before publishing a receipt.
            assertEquals(0,feed.queue("use",ITEM,0,1));
            feed.ack(id+15);
            assertEquals(0,feed.queue("use",ITEM,0,1));
            assertFalse(Files.exists(feed.command));
            feed.ack(id);
            long root=feed.publish("use",PACK,0,1);
            assertTrue(root>id);
            feed.ack(root);
            assertFalse(Files.exists(feed.command));
            feed.ack(feed.publish("use",BAG,0,1));
            feed.ack(feed.publish("equip",HAT,0,1));
            feed.ack(feed.publish("unequip",GEAR,PACK,1));
            feed.publish("move",HAT,PACK,1);
        }
    }

    @Test public void disallowInvalidAndStaleSelections() throws Exception {
        try (Feed feed=new Feed()) {
            assertEquals(0,feed.queue("delete",ITEM,0,1));
            assertEquals(0,feed.queue("move",ITEM,BAG,0));
            assertEquals(0,feed.queue("move",ITEM,BAG,33));
            assertEquals(0,feed.queue("move",ITEM,PACK,1));
            assertEquals(0,feed.queue("move",BAG,PACK+5,1));
            assertEquals(0,feed.queue("move",BAG,BAG,1));
            assertEquals(0,feed.queue("move",ITEM,HAT,2));
            assertEquals(0,feed.queue("move",GEAR,BAG,1));
            assertEquals(0,feed.queue("use",PACK+6,0,1));
            assertEquals(0,feed.queue("use",ITEM,BAG,1));
            assertEquals(0,feed.queue("use",777,0,1));
            assertEquals(0,feed.queue("equip",ITEM,0,1));
            assertEquals(0,feed.queue("unequip",HAT,PACK,1));
            assertEquals(0,feed.queue("unequip",PACK+7,PACK,1));
            assertFalse(Files.exists(feed.command));
            JSONObject old=feed.shown.get();
            feed.frame.put("itemActions",false);
            feed.update();
            assertEquals(0,feed.queue("use",ITEM,0,1));
            feed.frame.put("itemActions",true);
            feed.update();
            assertEquals(0,feed.reader.requestItem(old,"use",ITEM,0,1));
            SystemClock.sleep(2700);
            assertEquals(0,feed.queue("use",ITEM,0,1));
            assertFalse(Files.exists(feed.command));
        }
    }

    @Test public void pendingCommandsExpireAndClearOnCharacterSwitchAndLogout() throws Exception {
        try (Feed feed=new Feed()) {
            feed.publish("use",ITEM,0,1);
            SystemClock.sleep(4200);
            feed.update();
            assertFalse(Files.exists(feed.command));
            feed.publish("use",ITEM,0,1);
            feed.frame.put("playerId",124);
            feed.update();
            assertFalse(Files.exists(feed.command));
            feed.frame.put("playerId",123);
            feed.update();
            feed.publish("use",ITEM,0,1);
            feed.frame.put("inGame",false);
            feed.update();
            assertFalse(Files.exists(feed.command));
            assertEquals(0,feed.queue("use",ITEM,0,1));
        }
    }

    // Pause the serial file queue so a frame can change between the user's
    // tap and filesystem publication. The observer and watchdog remain real.
    private long advanceDuringRequest(Feed feed, boolean changeItem) throws Exception {
        var field=CompanionReader.class.getDeclaredField("IO");
        field.setAccessible(true);
        ScheduledThreadPoolExecutor queue=(ScheduledThreadPoolExecutor)field.get(null);
        CountDownLatch parked=new CountDownLatch(1), resume=new CountDownLatch(1);
        queue.submit(()->{ parked.countDown(); return resume.await(5,TimeUnit.SECONDS); });
        long id;
        try {
            assertTrue(parked.await(3,TimeUnit.SECONDS));
            id=feed.queue("move",ITEM,BAG,1);
            assertTrue(id>0);
            feed.frame.put("seq",++feed.seq).put("x",42);
            if (changeItem)
                feed.frame.getJSONObject("inventory").getJSONArray("items").getJSONObject(1).put("amount",19);
            Files.writeString(feed.data,feed.frame.toString());
        } finally {
            resume.countDown();
        }
        queue.submit(()->{}).get(3, TimeUnit.SECONDS);
        return id;
    }

    @Test public void newerCoordinatesAreAllowedButSelectedStackMustStillMatch() throws Exception {
        try (Feed feed=new Feed()) {
            long initial=feed.seq;
            long id=advanceDuringRequest(feed,false);
            JSONObject command=CompanionReader.read(feed.command);
            assertNotNull(command);
            assertEquals(initial,command.getLong("seq"));
            feed.ack(id);
            assertFalse(Files.exists(feed.command));
            advanceDuringRequest(feed,true);
            assertFalse(Files.exists(feed.command));
        }
    }

    @Test public void neverFollowReplacedMarkerOrMailbox() throws Exception {
        try (Feed feed=new Feed()) {
            Path outside=feed.dir.resolve("untouched");
            Files.writeString(outside,feed.session);
            Files.delete(feed.marker);
            Files.createSymbolicLink(feed.marker,outside);
            assertTrue(feed.queue("use",ITEM,0,1)>0);
            feed.update(); // The single IO executor has completed the command task.
            assertFalse(Files.exists(feed.command));
            Files.delete(feed.marker);
            Files.writeString(feed.marker,feed.session);
            SystemClock.sleep(4200);
            feed.update();
            Files.createSymbolicLink(feed.command,outside);
            assertTrue(feed.queue("use",ITEM,0,1)>0);
            feed.update();
            assertTrue(Files.isSymbolicLink(feed.command));
            assertEquals(feed.session,Files.readString(outside));
        }
    }
}
