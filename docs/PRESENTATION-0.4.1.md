# Turnip presentation and capture timing (0.4.1)

## Why

The Turnip path sets `MESA_VK_WSI_DEBUG=sw`, because the client's X server,
TigerVNC 1.12 (Debian 12), has no DRI3. Mesa only uses its MIT-SHM swapchain
when the server offers DRI3 and Present, so every frame takes the software
route: `vkQueuePresentKHR` waits for the frame's fence
([Mesa cc3e149f](https://gitlab.freedesktop.org/mesa/mesa/-/merge_requests/12502)),
then the calling thread sends the whole image with `xcb_put_image` from a
host-visible buffer. Software swapchains get no present thread. Mesa picks that
buffer by the host-coherent flag, and Turnip's first such type is likely its
uncached one, which the CPU reads slowly. The game's render thread therefore waits for the GPU and for a 3.7 MB socket copy
on every frame (1280×720). The Thor exports show EndDraw, which contains this
present, as the largest recurring cost: 8–17 ms in warm play
([0.2.14](OPTIMIZATION-0.2.14.md)), with single presents up to 86 ms
([0.2.18](THOR-0.2.18-ANALYSIS.md)).

Downstream, the frame bridge captured on a fixed 30/60 Hz timer. A new frame
could wait almost one interval, and when the game and timer drift, frames repeat
or are skipped.

## Faster Turnip frame delivery (opt-in)

`native/turnip-present/present.c` is an explicit Vulkan layer,
`VK_LAYER_MEMENTO_turnip_present`, below Wine's Vulkan thunk (and below the
cold-load observer when both run). It implements the swapchain for surfaces
created with `vkCreateXlibSurfaceKHR`/`vkCreateXcbSurfaceKHR`:

- **Images.** Device-local, optimal tiling, the app's usage plus transfer-source.
  Each has a readback buffer in host-cached memory when the driver offers it
  (cached-coherent, then cached with invalidation, then the old coherent type),
  a pre-recorded copy command buffer and a fence.
- **Present.** One submission waits for the app's semaphores at the transfer
  stage, copies the image into its buffer (layout PRESENT_SRC → TRANSFER_SRC →
  PRESENT_SRC, buffer barrier to host read) and signals the image's fence. The
  call then returns.
- **Worker.** A thread per swapchain waits for the fence, copies the buffer into
  one MIT-SHM segment, issues `ShmPutImage` and one round trip, then frees the
  image. Immediate and mailbox modes put only the newest queued frame; FIFO puts
  every frame. The worker uses its own XCB connection, so Wine's Xlib error
  handler never sees its requests; X errors are logged, as Mesa ignores them.
- **Acquire.** Returns the least recently presented free image. The app's
  semaphore and fence are signaled with an empty submission. `NOT_READY` and
  `TIMEOUT` follow the specification; a retired swapchain reports
  `OUT_OF_DATE`.
- **Queues.** All queue operations of the device go through one lock, so the
  layer's own submissions respect external synchronization.
- **Pass-through.** Devices with several queue families, swapchain flags,
  non-BGRA8 formats, other present modes, missing libxcb or a failed X or
  Vulkan setup keep the driver's swapchain. Several swapchains in one present
  are copied in one batch and waited on the calling thread.
- **Scope.** The layer links only libc; libxcb and libxcb-shm are opened at run
  time. It exports only `vkNegotiateLoaderLayerInterfaceVersion`.

`backend/client_turnip_present.py` verifies the bundled checksum and, for
Turnip launches with the option on, writes the layer manifest into the session
and adds it to `VK_LAYER_PATH`/`VK_INSTANCE_LAYERS` for the game process only.
A missing or changed layer reports `unavailable` and never blocks the launch.

## Capture frames as they arrive (default on)

`x11-frame-bridge` keeps the minimum spacing between captures (the display
target), then, if nothing has changed, waits up to one interval for XDamage
before answering "unchanged". The pointer is queried again after each wait.
The two-second safety capture and exact-pixel comparison are unchanged.
`--timer` restores the fixed timer. The report adds `capture_timing`,
`change_waits`, `change_wakes` and `change_wait_ms_per_request`.

## Logs

`client-wine.log` (presenter on):

| Line | Meaning |
| --- | --- |
| `TURNIP_PRESENT_LAYER` | The loader loaded the layer. |
| `TURNIP_PRESENT_ACTIVE` | A swapchain is on the layer: extent, images, mode, readback memory, `shm`, window depth. |
| `TURNIP_PRESENT_PASSTHROUGH reason=…` | This device or swapchain stayed on the driver. |
| `TURNIP_PRESENT_WINDOW` | Every five seconds: frames, frames put/skipped, GPU wait after submission, put time, end-to-end latency, acquire wait and the game's present call time. |
| `TURNIP_PRESENT_X_ERROR`, `TURNIP_PRESENT_DEVICE_LOST` | First X error, lost X connection, or device loss. |

With Cold-load timing on, `VULKAN_WINDOW … op=vkQueuePresentKHR` shows the
present time the game sees: total ÷ calls is the per-frame cost, with and
without the option. `client-frame-bridge.log` reports the capture timing.

## Tests

- `scripts/check-turnip-present.sh` (CI, ARM64): lavapipe with TigerVNC; known
  colors read back from the window, a 90-frame burst, resize with the old
  swapchain destroyed at once (SDL's order), every image acquirable then
  `NOT_READY`/`TIMEOUT`, fence-only acquire and two swapchains in one present;
  Khronos validation below the layer (its own Vulkan use) and above it (the
  app's use); ASan/UBSan; the disable switch.
- `scripts/check-fex-runtime.sh` and `tests/run-fex-proot.sh`: the TazUO
  SDL/FNA3D probe under Wine/FEX with the layer, alone and below the cold-load
  observer, directly and under PRoot with the app's SysV IPC emulation; the
  native probe against the runtime's TigerVNC 1.12.
- `scripts/check-presentation.sh`: every existing TigerVNC check with capture on
  change, plus a request made just before a frame is drawn must return that
  frame; one run keeps the timer.
- Locally the layer also ran clean under ThreadSanitizer.

## Not yet known

No Adreno phone has run the layer. Turnip's memory types on the Thor decide
whether readback memory is cached (`memory=` in `TURNIP_PRESENT_ACTIVE`). X is
still in the path: Xvnc copies the frame into its framebuffer and the bridge
copies it out. Sending frames from the layer straight to the Android Surface,
and an A/B of a newer Turnip than 26.0.0, are next once Thor timings are in.
