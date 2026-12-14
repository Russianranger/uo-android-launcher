# Experimental Mali support (0.4.0)

Phones without a Qualcomm Adreno GPU, such as the Pixel 9's Mali-G715, cannot use
Turnip, which drives Adreno through `/dev/kgsl-3d0`. They can use VirGL: the
guest's Mesa `virpipe` sends OpenGL over the vtest socket to an Android-side
server that draws with the phone's OpenGL ES driver. Termux users report that
path failing on Mali (`texImage2D 0x0502`, `EGL_BAD_ACCESS`) and working when
the server runs on ANGLE, which implements OpenGL ES on the phone's Vulkan
driver ([plan and research](https://claude.ai/artifact/DGCVwQRtbWJbzkaHp5d6YC)).

## What 0.4.0 adds

- **Option.** Client options → **Experimental Mali support** (`mali_angle`),
  shown only when the phone has no Adreno GPU and the APK carries ANGLE. Off by
  default; turning it on selects VirGL. Phones without Adreno also start on
  VirGL, and Turnip is disabled there.
- **Server.** `libvirgl-angle-server.so` is the same VirGL 1.3.0 server built in
  CI from `scripts/build-virgl.sh`, with libepoxy patched
  (`native/epoxy-patches/0001-android-library-paths.patch`) to load EGL/GLES
  from an absolute path. `native/virgl_main.c` accepts `--angle-dir DIR`, points
  libepoxy at `DIR/libEGL_angle.so`, `libGLESv1_CM_angle.so` and
  `libGLESv2_angle.so` (desktop GL requests also go to ANGLE), and removes the
  option before vtest parses its arguments. The probe child and every vtest
  worker therefore use ANGLE. The pinned `libvirgl-server.so` is unchanged.
- **ANGLE.** Termux's `angle-android` 2.1.24923-f09a19ce-2, Vulkan backend
  (ANGLE `f09a19ce`, 2025-02-23), arm64 libraries. `scripts/fetch-angle.py`
  verifies Termux's signed `InRelease` with the vendored apt keys
  (`native/angle/termux-keyring/`), then the Packages index and package
  SHA-256, and records each library's SHA-256 in `angle-bundle.json`. A different
  package version fails the build. `tests/test_fetch_angle.py` exercises the
  chain with a throwaway key.
- **Launch.** `GpuSupport.useAngle` applies only to VirGL, only when requested
  and never on an Adreno phone. `ClientRuntime` then starts
  `libvirgl-angle-server.so --angle-dir <nativeLibraryDir>`. The guest side is
  identical to VirGL. The runner reports `mali_angle` in the launch status, and
  Client options shows "Last launch: VirGL through ANGLE".

## Reading a Pixel log

`client-gpu.log` starts with `TRASC GPU translation: ANGLE from …` when the option
ran, followed by the probe's `TRASC GPU renderer:` line, which names ANGLE and
the Vulkan device. `ANGLE libraries are missing` or `Android graphics driver
initialization failed: EGL error …` mean the server stopped before serving the
client. Turn the option off to compare VirGL on the phone's own driver, or use
Software.

## Not yet done

No Mali phone has run it. Venus (Vulkan end to end) remains the later stage in
the plan, and needs a rebuilt SDL3 because Mali drivers lack `shaderClipDistance`.
