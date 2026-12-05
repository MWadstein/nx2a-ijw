"""Host-compiled regression tests for transactional saves in nxnative/dm/host/hle_fs.c.

Covers:
  - Per-transaction poison isolation (account vs. device save)
  - Stale writable handle rejection after rollback via work_gen (9a4a3c5f8)
  - ApplicationId 0 resolution and live read-only own-save scan (e26d42aec, 9a4a3c5f8)
  - Read-only write log capping (2a8ad3469)
  - Front-end notification on final save publication failure (b26102cf1)
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
HLE_FS = ROOT / 'nxnative/dm/host/hle_fs.c'


@unittest.skipUnless(sys.platform == 'darwin' and shutil.which('cc'), 'macOS host C compiler required')
class SaveTransactions(unittest.TestCase):
    def test_save_transactions_and_stale_handles(self):
        with tempfile.TemporaryDirectory(prefix='nx2a-save-txn-') as tmp:
            tdir = Path(tmp)
            # Minimal stub headers for hle.h and front.h so hle_fs.c compiles standalone on host.
            (tdir / 'front.h').write_text('#pragma once\n', encoding='utf-8')
            (tdir / 'hle.h').write_text(r'''#pragma once
#include <stdint.h>
#include <stddef.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <time.h>

typedef uint32_t Result;
#define RES_OK 0u
#define RES_FAIL 0x202u
#define DM_GAME_PROGRAM_ID 0x0100606026F12000ull
#define HLE_FORCE_BIG(sym, doc, ret, name, ...) static ret name(__VA_ARGS__)
#define HLE_FORCE HLE_FORCE_BIG

static struct { int fs; } g_flag;
static uint64_t g_t0_ns;
static uint64_t now_ns(void) { return clock_gettime_nsec_np(CLOCK_MONOTONIC); }
static int g_main_imports_save = 1;
static int dm_main_imports(const char *sym) { (void)sym; return g_main_imports_save; }
static int dm_mii_standin(const char *dir) { (void)dir; return 0; }
static void dm_guest_write_prepare(void *buf, size_t sz) { (void)buf; (void)sz; }

static char g_logbuf[65536];
static size_t g_loglen;
static int g_ro_log_lines;
static int g_ro_suppress_seen;
static void test_log(const char *fmt, ...) {
    char line[1024];
    va_list ap; va_start(ap, fmt); vsnprintf(line, sizeof line, fmt, ap); va_end(ap);
    if (strstr(line, "fs write to a read-only mount:")) g_ro_log_lines++;
    if (strstr(line, "(suppressing further messages)")) g_ro_suppress_seen++;
    size_t n = strlen(line);
    if (g_loglen + n + 2 < sizeof g_logbuf) {
        memcpy(g_logbuf + g_loglen, line, n);
        g_loglen += n;
        g_logbuf[g_loglen++] = '\n';
        g_logbuf[g_loglen] = 0;
    }
}
#define LOG(...) test_log(__VA_ARGS__)
#define die(...) do { fprintf(stderr, "die: " __VA_ARGS__); fprintf(stderr, "\n"); abort(); } while (0)
''', encoding='utf-8')

            (tdir / 'notify.c').write_text(r'''
int g_notify_count;
int g_notify_last_err;
void front_save_failed(int err) { g_notify_count++; g_notify_last_err = err; }
''', encoding='utf-8')
            shutil.copy2(HLE_FS, tdir / 'hle_fs.c')
            harness = tdir / 'test.c'
            harness.write_text('''#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/stat.h>

extern int g_notify_count;
extern int g_notify_last_err;

#include "hle_fs.c"

static void read_host_file(const char *path, char *out, size_t cap) {
    FILE *f = fopen(path, "rb");
    assert(f != NULL);
    size_t n = fread(out, 1, cap - 1, f);
    out[n] = 0;
    fclose(f);
}

int main(int argc, char **argv) {
    assert(argc == 2);
    const char *base = argv[1];
    char save_dir[512], dev_dir[520];
    snprintf(save_dir, sizeof save_dir, "%s/save", base);
    snprintf(dev_dir, sizeof dev_dir, "%s/save_device", base);
    setenv("DM_SAVE", save_dir, 1);

    // 1. Mount both account save and device save, plus own read-only save via ApplicationId 0.
    assert(h_fs_SaveExisting(0, NULL) == 1);
    assert(h_fs_SaveExisting(DM_GAME_PROGRAM_ID, NULL) == 1);
    assert(h_fs_SaveExisting(0x0100999999999999ull, NULL) == 0);
    assert(h_fs_MountSaveRO("badro", 0x0100999999999999ull, NULL) == 0x7d402u);

    assert(h_fs_MountSave("save", NULL) == RES_OK);
    assert(h_fs_MountDeviceSave("dev") == RES_OK);
    assert(h_fs_MountSaveRO("savero", 0, NULL) == RES_OK);

    // Seed committed files on both mounts.
    uint64_t fh = 0, dh = 0;
    assert(h_fs_CreateFile("save:/a.bin", 4) == RES_OK);
    assert(h_fs_OpenFile(&fh, "save:/a.bin", MODE_READ | MODE_WRITE) == RES_OK);
    assert(h_fs_WriteFile(fh, 0, "ORIG", 4, NULL) == RES_OK);
    h_fs_CloseFile(fh);
    assert(h_fs_Commit("save") == RES_OK);

    assert(h_fs_CreateFile("dev:/d.bin", 4) == RES_OK);
    assert(h_fs_OpenFile(&dh, "dev:/d.bin", MODE_READ | MODE_WRITE) == RES_OK);
    assert(h_fs_WriteFile(dh, 0, "DEV1", 4, NULL) == RES_OK);
    h_fs_CloseFile(dh);
    assert(h_fs_Commit("dev") == RES_OK);

    // 2. Per-transaction poison isolation + stale handle rejection after rollback (9a4a3c5f8).
    // Open a writable handle on save:/a.bin before poisoning and rolling back save:.
    uint64_t stale_h = 0;
    assert(h_fs_OpenFile(&stale_h, "save:/a.bin", MODE_READ | MODE_WRITE) == RES_OK);
    int save_txn = txn_of_dir(g_mnt[0].dir);
    assert(save_txn >= 0);
    save_poison_txn(save_txn, ENOSPC);

    // Device save is unaffected by account save's poison and commits cleanly.
    assert(h_fs_OpenFile(&dh, "dev:/d.bin", MODE_READ | MODE_WRITE) == RES_OK);
    assert(h_fs_WriteFile(dh, 0, "DEV2", 4, NULL) == RES_OK);
    h_fs_CloseFile(dh);
    g_notify_count = 0;
    assert(h_fs_Commit("dev") == RES_OK);
    assert(g_notify_count == 0);

    // Account save commit is refused, rolls back .work, bumps work_gen, and notifies front end.
    assert(h_fs_Commit("save") == RES_FAIL);
    assert(g_notify_count == 1 && g_notify_last_err == ENOSPC);

    // Both WriteFile and SetFileSize on the pre-rollback handle must be rejected.
    assert(h_fs_WriteFile(stale_h, 0, "LOST", 4, NULL) == RES_FAIL);
    assert(h_fs_SetFileSize(stale_h, 2) == RES_FAIL);
    h_fs_CloseFile(stale_h);

    // Opening a fresh handle after rollback succeeds and commits normally.
    assert(h_fs_OpenFile(&fh, "save:/a.bin", MODE_READ | MODE_WRITE) == RES_OK);
    assert(h_fs_WriteFile(fh, 0, "GOOD", 4, NULL) == RES_OK);
    h_fs_CloseFile(fh);
    assert(h_fs_Commit("save") == RES_OK);

    char buf[32], p[600];
    snprintf(p, sizeof p, "%s/a.bin", save_dir);
    read_host_file(p, buf, sizeof buf);
    assert(!strcmp(buf, "GOOD"));
    snprintf(p, sizeof p, "%s/d.bin", dev_dir);
    read_host_file(p, buf, sizeof buf);
    assert(!strcmp(buf, "DEV2"));

    // 3. Read-only own-save mount scans live (immutable=0) and sees sibling commits.
    uint64_t roh = 0;
    assert(h_fs_OpenFile(&roh, "savero:/later.bin", MODE_READ) == RES_PATH_NOT_FOUND);
    assert(h_fs_CreateFile("save:/later.bin", 4) == RES_OK);
    assert(h_fs_OpenFile(&fh, "save:/later.bin", MODE_READ | MODE_WRITE) == RES_OK);
    assert(h_fs_WriteFile(fh, 0, "LIVE", 4, NULL) == RES_OK);
    h_fs_CloseFile(fh);
    assert(h_fs_Commit("save") == RES_OK);

    assert(h_fs_OpenFile(&roh, "savero:/later.bin", MODE_READ) == RES_OK);
    size_t got = 0;
    memset(buf, 0, sizeof buf);
    assert(h_fs_ReadFile(&got, roh, 0, buf, 4) == RES_OK);
    assert(got == 4 && !memcmp(buf, "LIVE", 4));
    h_fs_CloseFile(roh);

    // 4. Read-only write log capping (2a8ad3469): 20 rejected writes produce at most 9 log lines.
    g_ro_log_lines = 0;
    g_ro_suppress_seen = 0;
    for (int k = 0; k < 20; k++) {
        char path[64];
        snprintf(path, sizeof path, "savero:/ro_%d.bin", k);
        assert(h_fs_CreateFile(path, 1) == RES_FAIL);
    }
    assert(g_ro_log_lines == 9);
    assert(g_ro_suppress_seen == 1);

    // 5. Final save publication failure notifies front_save_failed (b26102cf1).
    g_notify_count = 0;
    g_notify_last_err = 0;
    setenv("DM_TEST_FS_FAILAT", "commitclone:1", 1);
    assert(h_fs_Commit("save") == RES_FAIL);
    assert(g_notify_count == 1 && g_notify_last_err == ENOSPC);

    // Next commit succeeds without error.
    unsetenv("DM_TEST_FS_FAILAT");
    assert(h_fs_Commit("save") == RES_OK);
    return 0;
}
''', encoding='utf-8')

            exe = tdir / 'test_save_txn'
            subprocess.run(
                ['cc', '-std=gnu11', '-Wall', '-Wextra', '-Wno-unused-function',
                 '-Wno-unused-parameter', '-I', str(tdir), str(harness), str(tdir / 'notify.c'), '-o', str(exe), '-pthread'],
                check=True,
            )
            res = subprocess.run([str(exe), str(tdir)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stdout + res.stderr)


if __name__ == '__main__':
    unittest.main()
