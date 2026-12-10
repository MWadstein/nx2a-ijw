"""Exercise unaligned memory pool splitting in gfx_vk_core.c:mtl_pool_add."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import csrc  # noqa: E402


class UnalignedPools(unittest.TestCase):
    @unittest.skipUnless(shutil.which('cc'), 'a host C compiler is required')
    def test_mtl_pool_add_splits_unaligned_pools(self):
        src = (Path(__file__).resolve().parents[1] / 'nxnative/dm/android/gfx_vk_core.c').read_text(encoding='utf-8')
        func = csrc.function(src, 'void mtl_pool_add(')
        harness = r'''
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#define ZC_CHUNK 0x10000000ull
__attribute__((format(printf, 1, 2)))
static void vklog_sink(const char *fmt, ...) { (void)fmt; }
#define VKLOG(...) vklog_sink(__VA_ARGS__)

typedef struct {
    uint64_t lo, size, base, end;
    int lazy;
    int aligned_4k;
} piece_t;

static piece_t got[64];
static int ngot;
static int mock_zc_over;
static int mock_zc_off;
static int mock_lazy_mode;
static int mock_uncached;
static int mock_tracked;
static uint64_t mock_chunk = ZC_CHUNK;
static int mock_pagesize = 4096;
static int chunk_probed;

static void vk_init(void) {}
static int zc_over(uint64_t size) { (void)size; return mock_zc_over; }
static int zc_off(void) { return mock_zc_off; }
static uint64_t zc_chunk(void) { chunk_probed++; return mock_chunk; }
static int zc_lazy_mode(void) { return mock_lazy_mode; }
static int zc_uncached(void) { return mock_uncached; }
static int nvn_dirty_tracked(const void *mem, uint64_t size) { (void)mem; (void)size; return mock_tracked; }
static int getpagesize(void) { return mock_pagesize; }

static void pool_add_one(const void *mem, uint64_t size, uint64_t base, uint64_t end, int lazy) {
    assert(ngot < 64);
    uint64_t lo = (uint64_t)(uintptr_t)mem;
    got[ngot++] = (piece_t){lo, size, base, end, lazy, ((lo | size) & 0xfff) == 0};
}

FUNCTION

static void reset(void) {
    ngot = 0;
    chunk_probed = 0;
    mock_zc_over = 0;
    mock_zc_off = 0;
    mock_lazy_mode = 0;
    mock_uncached = 0;
    mock_tracked = 0;
    mock_chunk = ZC_CHUNK;
}

static void check_contiguous(uint64_t base, uint64_t size) {
    assert(ngot > 0);
    uint64_t cur = base;
    for (int i = 0; i < ngot; i++) {
        assert(got[i].base == base);
        assert(got[i].end == base + size);
        assert(got[i].lo == cur);
        assert(got[i].size > 0);
        cur += got[i].size;
    }
    assert(cur == base + size);
}

int main(void) {
    // 1. Large 4 KB-aligned start + non-4 KB-aligned size (2.56 GB + 1 KB, like XC2).
    reset();
    uint64_t base = 0x4f46300000ull, size = 0xa0319400ull;
    mtl_pool_add((const void *)(uintptr_t)base, size);
    check_contiguous(base, size);
    assert(ngot == 12);
    assert(chunk_probed == 1);
    for (int i = 0; i < 10; i++) {
        assert(got[i].size == ZC_CHUNK && got[i].aligned_4k && !got[i].lazy);
    }
    assert(got[10].size == 0x319000ull && got[10].aligned_4k && !got[10].lazy);
    assert(got[11].lo == base + 0xa0319000ull && got[11].size == 0x400ull && !got[11].aligned_4k && !got[11].lazy);

    // 2. Unaligned start AND unaligned end with 2 full 4 KB interior pages.
    reset();
    mock_lazy_mode = 2;
    mock_tracked = 1;
    mtl_pool_add((const void *)(uintptr_t)0x10400ull, 0x3800ull);
    check_contiguous(0x10400ull, 0x3800ull);
    assert(ngot == 3);
    assert(got[0].lo == 0x10400ull && got[0].size == 0xc00ull && !got[0].aligned_4k && !got[0].lazy);
    assert(got[1].lo == 0x11000ull && got[1].size == 0x2000ull && got[1].aligned_4k && got[1].lazy);
    assert(got[2].lo == 0x13000ull && got[2].size == 0xc00ull && !got[2].aligned_4k && !got[2].lazy);

    // 3. Unaligned start + 4 KB-aligned end.
    reset();
    mtl_pool_add((const void *)(uintptr_t)0x10400ull, 0x2c00ull);
    check_contiguous(0x10400ull, 0x2c00ull);
    assert(ngot == 2);
    assert(got[0].lo == 0x10400ull && got[0].size == 0xc00ull && !got[0].aligned_4k);
    assert(got[1].lo == 0x11000ull && got[1].size == 0x2000ull && got[1].aligned_4k);

    // 4. Small unaligned pools with no full 4 KB page stay a single copied piece.
    reset();
    mtl_pool_add((const void *)(uintptr_t)0x10000ull, 0x400ull);
    check_contiguous(0x10000ull, 0x400ull);
    assert(ngot == 1 && !got[0].aligned_4k && !got[0].lazy);

    reset();
    mtl_pool_add((const void *)(uintptr_t)0x10800ull, 0x1000ull);
    check_contiguous(0x10800ull, 0x1000ull);
    assert(ngot == 1 && !got[0].aligned_4k && !got[0].lazy);

    // 5. zc_over(size) keeps unaligned pool whole and copied.
    reset();
    mock_zc_over = 1;
    mtl_pool_add((const void *)(uintptr_t)base, size);
    check_contiguous(base, size);
    assert(ngot == 1 && !chunk_probed && !got[0].lazy);

    // 6. zc_off() keeps unaligned pool whole and copied without probing chunks.
    reset();
    mock_zc_off = 1;
    mtl_pool_add((const void *)(uintptr_t)base, size);
    check_contiguous(base, size);
    assert(ngot == 1 && !chunk_probed && !got[0].lazy);

    // 7. Standard 4 KB-aligned pools are unchanged.
    reset();
    mtl_pool_add((const void *)(uintptr_t)0x20000ull, 0x40000ull);
    check_contiguous(0x20000ull, 0x40000ull);
    assert(ngot == 1 && got[0].aligned_4k && !chunk_probed);

    reset();
    mock_chunk = 0x8000000ull; // 128 MB probed chunk
    mtl_pool_add((const void *)(uintptr_t)0x20000000ull, 0x18000000ull);
    check_contiguous(0x20000000ull, 0x18000000ull);
    assert(ngot == 3 && chunk_probed == 1);
    for (int i = 0; i < 3; i++) {
        assert(got[i].size == 0x8000000ull && got[i].aligned_4k);
    }

    return 0;
}
'''.replace('FUNCTION', func)
        with tempfile.TemporaryDirectory(prefix='nx2a-unaligned-pool-') as tmp:
            c, exe = Path(tmp) / 'check.c', Path(tmp) / 'check'
            c.write_text(harness, encoding='utf-8')
            subprocess.run(['cc', '-std=gnu11', '-Wall', '-Wextra', '-Werror', str(c), '-o', str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=15)

    @unittest.skipUnless(shutil.which('cc'), 'a host C compiler is required')
    def test_shadow_pools_need_sync_and_note_shadow(self):
        src = (Path(__file__).resolve().parents[1] / 'nxnative/dm/android/gfx_vk_core.c').read_text(encoding='utf-8')
        need_fn = csrc.function(src, 'static int shadow_pools_need_sync(')
        note_fn = csrc.function(src, 'void vk_pool_note_shadow(')
        harness = r'''
#include <assert.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>

typedef struct {
    uint64_t lo, hi;
    uint8_t *shadow, *baseline;
    int synced;
    uint64_t stamp0;
    const void *span;
} vkpool_t;

typedef struct {
    int shadow_touched;
} vksub_t;

static pthread_rwlock_t g_pool_mu = PTHREAD_RWLOCK_INITIALIZER;
static vkpool_t g_pool[8];
static int g_npool;
static vksub_t g_slot[4];
static int g_cur = -1;

static uint64_t dirty_lo, dirty_hi;
static int dirty_calls;

static int nvn_dirty_since_span(const void *span, const void *addr, uint64_t size, uint64_t stamp) {
    (void)span; (void)stamp;
    dirty_calls++;
    uint64_t a = (uint64_t)(uintptr_t)addr, b = a + size;
    return dirty_hi > dirty_lo && a < dirty_hi && b > dirty_lo;
}

NOTE_FN
NEED_FN

int main(void) {
    uint8_t sh[1024] = {0}, bl[1024] = {0};
    int dummy_span = 1;
    int has_shadow = -1;

    // 1. Zero-copy pools only: no shadow, no sync needed.
    g_npool = 1;
    g_pool[0] = (vkpool_t){.lo = 0x100000, .hi = 0x200000, .shadow = NULL};
    assert(shadow_pools_need_sync(&has_shadow) == 0 && has_shadow == 0);

    // 2. Unsynced shadow pool needs sync.
    g_npool = 2;
    g_pool[1] = (vkpool_t){.lo = 0x200000, .hi = 0x200400, .shadow = sh, .baseline = bl, .synced = 0, .span = &dummy_span};
    assert(shadow_pools_need_sync(&has_shadow) == 1 && has_shadow == 1);

    // 3. Tracked, synced, clean shadow pool (e.g. untouched 1 KB unaligned tail) skips sync.
    g_pool[1].synced = 1;
    dirty_lo = dirty_hi = 0;
    dirty_calls = 0;
    assert(shadow_pools_need_sync(&has_shadow) == 0 && has_shadow == 1 && dirty_calls == 1);

    // 4. Dirty block in shadow pool triggers sync.
    dirty_lo = 0x200100; dirty_hi = 0x200200;
    assert(shadow_pools_need_sync(&has_shadow) == 1 && has_shadow == 1);

    // 5. Untracked shadow pool (span == NULL) always needs sync.
    dirty_lo = dirty_hi = 0;
    g_pool[1].span = NULL;
    assert(shadow_pools_need_sync(&has_shadow) == 1 && has_shadow == 1);

    // 6. Missing baseline always needs sync.
    g_pool[1].span = &dummy_span;
    g_pool[1].baseline = NULL;
    assert(shadow_pools_need_sync(&has_shadow) == 1 && has_shadow == 1);

    // 7. vk_pool_note_shadow marks active slot only for shadow pools or NULL (BDA).
    g_cur = 2;
    g_slot[2].shadow_touched = 0;
    vk_pool_note_shadow(&g_pool[0]); // zero-copy
    assert(g_slot[2].shadow_touched == 0);
    vk_pool_note_shadow(&g_pool[1]); // copied
    assert(g_slot[2].shadow_touched == 1);
    g_slot[2].shadow_touched = 0;
    vk_pool_note_shadow(NULL); // BDA table with shadow pool
    assert(g_slot[2].shadow_touched == 1);
    g_cur = -1;
    vk_pool_note_shadow(&g_pool[1]); // no open submission: safe no-op
    return 0;
}
'''.replace('NOTE_FN', note_fn).replace('NEED_FN', need_fn)
        with tempfile.TemporaryDirectory(prefix='nx2a-shadow-sync-') as tmp:
            c, exe = Path(tmp) / 'check.c', Path(tmp) / 'check'
            c.write_text(harness, encoding='utf-8')
            subprocess.run(['cc', '-std=gnu11', '-Wall', '-Wextra', '-Werror', str(c), '-o', str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=15)


if __name__ == '__main__':
    unittest.main()
