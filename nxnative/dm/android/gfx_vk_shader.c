// Android port, Vulkan backend: the game's shaders (see gfx_vk.h).
// The bundle (written by dm/android/tools/shader_vk.py; its format in dm/android/tools/dmsv.py) is mapped read-only: entries sorted by key, each the SPIR-V of one Switch
// shader and its binary reflection. Version 2 stores each SPIR-V module as one zstd frame (dm/third_party/zstd), decompressed when the shader is first made (bundle_spv).
// The translator numbers every stage's bindings from 0 in set 0; at module creation each stage's bindings move to a set of its own (vertex 0, fragment 1,
// geometry 2, tessellation 3 / 4; compute 0) by rewriting the DescriptorSet decorations, so a program's stages never collide.
#include "gfx_vk.h"
#include "nvn_hmap.h"
#include "zstd.h"
#include "vk_spv_vertex.h"
#include "vk_spv_img_float.h"
#include <CommonCrypto/CommonDigest.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

// The two writable Vulkan products in the pack folder (the driver's pipeline cache and our prewarm records) used to be keyed only
// on the device and a constant. A re-port replaces the game's build and shaders but keeps those files, so stale records were handed
// to a different translator's driver state and crashed at startup. Hash-free identity: the loaded main build ID plus the bundle's
// size and mtime; both are available before either product is read, and a full digest of a ~1 GB bundle every boot is too costly.
void vk_cache_identity(uint8_t out[32]) {
    memset(out, 0, 32);
    const char *b = dm_main_build();
    if (b) strncpy((char *)out, b, 16);
    const char *p = getenv("DM_VK_SHADERS"); char buf[1024];
    if (!p) { const char *r = getenv("DM_ROOT"); snprintf(buf, sizeof buf, "%s/shaders.dmsv", r ? r : "."); p = buf; }
    struct stat st;
    if (!stat(p, &st)) {
        uint64_t size = (uint64_t)st.st_size;
        uint32_t sec = (uint32_t)st.st_mtim.tv_sec, nsec = (uint32_t)st.st_mtim.tv_nsec;
        memcpy(out + 16, &size, 8); memcpy(out + 24, &sec, 4); memcpy(out + 28, &nsec, 4);
    }
}

// spv_size: 0 = the SPIR-V is stored as it is (spv_len bytes; every version 1 entry), else a zstd frame of spv_len bytes that decompresses to spv_size (version 2 / 3)
typedef struct __attribute__((packed)) { uint64_t key; uint32_t stage, spv_off, spv_len, refl_off, refl_len, spv_size; } bent;
typedef struct __attribute__((packed)) { uint64_t key; uint32_t stage, spv_len; uint64_t spv_off, refl_off; uint32_t refl_len, spv_size; } bent3;
typedef struct { uint64_t key, spv_off, refl_off; uint32_t stage, spv_len, refl_len, spv_size; } bent_v;
static const uint8_t *g_bundle; static uint32_t g_ver, g_nent; static const uint8_t *g_ent;
static bent_v ent_read(const uint8_t *t, uint32_t ver, uint32_t i) {
    bent_v v;
    if (ver == 3) {
        bent3 e; memcpy(&e, t + 40ull * i, sizeof e);
        v = (bent_v){.key = e.key, .spv_off = e.spv_off, .refl_off = e.refl_off, .stage = e.stage, .spv_len = e.spv_len, .refl_len = e.refl_len, .spv_size = e.spv_size};
    } else {
        bent e; memcpy(&e, t + 32ull * i, sizeof e);
        v = (bent_v){.key = e.key, .spv_off = e.spv_off, .refl_off = e.refl_off, .stage = e.stage, .spv_len = e.spv_len, .refl_len = e.refl_len, .spv_size = e.spv_size};
    }
    return v;
}
// DM_VK_LAZY_SHADERS=1: when a shader is absent from shaders.dmsv, probe DM_ROOT/lazy_shaders/<key>.dmsv (single-entry DMSV written atomically by
// dm/android/tools/shader_lazy.py) instead of permanently poisoning the miss cache. Missing keys cool down for 250 ms between stat probes.
static int g_lazy_on; static char g_lazy_dir[1024];
typedef struct { uint64_t key, next_ns; } lazy_miss_t;
enum { NLAZY_MISS = 512 };
static lazy_miss_t g_lazy_miss[NLAZY_MISS];
static uint64_t mono_ns(void) { struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec; }
static int lazy_miss_active(uint64_t key, uint64_t now) { const lazy_miss_t *m = &g_lazy_miss[(key ^ (key >> 32)) & (NLAZY_MISS - 1)]; return m->key == key && now < m->next_ns; }
static void lazy_miss_mark(uint64_t key, uint64_t now) { lazy_miss_t *m = &g_lazy_miss[(key ^ (key >> 32)) & (NLAZY_MISS - 1)]; m->key = key; m->next_ns = now + 250000000ull; }
static void lazy_init(void) {
    const char *e = getenv("DM_VK_LAZY_SHADERS"); g_lazy_on = e && atoi(e) != 0;
    if (!g_lazy_on) return;
    const char *r = getenv("DM_ROOT"); snprintf(g_lazy_dir, sizeof g_lazy_dir, "%s/lazy_shaders", r ? r : ".");
    VKLOG("shaders: lazy overlay enabled (%s, DM_VK_LAZY_SHADERS=1)", g_lazy_dir);
}
static int lazy_peek_stage(uint64_t key) {
    if (!g_lazy_on) return -1;
    char path[1100]; snprintf(path, sizeof path, "%s/%016llx.dmsv", g_lazy_dir, (unsigned long long)key);
    int fd = open(path, O_RDONLY | O_CLOEXEC); if (fd < 0) return -1;
    uint8_t hdr[52]; ssize_t nr = read(fd, hdr, sizeof hdr); close(fd);
    if (nr < 44 || memcmp(hdr, "DMSV", 4)) return -1;
    uint32_t ver, n; memcpy(&ver, hdr + 4, 4); memcpy(&n, hdr + 8, 4);
    if (ver < 1 || ver > 3 || n != 1 || (ver == 3 && nr < 52)) return -1;
    bent_v e = ent_read(hdr + 12, ver, 0);
    if (e.key != key || e.stage > 7) return -1;
    return (int)e.stage;
}
// Validate only the index before publishing pointers into the mapping. Payloads
// and reflection headers stay untouched until their shader is requested.
void vk_shaders_open(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC); struct stat st;
    if (fd < 0 || fstat(fd, &st)) { if (getenv("DM_GL_ACTIVE")) VKLOG("no shader bundle at %s: an OpenGL ES game (gl_android.c) needs none", path);
                                    else VKLOG("[RED] no shader bundle at %s: nothing will be drawn", path); if (fd >= 0) close(fd); return; }
    const uint8_t *b = st.st_size >= 12 ? mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_SHARED, fd, 0) : MAP_FAILED; close(fd);
    if (b == MAP_FAILED || memcmp(b, "DMSV", 4)) { VKLOG("[RED] %s is not a shader bundle", path); if (b != MAP_FAILED) munmap((void *)b, (size_t)st.st_size); return; }
    uint32_t ver, n, nz = 0, bad = 0; memcpy(&ver, b + 4, 4); memcpy(&n, b + 8, 4); uint64_t sz = (uint64_t)st.st_size, raw = 0, stored = 0;
    if (ver < 1 || ver > 3) { VKLOG("[RED] %s: shader bundle version %u, this host reads 1, 2 and 3: nothing will be drawn", path, ver); munmap((void *)b, (size_t)sz); return; }
    uint64_t esz = ver == 3 ? 40ull : 32ull, table_end = 12 + esz * n, prev_key = 0;
    if (table_end > sz) bad = 1;
    else for (uint32_t i = 0; i < n; i++) { bent_v e = ent_read(b + 12, ver, i);
        if (e.stage > 7 || (i && e.key <= prev_key) || (ver == 1 && e.spv_size) ||
            e.spv_off < table_end || e.spv_off > sz || e.spv_len > sz - e.spv_off ||
            e.refl_off < table_end || e.refl_off > sz || e.refl_len > sz - e.refl_off || e.refl_len < 20) { bad++; continue; }
        prev_key = e.key;
        raw += e.spv_size ? e.spv_size : e.spv_len; stored += e.spv_len; nz += e.spv_size != 0; }
    if (bad) { VKLOG("[RED] %s: invalid shader index (%u bad records, %u shaders, %llu bytes): nothing will be drawn", path, bad, n, (unsigned long long)sz); munmap((void *)b, (size_t)sz); return; }
    g_bundle = b; g_ver = ver; g_nent = n; g_ent = b + 12;
    VKLOG("shader bundle %s: version %u, %u shaders (%u zstd-compressed), %.1f MB; SPIR-V %.1f MB stored, %.1f MB decompressed", path, ver, n, nz, sz / 1048576.0, stored / 1048576.0, raw / 1048576.0);
}
static void bundle_open_once(void) {
    lazy_init();
    const char *p = getenv("DM_VK_SHADERS"); char buf[1024];
    if (!p) { const char *r = getenv("DM_ROOT"); snprintf(buf, sizeof buf, "%s/shaders.dmsv", r ? r : "."); p = buf; }
    vk_shaders_open(p);
}
// once, and every caller waits until it is open: the replay and the prewarm threads both look shaders up at start, and a lookup that ran before the bundle
// was open cached its shader as missing for good (every draw skipped as "no program" in some runs)
static void bundle_auto(void) { static pthread_once_t once = PTHREAD_ONCE_INIT; pthread_once(&once, bundle_open_once); }
int vk_shader_keys(uint32_t stage, uint64_t *out, int max) {   // the bundle's shaders of one stage (gfx_vk_exec.c compute_warm)
    bundle_auto(); int n = 0;
    for (uint32_t i = 0; i < g_nent && n < max; i++) { bent_v e = ent_read(g_ent, g_ver, i); if (e.stage == stage) out[n++] = e.key; }
    return n;
}
static int find(uint64_t key, bent_v *out) {
    uint32_t lo = 0, hi = g_nent; size_t esz = g_ver == 3 ? 40 : 32;
    while (lo < hi) { uint32_t m = (lo + hi) / 2; uint64_t k; memcpy(&k, g_ent + esz * m, 8); if (k < key) lo = m + 1; else hi = m; }
    if (lo < g_nent) { uint64_t k; memcpy(&k, g_ent + esz * lo, 8); if (k == key) { if (out) *out = ent_read(g_ent, g_ver, lo); return 1; } }
    return 0;
}
int vk_shader_stage(uint64_t key) { bundle_auto(); bent_v e; return g_bundle && find(key, &e) ? (int)e.stage : lazy_peek_stage(key); }   // the NVN stage the bundle (or lazy overlay) has this shader as
// A shader's SPIR-V as the host's own copy (patched at module creation, then kept for the variants: vkshader_t spv), copied out of the mapping or decompressed from its zstd
// frame. Called outside g_sh_mu: the replay thread looks its shaders up under that lock while the prewarm threads make theirs. Decompression contexts (94 KB each) are kept
// for the next shader, one per thread decompressing at once. NULL, logged, when the module is not SPIR-V of its entry's length
static ZSTD_DCtx *g_dctx[8]; static int g_ndctx; static pthread_mutex_t g_dctx_mu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_unz_n, g_unz_bytes, g_unz_ns;   // modules decompressed, their bytes, the time it took (the log line at 64, 128, 256 ...)
static uint32_t *decode_spv(const uint8_t *base, const bent_v *e, uint32_t *nw) {
    uint32_t n = e->spv_size ? e->spv_size : e->spv_len, *w = n >= 20 && !(n & 3) ? malloc(n) : NULL; size_t r = n; char why[96] = "";
    if (w && !e->spv_size) memcpy(w, base + e->spv_off, n);
    else if (w) {
        struct timespec a, b; clock_gettime(CLOCK_MONOTONIC, &a);
        ZSTD_DCtx *dc = NULL; pthread_mutex_lock(&g_dctx_mu); if (g_ndctx) dc = g_dctx[--g_ndctx]; pthread_mutex_unlock(&g_dctx_mu);
        if (!dc) dc = ZSTD_createDCtx();
        r = dc ? ZSTD_decompressDCtx(dc, w, n, base + e->spv_off, e->spv_len) : 0;   // checks the frame's checksum too
        pthread_mutex_lock(&g_dctx_mu); if (dc && g_ndctx < 8) { g_dctx[g_ndctx++] = dc; dc = NULL; } pthread_mutex_unlock(&g_dctx_mu); ZSTD_freeDCtx(dc);
        clock_gettime(CLOCK_MONOTONIC, &b);
        uint64_t k = __atomic_add_fetch(&g_unz_n, 1, __ATOMIC_RELAXED), by = __atomic_add_fetch(&g_unz_bytes, n, __ATOMIC_RELAXED),
                 ns = __atomic_add_fetch(&g_unz_ns, (uint64_t)((b.tv_sec - a.tv_sec) * 1000000000ll + (b.tv_nsec - a.tv_nsec)), __ATOMIC_RELAXED);
        if (k >= 64 && !(k & (k - 1))) VKLOG("shaders: %llu decompressed so far, %.1f MB of SPIR-V in %.1f ms", (unsigned long long)k, by / 1048576.0, ns / 1e6);
    }
    if (!w) snprintf(why, sizeof why, "%u bytes of SPIR-V in its entry, not a module", n);
    else if (ZSTD_isError(r)) snprintf(why, sizeof why, "its SPIR-V does not decompress (zstd error %d, zstd_errors.h)", (int)ZSTD_getErrorCode(r));
    else if (r != n) snprintf(why, sizeof why, "its SPIR-V decompresses to %zu bytes, its entry says %u", r, n);
    else if (w[0] != 0x07230203) snprintf(why, sizeof why, "not SPIR-V (first word %#x)", w[0]);
    else if (w[4]) snprintf(why, sizeof why, "invalid SPIR-V schema %u", w[4]);
    else if (w[1] < 0x10000 || w[1] > 0x10400 || (w[1] & 0xff)) snprintf(why, sizeof why, "unsupported SPIR-V version %#x", w[1]);
    // Our translator emits SPIR-V 1.3 for Vulkan 1.1; check framing before any
    // runtime patcher walks instructions. This is not semantic spirv-val.
    if (!*why) for (uint32_t at = 5; at < n / 4;) {
        uint32_t count = w[at] >> 16;
        if (!count || count > n / 4 - at) { snprintf(why, sizeof why, "invalid SPIR-V instruction at word %u", at); break; }
        at += count;
    }
    if (*why) { VKLOG("[RED] shader %016llx: %s: left out as if missing", (unsigned long long)e->key, why); free(w); return NULL; }
    *nw = n / 4; return w;
}
static uint32_t *bundle_spv(const bent_v *e, uint32_t *nw) { return decode_spv(g_bundle, e, nw); }
static int lazy_load_file(uint64_t key, uint32_t **spv_out, uint32_t *nw_out, uint8_t **refl_out, uint32_t *refl_len_out) {
    if (!g_lazy_on) return 0;
    char path[1100]; snprintf(path, sizeof path, "%s/%016llx.dmsv", g_lazy_dir, (unsigned long long)key);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat st;
    if (fstat(fd, &st) || st.st_size < 44 || st.st_size > (64 << 20)) { close(fd); VKLOG("[RED] lazy shader %s: invalid size", path); return 0; }
    size_t sz = (size_t)st.st_size;
    const uint8_t *b = mmap(NULL, sz, PROT_READ, MAP_SHARED, fd, 0); close(fd);
    if (b == MAP_FAILED) return 0;
    uint32_t ver = 0, n = 0;
    if (memcmp(b, "DMSV", 4)) { VKLOG("[RED] lazy shader %s: not a DMSV file", path); munmap((void *)b, sz); return 0; }
    memcpy(&ver, b + 4, 4); memcpy(&n, b + 8, 4);
    uint64_t hdr_sz = ver == 3 ? 52ull : 44ull;
    if (ver < 1 || ver > 3 || n != 1 || sz < hdr_sz) { VKLOG("[RED] lazy shader %s: invalid DMSV record", path); munmap((void *)b, sz); return 0; }
    bent_v e = ent_read(b + 12, ver, 0);
    if (e.key != key || e.stage > 7 || (ver == 1 && e.spv_size) ||
        e.spv_off < hdr_sz || e.spv_off > sz || e.spv_len > sz - e.spv_off ||
        e.refl_off < hdr_sz || e.refl_off > sz || e.refl_len > sz - e.refl_off || e.refl_len < 20) {
        VKLOG("[RED] lazy shader %s: invalid DMSV record", path); munmap((void *)b, sz); return 0;
    }
    uint32_t nw = 0, *w = decode_spv(b, &e, &nw);
    if (!w) { munmap((void *)b, sz); return 0; }
    uint8_t *rb = malloc(e.refl_len);
    if (!rb) { free(w); munmap((void *)b, sz); return 0; }
    memcpy(rb, b + e.refl_off, e.refl_len);
    munmap((void *)b, sz);
    *spv_out = w; *nw_out = nw; *refl_out = rb; *refl_len_out = e.refl_len;
    return 1;
}

