#define _POSIX_C_SOURCE 200809L
#define VK_USE_PLATFORM_XCB_KHR
#include <vulkan/vulkan.h>
#include <xcb/xcb.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

/* Renders known colors through whichever swapchain the loader provides and reads
 * them back from the X server. With PROBE_LAYER=1 it also checks behavior that
 * only the Turnip presenter layer guarantees (every image can be acquired). */

#define CHECK(expr) do { VkResult r_ = (expr); if (r_ != VK_SUCCESS) { fprintf(stderr, "FAIL %s = %d (line %d)\n", #expr, r_, __LINE__); exit(2); } } while (0)
#define REQUIRE(cond, why) do { if (!(cond)) { fprintf(stderr, "FAIL %s (line %d)\n", why, __LINE__); exit(2); } } while (0)

static uint64_t now_ns(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec; }
static void pause_ms(int ms) { struct timespec t = {ms / 1000, (ms % 1000) * 1000000L}; nanosleep(&t, NULL); }

static xcb_connection_t *xc, *checker;
static xcb_screen_t *screen;
static VkInstance instance;
static VkPhysicalDevice physical;
static VkDevice device;
static VkQueue queue;
static uint32_t family;
static VkCommandPool pool;
static VkCommandBuffer cmd;
static VkFence frame_fence;
static VkFormat format;
static VkPresentModeKHR mode;
static bool layer;
static int validation_errors;
static uint64_t present_ns, present_max, presents, visible_ns, visible_max, visibles;

struct chain {
    xcb_window_t window;
    VkSurfaceKHR surface;
    VkSwapchainKHR swapchain;
    VkExtent2D extent;
    uint32_t count;
    VkImage images[16];
    VkSemaphore rendered[16];
};

static VKAPI_ATTR VkBool32 VKAPI_CALL messenger(VkDebugUtilsMessageSeverityFlagBitsEXT severity, VkDebugUtilsMessageTypeFlagsEXT types,
                                                const VkDebugUtilsMessengerCallbackDataEXT *data, void *user) {
    (void)types; (void)user;
    if (severity & VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) {
        validation_errors++;
        fprintf(stderr, "VALIDATION ERROR: %s\n", data->pMessage);
    } else if (severity & VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT) {
        fprintf(stderr, "VALIDATION WARNING: %s\n", data->pMessage);
    }
    return VK_FALSE;
}

static xcb_window_t make_window(int16_t x, uint16_t width, uint16_t height) {
    xcb_window_t window = xcb_generate_id(xc);
    uint32_t values[] = {screen->black_pixel};
    xcb_create_window(xc, XCB_COPY_FROM_PARENT, window, screen->root, x, 0, width, height, 0,
                      XCB_WINDOW_CLASS_INPUT_OUTPUT, screen->root_visual, XCB_CW_BACK_PIXEL, values);
    xcb_map_window(xc, window);
    xcb_flush(xc);
    free(xcb_get_input_focus_reply(xc, xcb_get_input_focus(xc), NULL));
    return window;
}

static uint32_t read_pixel(xcb_window_t window, int16_t x, int16_t y) {
    xcb_get_image_reply_t *reply = xcb_get_image_reply(checker, xcb_get_image(checker, XCB_IMAGE_FORMAT_Z_PIXMAP, window, x, y, 1, 1, ~0u), NULL);
    if (!reply) return 0xdeadbeef;
    uint32_t value = 0;
    if (xcb_get_image_data_length(reply) >= 4) memcpy(&value, xcb_get_image_data(reply), 4);
    free(reply);
    return value & 0xffffff;
}

static void expect_color(xcb_window_t window, int16_t x, int16_t y, uint32_t rgb, uint64_t since, const char *why) {
    for (int attempt = 0; attempt < 3000; attempt++) {
        if (read_pixel(window, x, y) == rgb) {
            uint64_t elapsed = now_ns() - since;
            visible_ns += elapsed; visibles++;
            if (elapsed > visible_max) visible_max = elapsed;
            return;
        }
        pause_ms(1);
    }
    fprintf(stderr, "FAIL %s: pixel (%d,%d) is %06x, expected %06x\n", why, x, y, read_pixel(window, x, y), rgb);
    exit(2);
}

static VkSemaphore semaphore(void) {
    VkSemaphoreCreateInfo info = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    VkSemaphore result;
    CHECK(vkCreateSemaphore(device, &info, NULL, &result));
    return result;
}

