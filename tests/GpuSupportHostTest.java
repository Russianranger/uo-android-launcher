package io.github.russianranger.trasc;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** Experimental Mali support applies only to VirGL on phones without Adreno, with ANGLE packaged. */
public final class GpuSupportHostTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        check(GpuSupport.useAngle("virgl", true, false), "A Mali phone asking for ANGLE with VirGL should get it");
        check(!GpuSupport.useAngle("virgl", false, false), "ANGLE must stay opt-in");
        check(!GpuSupport.useAngle("virgl", true, true), "Adreno phones keep their existing VirGL path");
        check(!GpuSupport.useAngle("software", true, false), "Software graphics never start the GPU bridge");
        check(!GpuSupport.useAngle("turnip", true, false), "Turnip is not a VirGL path");

        Path natives = Files.createTempDirectory("natives");
        check(!GpuSupport.angleAvailable(natives.toFile()), "An empty library directory has no ANGLE");
        for (String name : GpuSupport.ANGLE_FILES) {
            check(!GpuSupport.angleAvailable(natives.toFile()), "ANGLE needs every file, missing " + name);
            Files.write(natives.resolve(name), new byte[]{1});
        }
        check(GpuSupport.angleAvailable(natives.toFile()), "Packaged ANGLE not detected");
        new File(natives.toFile(), "libGLESv2_angle.so").delete();
        check(!GpuSupport.angleAvailable(natives.toFile()), "A missing GLES library must disable ANGLE");
        System.out.println("Experimental Mali graphics are opt-in, VirGL-only, skipped on Adreno and need every ANGLE file");
    }
}