// Run-time capture: a shader a draw needs that the bundle does not have is saved as DM_ROOT/captured_shaders/<key>.bin ("DMSC", u32 control length, u32 code length, the control
// section as its key hashed it, the code area), and the porter translates the folder into the bundle at the next port (porter/pipeline.py, shader_vk.py --capture).
// Xenoblade Chronicles 3 sets hundreds of programs whose code is in no game file (GLSLC outputs of its Firehawk effects, and vertex / pixel shaders of models: a machine near
// the camera in Everlight Plain drew as a black silhouette, its depth pre-pass drawn and its G-buffer draw skipped); 51 of them in the opening and the first field.
// The game may free a control section once SetShaders returns, so SetShaders keeps a copy of each one the bundle lacks (shader_set); the file is written only when a draw misses
// the key (vk_shader_missing) and the code area then still hashes to it
typedef struct { uint64_t key, data; uint32_t nctl, ncode; uint8_t *ctl; } pend_t;
enum { NPEND = 4096, NHMMA = 256 };
static pend_t g_pend[NPEND]; static unsigned g_npend; static pthread_mutex_t g_pend_mu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_hmma_keys[NHMMA]; static uint8_t g_hmma_flags[NHMMA]; static unsigned g_nhmma; static pthread_mutex_t g_hmma_mu = PTHREAD_MUTEX_INITIALIZER;
static void hmma_key_add(uint64_t key, uint8_t flags) {
    pthread_mutex_lock(&g_hmma_mu);
    for (unsigned i = 0; i < g_nhmma; i++) if (g_hmma_keys[i] == key) { g_hmma_flags[i] |= flags; pthread_mutex_unlock(&g_hmma_mu); return; }
    if (g_nhmma < NHMMA) { g_hmma_keys[g_nhmma] = key; g_hmma_flags[g_nhmma] = flags; g_nhmma++; }
    pthread_mutex_unlock(&g_hmma_mu);
}
int vk_shader_has_hmma(uint64_t key) {
    pthread_mutex_lock(&g_hmma_mu);
    int found = 0; for (unsigned i = 0; i < g_nhmma; i++) if (g_hmma_keys[i] == key) { found = g_hmma_flags[i]; break; }
    pthread_mutex_unlock(&g_hmma_mu);
    return found;
}
static void shader_set(const uint8_t k[8], const void *control, uint64_t data, uint32_t ncode) {
    uint64_t key = 0; for (int i = 0; i < 8; i++) key = key << 8 | k[i];
    if (!key || !control || !data || !ncode || ncode >= (1u << 24)) return;
    if (dm_sdk_ounce() && nvn_ctl_is_nvn2(control) && ncode >= 16) {
        uint32_t own = 0; memcpy(&own, (const uint8_t *)control + 0x30, 4);
        if ((own == 0 || own >= 0x57) && ((const uint8_t *)control)[0x56] == 5) {
            const uint8_t *code = (const uint8_t *)(uintptr_t)data;
            int has_hmma = 0, has_pow = 0, sq_hits = 0;
            for (size_t o = 0; o + 16 <= ncode; o += 16) {
                uint64_t lo, hi; memcpy(&lo, code + o, 8); memcpy(&hi, code + o + 8, 8);
                unsigned op = lo & 0xfff;
                if (op == 0x23c) has_hmma = 1;
                if ((lo & 0x1ff) == 0x108 && ((hi >> 10) & 0x3f) - 2 < 2) has_pow = 1;   // MUFU.EX2 / LG2
                if (sq_hits < 8 && (op == 0x220 || op == 0x232)) {   // FMUL / HMUL2 x * |x| (agl_ndsr_vr / _vr_light)
                    unsigned ra = (lo >> 24) & 0xff, rb = (lo >> 32) & 0xff;
                    if (ra == rb && ra != 0xff && ((hi >> 9) & 1) != ((lo >> 62) & 1) &&
                        (op != 0x232 || ((hi >> 10) & 3) == ((lo >> 60) & 3))) sq_hits++;
                }
            }
            if (has_hmma) {
                uint8_t fl = (uint8_t)(1 | (sq_hits >= 8 && !has_pow ? 2 : 0));
                hmma_key_add(key, fl);
                VKLOG("upscaler: detected HMMA compute shader %016llx (ncode %u%s)", (unsigned long long)key, ncode, (fl & 2) ? ", sqrt-input" : "");
            }
        }
    }
    if (vk_shader_stage(key) >= 0) return;
    uint32_t nctl = 0, code_len = 0; nvn_ctl_lens(control, &nctl, &code_len); (void)code_len;
    if (nvn_ctl_is_nvn2(control)) {
        uint32_t own = 0; memcpy(&own, (const uint8_t *)control + 0x30, 4);
        nctl = own >= 0xd0 && own <= 0x880 ? own : 0xd0;   // keep full NVN2 control metadata (+0x56 stage, +0x58 local/shared, +0xa9..+0xbb compute layout)
    }
    if (!nctl) return;
    uint8_t *c = malloc(nctl); if (!c) return; memcpy(c, control, nctl);
    pthread_mutex_lock(&g_pend_mu);
    pend_t *p = &g_pend[g_npend++ % NPEND]; free(p->ctl); *p = (pend_t){key, data, nctl, ncode, c};   // the oldest goes: a draw needs a program soon after it is set
    pthread_mutex_unlock(&g_pend_mu);
}
__attribute__((constructor)) static void shader_set_on(void) { extern void (*g_nvn_on_shader)(const uint8_t *, const void *, uint64_t, uint32_t); g_nvn_on_shader = shader_set; }
void vk_shader_missing(uint64_t key) {
    pend_t p = {0};
    pthread_mutex_lock(&g_pend_mu);
    for (unsigned i = 0; i < NPEND && i < g_npend; i++) if (g_pend[i].key == key && g_pend[i].ctl) { p = g_pend[i]; p.ctl = malloc(p.nctl); if (p.ctl) memcpy(p.ctl, g_pend[i].ctl, p.nctl); break; }
    pthread_mutex_unlock(&g_pend_mu);
    if (!p.ctl) { VKLOG("[RED] shader %016llx is not in the bundle (and was not set while the capture could see it)", (unsigned long long)key); return; }
    uint8_t md[CC_SHA256_DIGEST_LENGTH]; CC_SHA256_CTX hc; CC_SHA256_Init(&hc);
    if (nvn_ctl_is_nvn2(p.ctl) && p.nctl >= 0x34) {
        uint8_t ctl[0x48]; uint32_t hl = p.nctl < sizeof ctl ? p.nctl : (uint32_t)sizeof ctl;
        memcpy(ctl, p.ctl, hl); memset(ctl + 0x30, 0, 4);
        CC_SHA256_Update(&hc, ctl, hl);
    } else CC_SHA256_Update(&hc, p.ctl, p.nctl);
    CC_SHA256_Update(&hc, (const void *)(uintptr_t)p.data, p.ncode); CC_SHA256_Final(md, &hc);
    uint64_t now = 0; for (int i = 0; i < 8; i++) now = now << 8 | md[i];
    if (now != key) { VKLOG("[RED] shader %016llx is not in the bundle; its code area changed since SetShaders, not saved", (unsigned long long)key); free(p.ctl); return; }
    const char *r = getenv("DM_ROOT"); char dir[1024], path[1100], tmp[1110]; snprintf(dir, sizeof dir, "%s/captured_shaders", r ? r : "."); mkdir(dir, 0755);
    snprintf(path, sizeof path, "%s/%016llx.bin", dir, (unsigned long long)key); snprintf(tmp, sizeof tmp, "%s.part", path);
    struct stat st; if (!stat(path, &st)) { VKLOG("[RED] shader %016llx is not in the bundle: captured in %s by an earlier run, the next port translates it", (unsigned long long)key, path); free(p.ctl); return; }
    FILE *f = fopen(tmp, "wb"); uint32_t hdr[3] = {0x43534d44, p.nctl, p.ncode};   // "DMSC"
    int ok = f && fwrite(hdr, 1, 12, f) == 12 && fwrite(p.ctl, 1, p.nctl, f) == p.nctl && fwrite((const void *)(uintptr_t)p.data, 1, p.ncode, f) == p.ncode;
    if (f && fclose(f)) ok = 0;
    if (!ok || rename(tmp, path)) { VKLOG("[RED] shader %016llx is not in the bundle, and %s could not be written", (unsigned long long)key, path); unlink(tmp); }
    else VKLOG("[RED] shader %016llx is not in the bundle: saved to %s, the next port translates it", (unsigned long long)key, path);
    free(p.ctl);
}
static VkShaderStageFlags stage_flag(int st) {
    switch (st) { case 0: return VK_SHADER_STAGE_VERTEX_BIT; case 1: return VK_SHADER_STAGE_FRAGMENT_BIT; case 2: return VK_SHADER_STAGE_GEOMETRY_BIT;
                  case 3: return VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT; case 4: return VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
                  case 6: return VK_SHADER_STAGE_TASK_BIT_EXT; case 7: return VK_SHADER_STAGE_MESH_BIT_EXT; default: return VK_SHADER_STAGE_COMPUTE_BIT; }
}
static int set_of(int st) { return st == 5 || st == 0 || st == 7 ? 0 : st == 1 ? 1 : st == 2 || st == 6 ? 2 : st; }
static VkDescriptorType desc_type(int d) {
    switch (d) { case RD_UBO: return VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER; case RD_SSBO: return VK_DESCRIPTOR_TYPE_STORAGE_BUFFER; case RD_SAMPLED: return VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                 case RD_STORAGE: return VK_DESCRIPTOR_TYPE_STORAGE_IMAGE; case RD_TBUF: return VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER; case RD_STORAGE_TBUF: return VK_DESCRIPTOR_TYPE_STORAGE_TEXEL_BUFFER;
                 case RD_IMAGE: return VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE; default: return VK_DESCRIPTOR_TYPE_SAMPLER; }
}
// Stage interfaces. Vulkan requires every input location of a stage to be declared as an output of the stage before it (VUID-RuntimeSpirv-OpEntryPoint-08743);
// the translator writes each stage apart, so a stage may read locations the one before never declares. Xenoblade Chronicles 3's passthrough geometry shaders
// (written out as ordinary ones, forwarding all 16 attributes) follow vertex shaders with two outputs, and Adreno refused those pipelines (VK_ERROR_UNKNOWN).
// The earlier stage then gets a variant that declares the missing vec4 outputs and leaves them unwritten; a vertex shader's variant then stores (0, 0, 0, 1) to them
// as to its own outputs (spv_vs_init), the values Maxwell gives unwritten outputs, where Vulkan leaves them undefined.
static int spv_is_vec4(const uint32_t *w, uint32_t fn, uint32_t t) {   // a vec4 of 32-bit floats, or an array of them (per-vertex inputs)
    for (int depth = 0; depth < 3; depth++) { uint32_t i = 5, found = 0;
        while (i < fn) { uint32_t n = w[i] >> 16; if (!n) return 0; if (w[i + 1] == t && ((w[i] & 0xffff) == 23 || (w[i] & 0xffff) == 28 || (w[i] & 0xffff) == 32)) { found = i; break; } i += n; }
        if (!found) return 0; uint32_t op = w[found] & 0xffff;
        if (op == 32) { t = w[found + 3]; continue; }   // OpTypePointer
        if (op == 28) { t = w[found + 2]; continue; }   // OpTypeArray
        if (w[found + 3] != 4) return 0; for (i = 5; i < fn;) { if ((w[i] & 0xffff) == 22 && w[i + 1] == w[found + 2]) return w[i + 2] == 32; i += w[i] >> 16; } return 0; }
    return 0;
}
static void spv_io_locs(const uint32_t *w, uint32_t nw, uint32_t *in, uint32_t *out) {
    *in = *out = 0; uint32_t fn = nw;
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16; if (!n) return; if ((w[i] & 0xffff) == 54) { fn = i; break; } i += n; }
    for (uint32_t i = 5; i < fn;) { uint32_t n = w[i] >> 16;
        if ((w[i] & 0xffff) == 71 && n == 4 && w[i + 2] == 30 && w[i + 3] < 32) {   // OpDecorate Location
            uint32_t v = w[i + 1];
            for (uint32_t j = 5; j < fn;) { uint32_t m = w[j] >> 16; if ((w[j] & 0xffff) == 59 && w[j + 2] == v) {
                    if (spv_is_vec4(w, fn, w[j + 1])) { if (w[j + 3] == 1) *in |= 1u << w[i + 3]; else if (w[j + 3] == 3) *out |= 1u << w[i + 3]; }
                    else if (w[j + 3] == 3) *out |= 1u << w[i + 3];   // an output of another type still takes its location
                    break; }
                j += m; } }
        i += n; }
}
// A vertex shader's outputs start as (0, 0, 0, 1), as on Maxwell: the translator stores only the components the shader writes and Vulkan leaves the rest
// undefined (dmsh_build.py vs_init does the same for the Apple chain, found on Link's Awakening's lighting). Pokémon Legends: Arceus's deferred lighting draws
// with vertex shader 1327af7c2b78070e, which writes out0.xy only, and its pixel shaders divide by in0.w: every lit pixel was wrong (a washed-out picture,
// dark hair and cloth turned white). Each vec4 output with a Location gets that value stored at the entry point's start. NULL when the module is not as expected
static uint32_t *spv_vs_init(const uint32_t *w, uint32_t nw, uint32_t *onw) {
    uint32_t bound = w[3], fn = 0, ep = 0, f32 = 0, v4 = 0, c0 = 0, c1 = 0; uint8_t *ptr = calloc(bound, 1), *loc = calloc(bound, 1); uint32_t vars[32], nv = 0;
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) goto fail;
        if (op == 54) { fn = i; break; }
        if (op == 15 && n >= 3 && w[i + 1] == 0) ep = w[i + 2];   // OpEntryPoint Vertex
        if (op == 22 && n == 3 && w[i + 2] == 32) f32 = w[i + 1];
        if (op == 23 && n == 4 && w[i + 2] == f32 && w[i + 3] == 4 && f32) v4 = w[i + 1];
        if (op == 32 && n == 4 && w[i + 2] == 3 && v4 && w[i + 3] == v4 && w[i + 1] < bound) ptr[w[i + 1]] = 1;   // OpTypePointer Output vec4
        if (op == 43 && n == 4 && w[i + 1] == f32 && f32) { if (w[i + 3] == 0) c0 = w[i + 2]; else if (w[i + 3] == 0x3f800000) c1 = w[i + 2]; }
        if (op == 71 && n == 4 && w[i + 2] == 30 && w[i + 1] < bound) loc[w[i + 1]] = 1;   // Location
        i += n; }
    if (!fn || !ep || !v4) goto fail;
    for (uint32_t i = 5; i < fn;) { uint32_t n = w[i] >> 16; if ((w[i] & 0xffff) == 59 && n >= 4 && w[i + 3] == 3 && w[i + 1] < bound && ptr[w[i + 1]] && w[i + 2] < bound && loc[w[i + 2]] && nv < 32) vars[nv++] = w[i + 2]; i += n; }
    if (!nv) goto fail;
    uint32_t at = 0;   // the entry point's first block, after its OpVariables
    for (uint32_t i = fn; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n) goto fail;
        if (op == 54 && w[i + 2] == ep) { uint32_t j = i + n; while (j < nw && (w[j] & 0xffff) != 248) j += w[j] >> 16; j += 2;
            while (j < nw && ((w[j] & 0xffff) == 59 || (w[j] & 0xffff) == 8 || (w[j] & 0xffff) == 317)) j += w[j] >> 16; at = j; break; }
        i += n; }
    if (!at || at >= nw) goto fail;
    uint32_t dec[16], nd = 0, id = bound;
    if (!c0) { c0 = id++; dec[nd++] = 4u << 16 | 43; dec[nd++] = f32; dec[nd++] = c0; dec[nd++] = 0; }
    if (!c1) { c1 = id++; dec[nd++] = 4u << 16 | 43; dec[nd++] = f32; dec[nd++] = c1; dec[nd++] = 0x3f800000; }
    uint32_t cv = id++; dec[nd++] = 7u << 16 | 44; dec[nd++] = v4; dec[nd++] = cv; dec[nd++] = c0; dec[nd++] = c0; dec[nd++] = c0; dec[nd++] = c1;   // OpConstantComposite
    uint32_t *o = malloc(((size_t)nw + nd + 3 * nv) * 4), no = 0;
    memcpy(o, w, (size_t)fn * 4); no = fn; o[3] = id;
    memcpy(&o[no], dec, nd * 4); no += nd;
    memcpy(&o[no], &w[fn], (size_t)(at - fn) * 4); no += at - fn;
    for (uint32_t k = 0; k < nv; k++) { o[no++] = 3u << 16 | 62; o[no++] = vars[k]; o[no++] = cv; }   // OpStore
    memcpy(&o[no], &w[at], (size_t)(nw - at) * 4); no += nw - at;
    free(ptr); free(loc); *onw = no; return o;