static void make_chain(struct chain *c, VkSwapchainKHR old) {
    VkSurfaceCapabilitiesKHR caps;
    CHECK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, c->surface, &caps));
    c->extent = caps.currentExtent;
    uint32_t count = caps.minImageCount + 1;
    if (caps.maxImageCount && count > caps.maxImageCount) count = caps.maxImageCount;
    VkSwapchainCreateInfoKHR info = {
        .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR, .surface = c->surface, .minImageCount = count,
        .imageFormat = format, .imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR, .imageExtent = c->extent,
        .imageArrayLayers = 1, .imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
        .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE, .preTransform = caps.currentTransform,
        .compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, .presentMode = mode, .clipped = VK_TRUE, .oldSwapchain = old};
    CHECK(vkCreateSwapchainKHR(device, &info, NULL, &c->swapchain));
    /* A present may still wait on the old semaphores until the queue is idle. */
    if (c->count) CHECK(vkQueueWaitIdle(queue));
    for (uint32_t i = 0; i < c->count; i++) vkDestroySemaphore(device, c->rendered[i], NULL);
    c->count = 16;
    CHECK(vkGetSwapchainImagesKHR(device, c->swapchain, &c->count, c->images));
    for (uint32_t i = 0; i < c->count; i++) c->rendered[i] = semaphore();
}

static void record_clear(VkImage image, uint32_t rgb, bool after_acquire) {
    CHECK(vkResetCommandBuffer(cmd, 0));
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    CHECK(vkBeginCommandBuffer(cmd, &begin));
    VkImageSubresourceRange range = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    VkImageMemoryBarrier to_dst = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = 0, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
        .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = image, .subresourceRange = range};
    vkCmdPipelineBarrier(cmd, after_acquire ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                         VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &to_dst);
    VkClearColorValue color = {.float32 = {((rgb >> 16) & 255) / 255.0f, ((rgb >> 8) & 255) / 255.0f, (rgb & 255) / 255.0f, 1.0f}};
    vkCmdClearColorImage(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &color, 1, &range);
    VkImageMemoryBarrier to_present = to_dst;
    to_present.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    to_present.dstAccessMask = 0;
    to_present.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    to_present.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &to_present);
    CHECK(vkEndCommandBuffer(cmd));
}

static void submit(VkSemaphore wait, VkSemaphore signal) {
    VkPipelineStageFlags stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo info = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = wait ? 1 : 0, .pWaitSemaphores = &wait,
                         .pWaitDstStageMask = &stage, .commandBufferCount = 1, .pCommandBuffers = &cmd,
                         .signalSemaphoreCount = 1, .pSignalSemaphores = &signal};
    CHECK(vkResetFences(device, 1, &frame_fence));
    CHECK(vkQueueSubmit(queue, 1, &info, frame_fence));
    CHECK(vkWaitForFences(device, 1, &frame_fence, VK_TRUE, UINT64_MAX));
}

static VkResult present(struct chain **chains, uint32_t *indices, uint32_t n) {
    VkSwapchainKHR handles[4];
    VkSemaphore waits[4];
    VkResult results[4];
    for (uint32_t i = 0; i < n; i++) { handles[i] = chains[i]->swapchain; waits[i] = chains[i]->rendered[indices[i]]; }
    VkPresentInfoKHR info = {.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .waitSemaphoreCount = n, .pWaitSemaphores = waits,
                             .swapchainCount = n, .pSwapchains = handles, .pImageIndices = indices, .pResults = results};
    uint64_t start = now_ns();
    VkResult result = vkQueuePresentKHR(queue, &info);
    uint64_t elapsed = now_ns() - start;
    present_ns += elapsed; presents++;
    if (elapsed > present_max) present_max = elapsed;
    REQUIRE(result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR, "present result");
    for (uint32_t i = 0; i < n; i++) REQUIRE(results[i] == VK_SUCCESS || results[i] == VK_SUBOPTIMAL_KHR, "per-swapchain present result");
    return result;
}

static VkSemaphore acquired[2];
static unsigned frame_number;

