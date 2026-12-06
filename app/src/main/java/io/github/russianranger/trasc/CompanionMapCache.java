package io.github.russianranger.trasc;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.Pattern;

/** Read only the cache entry selected by the running TazUO client. Never search for a "newest" facet. */
final class CompanionMapCache {
    private static final Pattern TOKEN = Pattern.compile("Data/Client/map[0-9]{1,3}_[0-9a-f]{32}\\.png");
    static final int DECODE_SIDE = 2048;
    private static final int MAX_FILE = 64 * 1024 * 1024;

    static boolean matches(int facet, String token) {
        return facet >= 0 && facet < 127 && token != null && token.length() < 64
                && token.startsWith("Data/Client/map" + facet + "_") && TOKEN.matcher(token).matches();
    }

    private static SeekableByteChannel open(Path root, String relative) throws IOException {
        Path path = LocalLogs.checked(root, relative);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Missing client file");
        return Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    static String manifest(File clientRoot) throws IOException {
        try (SeekableByteChannel marker = open(clientRoot.toPath(), "memento-client.json")) {
            long size = marker.size();
            if (size < 2 || size > 16384) throw new IOException("Invalid client metadata");
            return new String(read(marker, (int) size).array(), StandardCharsets.UTF_8);
        }
    }

    static SeekableByteChannel openPng(File clientRoot, String executable, int facet, String token)
            throws IOException {
        if (!matches(facet, token) || executable == null || executable.length() > 4096 || executable.contains(":"))
            throw new IOException("Invalid map reference");
        Path exe = LocalLogs.checked(clientRoot.toPath(), executable);
        String name = exe.getFileName().toString();
        if (!("TazUO.exe".equalsIgnoreCase(name) || "ClassicUO.exe".equalsIgnoreCase(name))
                || !Files.isRegularFile(exe, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Missing imported client");
        return open(exe.getParent(), token);
    }

    static final class Size {
        final int width, height, sample;
        Size(int w, int h) throws IOException {
            // The generated image includes one border pixel on every edge.
            if (w < 3 || h < 3 || w > 16386 || h > 16386 || (long) w * h > 64L * 1024 * 1024)
                throw new IOException("Invalid map dimensions");
            width = w;
            height = h;
            int step = 1;
            while (Math.max(w, h) > DECODE_SIDE * step) step *= 2;
            sample = step;
        }

        boolean contains(int x, int y) {
            return x >= 0 && y >= 0 && x < width - 2 && y < height - 2;
        }
    }

    private static ByteBuffer read(SeekableByteChannel channel, int count) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(count);
        while (bytes.hasRemaining()) if (channel.read(bytes) <= 0) throw new EOFException();
        bytes.flip();
        return bytes;
    }

    /** Check signature, IHDR and IEND on the same open file descriptor that will be decoded. */
    static Size inspect(SeekableByteChannel image) throws IOException {
        long size = image.size();
        if (size < 57 || size > MAX_FILE) throw new IOException("Invalid map length");
        image.position(0);
        ByteBuffer header = read(image, 24);
        if (header.getLong() != 0x89504E470D0A1A0AL || header.getInt() != 13 || header.getInt() != 0x49484452)
            throw new IOException("Invalid PNG header");
        Size dimensions = new Size(header.getInt(), header.getInt());
        image.position(size - 12);
        ByteBuffer end = read(image, 12);
        if (end.getInt() != 0 || end.getLong() != 0x49454E44AE426082L)
            throw new IOException("Map still being written");
        image.position(0);
        return dimensions;
    }
}
