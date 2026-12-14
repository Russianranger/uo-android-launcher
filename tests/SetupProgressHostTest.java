package io.github.russianranger.trasc;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Build-step completion comes from installed files, as Play's own checks do. */
public final class SetupProgressHostTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void touch(File file) throws IOException {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), new byte[]{'x'});
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("setup-progress");
        File rootfs = base.resolve("rootfs").toFile(), work = base.resolve("work").toFile();
        rootfs.mkdirs();
        work.mkdirs();

        check(!SetupProgress.runtime(rootfs) && !SetupProgress.mono(rootfs), "An empty install has no runtime or Mono");
        check(SetupProgress.next(false, false, false, false, false, false).equals("runtime"), "The first step comes first");

        touch(new File(rootfs, "etc/trasc-runtime.json"));
        check(SetupProgress.runtime(rootfs), "Runtime marker not detected");
        // Debian's alternatives links point at absolute paths that only exist inside PRoot.
        new File(rootfs, "usr/bin").mkdirs();
        Files.createSymbolicLink(new File(rootfs, "usr/bin/mono").toPath(), Path.of("/etc/alternatives/mono-missing-on-host"));
        check(!SetupProgress.mono(rootfs), "Mono needs both mono and mcs");
        touch(new File(rootfs, "usr/bin/mcs"));
        check(SetupProgress.mono(rootfs), "A dangling alternatives link still means Mono is installed");

        touch(new File(work, "server/memento-build.json"));
        check(!SetupProgress.server(work), "A build report without WorldLinux.exe is not a built server");
        new File(work, "server/memento-build.json").delete();
        touch(new File(work, "server/WorldLinux.exe"));
        check(SetupProgress.server(work), "Play starts a compiled server even without its build report");

        check(!SetupProgress.client(work) && !SetupProgress.dotnet(work, false, true), ".NET cannot be ready before the client is imported");
        touch(new File(work, "client/current/memento-client.json"));
        check(SetupProgress.client(work), "Imported client not detected");
        check(SetupProgress.dotnet(work, true, true), "A self-contained client needs no separate .NET");
        check(!SetupProgress.dotnet(work, true, false), "A framework-dependent client needs dotnet.exe");
        touch(new File(work, "client/dotnet/dotnet.exe"));
        check(SetupProgress.dotnet(work, true, false), "Prepared .NET not detected");

        check(SetupProgress.next(true, true, true, false, false, false).equals("client"), "Client import follows the server");
        check(SetupProgress.next(true, true, true, true, true, true).equals("play"), "Every finished step leads back to Play");
        try {
            SetupProgress.next(true);
            throw new AssertionError("A partial state list must be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        System.out.println("Build steps read runtime, Mono, server, client, client runtime and .NET completion from disk");
    }
}
