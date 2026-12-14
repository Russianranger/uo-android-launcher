#define _GNU_SOURCE
#define VK_USE_PLATFORM_XLIB_KHR
#define VK_USE_PLATFORM_XCB_KHR
#include <vulkan/vulkan.h>
#include <vulkan/vk_layer.h>
#include <xcb/xcb.h>
#include <xcb/shm.h>
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ipc.h>
#include <sys/shm.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

/* Asynchronous X11 presentation for Turnip, revision 1.
 *
 * Without DRI3 (TigerVNC 1.12), Mesa presents through its software X11 path:
 * vkQueuePresentKHR waits for the GPU to finish the frame, then the calling
 * thread sends the whole frame through the X socket from a buffer that is
 * usually uncached. This explicit layer implements the swapchain for X11
 * surfaces instead. Present submits a GPU copy of the frame into host-cached
 * memory and returns; a worker thread waits for that copy and writes the frame
 * into the window with MIT-SHM. Surface queries still reach the driver.
 * Anything this layer does not support falls back to the driver's swapchain. */

#define LAYER_NAME "VK_LAYER_MEMENTO_turnip_present"
#define REVISION 1
#define EXPORT __attribute__((visibility("default")))

static uint64_t now_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec;
}

static void note(const char *kind, const char *format, ...) {
    char stamp[40];
    struct timespec t;
    struct tm tm;
    clock_gettime(CLOCK_REALTIME, &t);
    gmtime_r(&t.tv_sec, &tm);
    size_t n = strftime(stamp, sizeof(stamp), "%Y-%m-%dT%H:%M:%S", &tm);
    snprintf(stamp + n, sizeof(stamp) - n, ".%03ldZ", t.tv_nsec / 1000000);
    va_list args;
    va_start(args, format);
    flockfile(stderr);
    fprintf(stderr, "%s utc=%s pid=%ld tid=%ld revision=%d ", kind, stamp, (long)getpid(), (long)syscall(SYS_gettid), REVISION);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
    funlockfile(stderr);
    va_end(args);
}

/* libxcb and libxcb-shm are opened at run time. The layer itself needs only libc,
 * so the Vulkan loader can always load it; without libxcb it passes through. */
static struct {
    bool loaded, shm;
#define XCB_FN(name) __typeof__(&xcb_##name) name;
    XCB_FN(connect) XCB_FN(connection_has_error) XCB_FN(disconnect) XCB_FN(get_setup)
    XCB_FN(setup_pixmap_formats) XCB_FN(setup_pixmap_formats_length) XCB_FN(get_geometry)
    XCB_FN(get_geometry_reply) XCB_FN(generate_id) XCB_FN(create_gc_checked) XCB_FN(free_gc)
    XCB_FN(put_image) XCB_FN(get_maximum_request_length) XCB_FN(get_input_focus)
    XCB_FN(get_input_focus_reply) XCB_FN(poll_for_event) XCB_FN(flush) XCB_FN(request_check)
    XCB_FN(get_extension_data)
    XCB_FN(shm_attach_checked) XCB_FN(shm_detach) XCB_FN(shm_put_image)
#undef XCB_FN
    xcb_extension_t *shm_id;
} xcb;
static pthread_once_t xcb_once = PTHREAD_ONCE_INIT;

static void load_xcb(void) {
    void *lib = dlopen("libxcb.so.1", RTLD_NOW | RTLD_LOCAL);
    if (!lib) return;
#define LOAD(lib, name) if (!(xcb.name = (__typeof__(xcb.name))dlsym(lib, "xcb_" #name))) return;
    LOAD(lib, connect) LOAD(lib, connection_has_error) LOAD(lib, disconnect) LOAD(lib, get_setup)
    LOAD(lib, setup_pixmap_formats) LOAD(lib, setup_pixmap_formats_length) LOAD(lib, get_geometry)
    LOAD(lib, get_geometry_reply) LOAD(lib, generate_id) LOAD(lib, create_gc_checked) LOAD(lib, free_gc)
    LOAD(lib, put_image) LOAD(lib, get_maximum_request_length) LOAD(lib, get_input_focus)
    LOAD(lib, get_input_focus_reply) LOAD(lib, poll_for_event) LOAD(lib, flush) LOAD(lib, request_check)
    LOAD(lib, get_extension_data)
    xcb.loaded = true;
    void *shm = dlopen("libxcb-shm.so.0", RTLD_NOW | RTLD_LOCAL);
    if (!shm) return;
    LOAD(shm, shm_attach_checked) LOAD(shm, shm_detach) LOAD(shm, shm_put_image)
#undef LOAD
    xcb.shm_id = (xcb_extension_t *)dlsym(shm, "xcb_shm_id");
    xcb.shm = xcb.shm_id != NULL;
}

struct instance {
    VkInstance handle;
    PFN_vkGetInstanceProcAddr gipa;
    PFN_GetPhysicalDeviceProcAddr gpdpa;
    PFN_vkDestroyInstance DestroyInstance;
    PFN_vkCreateXlibSurfaceKHR CreateXlibSurfaceKHR;
    PFN_vkCreateXcbSurfaceKHR CreateXcbSurfaceKHR;
    PFN_vkDestroySurfaceKHR DestroySurfaceKHR;
    PFN_vkGetPhysicalDeviceMemoryProperties GetPhysicalDeviceMemoryProperties;
    PFN_vkGetPhysicalDeviceQueueFamilyProperties GetPhysicalDeviceQueueFamilyProperties;
    PFN_vkGetPhysicalDeviceImageFormatProperties GetPhysicalDeviceImageFormatProperties;
    struct instance *link;
};

struct device {
    VkDevice handle;
    VkPhysicalDevice physical;
    struct instance *instance;
    PFN_vkGetDeviceProcAddr gdpa;
    PFN_vkSetDeviceLoaderData set_loader_data;
#define DEVICE_FNS(X) \
    X(DestroyDevice) X(CreateSwapchainKHR) X(DestroySwapchainKHR) X(GetSwapchainImagesKHR) \
    X(AcquireNextImageKHR) X(AcquireNextImage2KHR) X(QueuePresentKHR) X(GetSwapchainStatusKHR) \
    X(ReleaseSwapchainImagesEXT) X(WaitForPresentKHR) X(SetHdrMetadataEXT) \
    X(QueueSubmit) X(QueueSubmit2) X(QueueSubmit2KHR) X(QueueBindSparse) X(QueueWaitIdle) X(DeviceWaitIdle) \
    X(GetDeviceQueue) X(CreateImage) X(DestroyImage) X(GetImageMemoryRequirements) X(BindImageMemory) \
    X(CreateBuffer) X(DestroyBuffer) X(GetBufferMemoryRequirements) X(BindBufferMemory) \
    X(AllocateMemory) X(FreeMemory) X(MapMemory) X(InvalidateMappedMemoryRanges) \
    X(CreateCommandPool) X(DestroyCommandPool) X(AllocateCommandBuffers) X(BeginCommandBuffer) \
    X(EndCommandBuffer) X(CmdPipelineBarrier) X(CmdCopyImageToBuffer) \
    X(CreateFence) X(DestroyFence) X(ResetFences) X(WaitForFences)
#define DECLARE(name) PFN_vk##name name;
    DEVICE_FNS(DECLARE)
#undef DECLARE
    VkPhysicalDeviceMemoryProperties memory;
    uint32_t family;
    VkQueue queue;
    VkFence scratch;
    const char *ineligible;
    /* Every queue operation of this device goes through this lock, so the
     * layer's own submissions respect the queues' external synchronization. */
    pthread_mutex_t queue_lock;
    struct device *link;
};

struct surface {
    VkSurfaceKHR handle;
    uint32_t window;
    struct surface *link;
};

enum image_state { IMAGE_FREE, IMAGE_ACQUIRED, IMAGE_PENDING };

struct image {
    VkImage image;
    VkDeviceMemory image_memory;
    VkBuffer buffer;
    VkDeviceMemory buffer_memory;
    const uint8_t *map;
    VkCommandBuffer cmd;
    VkFence fence;
    enum image_state state;
    uint64_t presented;
};

struct job {
    uint32_t index;
    VkFence fence;
    uint64_t present_id, submitted;
};

