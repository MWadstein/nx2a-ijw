// The Vulkan driver probe: the host's own load path (dm/android/gfx_vk_core.c, vk_init_once), cut down to
// the one question the app asks before it accepts a driver - does it load through adrenotools, and does it
// offer a Vulkan 1.3 GPU?
//
// It is a library of its own (libvkprobe.so, built by build_adrenotools.py) and it runs only in the app's
// :probe process: a driver that crashes while loading costs that process, never the app. The app passes the
// driver's folder and name, and the app's native library folder as the hook folder - Android requires the
// hooks to be loaded from there, which is why build_adrenotools.py copies them beside this library.
//
// One trap makes "the loader returned a handle" useless on its own: libadrenotools' hook, when the custom
// driver will not load, silently loads the system driver instead and still answers with a working loader
// (src/hook/hook_impl.cpp, "falling back!"). So the probe asks both paths for the GPU's identity - the
// driver's own name, id and version, and the device - and a custom driver that reports exactly what the
// system's does is the system's: refused.
//
// The return value is DriverProbe.Outcome's ordinal:
//   0 OK           loads, and offers a Vulkan 1.3 GPU of its own
//   1 NO_LOADER    libadrenotools.so or adrenotools_open_libvulkan is not there
//   2 NOT_LOADED   the loader could not open the driver (wrong ABI, missing symbols, a cut-short file), or
//                  opened the system's in its place
//   3 NO_ENTRY     it opened but has no vkGetInstanceProcAddr
//   4 NO_VULKAN_13 it loads but no physical device reports Vulkan 1.3 (a driver built for another GPU)

#define VK_NO_PROTOTYPES
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <vulkan/vulkan.h>

#define TAG "vkprobe"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

// A trace file, because the device's logcat does not carry this app's log lines and the loader's own messages
// are the only account of why a driver was refused. Appended to, and only while the app sets the path.
static FILE *g_tr;
static void tr(const char *fmt, ...) {
    if (!g_tr) return;
    va_list ap; va_start(ap, fmt); vfprintf(g_tr, fmt, ap); va_end(ap);
    fputc('\n', g_tr); fflush(g_tr);
}

#define CODE_OK 0
#define CODE_NO_LOADER 1
#define CODE_NOT_LOADED 2
#define CODE_NO_ENTRY 3
#define CODE_NO_VULKAN_13 4

// What a GPU says about itself: enough to tell two drivers apart on the same hardware (VkPhysicalDeviceProperties2,
// the driver's own name and id are core in Vulkan 1.2)
typedef struct {
    uint32_t id, version, api;
    char name[128], device[128];
    int n;
} GpuInfo;