static void frame(struct chain *c, uint32_t rgb, bool verify) {
    VkSemaphore wait = acquired[frame_number++ % 2];
    uint32_t index;
    VkResult result = vkAcquireNextImageKHR(device, c->swapchain, UINT64_MAX, wait, VK_NULL_HANDLE, &index);
    REQUIRE(result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR, "acquire");
    record_clear(c->images[index], rgb, true);
    submit(wait, c->rendered[index]);
    uint64_t start = now_ns();
    struct chain *one[] = {c};
    present(one, &index, 1);
    if (verify) {
        expect_color(c->window, 2, 2, rgb, start, "frame color");
        expect_color(c->window, (int16_t)(c->extent.width - 3), (int16_t)(c->extent.height - 3), rgb, start, "frame corner");
    }
}

int main(int argc, char **argv) {
    REQUIRE(argc == 2 && (!strcmp(argv[1], "fifo") || !strcmp(argv[1], "immediate")), "usage: probe fifo|immediate");
    layer = getenv("PROBE_LAYER") && !strcmp(getenv("PROBE_LAYER"), "1");
    bool debug = getenv("PROBE_DEBUG_UTILS") && !strcmp(getenv("PROBE_DEBUG_UTILS"), "1");
    xc = xcb_connect(NULL, NULL);
    checker = xcb_connect(NULL, NULL);
    REQUIRE(!xcb_connection_has_error(xc) && !xcb_connection_has_error(checker), "X connection");
    screen = xcb_setup_roots_iterator(xcb_get_setup(xc)).data;
    /* Side by side: an overlapped window has no contents to read back. */
    struct chain first = {.window = make_window(0, 320, 240)}, second = {.window = make_window(640, 160, 120)};

    const char *extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_XCB_SURFACE_EXTENSION_NAME, VK_EXT_DEBUG_UTILS_EXTENSION_NAME};
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "turnip-present-probe", .apiVersion = VK_API_VERSION_1_1};
    VkDebugUtilsMessengerCreateInfoEXT debug_info = {
        .sType = VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT,
        .messageSeverity = VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT,
        .messageType = VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT,
        .pfnUserCallback = messenger};
    VkInstanceCreateInfo instance_info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pNext = debug ? &debug_info : NULL,
                                          .pApplicationInfo = &app, .enabledExtensionCount = debug ? 3 : 2, .ppEnabledExtensionNames = extensions};
    CHECK(vkCreateInstance(&instance_info, NULL, &instance));
    VkDebugUtilsMessengerEXT messenger_handle = VK_NULL_HANDLE;
    if (debug) {
        PFN_vkCreateDebugUtilsMessengerEXT create = (PFN_vkCreateDebugUtilsMessengerEXT)vkGetInstanceProcAddr(instance, "vkCreateDebugUtilsMessengerEXT");
        REQUIRE(create, "debug utils");
        CHECK(create(instance, &debug_info, NULL, &messenger_handle));
    }
    VkXcbSurfaceCreateInfoKHR surface_info = {.sType = VK_STRUCTURE_TYPE_XCB_SURFACE_CREATE_INFO_KHR, .connection = xc, .window = first.window};
    CHECK(vkCreateXcbSurfaceKHR(instance, &surface_info, NULL, &first.surface));
    surface_info.window = second.window;
    CHECK(vkCreateXcbSurfaceKHR(instance, &surface_info, NULL, &second.surface));

    uint32_t count = 1;
    VkResult enumerated = vkEnumeratePhysicalDevices(instance, &count, &physical);
    REQUIRE((enumerated == VK_SUCCESS || enumerated == VK_INCOMPLETE) && count == 1, "physical device");
    VkQueueFamilyProperties families[16];
    count = 16;
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families);
    family = UINT32_MAX;
    for (uint32_t i = 0; i < count && family == UINT32_MAX; i++) {
        VkBool32 one = VK_FALSE, two = VK_FALSE;
        CHECK(vkGetPhysicalDeviceSurfaceSupportKHR(physical, i, first.surface, &one));
        CHECK(vkGetPhysicalDeviceSurfaceSupportKHR(physical, i, second.surface, &two));
        if ((families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) && one && two) family = i;
    }
    REQUIRE(family != UINT32_MAX, "presentable graphics queue");
    float priority = 1.0f;
    VkDeviceQueueCreateInfo queue_info = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = family,
                                          .queueCount = 1, .pQueuePriorities = &priority};
    const char *device_extensions[] = {VK_KHR_SWAPCHAIN_EXTENSION_NAME};
    VkDeviceCreateInfo device_info = {.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &queue_info,
                                      .enabledExtensionCount = 1, .ppEnabledExtensionNames = device_extensions};
    CHECK(vkCreateDevice(physical, &device_info, NULL, &device));
    vkGetDeviceQueue(device, family, 0, &queue);

    VkSurfaceFormatKHR formats[32];
    count = 32;
    CHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(physical, first.surface, &count, formats));
    format = VK_FORMAT_UNDEFINED;
    for (uint32_t i = 0; i < count; i++) if (formats[i].format == VK_FORMAT_B8G8R8A8_UNORM) format = formats[i].format;
    REQUIRE(format != VK_FORMAT_UNDEFINED, "BGRA8 UNORM surface format");
    VkPresentModeKHR modes[8];
    count = 8;
    CHECK(vkGetPhysicalDeviceSurfacePresentModesKHR(physical, first.surface, &count, modes));
    mode = VK_PRESENT_MODE_FIFO_KHR;
    if (!strcmp(argv[1], "immediate"))
        for (uint32_t i = 0; i < count; i++) if (modes[i] == VK_PRESENT_MODE_IMMEDIATE_KHR) mode = modes[i];

    VkCommandPoolCreateInfo pool_info = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
                                         .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = family};
    CHECK(vkCreateCommandPool(device, &pool_info, NULL, &pool));
    VkCommandBufferAllocateInfo allocate = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool,
                                            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1};
    CHECK(vkAllocateCommandBuffers(device, &allocate, &cmd));
    VkFenceCreateInfo fence_info = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    CHECK(vkCreateFence(device, &fence_info, NULL, &frame_fence));
    acquired[0] = semaphore();
    acquired[1] = semaphore();

    /* 1. Distinct colors, each read back from the window. */
    make_chain(&first, VK_NULL_HANDLE);
    REQUIRE(first.extent.width == 320 && first.extent.height == 240, "initial extent");
    const uint32_t colors[] = {0xff0000, 0x00ff00, 0x0000ff, 0x112233, 0xabcdef, 0x804020};
    for (unsigned i = 0; i < sizeof(colors) / sizeof(*colors); i++) frame(&first, colors[i], true);
    /* 2. A burst without waiting for the screen, then the last frame must show. */
    for (int i = 0; i < 90; i++) frame(&first, i % 2 ? 0x101010 : 0x202020, false);
    frame(&first, 0x345678, true);

    /* 3. Resize, recreate with oldSwapchain and destroy the old one at once (SDL's order). */
    uint32_t size[] = {400, 300};
    xcb_configure_window(xc, first.window, XCB_CONFIG_WINDOW_WIDTH | XCB_CONFIG_WINDOW_HEIGHT, size);
    xcb_flush(xc);
    free(xcb_get_input_focus_reply(xc, xcb_get_input_focus(xc), NULL));
    VkSwapchainKHR old = first.swapchain;
    make_chain(&first, old);
    vkDestroySwapchainKHR(device, old, NULL);
    REQUIRE(first.extent.width == 400 && first.extent.height == 300, "resized extent");
    frame(&first, 0x00aa55, true);

    unsigned not_ready = 0, timeouts = 0, fence_acquires = 0, all_acquired = 0;
    if (layer) {
        /* 4. Every image can be acquired; then NOT_READY and TIMEOUT follow. The
         * worker frees the last image just after the server shows it, so the
         * first acquisitions may wait briefly. */
        VkSemaphore waits[16];
        uint32_t indices[16], n = 0;
        for (; n < first.count; n++) {
            waits[n] = semaphore();
            CHECK(vkAcquireNextImageKHR(device, first.swapchain, 1000000000ull, waits[n], VK_NULL_HANDLE, &indices[n]));
        }
        all_acquired = n;
        VkSemaphore spare = semaphore();
        uint32_t ignored;
        REQUIRE(vkAcquireNextImageKHR(device, first.swapchain, 0, spare, VK_NULL_HANDLE, &ignored) == VK_NOT_READY, "acquire without timeout");
        not_ready = 1;
        uint64_t start = now_ns();
        REQUIRE(vkAcquireNextImageKHR(device, first.swapchain, 20000000ull, spare, VK_NULL_HANDLE, &ignored) == VK_TIMEOUT, "acquire timeout");
        REQUIRE(now_ns() - start >= 15000000ull, "timeout waited");
        timeouts = 1;
        vkDestroySemaphore(device, spare, NULL);
        for (uint32_t i = 0; i < n; i++) {
            record_clear(first.images[indices[i]], 0x0055aa, true);
            submit(waits[i], first.rendered[indices[i]]);
            struct chain *one[] = {&first};
            present(one, &indices[i], 1);
            vkDestroySemaphore(device, waits[i], NULL);
        }
        expect_color(first.window, 5, 5, 0x0055aa, now_ns(), "released images presented");
        /* 5. Acquire with a fence only. */
        uint32_t index;
        CHECK(vkResetFences(device, 1, &frame_fence));
        CHECK(vkAcquireNextImageKHR(device, first.swapchain, UINT64_MAX, VK_NULL_HANDLE, frame_fence, &index));
        CHECK(vkWaitForFences(device, 1, &frame_fence, VK_TRUE, 1000000000ull));
        record_clear(first.images[index], 0x777777, false);
        submit(VK_NULL_HANDLE, first.rendered[index]);
        struct chain *one[] = {&first};
        present(one, &index, 1);
        expect_color(first.window, 7, 7, 0x777777, now_ns(), "fence acquire");
        fence_acquires = 1;
    }

    /* 6. Two swapchains in one present call. */
    make_chain(&second, VK_NULL_HANDLE);
    uint32_t indices[2];
    VkSemaphore second_acquire = semaphore();
    VkResult result = vkAcquireNextImageKHR(device, first.swapchain, UINT64_MAX, acquired[0], VK_NULL_HANDLE, &indices[0]);
    REQUIRE(result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR, "acquire first of two");
    result = vkAcquireNextImageKHR(device, second.swapchain, UINT64_MAX, second_acquire, VK_NULL_HANDLE, &indices[1]);
    REQUIRE(result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR, "acquire second of two");
    record_clear(first.images[indices[0]], 0xcc3300, true);
    submit(acquired[0], first.rendered[indices[0]]);
    record_clear(second.images[indices[1]], 0x0033cc, true);
    submit(second_acquire, second.rendered[indices[1]]);
    struct chain *both[] = {&first, &second};
    uint64_t start = now_ns();
    present(both, indices, 2);
    expect_color(first.window, 3, 3, 0xcc3300, start, "first of two swapchains");
    expect_color(second.window, 3, 3, 0x0033cc, start, "second of two swapchains");

    CHECK(vkDeviceWaitIdle(device));
    vkDestroySwapchainKHR(device, second.swapchain, NULL);
    vkDestroySwapchainKHR(device, first.swapchain, NULL);
    for (uint32_t i = 0; i < first.count; i++) vkDestroySemaphore(device, first.rendered[i], NULL);
    for (uint32_t i = 0; i < second.count; i++) vkDestroySemaphore(device, second.rendered[i], NULL);
    vkDestroySemaphore(device, second_acquire, NULL);
    vkDestroySemaphore(device, acquired[0], NULL);
    vkDestroySemaphore(device, acquired[1], NULL);
    vkDestroyFence(device, frame_fence, NULL);
    vkDestroyCommandPool(device, pool, NULL);
    vkDestroyDevice(device, NULL);
    vkDestroySurfaceKHR(instance, first.surface, NULL);
    vkDestroySurfaceKHR(instance, second.surface, NULL);
    if (messenger_handle) {
        PFN_vkDestroyDebugUtilsMessengerEXT destroy = (PFN_vkDestroyDebugUtilsMessengerEXT)vkGetInstanceProcAddr(instance, "vkDestroyDebugUtilsMessengerEXT");
        destroy(instance, messenger_handle, NULL);
    }
    vkDestroyInstance(instance, NULL);
    xcb_destroy_window(xc, first.window);
    xcb_destroy_window(xc, second.window);
    xcb_disconnect(checker);
    xcb_disconnect(xc);
    REQUIRE(validation_errors == 0, "validation errors were reported");
    printf("TURNIP_PRESENT_PROBE_OK mode=%s layer=%d frames=%u presents=%llu present_ms_avg=%.3f present_ms_max=%.3f "
           "visible_ms_avg=%.3f visible_ms_max=%.3f all_acquired=%u not_ready=%u timeout=%u fence_acquire=%u two_swapchains=1 resized=1\n",
           argv[1], layer, frame_number, (unsigned long long)presents, present_ns / 1e6 / (presents ? presents : 1), present_max / 1e6,
           visible_ns / 1e6 / (visibles ? visibles : 1), visible_max / 1e6, all_acquired, not_ready, timeouts, fence_acquires);
    return 0;
}