struct stats {
    uint64_t since, frames, skipped, put_frames, put_errors;
    uint64_t gpu_wait, gpu_wait_max, put, put_max, latency, latency_max;
    uint64_t acquires, acquire_wait, acquire_wait_max, presents, present, present_max;
};

struct swapchain {
    struct device *device;
    uint32_t window, width, height, depth, count;
    VkFormat format;
    VkPresentModeKHR mode;
    VkMemoryPropertyFlags buffer_flags;
    VkCommandPool pool;
    struct image *images;
    pthread_mutex_t lock;
    pthread_cond_t changed;
    struct job *jobs;
    uint32_t job_head, job_count;
    bool stop, retired, lost, worker_started;
    uint64_t sequence, completed_present_id;
    pthread_t worker;
    xcb_connection_t *conn;
    xcb_gcontext_t gc;
    bool x_dead, shm;
    xcb_shm_seg_t seg;
    uint8_t *shm_addr;
    uint32_t max_request;
    uint32_t first_x_error;
    struct stats stats;
    struct swapchain *link;
};

static pthread_mutex_t registry = PTHREAD_MUTEX_INITIALIZER;
static struct instance *instances;
static struct device *devices;
static struct surface *surfaces;
static struct swapchain *swapchains;
static atomic_ulong generation;
static _Thread_local struct device *cached_device;
static _Thread_local void *cached_key;
static _Thread_local unsigned long cached_generation;

static void *dispatch_key(const void *handle) { return *(void *const *)handle; }

static struct instance *instance_for(VkInstance handle) {
    pthread_mutex_lock(&registry);
    void *key = dispatch_key(handle);
    struct instance *item = instances;
    while (item && item->handle != handle && dispatch_key(item->handle) != key) item = item->link;
    pthread_mutex_unlock(&registry);
    return item;
}

static struct instance *physical_instance(VkPhysicalDevice handle) {
    void *key = dispatch_key(handle);
    pthread_mutex_lock(&registry);
    struct instance *item = instances;
    while (item && dispatch_key(item->handle) != key) item = item->link;
    pthread_mutex_unlock(&registry);
    return item;
}

static struct device *device_for(const void *handle) {
    void *key = dispatch_key(handle);
    unsigned long current = atomic_load_explicit(&generation, memory_order_acquire);
    if (cached_device && cached_key == key && cached_generation == current) return cached_device;
    pthread_mutex_lock(&registry);
    struct device *item = devices;
    while (item && (void *)item->handle != handle && dispatch_key(item->handle) != key) item = item->link;
    cached_device = item;
    cached_key = key;
    cached_generation = current;
    pthread_mutex_unlock(&registry);
    return item;
}

static struct swapchain *ours(VkSwapchainKHR handle) {
    if (handle == VK_NULL_HANDLE) return NULL;
    pthread_mutex_lock(&registry);
    struct swapchain *item = swapchains;
    while (item && (VkSwapchainKHR)(uintptr_t)item != handle) item = item->link;
    pthread_mutex_unlock(&registry);
    return item;
}

static bool surface_window(VkSurfaceKHR handle, uint32_t *window) {
    pthread_mutex_lock(&registry);
    struct surface *item = surfaces;
    while (item && item->handle != handle) item = item->link;
    if (item) *window = item->window;
    pthread_mutex_unlock(&registry);
    return item != NULL;
}

static void remember_surface(VkSurfaceKHR handle, uint32_t window) {
    struct surface *item = calloc(1, sizeof(*item));
    if (!item) return; /* An unknown surface simply keeps the driver's swapchain. */
    item->handle = handle;
    item->window = window;
    pthread_mutex_lock(&registry);
    item->link = surfaces;
    surfaces = item;
    pthread_mutex_unlock(&registry);
}

static void forget_surface(VkSurfaceKHR handle) {
    pthread_mutex_lock(&registry);
    for (struct surface **link = &surfaces; *link; link = &(*link)->link) {
        if ((*link)->handle != handle) continue;
        struct surface *item = *link;
        *link = item->link;
        free(item);
        break;
    }
    pthread_mutex_unlock(&registry);
}

static const char *mode_name(VkPresentModeKHR mode) {
    switch (mode) {
    case VK_PRESENT_MODE_IMMEDIATE_KHR: return "immediate";
    case VK_PRESENT_MODE_MAILBOX_KHR: return "mailbox";
    case VK_PRESENT_MODE_FIFO_KHR: return "fifo";
    case VK_PRESENT_MODE_FIFO_RELAXED_KHR: return "fifo_relaxed";
    default: return "other";
    }
}

static const char *memory_name(VkMemoryPropertyFlags flags) {
    bool cached = flags & VK_MEMORY_PROPERTY_HOST_CACHED_BIT, coherent = flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    return cached ? (coherent ? "cached_coherent" : "cached") : (coherent ? "uncached_coherent" : "uncached");
}

static int pick_memory(const VkPhysicalDeviceMemoryProperties *memory, uint32_t bits,
                       const VkMemoryPropertyFlags *wanted, int choices, VkMemoryPropertyFlags *found) {
    for (int choice = 0; choice < choices; choice++)
        for (uint32_t i = 0; i < memory->memoryTypeCount; i++)
            if ((bits & (1u << i)) && (memory->memoryTypes[i].propertyFlags & wanted[choice]) == wanted[choice]) {
                if (found) *found = memory->memoryTypes[i].propertyFlags;
                return (int)i;
            }
    return -1;
}

/* ---- statistics, written by the worker every five seconds ---- */

static void report_locked(struct swapchain *s, uint64_t now, bool final) {
    struct stats *t = &s->stats;
    if (!t->since) t->since = now;
    if (!final && now - t->since < 5000000000ull) return;
    if (!t->frames && !t->acquires && !t->presents) { t->since = now; return; }
    double frames = t->frames ? (double)t->frames : 1, puts = t->put_frames ? (double)t->put_frames : 1;
    double acquires = t->acquires ? (double)t->acquires : 1, presents = t->presents ? (double)t->presents : 1;
    note("TURNIP_PRESENT_WINDOW",
         "seconds=%.3f frames=%llu put_frames=%llu skipped=%llu put_errors=%llu gpu_wait_ms_avg=%.3f gpu_wait_ms_max=%.3f "
         "put_ms_avg=%.3f put_ms_max=%.3f latency_ms_avg=%.3f latency_ms_max=%.3f acquire_wait_ms_avg=%.3f acquire_wait_ms_max=%.3f "
         "present_call_ms_avg=%.3f present_call_ms_max=%.3f extent=%ux%u images=%u mode=%s memory=%s shm=%d final=%d",
         (now - t->since) / 1e9, (unsigned long long)t->frames, (unsigned long long)t->put_frames,
         (unsigned long long)t->skipped, (unsigned long long)t->put_errors,
         t->gpu_wait / 1e6 / frames, t->gpu_wait_max / 1e6, t->put / 1e6 / puts, t->put_max / 1e6,
         t->latency / 1e6 / frames, t->latency_max / 1e6, t->acquire_wait / 1e6 / acquires, t->acquire_wait_max / 1e6,
         t->present / 1e6 / presents, t->present_max / 1e6, s->width, s->height, s->count, mode_name(s->mode),
         memory_name(s->buffer_flags), s->shm, final);
    memset(t, 0, sizeof(*t));
    t->since = now;
}

/* ---- X11 output ---- */

static void x_sync(struct swapchain *s) {
    xcb_generic_error_t *error = NULL;
    free(xcb.get_input_focus_reply(s->conn, xcb.get_input_focus(s->conn), &error));
    free(error);
    for (xcb_generic_event_t *event; (event = xcb.poll_for_event(s->conn)); free(event)) {
        if (event->response_type != 0) continue;
        s->stats.put_errors++;
        if (!s->first_x_error) {
            s->first_x_error = ((xcb_generic_error_t *)event)->error_code;
            note("TURNIP_PRESENT_X_ERROR", "error_code=%u window=0x%x", (unsigned)s->first_x_error, s->window);
        }
    }
    if (xcb.connection_has_error(s->conn) && !s->x_dead) {
        s->x_dead = true;
        note("TURNIP_PRESENT_X_ERROR", "connection_lost=1 window=0x%x", s->window);
    }
}

