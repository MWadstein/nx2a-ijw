// nv:: (the GPU driver glue layer beneath NVN: creates transfer memory, connects to the nvdrv service). NVN has been replaced wholesale with a host null device, so this layer has nothing to do.
// nv::SetGraphicsAllocator and nv::SetGraphicsDevtoolsAllocator are not taken over: the SDK's own setters only check their arguments and install the callbacks behind NvOsAlloc / Free / Realloc
// (on Switch 2 they also set up nn::gs's graphics allocator), which the SDK's movie extractor still allocates with.
#include "../host/hle.h"

static struct { void *mem; unsigned long size; int inited; } g_nv_pool;

#define WHY "NVN has been replaced wholesale with a host null device, so the driver glue layer has nothing to do"
HLE_FORCE("_ZN2nv18InitializeGraphicsEPvm", WHY "; pool recorded for nv::InitCheck / nv::GetGraphicsMemoryInfo", void, h_nv_Init, void *mem, unsigned long size) {
    g_nv_pool = (typeof(g_nv_pool)){mem, size, 1};
    LOG("nv::InitializeGraphics: pool %.2f MB, recorded (the host's graphics layer allocates its own)", size / 1048576.0);
}
HLE_FORCE("_ZN2nv16FinalizeGraphicsEv", WHY, void, h_nv_Fin, void) { g_nv_pool = (typeof(g_nv_pool)){0}; }
// nv::InitCheck aborts unless graphics are initialised; the SDK's own flag is never set because nv::InitializeGraphics runs on the host.
HLE_FORCE("_ZN2nv9InitCheckEv", WHY "; nv::InitializeGraphics recorded on the host", void, h_nv_InitCheck, void) {
    if (!g_nv_pool.inited) die("nv::InitCheck: graphics not initialised (nv::InitializeGraphics was not called)");
}
// Switch 2 (nn::gs) checks and GPU scheduling time query (no graphics server on the host).
HLE_FORCE("_ZN2nn2gs3sdk30CheckGraphicsSystemInitializedEPKcm", "the graphics system is the host's graphics layer, up from the start", void, h_gs_Check, const char *who, unsigned long n) { (void)who; (void)n; }
HLE_FORCE("_ZN2nn2gs3sdk27QueryApplicationGpuTimeSpanEPNS_8TimeSpanEmm", "application GPU scheduling time: the application is the only client of the host's GPU timeline",
          Result, h_gs_GpuTimeSpan, int64_t *out, uint64_t begin, uint64_t end) { *out = end > begin ? (int64_t)(end - begin) : 0; return RES_OK; }
// Graphics memory statistics (Webbed, GameMaker runner, SDK 12: its memory report at boot, main+0xbc21f0). The SDK's versions read the driver object InitializeGraphics never made
// (a null read at sdk+0x3e8b08). nv::MemoryInfo is 4 sizes (the game reads +0x0..+0x18), all 0 here: the host's memory is not the driver's
HLE_FORCE("_ZN2nv22DumpGraphicsMemoryInfoEv", WHY "; the dump goes to the host log", void, h_nv_DumpMem, void) {
    LOG("nv::DumpGraphicsMemoryInfo: pool %.2f MB, 0 used (host graphics layer)", g_nv_pool.size / 1048576.0);
}
HLE_FORCE("_ZN2nv21GetGraphicsMemoryInfoEPNS_10MemoryInfoE", WHY "; pool figures from nv::InitializeGraphics", void, h_nv_GetMem, uint64_t *info) {
    memset(info, 0, dm_sdk_ounce() ? 0x40 : 0x20);
    if (g_nv_pool.inited) { info[0] = g_nv_pool.size; info[2] = g_nv_pool.size; }
}
