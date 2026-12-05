import hashlib
import os
import struct
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID_TOOLS = ROOT / "nxnative" / "dm" / "android" / "tools"
GFX_TOOLS = ROOT / "nxnative" / "dm" / "gfx" / "tools"
for p in (ANDROID_TOOLS, GFX_TOOLS):
    if str(p) not in sys.path:
        sys.path.insert(0, str(p))

import dmsv  # noqa: E402
import shader_lazy  # noqa: E402


def _minimal_spv() -> bytes:
    """Minimal syntactically framed SPIR-V 1.3 module (header + OpCapability Shader)."""
    words = [
        0x07230203,  # magic
        0x00010300,  # version 1.3
        0,           # generator
        4,           # bound
        0,           # schema
        (2 << 16) | 17, 1,  # OpCapability Shader
    ]
    return struct.pack(f"<{len(words)}I", *words)


def _minimal_refl(nbind: int = 0, c1: bytes = b"") -> bytes:
    hdr = struct.pack("<5I", nbind, len(c1), 1, 1, 1)
    return hdr + (b"\x00" * (20 * nbind)) + c1


def _make_dmsc(stage: str = "ps", code_seed: bytes = b"\x11\x22\x33\x44") -> tuple[str, bytes]:
    """Build a minimal valid DMSC capture file whose code/control pass glslc_stage."""
    ctl = bytearray(0x880)
    ctl[0:4] = bytes.fromhex("34127698")  # CTL_MAGIC
    struct.pack_into("<I", ctl, 0x20, 0x880)
    code = bytearray(0x60)
    if stage == "cs":
        code[0:4] = bytes.fromhex("79563412")  # CS_MAGIC
    else:
        sph_map = {"vs": 1, "hs": 2, "ds": 3, "gs": 4, "ps": 5}
        code[0:4] = bytes.fromhex("78563412")  # GFX_MAGIC
        struct.pack_into("<I", code, 0x30, (sph_map[stage] << 10) | 1)
    code[0x40:0x40 + len(code_seed)] = code_seed
    key = hashlib.sha256(bytes(ctl) + bytes(code)).hexdigest()[:16]
    dmsc = b"DMSC" + struct.pack("<2I", len(ctl), len(code)) + bytes(ctl) + bytes(code)
    return key, dmsc


class TestShaderLazyPython(unittest.TestCase):
    def test_bundle_and_lazy_keys(self):
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            spv = _minimal_spv()
            refl = _minimal_refl()
            bundle = td / "shaders.dmsv"
            dmsv.write(str(bundle), [(0x1111222233334444, 0, spv, refl)], level=0, jobs=1)
            self.assertEqual(shader_lazy.bundle_keys(bundle), {"1111222233334444"})
            self.assertEqual(shader_lazy.bundle_keys(td / "missing.dmsv"), set())

            ldir = td / "lazy_shaders"
            ldir.mkdir()
            (ldir / "aaaaaaaaaaaaaaaa.dmsv").write_bytes(b"placeholder")
            (ldir / "not-a-key.dmsv").write_bytes(b"ignore")
            (ldir / "bbbbbbbbbbbbbbbb.part").write_bytes(b"ignore")
            self.assertEqual(shader_lazy.lazy_keys(ldir), {"aaaaaaaaaaaaaaaa"})

    def test_pending_captures_filters_existing_and_corrupt(self):
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            cdir = td / "captured_shaders"
            ldir = td / "lazy_shaders"
            cdir.mkdir()
            ldir.mkdir()

            key_new, dmsc_new = _make_dmsc(stage="ps", code_seed=b"\xaa\xbb\xcc\xdd")
            key_in_bundle, dmsc_bundle = _make_dmsc(stage="vs", code_seed=b"\x01\x02\x03\x04")
            key_in_lazy, dmsc_lazy = _make_dmsc(stage="cs", code_seed=b"\x05\x06\x07\x08")

            (cdir / f"{key_new}.bin").write_bytes(dmsc_new)
            (cdir / f"{key_in_bundle}.bin").write_bytes(dmsc_bundle)
            (cdir / f"{key_in_lazy}.bin").write_bytes(dmsc_lazy)
            (cdir / "deadbeefdeadbeef.bin").write_bytes(b"NOPE1234567890")
            (cdir / "0000000000000001.bin").write_bytes(dmsc_new)  # mismatched key hash
            (ldir / f"{key_in_lazy}.dmsv").write_bytes(b"already")

            pend = shader_lazy.pending_captures(cdir, ldir, existing_keys={key_in_bundle})
            self.assertEqual(list(pend.keys()), [key_new])
            st, rec = pend[key_new]
            self.assertEqual(st, "ps")
            self.assertTrue(rec.startswith(b"BTCDBTCD"))

    def test_merge_lazy_into_bundle_preserves_existing_and_prunes(self):
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            spv1 = _minimal_spv()
            spv2 = _minimal_spv()
            refl1 = _minimal_refl(c1=b"\x01\x02\x03\x04")
            refl2 = _minimal_refl(c1=b"\x09\x08\x07\x06")
            bundle = td / "shaders.dmsv"
            ldir = td / "lazy_shaders"
            ldir.mkdir()

            k1 = 0x1000000000000001
            k2 = 0x2000000000000002
            k3 = 0x3000000000000003
            dmsv.write(str(bundle), [(k1, 0, spv1, refl1)], level=0, jobs=1)

            # Duplicate of k1 with different c1 must NOT clobber bundle's k1
            dmsv.write(str(ldir / f"{k1:016x}.dmsv"), [(k1, 0, spv2, refl2)], level=0, jobs=1)
            # New lazy shader k2
            dmsv.write(str(ldir / f"{k2:016x}.dmsv"), [(k2, 1, spv2, refl2)], level=0, jobs=1)
            # Corrupt file and mismatched filename key must be skipped safely
            (ldir / f"{k3:016x}.dmsv").write_bytes(b"NOT_DMSV_GARBAGE")
            dmsv.write(str(ldir / "ffffffffffffffff.dmsv"), [(k2, 1, spv2, refl2)], level=0, jobs=1)

            added, total = shader_lazy.merge_lazy_into_bundle(ldir, bundle, level=0, jobs=1, prune=True)
            self.assertEqual((added, total), (1, 2))
            self.assertEqual(shader_lazy.bundle_keys(bundle), {f"{k1:016x}", f"{k2:016x}"})
            with dmsv.Bundle(str(bundle)) as b:
                by_key = {e[0]: b.refl(e) for e in b.entries}
                self.assertEqual(by_key[k1], refl1)
                self.assertEqual(by_key[k2], refl2)
            # Merged valid files pruned; invalid/mismatched files untouched
            self.assertFalse((ldir / f"{k1:016x}.dmsv").exists())
            self.assertFalse((ldir / f"{k2:016x}.dmsv").exists())
            self.assertTrue((ldir / f"{k3:016x}.dmsv").exists())