static void put_frame(struct swapchain *s, const struct image *image) {
    size_t stride = (size_t)s->width * 4, size = stride * s->height;
    if (s->shm) {
        memcpy(s->shm_addr, image->map, size);
        xcb.shm_put_image(s->conn, s->window, s->gc, (uint16_t)s->width, (uint16_t)s->height, 0, 0,
                          (uint16_t)s->width, (uint16_t)s->height, 0, 0, (uint8_t)s->depth,
                          XCB_IMAGE_FORMAT_Z_PIXMAP, 0, s->seg, 0);
    } else {
        uint32_t rows = s->max_request > stride + 64 ? (uint32_t)((s->max_request - 64) / stride) : 1;
        if (rows > s->height) rows = s->height;
        for (uint32_t y = 0; y < s->height; y += rows) {
            uint32_t n = s->height - y < rows ? s->height - y : rows;
            xcb.put_image(s->conn, XCB_IMAGE_FORMAT_Z_PIXMAP, s->window, s->gc, (uint16_t)s->width, (uint16_t)n,
                          0, (int16_t)y, 0, (uint8_t)s->depth, (uint32_t)(n * stride), image->map + y * stride);
        }
    }
    /* One round trip: the server has read the shared segment before reuse. */
    x_sync(s);
}

static const char *x_open(struct swapchain *s) {
    pthread_once(&xcb_once, load_xcb);
    if (!xcb.loaded) return "libxcb is unavailable";
    s->conn = xcb.connect(NULL, NULL);
    if (!s->conn || xcb.connection_has_error(s->conn)) return "cannot connect to the X server";
    xcb_generic_error_t *error = NULL;
    xcb_get_geometry_reply_t *geometry = xcb.get_geometry_reply(s->conn, xcb.get_geometry(s->conn, s->window), &error);
    free(error);
    if (!geometry) return "window geometry is unavailable";
    s->depth = geometry->depth;
    free(geometry);
    if (s->depth != 24 && s->depth != 32) return "window depth is not 24 or 32";
    const xcb_setup_t *setup = xcb.get_setup(s->conn);
    if (setup->image_byte_order != XCB_IMAGE_ORDER_LSB_FIRST) return "X image byte order is not LSB first";
    bool packed = false;
    const xcb_format_t *formats = xcb.setup_pixmap_formats(setup);
    for (int i = 0; i < xcb.setup_pixmap_formats_length(setup); i++)
        if (formats[i].depth == s->depth) packed = formats[i].bits_per_pixel == 32;
    if (!packed) return "X pixmap format is not 32 bits per pixel";
    s->gc = xcb.generate_id(s->conn);
    uint32_t exposures = 0;
    error = xcb.request_check(s->conn, xcb.create_gc_checked(s->conn, s->gc, s->window, XCB_GC_GRAPHICS_EXPOSURES, &exposures));
    if (error) {
        free(error);
        s->gc = 0;
        return "cannot draw into the window";
    }
    s->max_request = xcb.get_maximum_request_length(s->conn) * 4u;
    const xcb_query_extension_reply_t *extension = xcb.shm ? xcb.get_extension_data(s->conn, xcb.shm_id) : NULL;
    if (extension && extension->present) {
        size_t size = (size_t)s->width * s->height * 4;
        int id = shmget(IPC_PRIVATE, size, IPC_CREAT | 0600);
        if (id >= 0) {
            void *addr = shmat(id, NULL, 0);
            if (addr != (void *)-1) {
                s->seg = xcb.generate_id(s->conn);
                error = xcb.request_check(s->conn, xcb.shm_attach_checked(s->conn, s->seg, (uint32_t)id, 0));
                if (!error) {
                    s->shm = true;
                    s->shm_addr = addr;
                } else {
                    free(error);
                    shmdt(addr);
                }
            }
            shmctl(id, IPC_RMID, NULL);
        }
    }
    return NULL;
}

static void x_close(struct swapchain *s) {
    if (!s->conn) return;
    if (!xcb.connection_has_error(s->conn)) {
        if (s->shm) xcb.shm_detach(s->conn, s->seg);
        if (s->gc) xcb.free_gc(s->conn, s->gc);
        xcb.flush(s->conn);
        xcb_generic_error_t *error = NULL;
        free(xcb.get_input_focus_reply(s->conn, xcb.get_input_focus(s->conn), &error));
        free(error);
    }
    if (s->shm_addr) shmdt(s->shm_addr);
    xcb.disconnect(s->conn);
    s->conn = NULL;
}

/* ---- worker ---- */

static VkResult wait_fence(struct swapchain *s, VkFence fence, bool stopping) {
    struct device *d = s->device;
    uint64_t start = now_ns();
    for (;;) {
        VkResult result = d->WaitForFences(d->handle, 1, &fence, VK_TRUE, 100000000ull);
        if (result != VK_TIMEOUT) return result;
        /* Destruction must not free memory the GPU may still write. Give a hung
         * device a generous bound, then stop waiting rather than hang forever. */
        if (stopping && now_ns() - start > 5000000000ull) return VK_TIMEOUT;
    }
}

static void *worker_main(void *arg) {
    struct swapchain *s = arg;
    bool mailbox = s->mode == VK_PRESENT_MODE_IMMEDIATE_KHR || s->mode == VK_PRESENT_MODE_MAILBOX_KHR;
    pthread_mutex_lock(&s->lock);
    for (;;) {
        while (!s->job_count && !s->stop) pthread_cond_wait(&s->changed, &s->lock);
        if (!s->job_count) break;
        struct job job = s->jobs[s->job_head];
        s->job_head = (s->job_head + 1) % s->count;
        s->job_count--;
        /* Immediate and mailbox only need the newest frame on screen. */
        bool skip = mailbox && s->job_count > 0, stopping = s->stop;
        pthread_mutex_unlock(&s->lock);
        uint64_t start = now_ns();
        VkResult waited = job.fence ? wait_fence(s, job.fence, stopping) : VK_SUCCESS;
        uint64_t ready = now_ns(), done = ready;
        bool put = waited == VK_SUCCESS && !skip && !stopping && !s->x_dead;
        struct image *image = &s->images[job.index];
        if (put) {
            if (!(s->buffer_flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) {
                VkMappedMemoryRange range = {.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE,
                                             .memory = image->buffer_memory, .offset = 0, .size = VK_WHOLE_SIZE};
                s->device->InvalidateMappedMemoryRanges(s->device->handle, 1, &range);
            }
            put_frame(s, image);
            done = now_ns();
        }
        pthread_mutex_lock(&s->lock);
        if (waited == VK_ERROR_DEVICE_LOST && !s->lost) {
            s->lost = true;
            note("TURNIP_PRESENT_DEVICE_LOST", "window=0x%x", s->window);
        }
        image->state = IMAGE_FREE;
        if (job.present_id > s->completed_present_id) s->completed_present_id = job.present_id;
        struct stats *t = &s->stats;
        t->frames++;
        t->skipped += skip;
        if (put) {
            t->put_frames++;
            t->put += done - ready;
            if (done - ready > t->put_max) t->put_max = done - ready;
        }
        t->gpu_wait += ready - start;
        if (ready - start > t->gpu_wait_max) t->gpu_wait_max = ready - start;
        uint64_t latency = done >= job.submitted ? done - job.submitted : 0;
        t->latency += latency;
        if (latency > t->latency_max) t->latency_max = latency;
        pthread_cond_broadcast(&s->changed);
        report_locked(s, done, false);
    }
    pthread_mutex_unlock(&s->lock);
    return NULL;
}

/* ---- swapchain lifetime ---- */

static void free_ours(struct swapchain *s) {
    struct device *d = s->device;
    if (s->worker_started) {
        pthread_mutex_lock(&s->lock);
        s->stop = true;
        pthread_cond_broadcast(&s->changed);
        pthread_mutex_unlock(&s->lock);
        pthread_join(s->worker, NULL);
        pthread_mutex_lock(&s->lock);
        report_locked(s, now_ns(), true);
        pthread_mutex_unlock(&s->lock);
    }
    x_close(s);
    if (s->images) {
        for (uint32_t i = 0; i < s->count; i++) {
            struct image *image = &s->images[i];
            if (image->fence) d->DestroyFence(d->handle, image->fence, NULL);
            if (image->buffer) d->DestroyBuffer(d->handle, image->buffer, NULL);
            if (image->buffer_memory) d->FreeMemory(d->handle, image->buffer_memory, NULL);
            if (image->image) d->DestroyImage(d->handle, image->image, NULL);
            if (image->image_memory) d->FreeMemory(d->handle, image->image_memory, NULL);
        }
    }
    if (s->pool) d->DestroyCommandPool(d->handle, s->pool, NULL);
    pthread_cond_destroy(&s->changed);
    pthread_mutex_destroy(&s->lock);
    free(s->jobs);
    free(s->images);
    free(s);
}

static const char *unsupported(const VkSwapchainCreateInfoKHR *info) {
    if (info->flags) return "swapchain flags are set";
    if (info->imageArrayLayers != 1) return "more than one array layer";
    if (info->imageFormat != VK_FORMAT_B8G8R8A8_UNORM && info->imageFormat != VK_FORMAT_B8G8R8A8_SRGB)
        return "image format is not BGRA8";
    if (info->presentMode != VK_PRESENT_MODE_IMMEDIATE_KHR && info->presentMode != VK_PRESENT_MODE_MAILBOX_KHR &&
        info->presentMode != VK_PRESENT_MODE_FIFO_KHR && info->presentMode != VK_PRESENT_MODE_FIFO_RELAXED_KHR)
        return "present mode";
    if (!info->imageExtent.width || !info->imageExtent.height || info->imageExtent.width > 8192 || info->imageExtent.height > 8192)
        return "image extent";
    if (info->minImageCount > 8) return "more than eight images";
    return NULL;
}

static VkResult record_copy(struct swapchain *s, struct image *image) {
    struct device *d = s->device;
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    VkResult result = d->BeginCommandBuffer(image->cmd, &begin);
    if (result != VK_SUCCESS) return result;
    VkImageSubresourceRange range = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    /* The present semaphores are waited at the transfer stage; starting this
     * barrier at the same stage chains the layout change after them. */
    VkImageMemoryBarrier to_source = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = 0, .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
        .oldLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = image->image, .subresourceRange = range};
    d->CmdPipelineBarrier(image->cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
                          0, NULL, 0, NULL, 1, &to_source);
    VkBufferImageCopy region = {.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
                                .imageExtent = {s->width, s->height, 1}};
    d->CmdCopyImageToBuffer(image->cmd, image->image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image->buffer, 1, &region);
    VkImageMemoryBarrier back = to_source;
    back.srcAccessMask = 0;
    back.dstAccessMask = 0;
    back.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    back.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    VkBufferMemoryBarrier host = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
        .dstAccessMask = VK_ACCESS_HOST_READ_BIT, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .buffer = image->buffer, .offset = 0, .size = VK_WHOLE_SIZE};
    d->CmdPipelineBarrier(image->cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
                          0, NULL, 1, &host, 1, &back);
    return d->EndCommandBuffer(image->cmd);
}