fail:
    free(ptr); free(loc); return NULL;
}
static uint32_t *spv_add_outputs(const uint32_t *w, uint32_t nw, uint32_t mask, uint32_t *onw) {
    uint32_t fn = nw, ep = 0, lastdec = 0, bound = w[3], f32 = 0, v4 = 0, pv4 = 0;
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n) return NULL; if (op == 54) { fn = i; break; }
        if (op == 15 && !ep) ep = i; if (op == 71 || op == 72) lastdec = i + n;
        if (op == 22 && w[i + 2] == 32) f32 = w[i + 1];
        i += n; }
    if (!ep || !lastdec || !f32) return NULL;
    for (uint32_t i = 5; i < fn;) { if ((w[i] & 0xffff) == 23 && w[i + 2] == f32 && w[i + 3] == 4) v4 = w[i + 1]; i += w[i] >> 16; }
    if (v4) for (uint32_t i = 5; i < fn;) { if ((w[i] & 0xffff) == 32 && w[i + 2] == 3 && w[i + 3] == v4) pv4 = w[i + 1]; i += w[i] >> 16; }
    int k = __builtin_popcount(mask); uint32_t ids[32], nid = 0;
    uint32_t *o = malloc(((size_t)nw + 16 * k + 16) * 4), no = 5; memcpy(o, w, 20);
    for (int l = 0; l < 32; l++) if (mask >> l & 1) ids[nid++] = bound++;
    uint32_t tv4 = v4 ? v4 : bound++, tpv4 = pv4 ? pv4 : bound++;
    for (uint32_t i = 5; i < fn;) { uint32_t n = w[i] >> 16;
        if (i == ep) { o[no++] = (n + nid) << 16 | 15; memcpy(&o[no], &w[i + 1], (n - 1) * 4); no += n - 1; memcpy(&o[no], ids, nid * 4); no += nid; }   // the entry point lists them
        else { memcpy(&o[no], &w[i], n * 4); no += n; }
        i += n;
        if (i == lastdec) { uint32_t q = 0; for (int l = 0; l < 32; l++) if (mask >> l & 1) { o[no++] = 4u << 16 | 71; o[no++] = ids[q++]; o[no++] = 30; o[no++] = (uint32_t)l; } }   // Location
    }
    if (!v4) { o[no++] = 4u << 16 | 23; o[no++] = tv4; o[no++] = f32; o[no++] = 4; }
    if (!pv4) { o[no++] = 4u << 16 | 32; o[no++] = tpv4; o[no++] = 3; o[no++] = tv4; }
    for (uint32_t q = 0; q < nid; q++) { o[no++] = 4u << 16 | 59; o[no++] = tpv4; o[no++] = ids[q]; o[no++] = 3; }   // OpVariable Output
    memcpy(&o[no], &w[fn], (nw - fn) * 4); no += nw - fn;
    o[3] = bound; *onw = no; return o;
}
typedef struct { uint32_t blk, ptr, gen, alias, neg, add_l, add_r, sub_l, sub_r; } lerp_id_t;
typedef struct { uint32_t blk, val, gen; } lerp_ptr_t;
static uint32_t lerp_unwrap(const lerp_id_t *ids, uint32_t bound, uint32_t blk, uint32_t x) {
    for (int hop = 0; hop < 8 && x < bound && ids[x].blk == blk && ids[x].alias; hop++) x = ids[x].alias;
    return x;
}
static int lerp_same(const lerp_id_t *ids, uint32_t bound, uint32_t blk, uint32_t x, uint32_t y) {
    uint32_t ux = lerp_unwrap(ids, bound, blk, x), uy = lerp_unwrap(ids, bound, blk, y);
    if (ux == uy) return 1;
    if (ux < bound && uy < bound && ids[ux].blk == blk && ids[uy].blk == blk &&
        ids[ux].ptr && ids[ux].ptr == ids[uy].ptr && ids[ux].gen == ids[uy].gen) return 1;
    return 0;
}
static uint32_t lerp_match_diff(const lerp_id_t *ids, uint32_t bound, uint32_t blk, uint32_t cand, uint32_t a) {
    uint32_t d = lerp_unwrap(ids, bound, blk, cand);
    if (d >= bound || ids[d].blk != blk) return 0;
    if (ids[d].sub_l && lerp_same(ids, bound, blk, ids[d].sub_r, a)) return ids[d].sub_l;
    if (ids[d].add_l) {
        uint32_t ul = lerp_unwrap(ids, bound, blk, ids[d].add_l);
        if (ul < bound && ids[ul].blk == blk && ids[ul].neg && lerp_same(ids, bound, blk, ids[ul].neg, a)) return ids[d].add_r;
        uint32_t ur = lerp_unwrap(ids, bound, blk, ids[d].add_r);
        if (ur < bound && ids[ur].blk == blk && ids[ur].neg && lerp_same(ids, bound, blk, ids[ur].neg, a)) return ids[d].add_l;
    }
    return 0;
}
static uint32_t *spv_nan_lerp(const uint32_t *w, uint32_t nw, uint32_t *onw) {
    uint32_t bound = w[3], fn = nw, glsl = 0, f32 = 0, bty = 0;
    if (!bound) return NULL;
    for (uint32_t i = 5; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) return NULL;
        if (op == 54) { fn = i; break; }
        if (op == 11 && n >= 3 && !memcmp(&w[i + 2], "GLSL.std.450", 12)) glsl = w[i + 1];
        else if (op == 22 && n == 3 && w[i + 2] == 32) f32 = w[i + 1];
        else if (op == 20 && n == 2) bty = w[i + 1];
        i += n;
    }
    if (!glsl || !f32 || fn == nw) return NULL;
    uint32_t nfma = 0;
    for (uint32_t i = fn; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) return NULL;
        if (op == 12 && n == 8 && w[i + 1] == f32 && w[i + 3] == glsl && w[i + 4] == 50) nfma++;
        i += n;
    }
    if (!nfma) return NULL;
    lerp_id_t *ids = calloc(bound, sizeof *ids);
    lerp_ptr_t *ptrs = calloc(bound, sizeof *ptrs);
    uint32_t *o = malloc(((size_t)nw + 2 + 10 * (size_t)nfma) * 4);
    if (!ids || !ptrs || !o) { free(ids); free(ptrs); free(o); return NULL; }
    uint32_t new_bound = bound, no = 0, blk = 0, hits = 0;
    memcpy(o, w, (size_t)fn * 4); no = fn;
    int add_bty = !bty;
    if (add_bty) { bty = new_bound++; o[no++] = 2u << 16 | 20; o[no++] = bty; }
    for (uint32_t i = fn; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 248) { blk++; if (!blk) { hits = 0; break; } }
        else if (op == 61 && n >= 4 && w[i + 1] == f32 && w[i + 2] < bound && w[i + 3] < bound) {
            uint32_t r = w[i + 2], p = w[i + 3];
            ids[r] = (lerp_id_t){.blk = blk, .ptr = p, .gen = ptrs[p].blk == blk ? ptrs[p].gen : 0, .alias = ptrs[p].blk == blk ? ptrs[p].val : 0};
        } else if (op == 62 && n >= 3 && w[i + 1] < bound && w[i + 2] < bound) {
            uint32_t p = w[i + 1], g = (ptrs[p].blk == blk ? ptrs[p].gen : 0) + 1;
            ptrs[p] = (lerp_ptr_t){.blk = blk, .val = w[i + 2], .gen = g};
        } else if (op == 127 && n == 4 && w[i + 1] == f32 && w[i + 2] < bound) {
            ids[w[i + 2]] = (lerp_id_t){.blk = blk, .neg = w[i + 3]};
        } else if (op == 129 && n == 5 && w[i + 1] == f32 && w[i + 2] < bound) {
            ids[w[i + 2]] = (lerp_id_t){.blk = blk, .add_l = w[i + 3], .add_r = w[i + 4]};
        } else if (op == 131 && n == 5 && w[i + 1] == f32 && w[i + 2] < bound) {
            ids[w[i + 2]] = (lerp_id_t){.blk = blk, .sub_l = w[i + 3], .sub_r = w[i + 4]};
        } else if (op == 12 && n == 8 && w[i + 1] == f32 && w[i + 3] == glsl && w[i + 4] == 50) {
            uint32_t b = lerp_match_diff(ids, bound, blk, w[i + 6], w[i + 7]);
            if (!b) b = lerp_match_diff(ids, bound, blk, w[i + 5], w[i + 7]);
            if (b) {
                uint32_t res = w[i + 2], raw = new_bound++, isnan_id = new_bound++;
                memcpy(&o[no], &w[i], 8 * 4); o[no + 2] = raw; no += 8;
                o[no++] = 4u << 16 | 156; o[no++] = bty; o[no++] = isnan_id; o[no++] = raw;          // OpIsNan
                o[no++] = 6u << 16 | 169; o[no++] = f32; o[no++] = res; o[no++] = isnan_id; o[no++] = b; o[no++] = raw;   // OpSelect
                hits++; i += n; continue;
            }
        }
        memcpy(&o[no], &w[i], (size_t)n * 4); no += n; i += n;
    }
    free(ids); free(ptrs);
    if (!hits) { free(o); return NULL; }
    o[3] = new_bound; *onw = no; return o;
}
// Fixes two Ryujinx.Graphics.Shader TXQ SPIR-V bugs:
// 1. Bindless separate image TXQ: OpLoad %SampledImage %ptr_to_Image followed by OpImage %Image %load -> OpLoad %Image %ptr_to_Image + OpCopyObject.
// 2. Out-of-bounds vector OpCompositeExtract (e.g. TXQ .z on a 2D texture returning ivec2) -> OpCopyObject of OpConstant 1.
static uint32_t *spv_fix_txq(const uint32_t *w, uint32_t nw, uint32_t *onw, uint32_t *nhits) {
    uint32_t bound = w[3], fn = nw;
    if (!bound) return NULL;
    for (uint32_t i = 5; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) return NULL;
        if (op == 54) { fn = i; break; }
        i += n;
    }
    if (fn == nw) return NULL;
    uint8_t *is_int = calloc(bound, 1), *vec_sz = calloc(bound, 1), *fixed = calloc(bound, 1);
    uint32_t *sampled_base = calloc(bound, 4), *ptr_pointee = calloc(bound, 4), *const1 = calloc(bound, 4), *val_type = calloc(bound, 4);
    if (!is_int || !vec_sz || !fixed || !sampled_base || !ptr_pointee || !const1 || !val_type) {
        free(is_int); free(vec_sz); free(fixed); free(sampled_base); free(ptr_pointee); free(const1); free(val_type); return NULL;
    }
    for (uint32_t i = 5; i < fn;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 21 && n >= 4 && w[i + 1] < bound) is_int[w[i + 1]] = 1;
        else if (op == 23 && n == 4 && w[i + 1] < bound && w[i + 3] <= 4) vec_sz[w[i + 1]] = (uint8_t)w[i + 3];
        else if (op == 27 && n == 3 && w[i + 1] < bound) sampled_base[w[i + 1]] = w[i + 2];
        else if (op == 32 && n == 4 && w[i + 1] < bound) ptr_pointee[w[i + 1]] = w[i + 3];
        else if (op == 43 && n == 4 && w[i + 1] < bound && w[i + 3] == 1) const1[w[i + 1]] = w[i + 2];
        else if (op == 59 && n >= 4 && w[i + 2] < bound) val_type[w[i + 2]] = w[i + 1];
        i += n;
    }
    uint32_t hits = 0, nnew_c = 0;
    for (uint32_t i = fn; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (n >= 3 && op != 62 && op != 63 && op != 64 && op != 99 && op != 224 && op != 225 && op != 228 && op < 246 && w[i + 1] < bound && w[i + 2] < bound)
            val_type[w[i + 2]] = w[i + 1];
        if (op == 61 && n >= 4 && w[i + 1] < bound && w[i + 2] < bound && w[i + 3] < bound) {
            uint32_t rty = w[i + 1], pid = w[i + 3], base = sampled_base[rty], pty = val_type[pid];
            if (base && pty < bound && ptr_pointee[pty] == base) { val_type[w[i + 2]] = base; fixed[w[i + 2]] = 1; hits++; }
        } else if (op == 100 && n == 4 && w[i + 3] < bound && fixed[w[i + 3]]) {
            hits++;
        } else if (op == 81 && n == 5 && w[i + 1] < bound && w[i + 3] < bound) {
            uint32_t rty = w[i + 1], comp = w[i + 3], cty = val_type[comp];
            if (is_int[rty] && cty < bound && vec_sz[cty] && w[i + 4] >= vec_sz[cty]) {
                if (!const1[rty]) nnew_c++;
                hits++;
            }
        }
        i += n;
    }
    if (!hits) { free(is_int); free(vec_sz); free(fixed); free(sampled_base); free(ptr_pointee); free(const1); free(val_type); return NULL; }
    uint32_t *o = malloc(((size_t)nw + 4 * (size_t)nnew_c) * 4);
    if (!o) { free(is_int); free(vec_sz); free(fixed); free(sampled_base); free(ptr_pointee); free(const1); free(val_type); return NULL; }
    uint32_t new_bound = bound, no = fn;
    memcpy(o, w, (size_t)fn * 4);
    memset(const1, 0, bound * 4);
    for (uint32_t i = 5; i < fn;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 43 && n == 4 && w[i + 1] < bound && w[i + 3] == 1) const1[w[i + 1]] = w[i + 2];
        i += n;
    }
    for (uint32_t i = fn; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 81 && n == 5 && w[i + 1] < bound && w[i + 3] < bound) {
            uint32_t rty = w[i + 1], comp = w[i + 3], cty = val_type[comp];
            if (is_int[rty] && cty < bound && vec_sz[cty] && w[i + 4] >= vec_sz[cty] && !const1[rty]) {
                uint32_t cid = new_bound++;
                const1[rty] = cid;
                o[no++] = 4u << 16 | 43; o[no++] = rty; o[no++] = cid; o[no++] = 1;
            }
        }
        i += n;
    }
    for (uint32_t i = fn; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 61 && n >= 4 && w[i + 1] < bound && w[i + 2] < bound && w[i + 3] < bound && fixed[w[i + 2]]) {
            memcpy(&o[no], &w[i], (size_t)n * 4); o[no + 1] = sampled_base[w[i + 1]]; no += n;
        } else if (op == 100 && n == 4 && w[i + 3] < bound && fixed[w[i + 3]]) {
            o[no++] = 4u << 16 | 83; o[no++] = w[i + 1]; o[no++] = w[i + 2]; o[no++] = w[i + 3];
        } else if (op == 81 && n == 5 && w[i + 1] < bound && w[i + 3] < bound &&
                   is_int[w[i + 1]] && val_type[w[i + 3]] < bound && vec_sz[val_type[w[i + 3]]] && w[i + 4] >= vec_sz[val_type[w[i + 3]]]) {
            o[no++] = 4u << 16 | 83; o[no++] = w[i + 1]; o[no++] = w[i + 2]; o[no++] = const1[w[i + 1]];
        } else {
            memcpy(&o[no], &w[i], (size_t)n * 4); no += n;
        }
        i += n;
    }
    free(is_int); free(vec_sz); free(fixed); free(sampled_base); free(ptr_pointee); free(const1); free(val_type);
    o[3] = new_bound; *onw = no; if (nhits) *nhits = hits; return o;
}
static nvn_hmap g_shaders = {.klen = 16};   // {key, stage} → vkshader_t*
static pthread_mutex_t g_sh_mu = PTHREAD_MUTEX_INITIALIZER;
// Shared layouts keep pipeline layouts and descriptor bindings reusable across shaders; g_sh_mu protects this cache too.
static VkDescriptorSetLayout shader_layout(const VkDescriptorSetLayoutBinding *b, uint32_t n) {
    struct { uint32_t n, b[96][4]; } k = {.n = n};
    static nvn_hmap cache = {.klen = sizeof k};
    for (uint32_t i = 0; i < n; i++) {
        uint32_t j = i;
        while (j && k.b[j - 1][0] > b[i].binding) { memcpy(k.b[j], k.b[j - 1], sizeof k.b[j]); j--; }
        k.b[j][0] = b[i].binding; k.b[j][1] = b[i].descriptorType; k.b[j][2] = b[i].descriptorCount; k.b[j][3] = b[i].stageFlags;
    }
    VkDescriptorSetLayout layout = nvn_hm_get(&cache, &k);
    if (!layout) {
        VkDescriptorSetLayoutCreateInfo li = {VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, NULL, 0, n, b};
        VKCHK(vkCreateDescriptorSetLayout(V.dev, &li, NULL, &layout));
        void vk_dsl_register(VkDescriptorSetLayout l, const VkDescriptorSetLayoutBinding *b, uint32_t n); vk_dsl_register(layout, b, n);
        nvn_hm_put(&cache, &k, layout);
    }
    return layout;
}
static vkshader_t *vk_shader_q(uint64_t key, int stage, int quiet);
vkshader_t *vk_shader(uint64_t key, int stage) { return vk_shader_q(key, stage, 0); }
// A geometry shader's input primitive is fixed when it is translated, and Maxwell's shader header doesn't give it: shader_vk.py translates each geometry shader for
// triangles under its own key and for the other four kinds under derived keys. Read as triangles, the points Xenoblade Chronicles 3's particle updates draw were taken
// three at a time (Vulkan leaves a mismatch undefined), and the particles' records came out wrong: no husk particles, send-off particles or item orbs
vkshader_t *vk_shader_gs_topo(vkshader_t *gs, VkPrimitiveTopology topo) {
    int t;
    switch (topo) {
    case VK_PRIMITIVE_TOPOLOGY_POINT_LIST: t = 0; break;
    case VK_PRIMITIVE_TOPOLOGY_LINE_LIST: case VK_PRIMITIVE_TOPOLOGY_LINE_STRIP: t = 1; break;
    case VK_PRIMITIVE_TOPOLOGY_LINE_LIST_WITH_ADJACENCY: case VK_PRIMITIVE_TOPOLOGY_LINE_STRIP_WITH_ADJACENCY: t = 2; break;
    case VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST_WITH_ADJACENCY: case VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP_WITH_ADJACENCY: t = 4; break;
    default: return gs;   // triangles (lists, strips, fans): the shader's own translation
    }
    if (!gs) return gs;
    vkshader_t *v = vk_shader_q(gs->key ^ ((uint64_t)(t + 1) * 0x9E3779B97F4A7C15ull), 2, 1);
    { static int n; if (n < 8) { n++; VKLOG("geometry shader %016llx drawn with topology %d: %s", (unsigned long long)gs->key, (int)topo, v ? "its translation for that input" : "[RED] no translation for that input in the bundle, the triangles one"); } }
    if (!v) return gs;
    v->xfb = gs->xfb; memcpy(v->xfb_stride, gs->xfb_stride, sizeof v->xfb_stride);
    return v;
}
static vkshader_t *vk_shader_q(uint64_t key, int stage, int quiet) {
    bundle_auto();
    struct { uint64_t key; uint64_t stage; } hk = {key, (uint64_t)stage};
    pthread_mutex_lock(&g_sh_mu);
    vkshader_t *s = nvn_hm_get(&g_shaders, &hk);
    if (s) { pthread_mutex_unlock(&g_sh_mu); return s == (void *)1 ? NULL : s; }
    bent_v ev; int found = g_bundle ? find(key, &ev) : 0;
    uint32_t nw = 0, *w = NULL, rlen = 0;
    uint8_t *lazy_refl = NULL;
    if (!found) {
        if (!g_lazy_on) {
            nvn_hm_put(&g_shaders, &hk, (void *)1); pthread_mutex_unlock(&g_sh_mu);
            static int n; if (!quiet && n++ < 16) VKLOG("[RED] shader %016llx (stage %d) is not in the bundle", (unsigned long long)key, stage);
            return NULL;
        }
        if (lazy_miss_active(key, mono_ns())) { pthread_mutex_unlock(&g_sh_mu); return NULL; }
        pthread_mutex_unlock(&g_sh_mu);
        if (!lazy_load_file(key, &w, &nw, &lazy_refl, &rlen)) {
            pthread_mutex_lock(&g_sh_mu); lazy_miss_mark(key, mono_ns()); pthread_mutex_unlock(&g_sh_mu);
            static int n; if (!quiet && n++ < 16) VKLOG("[RED] shader %016llx (stage %d) is not in the bundle (waiting for lazy_shaders)", (unsigned long long)key, stage);
            return NULL;
        }
        pthread_mutex_lock(&g_sh_mu);
        if ((s = nvn_hm_get(&g_shaders, &hk))) { pthread_mutex_unlock(&g_sh_mu); free(w); free(lazy_refl); return s == (void *)1 ? NULL : s; }
    } else {
        pthread_mutex_unlock(&g_sh_mu);
        w = bundle_spv(&ev, &nw);   // copied or decompressed outside the lock
        pthread_mutex_lock(&g_sh_mu);
        if ((s = nvn_hm_get(&g_shaders, &hk))) { pthread_mutex_unlock(&g_sh_mu); free(w); return s == (void *)1 ? NULL : s; }   // another thread made it meanwhile
        if (!w) { nvn_hm_put(&g_shaders, &hk, (void *)1); pthread_mutex_unlock(&g_sh_mu); return NULL; }
        rlen = ev.refl_len;
    }
    // reflection
    const uint8_t *r = lazy_refl ? lazy_refl : (g_bundle + ev.refl_off); uint32_t hdr[5]; memcpy(hdr, r, 20);
    // Counts must fit this record, not merely the mapped file; widen before multiplying.
    if (20 + 20ull * hdr[0] + hdr[1] > rlen) {
        VKLOG("[RED] shader %016llx: reflection exceeds its record: left out as if missing", (unsigned long long)key);
        free(w); free(lazy_refl); if (!lazy_refl) nvn_hm_put(&g_shaders, &hk, (void *)1); else lazy_miss_mark(key, mono_ns()); pthread_mutex_unlock(&g_sh_mu); return NULL;
    }
    if (lazy_refl) VKLOG("shader %016llx (stage %d): loaded from lazy overlay %s", (unsigned long long)key, stage, g_lazy_dir);
    s = calloc(1, sizeof *s); s->key = key; s->stage = stage; s->set = set_of(stage);
    s->nbind = (int)hdr[0]; s->c1_len = hdr[1]; memcpy(s->local, hdr + 2, 12);
    s->b = (const dmsv_bind *)(r + 20); s->c1 = r + 20 + (size_t)20 * s->nbind;
    // SPIR-V with the stage's set
    int f64_used = 0; uint32_t xb = 4;
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n) break; if (op == 71 && n >= 4 && w[i + 2] == 34) w[i + 3] = (uint32_t)s->set;   // OpDecorate DescriptorSet
        if (op == 22 && n == 3 && w[i + 2] == 64) f64_used = 1;   // OpTypeFloat 64
        if (op == 16 && n >= 3 && w[i + 2] == 11) s->xfb = 1;     // OpExecutionMode Xfb: a vertex shader that captures transform feedback (shader_vk.py xfb_layout)
        if (op == 16 && n >= 3 && (w[i + 2] == 12 || w[i + 2] == 14 || w[i + 2] == 15)) s->depth_repl = 1;   // OpExecutionMode DepthReplacing / DepthGreater / DepthLess
        // each buffer's stride: the translator decorates an output XfbBuffer b, then XfbStride s (OpDecorate, or OpMemberDecorate for gl_Position's block)
        { uint32_t d = op == 71 && n >= 4 ? w[i + 2] : op == 72 && n >= 5 ? w[i + 3] : 0, v = op == 71 ? w[i + 3] : op == 72 && n >= 5 ? w[i + 4] : 0;
          if (d == 36) xb = v; else if (d == 37 && xb < 4) s->xfb_stride[xb] = v; }
        i += n; }
    // without VK_EXT_transform_feedback the capture declarations would make the module invalid: they are dropped (the capture's draws then write nothing, as before)
    if (s->xfb && !V.has_xfb) { uint32_t o = 5;
        for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) { while (i < nw) w[o++] = w[i++]; break; }
            int drop = (op == 17 && n == 2 && w[i + 1] == 53) || (op == 16 && n >= 3 && w[i + 2] == 11) ||   // OpCapability TransformFeedback, OpExecutionMode Xfb
                       (op == 71 && n >= 3 && (w[i + 2] == 36 || w[i + 2] == 37)) || (op == 72 && n >= 4 && (w[i + 3] == 36 || w[i + 3] == 37));   // XfbBuffer / XfbStride
            if (drop) i += n; else for (uint32_t k = 0; k < n; k++) w[o++] = w[i++]; }
        nw = o; s->xfb = 0; VKRED_ONCE(90, "the device has no transform feedback: shaders that capture it run without"); }
    // the translator declares Float64 in every shader; the device has shaderFloat64 off (Adreno has none), which makes the declaration invalid: when the
    // shader has no 64-bit float type it becomes a second Shader declaration
    if (!f64_used) for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || op != 17) break; if (n == 2 && w[i + 1] == 10) w[i + 1] = 1; i += n; }
    // the translator declares fragment shader interlock in every pixel shader; the device has no VK_EXT_fragment_shader_interlock: when the shader uses no
    // interlock instruction, its OpCapability and OpExtension are dropped
    { int used = 0; for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n) break; if (op == 5364 || op == 5365) used = 1; i += n; }   // OpBegin/EndInvocationInterlockEXT
      if (!used) { uint32_t o = 5;
        for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) { while (i < nw) w[o++] = w[i++]; break; }
            int drop = (op == 17 && n == 2 && (w[i + 1] == 5378 || w[i + 1] == 5363 || w[i + 1] == 5372)) ||   // FragmentShader{Pixel,Sample,ShadingRate}InterlockEXT
                       (op == 10 && !memcmp(&w[i + 1], "SPV_EXT_fragment_shader_interlock", 33));
            if (drop) i += n; else for (uint32_t k = 0; k < n; k++) w[o++] = w[i++]; }
        nw = o; } }
    // DM_VK_UBO_COMPONENT=1 (start-up; a game profile's android.tsv env row): fragment shaders' uniform buffer loads that pick a vector component at a run-time
    // index load the whole vector and take the component with OpVectorExtractDynamic (gfx_vk_ubo_comp.c). Turnip (Mesa, vulkan.ad07xx.so) did not give each
    // invocation its own component: Pokémon Violet's lighting drew hair white in waves that also held skin
    { static int on = -1; if (on < 0) { const char *e = getenv("DM_VK_UBO_COMPONENT"); on = e && atoi(e); if (on) VKLOG("shaders: uniform buffer components at run-time indices taken from the loaded vector in fragment shaders (DM_VK_UBO_COMPONENT)"); }
      uint32_t n2 = 0, sites = 0, *w2 = on && stage == 1 ? spv_ubo_component(w, nw, &n2, &sites) : NULL;
      if (w2) { free(w); w = w2; nw = n2; VKLOG("shader %016llx: %u uniform buffer components at run-time indices taken from the loaded vector (DM_VK_UBO_COMPONENT)", (unsigned long long)key, sites); } }
    // subgroup operations of a class the stage lacks (not in supportedStages, VUID-RuntimeSpirv-None-06343; a class not in supportedOperations; quad operations outside
    // fragment and compute without quadOperationsInAllStages, -06342): the module runs as subgroups of one invocation (gfx_vk_subgroup.c). On a Retroid Pocket 5
    // (Adreno 650, Turnip: compute alone) Pokemon Pokopia's fragment shader 541aa7b27f1fae4d, the translator's SHFL helper, lost the device at the title screen.
    // Qualcomm's driver on the Y700 (Adreno 830) lists fragment and compute alone too: 12 of Tears of the Kingdom's vertex shaders (ballots) and 1 of Xenoblade
    // Chronicles 3's are rewritten there. DM_VK_SUBGROUP_ONE_LANE=0 (start-up): no module is rewritten, as before, for A/B tests
    static int one_lane = -1; if (one_lane < 0) { const char *e = getenv("DM_VK_SUBGROUP_ONE_LANE"); one_lane = !(e && !atoi(e)); if (!one_lane) VKLOG("subgroups: no one-invocation rewrite (DM_VK_SUBGROUP_ONE_LANE=0)"); }
    if (one_lane) { uint32_t ops = V.sg_stages & stage_flag(stage) ? V.sg_ops : 0; if (stage != 1 && stage != 5 && !V.sg_quad_all) ops &= ~(uint32_t)VK_SUBGROUP_FEATURE_QUAD_BIT;
      char why[64]; uint32_t n2 = 0, *w2 = spv_one_lane(w, nw, ops, &n2, why, sizeof why);
      if (w2) { free(w); w = w2; nw = n2; VKLOG("shader %016llx (stage %d): subgroups of one invocation (the device's subgroup operations in this stage: %#x)", (unsigned long long)key, stage, ops); }
      else if (why[0]) VKLOG("[RED] shader %016llx (stage %d) uses subgroup operations the device lacks in this stage (it has %#x), and %s is not covered by the one-invocation rewrite: left as it is", (unsigned long long)key, stage, ops, why); }
    if (stage == 0) { uint32_t n2 = 0, *w2 = spv_vs_init(w, nw, &n2); if (w2) { free(w); w = w2; nw = n2; } }
    // Maxwell's FMNMX returns the operand that is a number when the other is NaN, and its saturate turns NaN into 0 (IEEE minNum / maxNum, as Metal's fmin / fmax).
    // The translator emits GLSL.std.450 FMin / FMax / FClamp, whose result is undefined for a NaN operand, and Adreno passes the NaN on: their NaN-aware forms NMin /
    // NMax / NClamp give Maxwell's results. Xenoblade Chronicles 3's fur pixel shaders (4fd6e9e891e821cf, f8cc7339c930dc07) take max(0, sqrt(1 - x² - y²)) of
    // their fur direction texels; where x² + y² is just over 1 the NaN went through, the whole fur vector became NaN and its saturate 0, which the motion blur
    // reads as full speed down-left: the Nopons' fur smeared over their faces (the Mac and Eden: clean). DM_VK_NAN_MINMAX=0 (start-up, A/B): as translated
    { static int on = -1; if (on < 0) { const char *e = getenv("DM_VK_NAN_MINMAX"); on = !(e && !strcmp(e, "0")); }
      uint32_t glsl = 0;
      for (uint32_t i = 5; on && i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) break;
          if (op == 11 && n >= 3 && !memcmp(&w[i + 2], "GLSL.std.450", 12)) glsl = w[i + 1];   // OpExtInstImport
          else if (op == 12 && n >= 5 && glsl && w[i + 3] == glsl) { uint32_t *x = &w[i + 4];   // OpExtInst: FMin 37 → NMin 79, FMax 40 → NMax 80, FClamp 43 → NClamp 81
              if (*x == 37) *x = 79; else if (*x == 40) *x = 80; else if (*x == 43) *x = 81; }
          i += n; } }
    // Temporal feedback lerps `fma(t, b - a, a)` (such as Xenoblade Chronicles: Definitive Edition's eye-adaptation shader cd9cefa3ccd18970, which blends
    // log2(prev) and log2(target) into a 1x1 R16F ping-pong): if `a` ever hits 0 (log2 -> -inf) or NaN, `fma(t, b - a, a)` produces NaN and permanently
    // latches the feedback target to NaN (crushing the entire 3D scene to black). Guarding each `fma(t, b - a, a)` with `isnan(res) ? b : res` is bit-exact
    // for all finite inputs and lets a poisoned or zero-initialized feedback target recover immediately to `b`. DM_VK_NAN_LERP=0 (start-up, A/B): off
    { static int on = -1; if (on < 0) { const char *e = getenv("DM_VK_NAN_LERP"); on = !(e && !strcmp(e, "0")); }
      if (on && stage == 1) { uint32_t n2 = 0, *w2 = spv_nan_lerp(w, nw, &n2); if (w2) { free(w); w = w2; nw = n2; } } }
    { uint32_t n2 = 0, nh = 0, *w2 = spv_fix_txq(w, nw, &n2, &nh); if (w2) { free(w); w = w2; nw = n2; VKLOG("shader %016llx (stage %d): fixed %u TXQ/bindless-image SPIR-V error(s)", (unsigned long long)key, stage, nh); } }
    spv_io_locs(w, nw, &s->in_locs, &s->out_locs);
    VkShaderModuleCreateInfo ci = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, NULL, 0, (size_t)nw * 4, w};
    VkResult vr = vkCreateShaderModule(V.dev, &ci, NULL, &s->mod); s->spv = w; s->nspv = nw;
    if (vr) { VKLOG("[RED] shader %016llx: vkCreateShaderModule %d", (unsigned long long)key, vr); free(w); free(lazy_refl); free(s); nvn_hm_put(&g_shaders, &hk, (void *)1); pthread_mutex_unlock(&g_sh_mu); return NULL; }
    // descriptor set layout: one entry per binding
    // The game's constant buffers and the driver segment are dynamic uniform buffers: their offset is given when the set is bound, so a set matches any draw's
    // with the same buffers (Unity updates a constant buffer before nearly every draw, and each update is a shadow at a new offset: NEO made a new set for
    // 94% of its draws, 5 ms a frame). Up to half the device's limit per stage, as the vertex and fragment sets share a pipeline layout. DM_VK_DYN_UBO=0: none.
    static int dyn_on = -1; if (dyn_on < 0) { const char *e = getenv("DM_VK_DYN_UBO"); dyn_on = !(e && !atoi(e)); }
    uint32_t dynmax = dyn_on ? V.props.limits.maxDescriptorSetUniformBuffersDynamic / 2 : 0;
    VkDescriptorSetLayoutBinding lb[96]; uint32_t nl = 0;
    for (int i = 0; i < s->nbind && nl < 96; i++) {
        const dmsv_bind *b = &s->b[i];
        int dyn = b->desc == RD_UBO && (b->kind == RK_CBUF || b->kind == RK_DRV) && b->count == 1 && (uint32_t)s->ndyn < dynmax;
        s->dyn[i] = (uint8_t)dyn; s->ndyn += dyn;
        lb[nl++] = (VkDescriptorSetLayoutBinding){b->binding, dyn ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC : desc_type(b->desc), b->count ? b->count : 32, stage_flag(stage), NULL};
    }
    s->dsl = shader_layout(lb, nl);
    nvn_hm_put(&g_shaders, &hk, s);
    pthread_mutex_unlock(&g_sh_mu);
    return s;
}
// Integer texels. Maxwell's texture instructions return the texel's 32-bit words as they are, and the shader decides what they mean; the translator declares
// every sampled image as float, which matches only float views. A view of an integer format, or the stencil of a depth-stencil texture (DepthStencilMode
// STENCIL), must be read through a uint / int image in Vulkan, and Adreno converts the value otherwise. Xenoblade Chronicles 3 tags each pixel's material
// for its lighting from the stencil's bit 3 (shader 094f4afb9c876459 tests the raw word & 8): read as float, every tag was 0 and the lit scene was black.
// A variant of the module retypes those bindings' images to uint / int and bitcasts each texel read back to float, which gives the shader the raw words.
// Storage texel buffers too: a store (OpImageWrite) of a vec4 of floats into a retyped image is bitcast to the integer type first, so the words land as written.
// Final Fantasy Resonance (Unreal Engine 5.6) builds its particle index tables in R32UI buffers its compute shaders write through float images (812650f2ed1cba0d
// stores four floats of a uniform buffer); through the R32_UINT views its battle's haze and dust sprites (vertex shader fb570ef861debd17) drew nothing, with the
// variant they draw (a frame with that shader left out differs in those areas)
typedef struct { const uint32_t *w; uint32_t fn, bound, *at, *nt, nnt; struct { uint32_t old, kind, id; } map[64]; int nmap; } spvi;
static uint32_t spvi_find(const uint32_t *a, uint32_t lo, uint32_t hi, uint32_t op, const uint32_t *ops, uint32_t nops) {   // a declaration op with these operands (after the result id)
    for (uint32_t j = lo; j < hi;) { uint32_t m = a[j] >> 16; if (!m) break; if ((a[j] & 0xffff) == op && m == nops + 2 && !memcmp(&a[j + 2], ops, nops * 4)) return a[j + 1]; j += m; }
    return 0;
}
static uint32_t spvi_decl(spvi *c, uint32_t op, const uint32_t *ops, uint32_t nops, int reuse) {   // an existing declaration, or a new one
    uint32_t id = reuse ? spvi_find(c->w, 5, c->fn, op, ops, nops) : 0; if (!id && reuse) id = spvi_find(c->nt, 0, c->nnt, op, ops, nops);
    if (id || c->nnt + nops + 2 > 4096) return id;
    id = c->bound++; c->nt[c->nnt++] = (nops + 2) << 16 | op; c->nt[c->nnt++] = id; memcpy(&c->nt[c->nnt], ops, nops * 4); c->nnt += nops; return id;
}
static uint32_t spvi_scalar(spvi *c, uint32_t k) { uint32_t o[2] = {32, k - 1}; return spvi_decl(c, 21, o, 2, 1); }   // OpTypeInt 32, unsigned (kind 1) / signed (2)
static uint32_t spvi_vec4(spvi *c, uint32_t k) { uint32_t o[2] = {spvi_scalar(c, k), 4}; return spvi_decl(c, 23, o, 2, 1); }
// the type for old with its image's sampled type made uint / int: images, sampled images, arrays of them, pointers to those
static uint32_t spvi_type(spvi *c, uint32_t old, uint32_t k) {
    for (int j = 0; j < c->nmap; j++) if (c->map[j].old == old && c->map[j].kind == k) return c->map[j].id;
    uint32_t i = old < c->bound ? c->at[old] : 0; if (!i) return 0;
    uint32_t n = c->w[i] >> 16, op = c->w[i] & 0xffff, d[12]; if (n > 12 || n < 3) return 0; memcpy(d, &c->w[i + 2], (n - 2) * 4);
    if (op == 25) d[0] = spvi_scalar(c, k);                                                                          // OpTypeImage: the sampled type
    else if (op == 27 || op == 28 || op == 29) { if (!(d[0] = spvi_type(c, d[0], k))) return 0; }                  // OpTypeSampledImage, OpTypeArray, OpTypeRuntimeArray
    else if (op == 32 && n == 4) { if (!(d[1] = spvi_type(c, d[1], k))) return 0; }                                // OpTypePointer
    else return 0;
    uint32_t id = spvi_decl(c, op, d, n - 2, op != 28 && op != 29); if (!id) return 0;
    if (c->nmap < 64) c->map[c->nmap++] = (typeof(c->map[0])){old, k, id};
    return id;
}
static uint32_t *spv_int_images(const uint32_t *w, uint32_t nw, const uint16_t *bind, const uint8_t *kind, int nb, uint32_t *onw) {
    spvi c = {.w = w, .fn = nw, .bound = w[3]};
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16; if (!n) return NULL; if ((w[i] & 0xffff) == 54) { c.fn = i; break; } i += n; }   // the first OpFunction
    uint32_t base = c.bound; c.at = calloc(base, sizeof *c.at); c.nt = malloc(4096 * 4);
    uint8_t *taint = calloc(base, 1);   // ids that are (pointers to) the retyped images: their kind
    for (uint32_t i = 5; i < c.fn;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op >= 19 && op <= 39 && w[i + 1] < base) c.at[w[i + 1]] = i;   // OpType*
        if (op == 71 && n >= 4 && w[i + 2] == 33) for (int k = 0; k < nb; k++) if (w[i + 3] == bind[k] && w[i + 1] < base) taint[w[i + 1]] = kind[k];   // OpDecorate Binding
        i += n; }
    // the functions, rewritten apart: every new type they need is known before the declarations are written
    uint32_t *fb = malloc(((size_t)(nw - c.fn) * 2 + 16) * 4), nf = 0, *mv = malloc(1024 * 4), nmv = 0; int ok = 1;
    for (uint32_t i = 5; i < c.fn && ok;) { uint32_t n = w[i] >> 16;   // the retyped variables, with their new pointer types
        if ((w[i] & 0xffff) == 59 && w[i + 2] < base && taint[w[i + 2]]) { uint32_t t = spvi_type(&c, w[i + 1], taint[w[i + 2]]); if (!t || nmv + n > 1024) ok = 0; else { memcpy(&mv[nmv], &w[i], n * 4); mv[nmv + 1] = t; nmv += n; } }
        i += n; }
    for (uint32_t i = c.fn; i < nw && ok;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n) { ok = 0; break; }
        uint32_t *x = &fb[nf]; memcpy(x, &w[i], n * 4); nf += n;
        uint32_t src = n >= 4 ? w[i + 3] : 0, k = src && src < base ? taint[src] : 0;
        if (op == 99 && n >= 4 && w[i + 1] < base && taint[w[i + 1]]) {   // ImageWrite image coord texel: the texel (a vec4 of floats) bitcast to the integer vec4
            uint32_t kk = taint[w[i + 1]], tx = w[i + 3], tt = 0;
            for (uint32_t j = c.fn; j < nw;) { uint32_t m = w[j] >> 16; if (!m) break; if (m >= 3 && w[j + 2] == tx && (w[j] & 0xffff) != 71 && (w[j] & 0xffff) != 72) { tt = w[j + 1]; break; } j += m; }
            uint32_t ti = tt && tt < base ? c.at[tt] : 0, ci = ti && (w[ti] & 0xffff) == 23 && w[ti] >> 16 == 4 && w[ti + 3] == 4 && w[ti + 2] < base ? c.at[w[ti + 2]] : 0;
            if (ci && (w[ci] & 0xffff) == 21) { i += n; continue; }   // integer texels already (an image the translator typed uint): as it is
            if (!ci || (w[ci] & 0xffff) != 22 || w[ci + 2] != 32) { ok = 0; break; }   // not a vec4 of 32-bit floats: no variant
            uint32_t r2 = c.bound++; nf -= n; fb[nf++] = 4u << 16 | 124; fb[nf++] = spvi_vec4(&c, kk); fb[nf++] = r2; fb[nf++] = tx;   // OpBitcast
            x = &fb[nf]; memcpy(x, &w[i], n * 4); x[3] = r2; nf += n;
        } else if (k && (op == 61 || op == 65 || op == 66 || op == 83 || op == 100 || op == 86)) {   // Load, AccessChain, InBoundsAccessChain, CopyObject, Image, SampledImage
            uint32_t t = spvi_type(&c, x[1], k); if (!t) { ok = 0; break; } x[1] = t; if (x[2] < base) taint[x[2]] = (uint8_t)k;
        } else if (k && (op == 87 || op == 88 || op == 91 || op == 92 || op == 95 || op == 96 || op == 98)) {   // Sample{Implicit,Explicit}Lod, SampleProj*, Fetch, Gather, Read: a vec4 of the integer type, bitcast back
            uint32_t ft = x[1], r = x[2], r2 = c.bound++; x[1] = spvi_vec4(&c, k); x[2] = r2;
            fb[nf++] = 4u << 16 | 124; fb[nf++] = ft; fb[nf++] = r; fb[nf++] = r2;   // OpBitcast
        }
        i += n; }
    uint32_t *o = NULL, no = 5;
    if (ok && c.nnt < 4096) {
        o = malloc(((size_t)c.fn + c.nnt + nmv + nf + 8) * 4); memcpy(o, w, 20); o[3] = c.bound;
        for (uint32_t i = 5; i < c.fn;) { uint32_t n = w[i] >> 16; if (!((w[i] & 0xffff) == 59 && w[i + 2] < base && taint[w[i + 2]])) { memcpy(&o[no], &w[i], n * 4); no += n; } i += n; }
        memcpy(&o[no], c.nt, c.nnt * 4); no += c.nnt; memcpy(&o[no], mv, nmv * 4); no += nmv; memcpy(&o[no], fb, nf * 4); no += nf;
        *onw = no;
    }
    free(c.at); free(c.nt); free(taint); free(fb); free(mv);
    return o;
}
// A variant of a fragment shader that writes gl_FragDepth = gl_FragCoord.z before each return of its entry point (DepthReplacing): the same depth, tested after the
// shader instead of by Adreno's early culling (gfx_vk_exec.c fdz says when). NULL when the shader writes its depth already or the module is not as expected
static uint32_t *spv_frag_depth(const uint32_t *w, uint32_t nw, uint32_t *onw) {
    spvi c = {.w = w, .fn = nw, .bound = w[3]};
    uint32_t ep = 0, epfn = 0, firsttype = 0, coord = 0, c2 = 0;
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) return NULL;
        if (op == 15) { if (ep || n < 3 || w[i + 1] != 4) return NULL; ep = i; epfn = w[i + 2]; }   // one entry point, a Fragment one
        if (op == 71 && n >= 4 && w[i + 2] == 11 && w[i + 3] == 22) return NULL;   // BuiltIn FragDepth: written already
        if (op == 71 && n >= 4 && w[i + 2] == 11 && w[i + 3] == 15) coord = w[i + 1];   // BuiltIn FragCoord
        if (!firsttype && ((op >= 19 && op <= 39) || (op >= 41 && op <= 52) || op == 59)) firsttype = i;   // the first type, constant or variable: the annotations end here
        if (op == 54) { c.fn = i; break; }   // the first OpFunction
        i += n; }
    if (!ep || !firsttype || c.fn == nw) return NULL;
    c.nt = malloc(4096 * 4);
    uint32_t o32[1] = {32}; uint32_t f32 = spvi_decl(&c, 22, o32, 1, 1), i32 = spvi_scalar(&c, 2);
    uint32_t ov4[2] = {f32, 4}; uint32_t v4 = spvi_decl(&c, 23, ov4, 2, 1);
    uint32_t op1[2] = {1, v4}, op2[2] = {1, f32}, op3[2] = {3, f32}; uint32_t pin4 = spvi_decl(&c, 32, op1, 2, 1), pinf = spvi_decl(&c, 32, op2, 2, 1), poutf = spvi_decl(&c, 32, op3, 2, 1);
    if (!f32 || !i32 || !v4 || !pin4 || !pinf || !poutf || c.nnt + 16 > 4096) { free(c.nt); return NULL; }
    for (uint32_t i = 5; i < c.fn;) { uint32_t n = w[i] >> 16; if ((w[i] & 0xffff) == 43 && n == 4 && w[i + 1] == i32 && w[i + 3] == 2) c2 = w[i + 2]; i += n; }   // OpConstant int 2
    if (!c2) { c2 = c.bound++; c.nt[c.nnt++] = 4u << 16 | 43; c.nt[c.nnt++] = i32; c.nt[c.nnt++] = c2; c.nt[c.nnt++] = 2; }
    int newcoord = !coord; if (newcoord) { coord = c.bound++; c.nt[c.nnt++] = 4u << 16 | 59; c.nt[c.nnt++] = pin4; c.nt[c.nnt++] = coord; c.nt[c.nnt++] = 1; }   // OpVariable Input
    uint32_t dv = c.bound++; c.nt[c.nnt++] = 4u << 16 | 59; c.nt[c.nnt++] = poutf; c.nt[c.nnt++] = dv; c.nt[c.nnt++] = 3;   // OpVariable Output
    uint32_t nret = 0; for (uint32_t i = c.fn; i < nw;) { uint32_t n = w[i] >> 16; if (!n) { free(c.nt); return NULL; } nret += (w[i] & 0xffff) == 253; i += n; }
    uint32_t *o = malloc(((size_t)nw + c.nnt + 16 + 12 * nret) * 4), no = 5; memcpy(o, w, 20);
    for (uint32_t i = 5; i < c.fn;) { uint32_t n = w[i] >> 16;
        if (i == firsttype) { uint32_t d[8] = {4u << 16 | 71, dv, 11, 22, 4u << 16 | 71, coord, 11, 15}; memcpy(&o[no], d, (newcoord ? 8 : 4) * 4); no += newcoord ? 8 : 4; }   // BuiltIn FragDepth (FragCoord)
        if (i == ep) { o[no++] = (n + 1 + newcoord) << 16 | 15; memcpy(&o[no], &w[i + 1], (n - 1) * 4); no += n - 1; o[no++] = dv; if (newcoord) o[no++] = coord;   // the entry point lists them
                       o[no++] = 3u << 16 | 16; o[no++] = epfn; o[no++] = 12; }   // OpExecutionMode DepthReplacing
        else { memcpy(&o[no], &w[i], n * 4); no += n; }
        i += n; }
    memcpy(&o[no], c.nt, c.nnt * 4); no += c.nnt;
    int in_ep = 0;
    for (uint32_t i = c.fn; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 54) in_ep = w[i + 2] == epfn; else if (op == 56) in_ep = 0;   // OpFunction / OpFunctionEnd
        if (op == 253 && in_ep) { uint32_t a = c.bound++, b = c.bound++, x[12] = {5u << 16 | 65, pinf, a, coord, c2, 4u << 16 | 61, f32, b, a, 3u << 16 | 62, dv, b};   // AccessChain .z, Load, Store
                                  memcpy(&o[no], x, sizeof x); no += 12; }
        memcpy(&o[no], &w[i], n * 4); no += n; i += n; }
    o[3] = c.bound; *onw = no; free(c.nt); return o;
}
// Separate only GS buffer effects that do not drive its rasterization. User UBOs
// and textures could alias a written buffer, so this first path accepts only the
// host's immutable driver/support/constant segments and direct storage buffers.
int vk_shader_gs_split_ready(vkshader_t *s) {
    if (!s || s->stage != 2 || s->xfb || !s->spv || !V.has_gs_pointsize) return 0;
    pthread_mutex_lock(&g_sh_mu);
    if (s->gs_split) { int ok = s->gs_split == 1; pthread_mutex_unlock(&g_sh_mu); return ok; }
    s->gs_split = 2;
    for (int i = 0; i < s->nbind; i++) {
        int k = s->b[i].kind;
        if (k != RK_SUPPORT && k != RK_DRV && k != RK_C1 && k != RK_CBUF && k != RK_SBUF) { pthread_mutex_unlock(&g_sh_mu); return 0; }
    }
    uint32_t nr = 0, ne = 0, *r = NULL, *e = NULL; char why[128];
    r = spv_gs_split(s->spv, s->nspv, 2, &nr, why, sizeof why);
    if (r) e = spv_gs_split(s->spv, s->nspv, 1, &ne, why, sizeof why);
    if (e) {
        // Adreno's GS subgroup includes the physical output-vertex threads. Run
        // guest warp scalarization in singleton groups in the effects pass.
        uint32_t nn = 0, *one = spv_one_lane(e, ne, 0, &nn, why, sizeof why);
        if (one) { free(e); e = one; ne = nn; }
        else if (why[0]) { free(e); e = NULL; }
    }
    if (e && r) {
        VkShaderModuleCreateInfo ei = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, NULL, 0, (size_t)ne * 4, e};
        VkShaderModuleCreateInfo ri = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, NULL, 0, (size_t)nr * 4, r};
        VkResult a = vkCreateShaderModule(V.dev, &ei, NULL, &s->gs_mod[0]);
        VkResult b = a ? a : vkCreateShaderModule(V.dev, &ri, NULL, &s->gs_mod[1]);
        if (!a && !b) { s->gs_split = 1; s->gs_spv2 = r; s->gs_nspv2 = nr; r = NULL; VKLOG("geometry shader %016llx: buffer effects separated from rasterization", (unsigned long long)s->key); }
        else { if (s->gs_mod[0]) vkDestroyShaderModule(V.dev, s->gs_mod[0], NULL); if (s->gs_mod[1]) vkDestroyShaderModule(V.dev, s->gs_mod[1], NULL); s->gs_mod[0] = s->gs_mod[1] = VK_NULL_HANDLE; }
    }
    free(e); free(r); int ok = s->gs_split == 1;
    pthread_mutex_unlock(&g_sh_mu); return ok;
}
VkShaderModule vk_shader_gs_split_mod(vkshader_t *s, int mode, uint32_t xo) {
    if (mode != 2 || !xo || !s->gs_spv2) return s->gs_mod[mode - 1];
    pthread_mutex_lock(&g_sh_mu);
    if (s->gs_mod2_xo && (s->gs_xo & xo) == xo) { VkShaderModule m = s->gs_mod2_xo; pthread_mutex_unlock(&g_sh_mu); return m; }
    uint32_t want = s->gs_xo | xo, n2 = 0, *w2 = spv_add_outputs(s->gs_spv2, s->gs_nspv2, want, &n2);
    VkShaderModule m = s->gs_mod[1];
    if (w2) {
        VkShaderModuleCreateInfo ci = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, NULL, 0, (size_t)n2 * 4, w2};
        if (!vkCreateShaderModule(V.dev, &ci, NULL, &m)) { s->gs_mod2_xo = m; s->gs_xo = want; VKLOG("geometry shader %016llx: split raster variant with outputs added %#x", (unsigned long long)s->key, want); }
        else m = s->gs_mod[1];
        free(w2);
    }
    pthread_mutex_unlock(&g_sh_mu);
    return m;
}

