package io.github.russianranger.trasc;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.zip.DeflaterOutputStream;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=33)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CompanionInventoryArtTest {
    private Path root, assets;
    private CompanionInventoryArt art;
    private ImageView view;
    private ColorDrawable fallback;
    private static final int ID = 0xe75;
    // From ClassicUO.IO.UOFileUop.CreateHash("build/artlegacymul/00020085.tga") in 5.2.0.
    private static final long HASH = 0xdc98c72f82af63a8L;

    @Before public void init() throws Exception {
        root = Files.createTempDirectory("pack-icons");
        assets = Files.createDirectories(root.resolve("Data/Files"));
        Files.writeString(root.resolve("memento-client.json"), "{\"assets\":\"Data/Files\"}");
        art = new CompanionInventoryArt(root.toFile());
        view = new ImageView(RuntimeEnvironment.getApplication());
        fallback = new ColorDrawable(0xffaaaa00);
    }

    @After public void cleanup() throws Exception {
        art.close();
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    private void finishWork() throws Exception {
        Field f = CompanionInventoryArt.class.getDeclaredField("worker");
        f.setAccessible(true);
        ((ExecutorService) f.get(art)).submit(() -> {}).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static ByteBuffer le(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }

    private static byte[] sprite() {
        // Row 0 has a transparent gap, one red pixel and one grey pixel. Row 1 has one blue pixel.
        ByteBuffer b = le(34).putInt(0).putShort((short) 3).putShort((short) 2);
        for (int word : new int[]{0, 6, 1, 2, 0x7c00, 0x4210, 0, 0, 0, 1, 31, 0, 0}) b.putShort((short) word);
        return b.array();
    }

    private void mul(byte[] data) throws Exception {
        int at = (0x4000 + ID) * 12;
        ByteBuffer idx = le(at + 12);
        idx.putInt(at, 3).putInt(at+4, data.length);
        Files.write(assets.resolve("ArtIdx.MUL"), idx.array());
        Files.write(assets.resolve("ART.mul"), le(data.length + 3).put(new byte[3]).put(data).array());
    }

    private Bitmap bindBitmap(int hue) throws Exception {
        art.bind(view, ID, hue, fallback);
        finishWork();
        assertTrue(view.getDrawable() instanceof BitmapDrawable);
        return ((BitmapDrawable) view.getDrawable()).getBitmap();
    }

    @Test public void mulRunsAndDyePalette() throws Exception {
        mul(sprite());
        // Hue nine is the first palette of group two.
        Files.write(assets.resolve("HuEs.mul"), le(1416).putShort(712 + 16*2, (short) 0x03e0)
                .putShort(712 + 31*2, (short) 0x001f).array());
        Bitmap plain = bindBitmap(0);
        assertEquals(0, plain.getPixel(0,0));
        assertEquals(0xffff0000, plain.getPixel(1,0));
        assertEquals(0xff0000ff, plain.getPixel(0,1));
        assertEquals(0, plain.getPixel(1,1));
        Bitmap dyed = bindBitmap(9);
        assertEquals(0xff0000ff, dyed.getPixel(1,0));
        assertEquals(0xff00ff00, dyed.getPixel(2,0));
        Bitmap partial = bindBitmap(0x8009);
        assertEquals(0xffff0000, partial.getPixel(1,0));
        assertEquals(0xff00ff00, partial.getPixel(2,0));
        assertSame(plain, bindBitmap(0));
    }

    private void uop(boolean compressed, boolean loop) throws Exception {
        byte[] data = sprite();
        if (compressed) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DeflaterOutputStream out = new DeflaterOutputStream(bytes)) { out.write(data); }
            data = bytes.toByteArray();
        }
        ByteBuffer b = le(100 + data.length);
        b.putInt(0x0050594d).putInt(5).putInt(0).putLong(28).putInt(1).putInt(1);
        b.putInt(1).putLong(loop ? 28 : 0);
        b.putLong(80).putInt(20).putInt(data.length).putInt(sprite().length).putLong(HASH)
                .putInt(0).putShort((short) (compressed ? 1 : 0));
        b.position(100);
        b.put(data);
        Files.write(assets.resolve("artLegacyMUL.uop"), b.array());
    }

    @Test public void clientUopHashPlainAndCompressed() throws Exception {
        for (boolean zlib : new boolean[]{false, true}) {
            uop(zlib, false);
            art.close();
            art = new CompanionInventoryArt(root.toFile());
            assertEquals(0xffff0000, bindBitmap(0).getPixel(1,0));
        }
    }

    @Test public void noStaleBindingAfterReuseOrLogout() throws Exception {
        mul(sprite());
        art.bind(view, ID, 0, fallback);
        art.bind(view, ID + 1, 0, fallback);
        finishWork();
        assertSame(fallback, view.getDrawable());
        art.bind(view, ID, 1, fallback);
        art.clear();
        finishWork();
        assertSame(fallback, view.getDrawable());
        art.close();
        art.bind(view, ID, 0, fallback);
        assertSame(fallback, view.getDrawable());
    }

    private void assertMissing() throws Exception {
        art.close();
        art = new CompanionInventoryArt(root.toFile());
        art.bind(view, ID, 0, fallback);
        finishWork();
        assertSame(fallback, view.getDrawable());
    }

    @Test public void damagedFilesAndUnsafePathsKeepGlyph() throws Exception {
        assertMissing();
        uop(true, true);
        assertMissing();
        Files.delete(assets.resolve("artLegacyMUL.uop"));
        mul(le(16).putInt(0).putInt(0x7fff7fff).array());
        assertMissing();
        byte[] damaged = sprite();
        damaged[14] = 3; // offset 1 + count 3 would spill across the row
        mul(damaged);
        assertMissing();
        mul(sprite());
        Files.move(assets.resolve("ART.mul"), root.resolve("outside"));
        Files.createSymbolicLink(assets.resolve("ART.mul"), root.resolve("outside"));
        assertMissing();
        Files.delete(assets.resolve("ART.mul"));
        mul(sprite());
        Files.createSymbolicLink(root.resolve("linked"), assets);
        Files.writeString(root.resolve("memento-client.json"), "{\"assets\":\"linked\"}");
        assertMissing();
        Files.writeString(root.resolve("memento-client.json"), "{\"assets\":\"Data/../Data/Files\"}");
        assertMissing();
    }
}