static VkResult create_ours(struct device *d, const VkSwapchainCreateInfoKHR *info, uint32_t window,
                            struct swapchain **out, const char **reason) {
    struct swapchain *s = calloc(1, sizeof(*s));
    if (!s) { *reason = "out of host memory"; return VK_ERROR_OUT_OF_HOST_MEMORY; }
    s->device = d;
    s->window = window;
    s->width = info->imageExtent.width;
    s->height = info->imageExtent.height;
    s->format = info->imageFormat;
    s->mode = info->presentMode;
    s->count = info->minImageCount < 2 ? 2 : info->minImageCount;
    pthread_condattr_t attributes;
    pthread_condattr_init(&attributes);
    pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
    pthread_cond_init(&s->changed, &attributes);
    pthread_condattr_destroy(&attributes);
    pthread_mutex_init(&s->lock, NULL);
    s->images = calloc(s->count, sizeof(*s->images));
    s->jobs = calloc(s->count, sizeof(*s->jobs));
    if (!s->images || !s->jobs) { *reason = "out of host memory"; free_ours(s); return VK_ERROR_OUT_OF_HOST_MEMORY; }
    if ((*reason = x_open(s))) { free_ours(s); return VK_ERROR_INITIALIZATION_FAILED; }

    VkImageUsageFlags usage = info->imageUsage | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    VkImageFormatProperties properties;
    if (!d->instance->GetPhysicalDeviceImageFormatProperties ||
        d->instance->GetPhysicalDeviceImageFormatProperties(d->physical, s->format, VK_IMAGE_TYPE_2D, VK_IMAGE_TILING_OPTIMAL,
                                                            usage, 0, &properties) != VK_SUCCESS ||
        properties.maxExtent.width < s->width || properties.maxExtent.height < s->height) {
        *reason = "image usage is not supported";
        free_ours(s);
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    VkCommandPoolCreateInfo pool = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = d->family};
    VkResult result = d->CreateCommandPool(d->handle, &pool, NULL, &s->pool);
    VkDeviceSize bytes = (VkDeviceSize)s->width * s->height * 4;
    for (uint32_t i = 0; i < s->count && result == VK_SUCCESS; i++) {
        struct image *image = &s->images[i];
        VkImageCreateInfo create = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType = VK_IMAGE_TYPE_2D, .format = s->format,
            .extent = {s->width, s->height, 1}, .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
            .tiling = VK_IMAGE_TILING_OPTIMAL, .usage = usage, .sharingMode = info->imageSharingMode,
            .queueFamilyIndexCount = info->imageSharingMode == VK_SHARING_MODE_CONCURRENT ? info->queueFamilyIndexCount : 0,
            .pQueueFamilyIndices = info->imageSharingMode == VK_SHARING_MODE_CONCURRENT ? info->pQueueFamilyIndices : NULL,
            .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED};
        if ((result = d->CreateImage(d->handle, &create, NULL, &image->image)) != VK_SUCCESS) break;
        VkMemoryRequirements needs;
        d->GetImageMemoryRequirements(d->handle, image->image, &needs);
        VkMemoryPropertyFlags device_local[] = {VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0};
        int type = pick_memory(&d->memory, needs.memoryTypeBits, device_local, 2, NULL);
        if (type < 0) { result = VK_ERROR_OUT_OF_DEVICE_MEMORY; break; }
        VkMemoryAllocateInfo allocate = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = needs.size,
                                         .memoryTypeIndex = (uint32_t)type};
        if ((result = d->AllocateMemory(d->handle, &allocate, NULL, &image->image_memory)) != VK_SUCCESS) break;
        if ((result = d->BindImageMemory(d->handle, image->image, image->image_memory, 0)) != VK_SUCCESS) break;

        VkBufferCreateInfo buffer = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = bytes,
                                     .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT, .sharingMode = VK_SHARING_MODE_EXCLUSIVE};
        if ((result = d->CreateBuffer(d->handle, &buffer, NULL, &image->buffer)) != VK_SUCCESS) break;
        d->GetBufferMemoryRequirements(d->handle, image->buffer, &needs);
        /* The CPU reads every frame: prefer cached memory over Turnip's default
         * write-combined type, which is slow to read. */
        VkMemoryPropertyFlags readable[] = {
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_CACHED_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_CACHED_BIT,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT};
        VkMemoryPropertyFlags flags = 0;
        type = pick_memory(&d->memory, needs.memoryTypeBits, readable, 4, &flags);
        if (type < 0) { result = VK_ERROR_OUT_OF_DEVICE_MEMORY; break; }
        s->buffer_flags = flags;
        allocate.allocationSize = needs.size;
        allocate.memoryTypeIndex = (uint32_t)type;
        if ((result = d->AllocateMemory(d->handle, &allocate, NULL, &image->buffer_memory)) != VK_SUCCESS) break;
        if ((result = d->BindBufferMemory(d->handle, image->buffer, image->buffer_memory, 0)) != VK_SUCCESS) break;
        void *map = NULL;
        if ((result = d->MapMemory(d->handle, image->buffer_memory, 0, VK_WHOLE_SIZE, 0, &map)) != VK_SUCCESS) break;
        image->map = map;

        VkCommandBufferAllocateInfo command = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = s->pool,
                                               .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1};
        if ((result = d->AllocateCommandBuffers(d->handle, &command, &image->cmd)) != VK_SUCCESS) break;
        if ((result = d->set_loader_data(d->handle, image->cmd)) != VK_SUCCESS) break;
        if ((result = record_copy(s, image)) != VK_SUCCESS) break;
        VkFenceCreateInfo fence = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        if ((result = d->CreateFence(d->handle, &fence, NULL, &image->fence)) != VK_SUCCESS) break;
    }
    if (result != VK_SUCCESS) {
        *reason = "could not create swapchain resources";
        free_ours(s);
        return result;
    }
    sigset_t all, previous;
    sigfillset(&all);
    /* Wine routes some signals to its own threads; keep them off this one. */
    pthread_sigmask(SIG_SETMASK, &all, &previous);
    int started = pthread_create(&s->worker, NULL, worker_main, s);
    pthread_sigmask(SIG_SETMASK, &previous, NULL);
    if (started) {
        *reason = "could not start the presentation thread";
        free_ours(s);
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    s->worker_started = true;
    s->stats.since = now_ns();
    note("TURNIP_PRESENT_ACTIVE", "window=0x%x extent=%ux%u images=%u format=%d mode=%s memory=%s shm=%d depth=%u",
         s->window, s->width, s->height, s->count, (int)s->format, mode_name(s->mode), memory_name(s->buffer_flags),
         s->shm, s->depth);
    *out = s;
    return VK_SUCCESS;
}