// The GPUs a driver offers (gfx_vk_core.c drv_has_gpu, the same instance the host makes before it runs)
static int read_gpu(PFN_vkGetInstanceProcAddr g, GpuInfo *out, const char *what) {
    memset(out, 0, sizeof *out);
    if (!g) { tr("  %s: no vkGetInstanceProcAddr", what); return 0; }
    PFN_vkCreateInstance ci = (PFN_vkCreateInstance)g(NULL, "vkCreateInstance");
    VkInstance in;
    VkApplicationInfo app = {VK_STRUCTURE_TYPE_APPLICATION_INFO, NULL, "nx2apro", 1, "nxnative", 1, VK_API_VERSION_1_3};
    VkInstanceCreateInfo ici = {VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, NULL, 0, &app, 0, NULL, 0, NULL};
    VkResult ir = ci ? ci(&ici, NULL, &in) : VK_ERROR_INITIALIZATION_FAILED;
    if (!ci || ir) {
        LOGW("vkCreateInstance: no entry point or %d", ir);
        tr("  %s: vkCreateInstance %s%d", what, ci ? "error " : "no entry point, ", ir);
        return 0;
    }
    PFN_vkEnumeratePhysicalDevices ep = (PFN_vkEnumeratePhysicalDevices)g(in, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties2 gp2 = (PFN_vkGetPhysicalDeviceProperties2)g(in, "vkGetPhysicalDeviceProperties2");
    PFN_vkDestroyInstance di = (PFN_vkDestroyInstance)g(in, "vkDestroyInstance");
    VkPhysicalDevice pd[8];
    uint32_t n = 8;
    VkResult er = ep ? ep(in, &n, pd) : VK_ERROR_INITIALIZATION_FAILED;
    if (er < 0) { LOGW("vkEnumeratePhysicalDevices: %d", er); tr("  %s: vkEnumeratePhysicalDevices %d", what, er); }
    for (uint32_t i = 0; er >= 0 && i < n; i++) {
        VkPhysicalDeviceDriverProperties drv = {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
        VkPhysicalDeviceProperties2 p = {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2};
        if (gp2) { p.pNext = &drv; gp2(pd[i], &p); }
        if (!out->n) {   // the first GPU is the one the host would pick
            out->id = drv.driverID; out->version = p.properties.driverVersion; out->api = p.properties.apiVersion;
            snprintf(out->name, sizeof out->name, "%s", drv.driverName);
            snprintf(out->device, sizeof out->device, "%s", p.properties.deviceName);
        }
        out->n++;
        LOGI("device %s, Vulkan %u.%u.%u", p.properties.deviceName, VK_API_VERSION_MAJOR(p.properties.apiVersion),
             VK_API_VERSION_MINOR(p.properties.apiVersion), VK_API_VERSION_PATCH(p.properties.apiVersion));
        tr("  %s: device %s, %s %u, driver 0x%x, Vulkan %u.%u.%u", what, p.properties.deviceName, drv.driverName,
           drv.driverID, p.properties.driverVersion, VK_API_VERSION_MAJOR(p.properties.apiVersion),
           VK_API_VERSION_MINOR(p.properties.apiVersion), VK_API_VERSION_PATCH(p.properties.apiVersion));
    }
    if (di) di(in, NULL);
    return out->n > 0;
}

JNIEXPORT jint JNICALL Java_com_nx_android_data_drivers_NativeDriverProbe_probe(
        JNIEnv *env, jclass cls, jstring jdriver, jstring jhooks, jstring jtrace) {
    (void)cls;
    const char *driver = (*env)->GetStringUTFChars(env, jdriver, NULL);
    const char *hooks = (*env)->GetStringUTFChars(env, jhooks, NULL);
    const char *tracePath = jtrace ? (*env)->GetStringUTFChars(env, jtrace, NULL) : NULL;
    int code = CODE_NOT_LOADED;

    if (tracePath) g_tr = fopen(tracePath, "a");
    tr("probe %s (hooks %s)", driver ? driver : "(none)", hooks ? hooks : "(none)");
    LOGI("probing %s (hooks %s)", driver ? driver : "(none)", hooks ? hooks : "(none)");

    void *at = dlopen("libadrenotools.so", RTLD_NOW | RTLD_LOCAL);
    tr("  dlopen libadrenotools.so: %p (%s)", at, at ? "ok" : dlerror());
    void *(*open_vk)(int, int, const char *, const char *, const char *, const char *, const char *, void **) =
            at ? (void *(*)(int, int, const char *, const char *, const char *, const char *, const char *, void **))
                    dlsym(at, "adrenotools_open_libvulkan") : NULL;
    if (!at || !open_vk) {
        LOGW("no loader: %s", at ? "no adrenotools_open_libvulkan" : dlerror());
        tr("  no loader: %s", at ? "no adrenotools_open_libvulkan" : dlerror());
        code = CODE_NO_LOADER;
        goto done;
    }

    // The driver's folder and file name: the loader opens the file from the folder (dlopen cannot use a path
    // the app does not own, and this one is the app's own files folder). The folder ends with a slash, as the
    // host hands it over (gfx_vk_core.c: drvdir): the loader joins the name onto it as it is.
    char dir[512] = "", name[256] = "";
    const char *slash = driver ? strrchr(driver, '/') : NULL;
    if (!slash) goto done;
    snprintf(dir, sizeof dir, "%.*s/", (int)(slash - driver), driver);
    snprintf(name, sizeof name, "%s", slash + 1);

    void *lib = open_vk(RTLD_NOW | RTLD_LOCAL, 1 /* ADRENOTOOLS_DRIVER_CUSTOM */, NULL, hooks, dir, name, NULL, NULL);
    tr("  open_libvulkan: %p", lib);
    if (!lib) {
        LOGW("the loader could not open %s%s", dir, name);
        tr("  the loader could not open %s%s (%s)", dir, name, dlerror() ? dlerror() : "no message");
        goto done;
    }

    PFN_vkGetInstanceProcAddr g = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
    if (!g) {
        LOGW("no vkGetInstanceProcAddr in %s", name);
        tr("  no vkGetInstanceProcAddr in %s", name);
        code = CODE_NO_ENTRY;
        goto done;
    }

    GpuInfo mine;
    int found = read_gpu(g, &mine, "custom");
    int has13 = mine.api >= VK_API_VERSION_1_3;   // the host's bar: a driver offers a Vulkan 1.3 GPU
    if (!found) { code = CODE_NOT_LOADED; goto done; }
    if (!has13) { code = CODE_NO_VULKAN_13; goto done; }

    // The system driver in the same process, for its own answer: the hook loads it in place of a custom driver
    // it could not load, so a custom driver that reports exactly what the system's does is the system's
    GpuInfo sys;
    void *syslib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr sg = syslib ? (PFN_vkGetInstanceProcAddr)dlsym(syslib, "vkGetInstanceProcAddr") : NULL;
    if (read_gpu(sg, &sys, "system") &&
        sys.id == mine.id && sys.version == mine.version && sys.api == mine.api &&
        !strcmp(sys.name, mine.name) && !strcmp(sys.device, mine.device)) {
        tr("  the loader's answer is the system driver's: %s was not loaded", name);
        LOGW("the loader fell back to the system driver for %s", name);
        code = CODE_NOT_LOADED;
        goto done;
    }
    code = CODE_OK;

done:
    LOGI("result %d", code);
    tr("  result %d", code);
    if (g_tr) { fclose(g_tr); g_tr = NULL; }
    if (tracePath) (*env)->ReleaseStringUTFChars(env, jtrace, tracePath);
    if (driver) (*env)->ReleaseStringUTFChars(env, jdriver, driver);
    if (hooks) (*env)->ReleaseStringUTFChars(env, jhooks, hooks);
    return code;
}
