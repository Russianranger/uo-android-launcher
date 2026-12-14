package io.github.russianranger.trasc;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/**
 * Which guided Build steps are finished, read from what is installed on disk, so a
 * checkmark survives leaving the app, a restart or a restored session backup.
 */
final class SetupProgress {
    /** Build order: the server first, then the client. */
    static final String[] STEPS = {"runtime", "mono", "server", "client", "client_runtime", "dotnet"};

    private SetupProgress() {}

    static boolean runtime(File rootfs) {
        return new File(rootfs, "etc/trasc-runtime.json").isFile();
    }

    /**
     * Debian links mono through /etc/alternatives with absolute targets, which point
     * outside the app's rootfs here, so check the entries themselves.
     */
    static boolean mono(File rootfs) {
        return runtime(rootfs) && present(new File(rootfs, "usr/bin/mono")) && present(new File(rootfs, "usr/bin/mcs"));
    }

    /** The same file Play checks before it starts the server; the build report is shown when present. */
    static boolean server(File work) {
        return new File(work, "server/WorldLinux.exe").isFile();
    }

    static boolean client(File work) {
        return new File(work, "client/current/memento-client.json").isFile();
    }

    /** A self-contained client brings its own .NET; otherwise Play needs dotnet.exe. */
    static boolean dotnet(File work, boolean clientImported, boolean selfContained) {
        if (!clientImported) return false;
        return selfContained || new File(work, "client/dotnet/dotnet.exe").isFile();
    }

    /** The first unfinished step, or "play" once every step is done. */
    static String next(boolean... done) {
        if (done.length != STEPS.length) throw new IllegalArgumentException("One state per step");
        for (int i = 0; i < STEPS.length; i++) if (!done[i]) return STEPS[i];
        return "play";
    }

    private static boolean present(File file) {
        return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }
}