static void retire(struct swapchain *s) {
    pthread_mutex_lock(&s->lock);
    s->retired = true;
    pthread_cond_broadcast(&s->changed);
    pthread_mutex_unlock(&s->lock);
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateSwapchainKHR(VkDevice device, const VkSwapchainCreateInfoKHR *info,
                                                               const VkAllocationCallbacks *allocator, VkSwapchainKHR *out) {
    struct device *d = device_for(device);
    struct swapchain *old = ours(info->oldSwapchain);
    uint32_t window = 0;
    const char *reason = d->ineligible;
    if (!reason && !surface_window(info->surface, &window)) reason = "surface was not created for an X11 window";
    if (!reason) reason = unsupported(info);
    if (!reason) {
        struct swapchain *s = NULL;
        if (create_ours(d, info, window, &s, &reason) == VK_SUCCESS) {
            if (old) retire(old);
            pthread_mutex_lock(&registry);
            s->link = swapchains;
            swapchains = s;
            pthread_mutex_unlock(&registry);
            *out = (VkSwapchainKHR)(uintptr_t)s;
            return VK_SUCCESS;
        }
    }
    note("TURNIP_PRESENT_PASSTHROUGH", "reason=\"%s\"", reason);
    VkSwapchainCreateInfoKHR copy = *info;
    if (old) {
        retire(old);
        copy.oldSwapchain = VK_NULL_HANDLE;
    }
    return d->CreateSwapchainKHR(device, &copy, allocator, out);
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroySwapchainKHR(VkDevice device, VkSwapchainKHR handle,
                                                            const VkAllocationCallbacks *allocator) {
    struct device *d = device_for(device);
    struct swapchain *s = ours(handle);
    if (!s) {
        d->DestroySwapchainKHR(device, handle, allocator);
        return;
    }
    pthread_mutex_lock(&registry);
    for (struct swapchain **link = &swapchains; *link; link = &(*link)->link)
        if (*link == s) { *link = s->link; break; }
    pthread_mutex_unlock(&registry);
    free_ours(s);
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_GetSwapchainImagesKHR(VkDevice device, VkSwapchainKHR handle,
                                                                  uint32_t *count, VkImage *images) {
    struct swapchain *s = ours(handle);
    if (!s) return device_for(device)->GetSwapchainImagesKHR(device, handle, count, images);
    if (!images) {
        *count = s->count;
        return VK_SUCCESS;
    }
    uint32_t n = *count < s->count ? *count : s->count;
    for (uint32_t i = 0; i < n; i++) images[i] = s->images[i].image;
    *count = n;
    return n < s->count ? VK_INCOMPLETE : VK_SUCCESS;
}

static VkResult acquire(struct swapchain *s, uint64_t timeout, VkSemaphore semaphore, VkFence fence, uint32_t *index) {
    struct device *d = s->device;
    uint64_t start = now_ns();
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    if (timeout != UINT64_MAX) {
        uint64_t nanoseconds = (uint64_t)deadline.tv_nsec + timeout % 1000000000ull;
        deadline.tv_sec += (time_t)(timeout / 1000000000ull + nanoseconds / 1000000000ull);
        deadline.tv_nsec = (long)(nanoseconds % 1000000000ull);
    }
    pthread_mutex_lock(&s->lock);
    int chosen = -1;
    for (;;) {
        if (s->lost) { pthread_mutex_unlock(&s->lock); return VK_ERROR_DEVICE_LOST; }
        if (s->retired) { pthread_mutex_unlock(&s->lock); return VK_ERROR_OUT_OF_DATE_KHR; }
        for (uint32_t i = 0; i < s->count; i++)
            if (s->images[i].state == IMAGE_FREE && (chosen < 0 || s->images[i].presented < s->images[chosen].presented))
                chosen = (int)i;
        if (chosen >= 0) break;
        if (!timeout) { pthread_mutex_unlock(&s->lock); return VK_NOT_READY; }
        if (timeout == UINT64_MAX) pthread_cond_wait(&s->changed, &s->lock);
        else if (pthread_cond_timedwait(&s->changed, &s->lock, &deadline) == ETIMEDOUT) {
            for (uint32_t i = 0; i < s->count && chosen < 0; i++)
                if (s->images[i].state == IMAGE_FREE) chosen = (int)i;
            if (chosen >= 0 && !s->lost && !s->retired) break;
            pthread_mutex_unlock(&s->lock);
            return VK_TIMEOUT;
        }
    }
    s->images[chosen].state = IMAGE_ACQUIRED;
    uint64_t waited = now_ns() - start;
    s->stats.acquires++;
    s->stats.acquire_wait += waited;
    if (waited > s->stats.acquire_wait_max) s->stats.acquire_wait_max = waited;
    pthread_mutex_unlock(&s->lock);
    if (semaphore || fence) {
        /* The image is already idle, so an empty batch signals the app's sync objects. */
        VkSubmitInfo submit = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                               .signalSemaphoreCount = semaphore ? 1 : 0, .pSignalSemaphores = &semaphore};
        pthread_mutex_lock(&d->queue_lock);
        VkResult result = d->QueueSubmit(d->queue, 1, &submit, fence);
        pthread_mutex_unlock(&d->queue_lock);
        if (result != VK_SUCCESS) {
            pthread_mutex_lock(&s->lock);
            s->images[chosen].state = IMAGE_FREE;
            pthread_cond_broadcast(&s->changed);
            pthread_mutex_unlock(&s->lock);
            return result;
        }
    }
    *index = (uint32_t)chosen;
    return VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_AcquireNextImageKHR(VkDevice device, VkSwapchainKHR handle, uint64_t timeout,
                                                                VkSemaphore semaphore, VkFence fence, uint32_t *index) {
    struct swapchain *s = ours(handle);
    if (!s) return device_for(device)->AcquireNextImageKHR(device, handle, timeout, semaphore, fence, index);
    return acquire(s, timeout, semaphore, fence, index);
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_AcquireNextImage2KHR(VkDevice device, const VkAcquireNextImageInfoKHR *info,
                                                                 uint32_t *index) {
    struct swapchain *s = ours(info->swapchain);
    if (!s) return device_for(device)->AcquireNextImage2KHR(device, info, index);
    return acquire(s, info->timeout, info->semaphore, info->fence, index);
}

static const void *find_next(const void *chain, VkStructureType type) {
    for (const VkBaseInStructure *item = chain; item; item = item->pNext)
        if (item->sType == type) return item;
    return NULL;
}

static VkResult signal_fence(struct device *d, VkFence fence) {
    VkSubmitInfo empty = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO};
    return d->QueueSubmit(d->queue, 1, &empty, fence);
}

/* Marks an acquired image as presented and queues it for the worker. */
static void hand_over(struct swapchain *s, uint32_t index, VkFence fence, uint64_t present_id, uint64_t submitted) {
    pthread_mutex_lock(&s->lock);
    struct image *image = &s->images[index];
    image->state = IMAGE_PENDING;
    image->presented = ++s->sequence;
    s->jobs[(s->job_head + s->job_count) % s->count] = (struct job){index, fence, present_id, submitted};
    s->job_count++;
    pthread_cond_broadcast(&s->changed);
    pthread_mutex_unlock(&s->lock);
}

static bool presentable(struct swapchain *s, uint32_t index) {
    pthread_mutex_lock(&s->lock);
    bool ok = index < s->count && s->images[index].state == IMAGE_ACQUIRED;
    pthread_mutex_unlock(&s->lock);
    return ok;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueuePresentKHR(VkQueue queue, const VkPresentInfoKHR *info) {
    struct device *d = device_for(queue);
    uint32_t mine = 0;
    for (uint32_t i = 0; i < info->swapchainCount; i++) mine += ours(info->pSwapchains[i]) != NULL;
    if (!mine) {
        pthread_mutex_lock(&d->queue_lock);
        VkResult result = d->QueuePresentKHR(queue, info);
        pthread_mutex_unlock(&d->queue_lock);
        return result;
    }
    uint64_t start = now_ns();
    const VkPresentIdKHR *ids = find_next(info->pNext, VK_STRUCTURE_TYPE_PRESENT_ID_KHR);
    const VkSwapchainPresentFenceInfoEXT *fences = find_next(info->pNext, VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT);
    VkPipelineStageFlags stage_buffer[16], *stages = stage_buffer;
    if (info->waitSemaphoreCount > 16 && !(stages = malloc(info->waitSemaphoreCount * sizeof(*stages))))
        return VK_ERROR_OUT_OF_HOST_MEMORY;
    for (uint32_t i = 0; i < info->waitSemaphoreCount; i++) stages[i] = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo submit = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = info->waitSemaphoreCount,
                           .pWaitSemaphores = info->pWaitSemaphores, .pWaitDstStageMask = stages};
    VkResult overall = VK_SUCCESS;
    pthread_mutex_lock(&d->queue_lock);
    if (mine == 1 && info->swapchainCount == 1) {
        /* The common case: copy on the GPU, return, and let the worker finish. */
        struct swapchain *s = ours(info->pSwapchains[0]);
        uint32_t index = info->pImageIndices[0];
        bool valid = presentable(s, index);
        VkFence fence = valid ? s->images[index].fence : VK_NULL_HANDLE;
        if (valid) {
            submit.commandBufferCount = 1;
            submit.pCommandBuffers = &s->images[index].cmd;
            overall = d->ResetFences(d->handle, 1, &fence);
        }
        if (overall == VK_SUCCESS) overall = d->QueueSubmit(d->queue, 1, &submit, fence);
        if (overall == VK_SUCCESS && valid)
            hand_over(s, index, fence, ids && ids->pPresentIds ? ids->pPresentIds[0] : 0, start);
        else if (valid) {
            pthread_mutex_lock(&s->lock);
            s->images[index].state = IMAGE_FREE;
            pthread_cond_broadcast(&s->changed);
            pthread_mutex_unlock(&s->lock);
        }
        if (overall == VK_SUCCESS && fences && fences->pFences && fences->pFences[0]) overall = signal_fence(d, fences->pFences[0]);
        if (info->pResults) info->pResults[0] = overall;
    } else {
        /* Several swapchains in one call: copy them in one batch, wait for it on
         * this thread, then present any driver swapchains without semaphores. */
        VkCommandBuffer command_buffer[16], *commands = command_buffer;
        if (info->swapchainCount > 16 && !(commands = malloc(info->swapchainCount * sizeof(*commands))))
            overall = VK_ERROR_OUT_OF_HOST_MEMORY;
        uint32_t used = 0;
        for (uint32_t i = 0; i < info->swapchainCount && overall == VK_SUCCESS; i++) {
            struct swapchain *s = ours(info->pSwapchains[i]);
            if (s && presentable(s, info->pImageIndices[i])) commands[used++] = s->images[info->pImageIndices[i]].cmd;
        }
        if (overall == VK_SUCCESS && !d->scratch) {
            VkFenceCreateInfo create = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
            overall = d->CreateFence(d->handle, &create, NULL, &d->scratch);
        }
        if (overall == VK_SUCCESS) overall = d->ResetFences(d->handle, 1, &d->scratch);
        submit.commandBufferCount = used;
        submit.pCommandBuffers = commands;
        if (overall == VK_SUCCESS) overall = d->QueueSubmit(d->queue, 1, &submit, d->scratch);
        if (overall == VK_SUCCESS) overall = d->WaitForFences(d->handle, 1, &d->scratch, VK_TRUE, UINT64_MAX);
        for (uint32_t i = 0; i < info->swapchainCount; i++) {
            struct swapchain *s = ours(info->pSwapchains[i]);
            if (!s) continue;
            uint32_t index = info->pImageIndices[i];
            if (presentable(s, index)) {
                if (overall == VK_SUCCESS) hand_over(s, index, VK_NULL_HANDLE, ids && ids->pPresentIds ? ids->pPresentIds[i] : 0, start);
                else {
                    pthread_mutex_lock(&s->lock);
                    s->images[index].state = IMAGE_FREE;
                    pthread_cond_broadcast(&s->changed);
                    pthread_mutex_unlock(&s->lock);
                }
            }
            if (info->pResults) info->pResults[i] = overall;
        }
        uint32_t natives = info->swapchainCount - mine;
        if (natives && overall == VK_SUCCESS) {
            VkSwapchainKHR handles[16];
            uint32_t indices[16], positions[16];
            VkResult results[16];
            uint32_t n = 0;
            for (uint32_t i = 0; i < info->swapchainCount && n < 16; i++)
                if (!ours(info->pSwapchains[i])) {
                    positions[n] = i;
                    handles[n] = info->pSwapchains[i];
                    indices[n++] = info->pImageIndices[i];
                }
            VkPresentInfoKHR native = {.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .swapchainCount = n,
                                       .pSwapchains = handles, .pImageIndices = indices, .pResults = results};
            VkResult result = d->QueuePresentKHR(queue, &native);
            for (uint32_t j = 0; j < n; j++) {
                if (info->pResults) info->pResults[positions[j]] = results[j];
                if (fences && fences->pFences && fences->pFences[positions[j]]) signal_fence(d, fences->pFences[positions[j]]);
            }
            if (result != VK_SUCCESS) overall = result;
        }
        for (uint32_t i = 0; i < info->swapchainCount && overall == VK_SUCCESS; i++)
            if (ours(info->pSwapchains[i]) && fences && fences->pFences && fences->pFences[i]) signal_fence(d, fences->pFences[i]);
        if (commands != command_buffer) free(commands);
    }
    pthread_mutex_unlock(&d->queue_lock);
    if (stages != stage_buffer) free(stages);
    uint64_t elapsed = now_ns() - start;
    for (uint32_t i = 0; i < info->swapchainCount; i++) {
        struct swapchain *s = ours(info->pSwapchains[i]);
        if (!s) continue;
        pthread_mutex_lock(&s->lock);
        s->stats.presents++;
        s->stats.present += elapsed;
        if (elapsed > s->stats.present_max) s->stats.present_max = elapsed;
        pthread_mutex_unlock(&s->lock);
    }
    return overall;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_GetSwapchainStatusKHR(VkDevice device, VkSwapchainKHR handle) {
    struct swapchain *s = ours(handle);
    if (!s) return device_for(device)->GetSwapchainStatusKHR(device, handle);
    pthread_mutex_lock(&s->lock);
    VkResult result = s->lost ? VK_ERROR_DEVICE_LOST : s->retired ? VK_ERROR_OUT_OF_DATE_KHR : VK_SUCCESS;
    pthread_mutex_unlock(&s->lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_ReleaseSwapchainImagesEXT(VkDevice device, const VkReleaseSwapchainImagesInfoEXT *info) {
    struct swapchain *s = ours(info->swapchain);
    if (!s) return device_for(device)->ReleaseSwapchainImagesEXT(device, info);
    pthread_mutex_lock(&s->lock);
    for (uint32_t i = 0; i < info->imageIndexCount; i++)
        if (info->pImageIndices[i] < s->count && s->images[info->pImageIndices[i]].state == IMAGE_ACQUIRED)
            s->images[info->pImageIndices[i]].state = IMAGE_FREE;
    pthread_cond_broadcast(&s->changed);
    pthread_mutex_unlock(&s->lock);
    return VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_WaitForPresentKHR(VkDevice device, VkSwapchainKHR handle, uint64_t id, uint64_t timeout) {
    struct swapchain *s = ours(handle);
    if (!s) return device_for(device)->WaitForPresentKHR(device, handle, id, timeout);
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    if (timeout != UINT64_MAX) {
        uint64_t nanoseconds = (uint64_t)deadline.tv_nsec + timeout % 1000000000ull;
        deadline.tv_sec += (time_t)(timeout / 1000000000ull + nanoseconds / 1000000000ull);
        deadline.tv_nsec = (long)(nanoseconds % 1000000000ull);
    }
    VkResult result = VK_SUCCESS;
    pthread_mutex_lock(&s->lock);
    while (s->completed_present_id < id && !s->lost && !s->retired) {
        if (!timeout) { result = VK_TIMEOUT; break; }
        if (timeout == UINT64_MAX) pthread_cond_wait(&s->changed, &s->lock);
        else if (pthread_cond_timedwait(&s->changed, &s->lock, &deadline) == ETIMEDOUT) {
            if (s->completed_present_id < id) result = VK_TIMEOUT;
            break;
        }
    }
    if (result == VK_SUCCESS && s->completed_present_id < id) result = s->lost ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DATE_KHR;
    pthread_mutex_unlock(&s->lock);
    return result;
}

static VKAPI_ATTR void VKAPI_CALL layer_SetHdrMetadataEXT(VkDevice device, uint32_t count, const VkSwapchainKHR *handles,
                                                          const VkHdrMetadataEXT *metadata) {
    VkSwapchainKHR kept[16];
    VkHdrMetadataEXT values[16];
    uint32_t n = 0;
    for (uint32_t i = 0; i < count && n < 16; i++)
        if (!ours(handles[i])) { kept[n] = handles[i]; values[n++] = metadata[i]; }
    if (n) device_for(device)->SetHdrMetadataEXT(device, n, kept, values);
}

/* ---- queue external synchronization ---- */

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueueSubmit(VkQueue queue, uint32_t count, const VkSubmitInfo *submits, VkFence fence) {
    struct device *d = device_for(queue);
    pthread_mutex_lock(&d->queue_lock);
    VkResult result = d->QueueSubmit(queue, count, submits, fence);
    pthread_mutex_unlock(&d->queue_lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueueSubmit2(VkQueue queue, uint32_t count, const VkSubmitInfo2 *submits, VkFence fence) {
    struct device *d = device_for(queue);
    pthread_mutex_lock(&d->queue_lock);
    VkResult result = d->QueueSubmit2(queue, count, submits, fence);
    pthread_mutex_unlock(&d->queue_lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueueSubmit2KHR(VkQueue queue, uint32_t count, const VkSubmitInfo2 *submits, VkFence fence) {
    struct device *d = device_for(queue);
    pthread_mutex_lock(&d->queue_lock);
    VkResult result = d->QueueSubmit2KHR(queue, count, submits, fence);
    pthread_mutex_unlock(&d->queue_lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueueBindSparse(VkQueue queue, uint32_t count, const VkBindSparseInfo *binds, VkFence fence) {
    struct device *d = device_for(queue);
    pthread_mutex_lock(&d->queue_lock);
    VkResult result = d->QueueBindSparse(queue, count, binds, fence);
    pthread_mutex_unlock(&d->queue_lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueueWaitIdle(VkQueue queue) {
    struct device *d = device_for(queue);
    pthread_mutex_lock(&d->queue_lock);
    VkResult result = d->QueueWaitIdle(queue);
    pthread_mutex_unlock(&d->queue_lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_DeviceWaitIdle(VkDevice device) {
    struct device *d = device_for(device);
    pthread_mutex_lock(&d->queue_lock);
    VkResult result = d->DeviceWaitIdle(device);
    pthread_mutex_unlock(&d->queue_lock);
    return result;
}

/* ---- surfaces ---- */

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateXlibSurfaceKHR(VkInstance instance, const VkXlibSurfaceCreateInfoKHR *info,
                                                                 const VkAllocationCallbacks *allocator, VkSurfaceKHR *out) {
    VkResult result = instance_for(instance)->CreateXlibSurfaceKHR(instance, info, allocator, out);
    if (result == VK_SUCCESS) remember_surface(*out, (uint32_t)info->window);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateXcbSurfaceKHR(VkInstance instance, const VkXcbSurfaceCreateInfoKHR *info,
                                                                const VkAllocationCallbacks *allocator, VkSurfaceKHR *out) {
    VkResult result = instance_for(instance)->CreateXcbSurfaceKHR(instance, info, allocator, out);
    if (result == VK_SUCCESS) remember_surface(*out, info->window);
    return result;
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroySurfaceKHR(VkInstance instance, VkSurfaceKHR surface,
                                                          const VkAllocationCallbacks *allocator) {
    forget_surface(surface);
    instance_for(instance)->DestroySurfaceKHR(instance, surface, allocator);
}

/* ---- instance and device lifetime ---- */

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetInstanceProcAddr(VkInstance instance, const char *name);
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetDeviceProcAddr(VkDevice device, const char *name);

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateInstance(const VkInstanceCreateInfo *info, const VkAllocationCallbacks *allocator,
                                                           VkInstance *out) {
    VkLayerInstanceCreateInfo *chain = (VkLayerInstanceCreateInfo *)info->pNext;
    while (chain && (chain->sType != VK_STRUCTURE_TYPE_LOADER_INSTANCE_CREATE_INFO || chain->function != VK_LAYER_LINK_INFO))
        chain = (VkLayerInstanceCreateInfo *)chain->pNext;
    if (!chain) return VK_ERROR_INITIALIZATION_FAILED;
    struct instance *item = calloc(1, sizeof(*item));
    if (!item) return VK_ERROR_OUT_OF_HOST_MEMORY;
    item->gipa = chain->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    item->gpdpa = chain->u.pLayerInfo->pfnNextGetPhysicalDeviceProcAddr;
    PFN_vkCreateInstance create = (PFN_vkCreateInstance)item->gipa(VK_NULL_HANDLE, "vkCreateInstance");
    chain->u.pLayerInfo = chain->u.pLayerInfo->pNext;
    VkResult result = create ? create(info, allocator, out) : VK_ERROR_INITIALIZATION_FAILED;
    if (result != VK_SUCCESS) {
        free(item);
        return result;
    }
    item->handle = *out;
    /* Resolve the next functions now; on the 1.3.239 loader used by Wine/FEX,
     * resolving vkDestroyInstance again during destruction can pick another terminator. */
#define RESOLVE(name) item->name = (PFN_vk##name)item->gipa(*out, "vk" #name);
    RESOLVE(DestroyInstance) RESOLVE(CreateXlibSurfaceKHR) RESOLVE(CreateXcbSurfaceKHR) RESOLVE(DestroySurfaceKHR)
    RESOLVE(GetPhysicalDeviceMemoryProperties) RESOLVE(GetPhysicalDeviceQueueFamilyProperties)
    RESOLVE(GetPhysicalDeviceImageFormatProperties)
#undef RESOLVE
    pthread_mutex_lock(&registry);
    item->link = instances;
    instances = item;
    pthread_mutex_unlock(&registry);
    note("TURNIP_PRESENT_LAYER", "disabled=%d", getenv("MEMENTO_TURNIP_PRESENT_DISABLE") != NULL);
    return VK_SUCCESS;
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroyInstance(VkInstance instance, const VkAllocationCallbacks *allocator) {
    struct instance *item = instance_for(instance);
    if (!item) return;
    item->DestroyInstance(instance, allocator);
    pthread_mutex_lock(&registry);
    for (struct instance **link = &instances; *link; link = &(*link)->link)
        if (*link == item) { *link = item->link; break; }
    pthread_mutex_unlock(&registry);
    free(item);
}

static const char *eligibility(struct device *d, const VkDeviceCreateInfo *info) {
    if (getenv("MEMENTO_TURNIP_PRESENT_DISABLE")) return "disabled by MEMENTO_TURNIP_PRESENT_DISABLE";
    bool swapchain = false;
    for (uint32_t i = 0; i < info->enabledExtensionCount; i++)
        if (!strcmp(info->ppEnabledExtensionNames[i], VK_KHR_SWAPCHAIN_EXTENSION_NAME)) swapchain = true;
    if (!swapchain) return "VK_KHR_swapchain is not enabled";
    if (!info->queueCreateInfoCount) return "no queues";
    d->family = info->pQueueCreateInfos[0].queueFamilyIndex;
    for (uint32_t i = 0; i < info->queueCreateInfoCount; i++) {
        if (info->pQueueCreateInfos[i].queueFamilyIndex != d->family) return "queues from several families";
        if (info->pQueueCreateInfos[i].flags) return "protected or flagged queues";
    }
    if (!d->set_loader_data) return "loader data callback is unavailable";
#define REQUIRED(name) if (!d->name) return "vk" #name " is unavailable";
    REQUIRED(CreateSwapchainKHR) REQUIRED(GetDeviceQueue) REQUIRED(QueueSubmit) REQUIRED(CreateImage) REQUIRED(CreateBuffer)
    REQUIRED(AllocateMemory) REQUIRED(MapMemory) REQUIRED(CreateCommandPool) REQUIRED(CmdCopyImageToBuffer)
    REQUIRED(CmdPipelineBarrier) REQUIRED(CreateFence) REQUIRED(WaitForFences) REQUIRED(ResetFences)
    REQUIRED(InvalidateMappedMemoryRanges)
#undef REQUIRED
    uint32_t count = 0;
    d->instance->GetPhysicalDeviceQueueFamilyProperties(d->physical, &count, NULL);
    VkQueueFamilyProperties *families = calloc(count ? count : 1, sizeof(*families));
    if (!families) return "out of host memory";
    d->instance->GetPhysicalDeviceQueueFamilyProperties(d->physical, &count, families);
    bool copies = d->family < count &&
                  (families[d->family].queueFlags & (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT | VK_QUEUE_TRANSFER_BIT));
    free(families);
    if (!copies) return "queue family cannot copy";
    d->GetDeviceQueue(d->handle, d->family, 0, &d->queue);
    if (!d->queue || d->set_loader_data(d->handle, d->queue) != VK_SUCCESS) return "queue is unavailable";
    d->instance->GetPhysicalDeviceMemoryProperties(d->physical, &d->memory);
    return NULL;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateDevice(VkPhysicalDevice physical, const VkDeviceCreateInfo *info,
                                                         const VkAllocationCallbacks *allocator, VkDevice *out) {
    struct instance *instance = physical_instance(physical);
    VkLayerDeviceCreateInfo *link = NULL;
    PFN_vkSetDeviceLoaderData set = NULL;
    for (VkLayerDeviceCreateInfo *item = (VkLayerDeviceCreateInfo *)info->pNext; item; item = (VkLayerDeviceCreateInfo *)item->pNext) {
        if (item->sType != VK_STRUCTURE_TYPE_LOADER_DEVICE_CREATE_INFO) continue;
        if (item->function == VK_LAYER_LINK_INFO && !link) link = item;
        else if (item->function == VK_LOADER_DATA_CALLBACK && !set) set = item->u.pfnSetDeviceLoaderData;
    }
    if (!instance || !link) return VK_ERROR_INITIALIZATION_FAILED;
    PFN_vkGetInstanceProcAddr gipa = link->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    PFN_vkGetDeviceProcAddr gdpa = link->u.pLayerInfo->pfnNextGetDeviceProcAddr;
    PFN_vkCreateDevice create = (PFN_vkCreateDevice)gipa(instance->handle, "vkCreateDevice");
    if (!create) return VK_ERROR_INITIALIZATION_FAILED;
    struct device *d = calloc(1, sizeof(*d));
    if (!d) return VK_ERROR_OUT_OF_HOST_MEMORY;
    link->u.pLayerInfo = link->u.pLayerInfo->pNext;
    VkResult result = create(physical, info, allocator, out);
    if (result != VK_SUCCESS) {
        free(d);
        return result;
    }
    d->handle = *out;
    d->physical = physical;
    d->instance = instance;
    d->gdpa = gdpa;
    d->set_loader_data = set;
#define RESOLVE(name) d->name = (PFN_vk##name)gdpa(*out, "vk" #name);
    DEVICE_FNS(RESOLVE)
#undef RESOLVE
    pthread_mutex_init(&d->queue_lock, NULL);
    d->ineligible = eligibility(d, info);
    if (d->ineligible) note("TURNIP_PRESENT_PASSTHROUGH", "reason=\"%s\" scope=device", d->ineligible);
    pthread_mutex_lock(&registry);
    d->link = devices;
    devices = d;
    atomic_fetch_add_explicit(&generation, 1, memory_order_release);
    pthread_mutex_unlock(&registry);
    return VK_SUCCESS;
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroyDevice(VkDevice device, const VkAllocationCallbacks *allocator) {
    struct device *d = device_for(device);
    if (!d) return;
    for (;;) {
        pthread_mutex_lock(&registry);
        struct swapchain **link = &swapchains;
        while (*link && (*link)->device != d) link = &(*link)->link;
        struct swapchain *left = *link;
        if (left) *link = left->link;
        pthread_mutex_unlock(&registry);
        if (!left) break;
        free_ours(left);
    }
    if (d->scratch) d->DestroyFence(device, d->scratch, NULL);
    d->DestroyDevice(device, allocator);
    pthread_mutex_lock(&registry);
    for (struct device **link = &devices; *link; link = &(*link)->link)
        if (*link == d) { *link = d->link; break; }
    atomic_fetch_add_explicit(&generation, 1, memory_order_release);
    pthread_mutex_unlock(&registry);
    pthread_mutex_destroy(&d->queue_lock);
    free(d);
}

static PFN_vkVoidFunction hook(const char *name) {
#define HOOK(fn) if (!strcmp(name, "vk" #fn)) return (PFN_vkVoidFunction)layer_##fn;
    HOOK(GetInstanceProcAddr) HOOK(GetDeviceProcAddr) HOOK(CreateInstance) HOOK(DestroyInstance)
    HOOK(CreateDevice) HOOK(DestroyDevice) HOOK(CreateXlibSurfaceKHR) HOOK(CreateXcbSurfaceKHR) HOOK(DestroySurfaceKHR)
    HOOK(CreateSwapchainKHR) HOOK(DestroySwapchainKHR) HOOK(GetSwapchainImagesKHR) HOOK(AcquireNextImageKHR)
    HOOK(AcquireNextImage2KHR) HOOK(QueuePresentKHR) HOOK(GetSwapchainStatusKHR) HOOK(ReleaseSwapchainImagesEXT)
    HOOK(WaitForPresentKHR) HOOK(SetHdrMetadataEXT) HOOK(QueueSubmit) HOOK(QueueSubmit2) HOOK(QueueSubmit2KHR)
    HOOK(QueueBindSparse) HOOK(QueueWaitIdle) HOOK(DeviceWaitIdle)
#undef HOOK
    return NULL;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetInstanceProcAddr(VkInstance instance, const char *name) {
    if (!name) return NULL;
    if (!strcmp(name, "vkGetInstanceProcAddr") || !strcmp(name, "vkCreateInstance")) return hook(name);
    if (!instance) return NULL;
    struct instance *item = instance_for(instance);
    if (!item) return NULL;
    PFN_vkVoidFunction next = item->gipa(instance, name);
    if (!next) return NULL;
    PFN_vkVoidFunction mine = hook(name);
    return mine ? mine : next;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetDeviceProcAddr(VkDevice device, const char *name) {
    if (!device || !name) return NULL;
    struct device *d = device_for(device);
    if (!d) return NULL;
    PFN_vkVoidFunction next = d->gdpa(device, name);
    if (!next) return NULL;
    PFN_vkVoidFunction mine = hook(name);
    return mine ? mine : next;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetPhysicalDeviceProcAddr(VkInstance instance, const char *name) {
    if (!instance || !name) return NULL;
    struct instance *item = instance_for(instance);
    if (!item) return NULL;
    return item->gpdpa ? item->gpdpa(instance, name) : item->gipa(instance, name);
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkNegotiateLoaderLayerInterfaceVersion(VkNegotiateLayerInterface *version) {
    if (!version || version->sType != LAYER_NEGOTIATE_INTERFACE_STRUCT || version->loaderLayerInterfaceVersion < 2)
        return VK_ERROR_INITIALIZATION_FAILED;
    version->loaderLayerInterfaceVersion = 2;
    version->pfnGetInstanceProcAddr = layer_GetInstanceProcAddr;
    version->pfnGetDeviceProcAddr = layer_GetDeviceProcAddr;
    version->pfnGetPhysicalDeviceProcAddr = layer_GetPhysicalDeviceProcAddr;
    return VK_SUCCESS;
}