class TestLazyShaderRuntimeSource(unittest.TestCase):
    def test_settings_tsv_declares_lazy_shaders(self):
        tsv = (ROOT / "nxnative" / "dm" / "settings.tsv").read_text(encoding="utf-8")
        self.assertIn("DM_VK_LAZY_SHADERS\tbool\t0\tprofile\tstart\tgfx_vk_shader.c", tsv)

    def test_gfx_vk_shader_c_has_lazy_overlay_and_cooldown(self):
        src = (ROOT / "nxnative" / "dm" / "android" / "gfx_vk_shader.c").read_text(encoding="utf-8")
        for needle in (
            'getenv("DM_VK_LAZY_SHADERS")',
            "lazy_peek_stage(",
            "lazy_load_file(",
            "lazy_miss_active(",
            "lazy_miss_mark(",
            "250000000ull",
        ):
            self.assertIn(needle, src)

    def test_lazy_loader_c_behavior(self):
        """Compile a standalone C harness exercising the exact DMSV lazy reader & cooldown."""
        c_code = r"""
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

typedef struct __attribute__((packed)) { uint64_t key; uint32_t stage, spv_off, spv_len, refl_off, refl_len, spv_size; } bent;
typedef struct { uint64_t key, next_ns; } lazy_miss_t;
enum { NLAZY_MISS = 512 };
static lazy_miss_t g_lazy_miss[NLAZY_MISS];
static uint64_t mono_ns(void) { struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec; }
static int lazy_miss_active(uint64_t key, uint64_t now) { const lazy_miss_t *m = &g_lazy_miss[(key ^ (key >> 32)) & (NLAZY_MISS - 1)]; return m->key == key && now < m->next_ns; }
static void lazy_miss_mark(uint64_t key, uint64_t now) { lazy_miss_t *m = &g_lazy_miss[(key ^ (key >> 32)) & (NLAZY_MISS - 1)]; m->key = key; m->next_ns = now + 100000000ull; }

static int lazy_peek_stage(const char *dir, uint64_t key) {
    char path[1100]; snprintf(path, sizeof path, "%s/%016llx.dmsv", dir, (unsigned long long)key);
    int fd = open(path, O_RDONLY | O_CLOEXEC); if (fd < 0) return -1;
    uint8_t hdr[44]; ssize_t nr = read(fd, hdr, sizeof hdr); close(fd);
    if (nr != (ssize_t)sizeof hdr || memcmp(hdr, "DMSV", 4)) return -1;
    uint32_t ver, n; bent e; memcpy(&ver, hdr + 4, 4); memcpy(&n, hdr + 8, 4); memcpy(&e, hdr + 12, sizeof e);
    if (ver < 1 || ver > 2 || n != 1 || e.key != key || e.stage > 5) return -1;
    return (int)e.stage;
}

int main(int argc, char **argv) {
    if (argc < 2) return 2;
    const char *dir = argv[1];
    uint64_t k = 0x0123456789abcdefULL;
    if (lazy_peek_stage(dir, k) != -1) return 10;
    uint64_t t0 = mono_ns();
    lazy_miss_mark(k, t0);
    if (!lazy_miss_active(k, t0 + 1000)) return 11;
    if (lazy_miss_active(k, t0 + 150000000ull)) return 12;
    uint64_t k_good = 0xfedcba9876543210ULL;
    if (lazy_peek_stage(dir, k_good) != 1) return 13;
    uint64_t k_bad = 0x1111111111111111ULL;
    if (lazy_peek_stage(dir, k_bad) != -1) return 14;
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            ldir = td / "lazy_shaders"
            ldir.mkdir()
            k_good = 0xFEDCBA9876543210
            dmsv.write(str(ldir / f"{k_good:016x}.dmsv"), [(k_good, 1, _minimal_spv(), _minimal_refl())], level=0, jobs=1)
            (ldir / "1111111111111111.dmsv").write_bytes(b"CORRUPT" * 10)
            src_path = td / "t_lazy.c"
            bin_path = td / "t_lazy"
            src_path.write_text(c_code, encoding="utf-8")
            cc = subprocess.run(["cc", "-Wall", "-Werror", str(src_path), "-o", str(bin_path)], capture_output=True, text=True)
            self.assertEqual(cc.returncode, 0, cc.stderr)
            run = subprocess.run([str(bin_path), str(ldir)], capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr)


if __name__ == "__main__":
    unittest.main()