// DM_VK_SPV_DIR=<dir> with DM_VK_SPV_ALT=1 (live, debugging): pipelines made while it is on use <dir>/<key>.spv in place of the bundle's code where the file
// exists (same bindings), so two compilations of a shader can be compared in one run: the translator's module through spirv-opt, its GLSL through glslc...
static VkShaderModule alt_module(vkshader_t *s) {
    const char *dir = getenv("DM_VK_SPV_DIR"); char path[512]; if (!dir) return s->mod;
    snprintf(path, sizeof path, "%s/%016llx.spv", dir, (unsigned long long)s->key); FILE *f = fopen(path, "rb"); if (!f) return s->mod;
    fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET); uint32_t *w = n > 20 && !(n & 3) ? malloc((size_t)n) : NULL; VkShaderModule m = s->mod;
    if (w && fread(w, 1, (size_t)n, f) == (size_t)n) { VkShaderModuleCreateInfo ci = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, NULL, 0, (size_t)n, w};
        for (uint32_t i = 5, nw = (uint32_t)(n / 4); i < nw;) { uint32_t k = w[i] >> 16; if (!k) break; if ((w[i] & 0xffff) == 71 && k >= 4 && w[i + 2] == 34) w[i + 3] = (uint32_t)s->set; i += k; }   // the stage's set, as at load
        if (vkCreateShaderModule(V.dev, &ci, NULL, &m)) m = s->mod; else VKLOG("shader %016llx: alternative code from %s", (unsigned long long)s->key, path); }
    free(w); fclose(f); return m;
}
// A fragment shader's dual-source variant (gfx_vk_exec.c pkey dual): its output at location 1 becomes location 0, index 1, the second source of target 0's blend.
// NULL when it has no output at location 1, or outputs past it (one dual-source attachment at most: maxFragmentDualSrcAttachments)
static uint32_t *spv_dual(const uint32_t *w, uint32_t nw, uint32_t *onw) {
    uint32_t bound = w[3], fn = nw, at = 0, v1 = 0; uint8_t *out = calloc(bound, 1); int past = 0;
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) { free(out); return NULL; }
        if (op == 54) { fn = i; break; }
        if (op == 59 && n >= 4 && w[i + 3] == 3 && w[i + 2] < bound) out[w[i + 2]] = 1;   // OpVariable ... Output
        i += n; }
    for (uint32_t i = 5; i < fn;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 71 && n == 4 && w[i + 2] == 30 && w[i + 1] < bound && out[w[i + 1]]) { if (w[i + 3] == 1) { at = i; v1 = w[i + 1]; } else if (w[i + 3] > 1) past = 1; }   // Location
        if (op == 71 && n == 4 && w[i + 2] == 32) past = 1;   // an Index already: not a shader this is for
        i += n; }
    free(out);
    if (!at || past) return NULL;
    uint32_t *o = malloc(((size_t)nw + 4) * 4); memcpy(o, w, (size_t)(at + 4) * 4); o[at + 3] = 0;   // Location 1 → 0
    o[at + 4] = 4u << 16 | 71; o[at + 5] = v1; o[at + 6] = 32; o[at + 7] = 1;   // OpDecorate ... Index 1
    memcpy(&o[at + 8], &w[at + 4], (size_t)(nw - at - 4) * 4); *onw = nw + 4;
    return o;
}
// A fragment shader's fixed-function NVN alpha test variant (nvnColorStateSetAlphaTest + nvnCommandBufferSetAlphaRef):
// before each OpReturn in the fragment entry point, compares colour output location 0's alpha against ref_bits and OpKills on failure.
static uint32_t *spv_alpha_test(const uint32_t *w, uint32_t nw, int func, uint32_t ref_bits, uint32_t *onw) {
    uint32_t cmp_op = 0;
    switch (func) {
    case 2: cmp_op = 184; break;   // NVN_ALPHA_FUNC_LESS     -> OpFOrdLessThan
    case 3: cmp_op = 180; break;   // NVN_ALPHA_FUNC_EQUAL    -> OpFOrdEqual
    case 4: cmp_op = 188; break;   // NVN_ALPHA_FUNC_LEQUAL   -> OpFOrdLessThanEqual
    case 5: cmp_op = 186; break;   // NVN_ALPHA_FUNC_GREATER  -> OpFOrdGreaterThan
    case 6: cmp_op = 183; break;   // NVN_ALPHA_FUNC_NOTEQUAL -> OpFUnordNotEqual
    case 7: cmp_op = 190; break;   // NVN_ALPHA_FUNC_GEQUAL   -> OpFOrdGreaterThanEqual
    default: return NULL;
    }
    spvi c = {.w = w, .fn = nw, .bound = w[3]};
    uint32_t epfn = 0, out0 = 0;
    uint8_t *is_out = calloc(c.bound ? c.bound : 1, 1), *is_idx1 = calloc(c.bound ? c.bound : 1, 1);
    if (!is_out || !is_idx1) { free(is_out); free(is_idx1); return NULL; }
    for (uint32_t i = 5; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff; if (!n || i + n > nw) { free(is_out); free(is_idx1); return NULL; }
        if (op == 15 && n >= 3 && w[i + 1] == 4) epfn = w[i + 2];
        if (op == 59 && n >= 4 && w[i + 3] == 3 && w[i + 2] < c.bound) is_out[w[i + 2]] = 1;
        if (op == 71 && n == 4 && w[i + 2] == 32 && w[i + 3] != 0 && w[i + 1] < c.bound) is_idx1[w[i + 1]] = 1;
        if (op == 54) { c.fn = i; break; }
        i += n; }
    for (uint32_t i = 5; i < c.fn;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 71 && n == 4 && w[i + 2] == 30 && w[i + 3] == 0 && w[i + 1] < c.bound && is_out[w[i + 1]] && !is_idx1[w[i + 1]]) { out0 = w[i + 1]; break; }
        i += n; }
    free(is_out); free(is_idx1);
    if (!epfn || !out0 || c.fn == nw) return NULL;
    c.nt = malloc(4096 * 4); if (!c.nt) return NULL;
    uint32_t o32[1] = {32}, dummy = 0;
    uint32_t f32 = spvi_decl(&c, 22, o32, 1, 1), i32 = spvi_scalar(&c, 2), bty = spvi_decl(&c, 20, &dummy, 0, 1);
    uint32_t opout[2] = {3, f32}; uint32_t poutf = spvi_decl(&c, 32, opout, 2, 1);
    if (!f32 || !i32 || !bty || !poutf || c.nnt + 16 > 4096) { free(c.nt); return NULL; }
    uint32_t c3 = 0, cref = 0;
    for (uint32_t i = 5; i < c.fn;) { uint32_t n = w[i] >> 16;
        if ((w[i] & 0xffff) == 43 && n == 4) {
            if (w[i + 1] == i32 && w[i + 3] == 3) c3 = w[i + 2];
            if (w[i + 1] == f32 && w[i + 3] == ref_bits) cref = w[i + 2];
        }
        i += n; }
    if (!c3) { c3 = c.bound++; c.nt[c.nnt++] = 4u << 16 | 43; c.nt[c.nnt++] = i32; c.nt[c.nnt++] = c3; c.nt[c.nnt++] = 3; }
    if (!cref) { cref = c.bound++; c.nt[c.nnt++] = 4u << 16 | 43; c.nt[c.nnt++] = f32; c.nt[c.nnt++] = cref; c.nt[c.nnt++] = ref_bits; }
    uint32_t nret = 0; for (uint32_t i = c.fn; i < nw;) { uint32_t n = w[i] >> 16; if (!n) { free(c.nt); return NULL; } nret += (w[i] & 0xffff) == 253; i += n; }
    uint32_t *o = malloc(((size_t)nw + c.nnt + 32 * nret + 16) * 4), no = 0;
    if (!o) { free(c.nt); return NULL; }
    memcpy(o, w, (size_t)c.fn * 4); no = c.fn;
    memcpy(&o[no], c.nt, c.nnt * 4); no += c.nnt;
    int in_ep = 0;
    for (uint32_t i = c.fn; i < nw;) { uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 54) in_ep = w[i + 2] == epfn; else if (op == 56) in_ep = 0;
        if (op == 253 && in_ep) {
            uint32_t aptr = c.bound++, aval = c.bound++, cond = c.bound++, lkill = c.bound++, lpass = c.bound++;
            uint32_t x[26] = {
                5u << 16 | 65, poutf, aptr, out0, c3,         // OpAccessChain %poutf %out0 %c3
                4u << 16 | 61, f32, aval, aptr,               // OpLoad %f32 %aptr
                5u << 16 | cmp_op, bty, cond, aval, cref,     // OpFOrd* / OpFUnordNotEqual
                3u << 16 | 247, lpass, 0,                     // OpSelectionMerge %lpass None
                4u << 16 | 250, cond, lpass, lkill,           // OpBranchConditional %cond %lpass %lkill
                2u << 16 | 248, lkill,                        // OpLabel %lkill
                1u << 16 | 252,                               // OpKill
                2u << 16 | 248, lpass,                        // OpLabel %lpass
            };
            memcpy(&o[no], x, sizeof x); no += 26;
        }
        memcpy(&o[no], &w[i], n * 4); no += n; i += n; }
    o[3] = c.bound; *onw = no; free(c.nt); return o;
}
static VkShaderModule vk_shader_module_(vkshader_t *s, uint64_t um, uint64_t im, uint32_t xo, int fd, uint64_t vi, uint64_t fm, uint64_t fh);
VkShaderModule vk_shader_module(vkshader_t *s, uint64_t um, uint64_t im, uint32_t xo, int fd, uint64_t vi) { extern int g_prof_on; extern uint64_t g_prof_ns[8]; struct timespec a, b; if (g_prof_on) clock_gettime(CLOCK_MONOTONIC, &a);
    VkShaderModule m = vk_shader_module_(s, um, im, xo, fd, vi, 0, 0); if (g_prof_on) { clock_gettime(CLOCK_MONOTONIC, &b); g_prof_ns[3] += (uint64_t)((b.tv_sec - a.tv_sec) * 1000000000ll + (b.tv_nsec - a.tv_nsec)); } return m; }
