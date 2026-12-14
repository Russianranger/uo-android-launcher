package io.github.russianranger.trasc;

import java.io.File;

/**
 * Which graphics paths this phone can use. Turnip needs Qualcomm's KGSL device;
 * experimental Mali support needs the ANGLE build of the VirGL server and ANGLE's
 * libraries in the APK. Adreno phones keep their existing paths unchanged.
 */
final class GpuSupport {
    static final File KGSL = new File("/dev/kgsl-3d0");
    static final File MALI = new File("/dev/mali0");
    static final String ANGLE_SERVER = "libvirgl-angle-server.so";
    static final String[] ANGLE_FILES = {ANGLE_SERVER, "libEGL_angle.so", "libGLESv2_angle.so"};

    private GpuSupport() {}

    static boolean adreno() {
        return KGSL.exists();
    }

    static boolean mali() {
        return MALI.exists();
    }

    /** Every file the ANGLE server needs is in the app's native library directory. */
    static boolean angleAvailable(File natives) {
        for (String name : ANGLE_FILES) if (!new File(natives, name).isFile()) return false;
        return true;
    }

    /** VirGL goes through ANGLE only when asked, on a phone without Adreno, with ANGLE packaged. */
    static boolean useAngle(String renderer, boolean requested, boolean adreno) {
        return requested && !adreno && "virgl".equals(renderer);
    }
}
