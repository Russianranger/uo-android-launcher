package io.github.russianranger.trasc;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Static item icons from the imported client. Only the single worker touches the filesystem. */
final class CompanionInventoryArt implements AutoCloseable {
    private static final int MAX_ENTRY = 512 * 1024;
    private final File root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), r -> new Thread(r, "Memento pack art"),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Map<ImageView, Integer> targets = new WeakHashMap<>();
    private final LruCache<Integer, Optional<Bitmap>> cache = new LruCache<Integer, Optional<Bitmap>>(2 * 1024 * 1024) {
        @Override protected int sizeOf(Integer key, Optional<Bitmap> image) {
            // Cache misses as well, with a fixed cost to limit the total entry count.
            return Math.max(4096, image.isPresent() ? image.get().getAllocationByteCount() : 0);
        }
    };
    private volatile int generation;
    private boolean closed;
    private boolean scanned;
    private final Map<String, String> files = new HashMap<>();
    private UopIndex index;

    CompanionInventoryArt(File clientRoot) { root = clientRoot; }

    void bind(ImageView view, int graphic, int hue, Drawable fallback) {
        targets.remove(view);
        if (closed || root == null || graphic < 0 || graphic > 0xffff || hue < 0 || hue > 0xffff) {
            view.setImageDrawable(fallback);
            return;
        }
        int key = hue << 16 | graphic;
        Optional<Bitmap> hit = cache.get(key);
        if (hit != null && hit.isPresent()) view.setImageBitmap(hit.get());
        else view.setImageDrawable(fallback);
        if (hit != null) return;
        targets.put(view, key);
        int current = generation;
        worker.execute(() -> {
            if (current != generation) return;
            Optional<Bitmap> cached = cache.get(key);
            Bitmap bitmap = cached != null ? cached.orElse(null) : load(graphic, hue);
            if (current != generation) return;
            if (cached == null) cache.put(key, Optional.ofNullable(bitmap));
            main.post(() -> {
                if (current == generation && Objects.equals(targets.get(view), key)) {
                    targets.remove(view);
                    if (bitmap != null) view.setImageBitmap(bitmap);
                }
            });
        });
    }

    void clear() {
        generation++;
        worker.getQueue().clear();
        main.removeCallbacksAndMessages(null);
        targets.clear();
    }

    @Override public void close() {
        closed = true;
        clear();
        worker.shutdownNow();
        cache.evictAll();
    }

    private void scan() throws Exception {
        scanned = true;
        String relative = new JSONObject(CompanionMapCache.manifest(root)).getString("assets");
        if (relative.isEmpty() || relative.length() > 4096 || relative.contains(":")) return;
        Path base = root.toPath().toAbsolutePath().normalize(), folder = LocalLogs.checked(base, relative);
        Map<String, String> names = new HashMap<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            int seen = 0;
            for (Path entry : entries) {
                if (++seen > 8192) return;
                String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                switch (name) {
                    case "art.mul": case "artidx.mul": case "artlegacymul.uop": case "mainmisc.uop": case "hues.mul":
                        if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                                && names.put(name, base.relativize(entry).toString()) != null) return;
                }
            }
        }
        files.putAll(names);
        if (files.containsKey("artlegacymul.uop") && (files.containsKey("mainmisc.uop")
                || !files.containsKey("art.mul") || !files.containsKey("artidx.mul"))) {
            try (SeekableByteChannel data = open("artlegacymul.uop")) { index = new UopIndex(data); }
        }
    }

    private SeekableByteChannel open(String key) throws IOException {
        Path path = LocalLogs.checked(root.toPath(), files.get(key));
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing item art");
        return Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    private static ByteBuffer read(SeekableByteChannel data, long offset, int size) throws IOException {
        if (offset < 0 || size <= 0 || size > MAX_ENTRY || offset > data.size() - size)
            throw new IOException("Invalid art range");
        data.position(offset);
        ByteBuffer b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) if (data.read(b) <= 0) throw new IOException("Short art read");
        b.rewind();
        return b;
    }

    private Bitmap load(int graphic, int hue) {
        try {
            if (!scanned) scan();
            int id = graphic + 0x4000; // Static artwork follows the 16,384 land tiles.
            ByteBuffer image;
            if (index != null) {
                try (SeekableByteChannel data = open("artlegacymul.uop")) { image = index.entry(data, id); }
            } else {
                if (!files.containsKey("artidx.mul") || !files.containsKey("art.mul")) return null;
                try (SeekableByteChannel offsets = open("artidx.mul"); SeekableByteChannel art = open("art.mul")) {
                    ByteBuffer row = read(offsets, id * 12L, 12);
                    image = read(art, row.getInt() & 0xffffffffL, row.getInt());
                }
            }
            if (image == null) return null;
            int dye = (hue & 0x3fff) - 1;
            ByteBuffer palette = null;
            if (dye >= 0 && files.containsKey("hues.mul")) {
                // Eight 88-byte palettes per group, preceded by a four-byte group header.
                try (SeekableByteChannel hues = open("hues.mul")) {
                    palette = read(hues, 708L * (dye / 8) + 4 + 88 * (dye % 8), 64);
                } catch (IOException missingHue) { /* retain the original ink */ }
            }
            return decode(image, palette, (hue & 0x8000) != 0);
        } catch (Exception invalidOrMissing) {
            // Missing custom art, unsupported compression or an incomplete import keeps the row glyph.
            return null;
        }
    }

    /** The first word of each scanline is a word offset from the end of the row table. */
    private static Bitmap decode(ByteBuffer b, ByteBuffer palette, boolean partial) {
        int width = b.getShort(4), height = b.getShort(6);
        if (width <= 0 || height <= 0 || width > 512 || height > 512 || width * height > 65536) return null;
        int[] pixels = new int[width * height];
        boolean visible = false;
        for (int y = 0; y < height; y++) {
            b.position(8 + height * 2 + (b.getShort(8 + y * 2) & 0xffff) * 2);
            int x = 0;
            while (true) {
                int skip = b.getShort() & 0xffff, count = b.getShort() & 0xffff;
                if (skip == 0 && count == 0) break;
                x += skip;
                if (x + count > width) return null;
                for (int end = x + count; x < end; x++) {
                    int color = b.getShort() & 0xffff;
                    if (color == 0) continue;
                    int red = color >> 10 & 31;
                    if (palette != null && (!partial || (red == (color >> 5 & 31) && red == (color & 31))))
                        color = palette.getShort(red * 2);
                    int rgb = ((color & 0x7c00) << 9) | ((color & 0x03e0) << 6) | ((color & 31) << 3);
                    pixels[y * width + x] = 0xff000000 | rgb | ((rgb >> 5) & 0x070707);
                    visible = true;
                }
            }
        }
        return visible ? Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888) : null;
    }

    /** Compact lookup table for artLegacyMUL.uop. Keep only hashes and directory offsets (2 MiB). */
    private static final class UopIndex {
        private static final int CAPACITY = 1 << 17;
        private final long[] hashes = new long[CAPACITY], offsets = new long[CAPACITY];

        private int slot(long hash) throws IOException {
            int i = Long.hashCode(hash) & (CAPACITY - 1);
            for (int n = 0; n < 512; n++) {
                if (offsets[i] == 0 || hashes[i] == hash) return i;
                i = (i + 1) & (CAPACITY - 1);
            }
            throw new IOException("Invalid UOP hash table");
        }

        UopIndex(SeekableByteChannel data) throws IOException {
            ByteBuffer header = read(data, 0, 28);
            if (header.getInt(0) != 0x0050594d) throw new IOException("Invalid UOP magic");
            long block = header.getLong(12);
            Set<Long> visited = new HashSet<>();
            int entries = 0;
            while (block != 0) {
                if (!visited.add(block) || visited.size() > 1024 || Thread.currentThread().isInterrupted())
                    throw new IOException("Invalid UOP chain");
                ByteBuffer head = read(data, block, 12);
                int count = head.getInt();
                if (count <= 0 || count > 8192 || (entries += count) > 98304) throw new IOException("UOP too large");
                ByteBuffer table = read(data, block + 12, count * 34);
                for (int p = 0; p < table.limit(); p += 34) {
                    if (table.getLong(p) == 0) continue;
                    long key = table.getLong(p + 20);
                    int i = slot(key);
                    if (offsets[i] != 0) throw new IOException("Duplicate UOP entry");
                    offsets[i] = block + 12 + p;
                    hashes[i] = key;
                }
                block = head.getLong();
            }
        }

        ByteBuffer entry(SeekableByteChannel data, int id) throws IOException, DataFormatException {
            long hash = artHash(id), pos = offsets[slot(hash)];
            if (pos == 0) return null;
            ByteBuffer entry = read(data, pos, 34);
            long start = entry.getLong();
            int header = entry.getInt(), size = entry.getInt(), raw = entry.getInt();
            if (entry.getLong() != hash || header < 0 || start <= 0 || raw < 8 || raw > MAX_ENTRY) return null;
            int compression = entry.getShort(32);
            ByteBuffer payload = read(data, start + header, size);
            if (compression == 0) return size == raw ? payload : null;
            if (compression != 1) return null;
            Inflater inflater = new Inflater();
            try {
                inflater.setInput(payload.array());
                byte[] output = new byte[raw + 1];
                if (inflater.inflate(output) != raw || !inflater.finished() || inflater.getRemaining() != 0) return null;
                return ByteBuffer.wrap(output, 0, raw).order(ByteOrder.LITTLE_ENDIAN);
            } finally { inflater.end(); }
        }

        /** Jenkins lookup3, with the client's high/low words for its fixed 31-byte art path. */
        private static long artHash(int id) {
            String name = String.format(Locale.ROOT, "build/artlegacymul/%08d.tga", id);
            ByteBuffer bytes = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < name.length(); i++) bytes.put((byte) name.charAt(i));
            int a = 0xdeadbeef + name.length(), b = a, c = a;
            for (int i = 0; i < 24; i += 12) {
                a += bytes.getInt(i); b += bytes.getInt(i + 4); c += bytes.getInt(i + 8);
                a = (a - c) ^ Integer.rotateLeft(c, 4); c += b;
                b = (b - a) ^ Integer.rotateLeft(a, 6); a += c;
                c = (c - b) ^ Integer.rotateLeft(b, 8); b += a;
                a = (a - c) ^ Integer.rotateLeft(c, 16); c += b;
                b = (b - a) ^ Integer.rotateLeft(a, 19); a += c;
                c = (c - b) ^ Integer.rotateLeft(b, 4); b += a;
            }
            a += bytes.getInt(24); b += bytes.getInt(28);
            c = (c ^ b) - Integer.rotateLeft(b, 14);
            a = (a ^ c) - Integer.rotateLeft(c, 11);
            b = (b ^ a) - Integer.rotateLeft(a, 25);
            c = (c ^ b) - Integer.rotateLeft(b, 16);
            a = (a ^ c) - Integer.rotateLeft(c, 4);
            b = (b ^ a) - Integer.rotateLeft(a, 14);
            c = (c ^ b) - Integer.rotateLeft(b, 24);
            return ((long) b << 32) | (c & 0xffffffffL);
        }
    }
}