VkShaderModule vk_shader_module_compute(vkshader_t *s, uint64_t um, uint64_t im, uint64_t fm, uint64_t fh, int alt) { extern int g_prof_on; extern uint64_t g_prof_ns[8]; struct timespec a, b; if (g_prof_on) clock_gettime(CLOCK_MONOTONIC, &a);
    VkShaderModule m = vk_shader_module_(s, um, im, alt && !(um | im | fm | fh) ? 1u << 31 : 0, 0, 0, fm, fh); if (g_prof_on) { clock_gettime(CLOCK_MONOTONIC, &b); g_prof_ns[3] += (uint64_t)((b.tv_sec - a.tv_sec) * 1000000000ll + (b.tv_nsec - a.tv_nsec)); } return m; }
static VkShaderModule vk_shader_module_(vkshader_t *s, uint64_t um, uint64_t im, uint32_t xo, int fd, uint64_t vi, uint64_t fm, uint64_t fh) {
    int afunc = (fd >> 2) & 7; int dual = fd >> 1 & 1; fd &= 1;   // fd bit 1: dual-source; bits 2-4: NVN alpha test func (2..7)
    if (fd && (s->stage != 1 || s->depth_repl)) fd = 0;
    if (dual && s->stage != 1) dual = 0;
    if (afunc && s->stage != 1) afunc = 0;
    if (!afunc && s->stage == 1) vi = 0;
    if (!(um | im | xo | (uint64_t)fd | (uint64_t)dual | (uint64_t)afunc | vi | fm | fh) || !s->spv) return s->mod;
    if (xo == 1u << 31) {   // DM_VK_SPV_ALT
        pthread_mutex_lock(&g_sh_mu); for (int i = 0; i < s->nvar; i++) if (s->var[i].um == 0 && s->var[i].im == 0 && s->var[i].xo == xo && s->var[i].fm == 0 && s->var[i].fh == 0) { VkShaderModule m = s->var[i].mod; pthread_mutex_unlock(&g_sh_mu); return m; }
        VkShaderModule m = alt_module(s); if (s->nvar < 8) s->var[s->nvar++] = (typeof(s->var[0])){0, 0, xo, 0, m, 0, 0, 0}; pthread_mutex_unlock(&g_sh_mu); return m; }
    xo &= ~(1u << 31);
    int fd_key = fd | (dual << 1) | (afunc << 2);
    pthread_mutex_lock(&g_sh_mu);
    for (int i = 0; i < s->nvar; i++) if (s->var[i].um == um && s->var[i].im == im && s->var[i].xo == xo && s->var[i].fd == fd_key && s->var[i].vi == vi && s->var[i].fm == fm && s->var[i].fh == fh) { VkShaderModule m = s->var[i].mod; pthread_mutex_unlock(&g_sh_mu); return m; }
    uint16_t bind[64]; uint8_t kind[64]; int nb = 0;
    for (int i = 0; i < s->nbind && i < 64; i++) if ((um | im) >> i & 1) { bind[nb] = s->b[i].binding; kind[nb++] = um >> i & 1 ? 1 : 2; }
    uint32_t nw = s->nspv, *w = nb ? spv_int_images(s->spv, s->nspv, bind, kind, nb, &nw) : NULL; VkShaderModule m = s->mod;
    if ((fm | fh) && (w || !nb)) {
        uint16_t fbind[64]; uint8_t fmode[64]; int nfb = 0;
        for (int i = 0; i < s->nbind && i < 64; i++) {
            int b0 = (int)(fm >> i & 1), b1 = (int)(fh >> i & 1);
            if (b0 || b1) { fbind[nfb] = s->b[i].binding; fmode[nfb++] = (uint8_t)(b0 && b1 ? 2 : b0 ? 1 : 3); }
        }
        if (nfb) { uint32_t n2 = 0, *w2 = spv_img_floatize(w ? w : s->spv, nw, fbind, fmode, nfb, &n2); free(w); w = w2; nw = n2; }
    }
    if (xo && (w || !(nb || fm || fh))) { uint32_t n2 = 0, *w2 = spv_add_outputs(w ? w : s->spv, nw, xo, &n2); free(w); w = w2; nw = n2;
        if (w && s->stage == 0) { uint32_t n3 = 0, *w3 = spv_vs_init(w, nw, &n3); if (w3) { free(w); w = w3; nw = n3; } } }   // the added outputs start as (0, 0, 0, 1) too
    if (fd && (w || !(nb || xo || fm || fh))) { uint32_t n2 = 0, *w2 = spv_frag_depth(w ? w : s->spv, nw, &n2); free(w); w = w2; nw = n2; }
    if (dual && (w || !(nb || xo || fd || fm || fh))) { uint32_t n2 = 0, *w2 = spv_dual(w ? w : s->spv, nw, &n2); free(w); w = w2; nw = n2; }
    if (afunc && (w || !(nb || xo || fd || dual || fm || fh))) { uint32_t n2 = 0, *w2 = spv_alpha_test(w ? w : s->spv, nw, afunc, (uint32_t)vi, &n2); free(w); w = w2; nw = n2; }
    if (vi && s->stage == 0) { uint32_t n2 = 0, *w2 = spv_vertex_signedness(w ? w : s->spv, nw, vi, &n2); free(w); w = w2; nw = n2; }
    if (w) { VkShaderModuleCreateInfo ci = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, NULL, 0, (size_t)nw * 4, w};
        if (vkCreateShaderModule(V.dev, &ci, NULL, &m)) { m = s->mod; VKLOG("[RED] shader %016llx: its variant was refused (bindings %#llx / %#llx, float-img %#llx / %#llx, outputs %#x, fragment depth %d, dual source %d, alpha test %d)", (unsigned long long)s->key, (unsigned long long)um, (unsigned long long)im, (unsigned long long)fm, (unsigned long long)fh, xo, fd, dual, afunc); }
        else VKLOG("shader %016llx: variant for bindings %#llx (uint texels) %#llx (int texels), float-img %#llx / %#llx, outputs added %#x, fragment depth written %d, dual source %d, alpha test %d", (unsigned long long)s->key, (unsigned long long)um, (unsigned long long)im, (unsigned long long)fm, (unsigned long long)fh, xo, fd, dual, afunc);
        free(w); }
    else VKLOG("[RED] shader %016llx: no variant could be made (bindings %#llx / %#llx, float-img %#llx / %#llx, outputs %#x, fragment depth %d, dual source %d, alpha test %d)", (unsigned long long)s->key, (unsigned long long)um, (unsigned long long)im, (unsigned long long)fm, (unsigned long long)fh, xo, fd, dual, afunc);
    if (s->nvar < 8) s->var[s->nvar++] = (typeof(s->var[0])){um, im, xo, fd_key, m, vi, fm, fh};
    pthread_mutex_unlock(&g_sh_mu);
    return m;
}
// Static support, zero and disabled-attribute buffers. Maxwell supplies (0,0,0,1) for disabled generic attributes; its register words are float bit patterns even when a shader reads them as integers.
static VkBuffer static_buf(int which) {
    static VkBuffer b[3]; static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    { VkBuffer r = __atomic_load_n(&b[which], __ATOMIC_ACQUIRE); if (r) return r; }   // made already: no lock (every draw binds them)
    pthread_mutex_lock(&mu);
    if (!b[which]) {
        VkBuffer nb; VkBufferCreateInfo bi = {VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, NULL, 0, 65536, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, VK_SHARING_MODE_EXCLUSIVE};
        VKCHK(vkCreateBuffer(V.dev, &bi, NULL, &nb)); VkMemoryRequirements req; vkGetBufferMemoryRequirements(V.dev, nb, &req);
        VkMemoryAllocateInfo ai = {VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, NULL, req.size, vk_mem_type(req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, 0)};
        VkDeviceMemory m; VKCHK(vkAllocateMemory(V.dev, &ai, NULL, &m)); VKCHK(vkBindBufferMemory(V.dev, nb, m, 0));
        void *p; VKCHK(vkMapMemory(V.dev, m, 0, VK_WHOLE_SIZE, 0, &p)); memset(p, 0, 65536);
        if (which == 0) for (int i = 0; i < 73; i++) *(float *)((uint8_t *)p + 192 + 16 * i) = 1.0f;   // render_scale[i].x (SupportBuffer.cs layout)
        if (which == 2) ((float *)p)[3] = 1.0f;   // Odyssey's depth pre-pass reads an absent attribute's .w as its flower displacement weight; zero disagrees with the material pass and leaves stale colour.
        __atomic_store_n(&b[which], nb, __ATOMIC_RELEASE);   // published once filled
    }
    pthread_mutex_unlock(&mu);
    return b[which];
}
VkBuffer vk_support_buffer(void) { return static_buf(0); }
VkBuffer vk_zero_buffer(void) { return static_buf(1); }
VkBuffer vk_default_attribute_buffer(void) { return static_buf(2); }
// a shader's c1 constants: copied once into a buffer of their own (the bundle bytes do not change; the reflection is never compressed)
void vk_shader_c1(vkshader_t *s, VkBuffer *buf, VkDeviceSize *off, VkDeviceSize *len) {
    if (!s->c1_len) { *buf = vk_zero_buffer(); *off = 0; *len = 65536; return; }
    if (!s->c1_buf) {
        VkBufferCreateInfo bi = {VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, NULL, 0, (s->c1_len + 255) & ~255u, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, VK_SHARING_MODE_EXCLUSIVE};
        VKCHK(vkCreateBuffer(V.dev, &bi, NULL, &s->c1_buf)); VkMemoryRequirements req; vkGetBufferMemoryRequirements(V.dev, s->c1_buf, &req);
        VkMemoryAllocateInfo ai = {VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, NULL, req.size, vk_mem_type(req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, 0)};
        VkDeviceMemory m; VKCHK(vkAllocateMemory(V.dev, &ai, NULL, &m)); VKCHK(vkBindBufferMemory(V.dev, s->c1_buf, m, 0));
        void *p; VKCHK(vkMapMemory(V.dev, m, 0, VK_WHOLE_SIZE, 0, &p)); memset(p, 0, bi.size); memcpy(p, s->c1, s->c1_len);
    }
    *buf = s->c1_buf; *off = 0; *len = (s->c1_len + 255) & ~255u;
}
// pipeline layouts by the set layouts of their stages (an empty layout fills the sets of absent stages)
VkPipelineLayout vk_pipeline_layout(VkDescriptorSetLayout sets[5], int nsets) {
    static VkDescriptorSetLayout empty; static nvn_hmap cache = {.klen = 5 * sizeof(VkDescriptorSetLayout)}; static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    pthread_mutex_lock(&mu);
    if (!empty) { VkDescriptorSetLayoutCreateInfo li = {VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO}; VKCHK(vkCreateDescriptorSetLayout(V.dev, &li, NULL, &empty)); }
    VkDescriptorSetLayout k[5]; for (int i = 0; i < 5; i++) { k[i] = i < nsets && sets[i] ? sets[i] : (i < nsets ? empty : VK_NULL_HANDLE); if (i < nsets) sets[i] = k[i]; }   // absent stages get the empty layout (the caller allocates their sets from it)
    VkPipelineLayout pl = nvn_hm_get(&cache, k);
    if (!pl) {
        VkPipelineLayoutCreateInfo ci = {VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO, NULL, 0, (uint32_t)nsets, k};
        VKCHK(vkCreatePipelineLayout(V.dev, &ci, NULL, &pl)); nvn_hm_put(&cache, k, pl);
    }
    pthread_mutex_unlock(&mu);
    return pl;
}
