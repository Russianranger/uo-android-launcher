package io.github.russianranger.trasc;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

public final class CompanionMapHostTest {
    private static final String EXE = "Memento/Client/TazUO.exe";
    private static final String TOKEN = "Data/Client/map1_0123456789abcdef0123456789abcdef.png";
    private interface Operation { void run() throws Exception; }

    private static void check(boolean valid, String problem) {
        if (!valid) throw new AssertionError(problem);
    }

    private static void reject(Operation op) throws Exception {
        try { op.run(); throw new AssertionError("Expected unsafe or invalid map to be rejected"); }
        catch (IOException expected) { }
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < .01f, "Expected " + expected + " but got " + actual);
    }

    private static CompanionMapCache.Size inspect(File root) throws Exception {
        try (SeekableByteChannel png = CompanionMapCache.openPng(root, EXE, 1, TOKEN)) {
            CompanionMapCache.Size size = CompanionMapCache.inspect(png);
            check(png.position() == 0, "Image should be rewound for decoding");
            return size;
        }
    }

    private static void cache(Path base) throws Exception {
        Path root = base.resolve("current"), exe = root.resolve(EXE);
        Path metadata = root.resolve("memento-client.json"), image = exe.getParent().resolve(TOKEN);
        Files.createDirectories(image.getParent());
        Files.createFile(exe);
        String manifest = "{\"format\":1,\"executable\":\"" + EXE + "\"}";
        Files.writeString(metadata, manifest);
        check(CompanionMapCache.manifest(root.toFile()).equals(manifest), "Wrong import metadata");
        // Another file for this facet must never be chosen as a fallback.
        Path other = image.resolveSibling("map1_00000000000000000000000000000000.png");
        ImageIO.write(new BufferedImage(160, 90, BufferedImage.TYPE_BYTE_INDEXED), "png", other.toFile());
        reject(() -> inspect(root.toFile()));
        Files.copy(other, image);
        CompanionMapCache.Size size = inspect(root.toFile());
        check(size.width == 160 && size.height == 90 && size.sample == 1, "Wrong header or sample");
        check(size.contains(0, 0) && size.contains(157, 87) && !size.contains(158, 0) &&
                !size.contains(0, 88) && !size.contains(-1, 0), "Padding counted as gameplay tiles");

        for (String invalid : new String[]{null, "", "../" + TOKEN, "/" + TOKEN, TOKEN + ".log",
                TOKEN.replace("map1_", "map01_"), TOKEN.replace("map1_", "map0_"),
                TOKEN.replace("abcdef", "abcxyz"), TOKEN.replace('/', '\\'), TOKEN.replace("Data/", "Data/../")})
            check(!CompanionMapCache.matches(1, invalid), "Accepted bad token " + invalid);
        reject(() -> CompanionMapCache.openPng(root.toFile(), EXE, 2, TOKEN));
        reject(() -> CompanionMapCache.openPng(root.toFile(), "../" + EXE, 1, TOKEN));
        reject(() -> CompanionMapCache.openPng(root.toFile(), exe.toString(), 1, TOKEN));
        reject(() -> CompanionMapCache.openPng(root.toFile(), "Memento/Client/Other.exe", 1, TOKEN));

        byte[] valid = Files.readAllBytes(image);
        Files.write(image, Arrays.copyOf(valid, valid.length - 1));
        reject(() -> inspect(root.toFile()));
        byte[] bad = valid.clone();
        bad[0] = 0;
        Files.write(image, bad);
        reject(() -> inspect(root.toFile()));
        bad = valid.clone();
        ByteBuffer.wrap(bad).putInt(16, Integer.MAX_VALUE);
        Files.write(image, bad);
        reject(() -> inspect(root.toFile()));
        try (RandomAccessFile file = new RandomAccessFile(image.toFile(), "rw")) {
            file.setLength(64L * 1024 * 1024 + 1);
        }
        reject(() -> inspect(root.toFile()));
        Files.delete(image);
        Files.createSymbolicLink(image, other);
        reject(() -> inspect(root.toFile()));
        Files.delete(image);
        Files.copy(other, image);
        Path folder = image.getParent(), renamed = folder.resolveSibling("renamed");
        Files.move(folder, renamed);
        Files.createSymbolicLink(folder, renamed);
        reject(() -> inspect(root.toFile()));
        Files.write(metadata, new byte[16385]);
        reject(() -> CompanionMapCache.manifest(root.toFile()));
        Files.delete(metadata);
        Files.createSymbolicLink(metadata, exe);
        reject(() -> CompanionMapCache.manifest(root.toFile()));
    }

    private static void projection() throws Exception {
        CompanionMapCache.Size map = new CompanionMapCache.Size(7170, 4098);
        check(map.sample == 4, "Oversized decode on Sosaria");
        check(new CompanionMapCache.Size(2048, 2048).sample == 1, "Unneeded downsampling");
        check(new CompanionMapCache.Size(2049, 2048).sample == 2, "Unsafe downsampling");
        reject(() -> new CompanionMapCache.Size(16384, 16384));
        reject(() -> new CompanionMapCache.Size(-1, 64));
        CompanionMapCamera c = new CompanionMapCamera(map);
        c.movePlayer(3000, 1500);
        c.resize(1240, 720);
        near(c.markerX(), 620); near(c.markerY(), 360);
        near(c.left(), 620 - 3001.5f * 1.5f);
        near(c.top(), 360 - 1501.5f * 1.5f);
        c.pan(100, 50);
        near(c.markerX(), 520); near(c.markerY(), 310);
        c.movePlayer(3010, 1520);
        near(c.markerX(), 535); near(c.markerY(), 340);
        c.zoom(2, 535, 340);
        near(c.markerX(), 535); near(c.markerY(), 340);
        c.recenter();
        c.movePlayer(3040, 1600);
        near(c.markerX(), 620); near(c.markerY(), 360);
        c.zoom(.001f, 620, 360);
        near(c.right() - c.left(), 1240);
        c.zoom(1000f, 620, 360);
        near(c.right() - c.left(), map.width * 8f);
        c.resize(800, 540);
        near(c.markerX(), 400); near(c.markerY(), 270);
        c.movePlayer(0, 0);
        check(c.markerX() > 0 && c.markerY() > 0, "Lost player at map origin");
        c.pan(-100000, 100000);
        check(c.left() <= 24.01f && c.bottom() >= 515.99f, "Panned beyond the image");
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("memento-companion-map");
        try {
            cache(base);
            projection();
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        System.out.println("Companion map checks passed: confined exact cache selection, PNG bounds and completion, camera projection, pan, zoom and follow");
    }
}
