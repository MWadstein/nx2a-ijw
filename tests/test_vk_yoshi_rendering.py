"""Unit tests for bindless UBO handle swap, target-10 2D-row buffer textures, and per-mip GPU preservation."""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


@unittest.skipUnless(shutil.which("cc"), "a host C compiler is required")
class VkYoshiRenderingTest(unittest.TestCase):
    def test_ubo_tex_word_swapped_and_normal(self):
        desc_src = (ROOT / "nxnative/dm/android/gfx_vk_exec_descriptors.inc").read_text(encoding="utf-8")
        start = desc_src.index("static uint32_t ubo_tex_word(")
        end = desc_src.index("\n}", start) + 2
        fn = desc_src[start:end]
        code = r"""
#include <assert.h>
#include <stdint.h>
enum { RS_NONE = 0, RS_TEX = 1, RS_SLOT = 2, RS_ID = 3, RS_UBO = 4 };
typedef struct { int reg; int off; int samp; int samp_arg; } dmsv_bind;
static uint32_t g_ubo[64];
static uint32_t ubo_word(int st, int reg, int off) { (void)st; (void)reg; return g_ubo[off / 4]; }
""" + fn + r"""
int main(void) {
    // Normal order: o0 = texture (0x73f), o1 = sampler (0x10200000)
    g_ubo[4] = 0x0000073fu;
    g_ubo[22] = 0x10200000u;
    dmsv_bind b_norm = { .reg = 0, .off = 16, .samp = RS_UBO, .samp_arg = 0 | (88 << 8) };
    assert(ubo_tex_word(1, &b_norm, 0) == 0x0000073fu);

    // Swapped order (SceneTexturesStruct GBufferA..D): o0 = sampler (0x10200000), o1 = texture (0x73a)
    g_ubo[8] = 0x0000073au;
    dmsv_bind b_swap = { .reg = 0, .off = 88, .samp = RS_UBO, .samp_arg = 0 | (32 << 8) };
    uint32_t combined = ubo_tex_word(1, &b_swap, 0);
    assert((combined & 0xfffffu) == 0x73au);
    assert((combined >> 20) == 0x102u);

    // Unbound: both 0
    g_ubo[10] = 0; g_ubo[11] = 0;
    dmsv_bind b_zero = { .reg = 0, .off = 40, .samp = RS_UBO, .samp_arg = 0 | (44 << 8) };
    assert(ubo_tex_word(1, &b_zero, 0) == 0);
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as tmp:
            c = pathlib.Path(tmp) / "ubo_swap.c"
            exe = pathlib.Path(tmp) / "ubo_swap"
            c.write_text(code, encoding="utf-8")
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", str(c), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True)

    def test_tbuf_2d_rows_and_per_mip_gpu_preservation_in_source(self):
        tex_src = (ROOT / "nxnative/dm/android/gfx_vk_tex.c").read_text(encoding="utf-8")
        copies_src = (ROOT / "nxnative/dm/android/gfx_vk_exec_copies.inc").read_text(encoding="utf-8")
        hdr_src = (ROOT / "nxnative/dm/android/gfx_vk.h").read_text(encoding="utf-8")
        xfb_src = (ROOT / "nxnative/dm/android/gfx_vk_exec_xfb.inc").read_text(encoding="utf-8")

        self.assertIn("NVN_TEXTURE_TARGET_BUFFER", tex_src)
        self.assertIn("im->w = n > 16384u ? 16384u : n; im->h = (n + 16383u) / 16384u;", tex_src)
        self.assertIn("uint32_t gpu_w_levels;", hdr_src)
        self.assertIn("uint64_t pkg_lv_hash[16];", hdr_src)
        self.assertIn("im->gpu_w_levels & (1u << lv)", tex_src)
        self.assertIn("d->gpu_w_levels |= 1u << ds.mipLevel;", copies_src)
        self.assertIn("im->gpu_w_levels |= 1u << r.imageSubresource.mipLevel;", copies_src)
        self.assertIn("uint32_t strm = (a >> 27) & 0x1f;", xfb_src)


    def test_dlss_runtime_opmode_switch_uses_output_texture_size(self):
        nvn_src = (ROOT / "nxnative/dm/gfx/nvn/hle_nvn.c").read_text(encoding="utf-8")
        start = nvn_src.index("// ---------- Switch 2 (NVN2) DLSS:")
        end = nvn_src.index("// ---------- State objects:", start)
        dlss_src = nvn_src[start:end]
        code = r"""
#include <assert.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#define MAGIC(a,b,c,d) ((uint32_t)(a) | ((uint32_t)(b)<<8) | ((uint32_t)(c)<<16) | ((uint32_t)(d)<<24))
#define NVN_NOPROTO(name, ret, ...) static ret name(__VA_ARGS__)
#define B(x) ((x) & 0xff)
enum { DLSS_COLOR = 0, DLSS_OUTPUT = 1, DLSS_DEPTH = 2, DLSS_MOTION = 3, DLSS_EXPOSURE = 4, DLSS_BIAS = 5, DLSS_TEXTURES = 6 };
typedef int NVNboolean;
typedef struct NVNdevice NVNdevice;
typedef struct NVNmemoryPool NVNmemoryPool;
typedef struct NVNtexturePool NVNtexturePool;
typedef struct NVNtexture NVNtexture;
typedef struct NVNtextureView NVNtextureView;
typedef struct NVNcommandBuffer NVNcommandBuffer;
typedef struct { struct { uint32_t width, height; } d; } tex_t;
typedef struct {
    const tex_t *tex[DLSS_TEXTURES];
    int32_t base[DLSS_TEXTURES][2];
    int32_t iw, ih, ow, oh;
    float mv[2], jitter[2], pre_exposure;
    uint32_t flags, reset;
    uint64_t net;
} p_dlss;
static p_dlss g_last;
static int g_mode;
static int dm_opmode(void) { return g_mode; }
static uint64_t nvn_new_serial(void) { static uint64_t s; return ++s; }
#define CTX(p) ((const tex_t *)(p))
#define REC_SNAP(c, op, T, n) ((void)(c), memset(&g_last, 0, sizeof g_last), &g_last)
#define SNAP_OFF(T) 0
static const tex_t *tex_snap(void *o, int off, int i, const NVNtexture *t, uint64_t ra) { (void)o; (void)off; (void)i; (void)ra; return (const tex_t *)t; }
""" + dlss_src + r"""
int main(void) {
    dlss_builder_t b;
    dlss_net_t net;
    dlss_params_t p;
    tex_t in_h = { .d = { 640, 360 } }, out_h = { .d = { 1280, 720 } };
    tex_t in_d = { .d = { 960, 540 } }, out_d = { .d = { 1920, 1080 } };

    // Boot handheld (opmode 0): initialize network at 1280x720
    g_mode = 0;
    nvnDlssNetworkBuilderSetDefaults(&b);
    nvnDlssNetworkBuilderSetOutputResolution(&b, 1280, 720);
    assert(nvnDlssNetworkInitialize(&net, &b) == 1);

    // Handheld evaluate: 640x360 -> 1280x720
    nvnDlssParametersSetDefaults(&p);
    nvnDlssParametersSetInputColor(&p, (const NVNtexture *)&in_h, NULL);
    nvnDlssParametersSetOutputColor(&p, (const NVNtexture *)&out_h, NULL);
    nvnDlssParametersSetInputSubrectangleSize(&p, 640, 360);
    nvnCommandBufferEvaluateDlss(NULL, &net, &p);
    assert(g_last.iw == 640 && g_last.ih == 360 && g_last.ow == 1280 && g_last.oh == 720);

    // Same-opmode pooled oversized output texture still respects net output resolution (1280x720)
    nvnDlssParametersSetOutputColor(&p, (const NVNtexture *)&out_d, NULL);
    nvnCommandBufferEvaluateDlss(NULL, &net, &p);
    assert(g_last.ow == 1280 && g_last.oh == 720);

    // Runtime switch to docked (opmode 1) without nvnDlssNetworkResize: must use output texture size (1920x1080)
    g_mode = 1;
    nvnDlssParametersSetInputColor(&p, (const NVNtexture *)&in_d, NULL);
    nvnDlssParametersSetOutputColor(&p, (const NVNtexture *)&out_d, NULL);
    nvnDlssParametersSetInputSubrectangleSize(&p, 960, 540);
    nvnCommandBufferEvaluateDlss(NULL, &net, &p);
    assert(g_last.iw == 960 && g_last.ih == 540 && g_last.ow == 1920 && g_last.oh == 1080);

    // Explicit Resize in docked mode updates net.opmode so resized dims apply again
    assert(nvnDlssNetworkResize(&net, 1600, 900) == 1);
    nvnCommandBufferEvaluateDlss(NULL, &net, &p);
    assert(g_last.ow == 1600 && g_last.oh == 900);
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as tmp:
            c = pathlib.Path(tmp) / "dlss_opmode.c"
            exe = pathlib.Path(tmp) / "dlss_opmode"
            c.write_text(code, encoding="utf-8")
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-Wno-unused-function", str(c), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True)

    def test_sage_shader_blocks_finds_niagara_and_multi_block_materials(self):
        import struct, sys
        sys.path.insert(0, str(ROOT / "nxnative/dm/gfx/tools"))
        import uepak

        def make_block(payloads):
            out = bytearray(struct.pack("<I", len(payloads)))
            for i in range(len(payloads)):
                out += bytes([i & 0xff]) * 20
            out += struct.pack("<I", len(payloads))
            for cb, uncomp, freq in payloads:
                out += struct.pack("<I", len(cb)) + cb + struct.pack("<IB", uncomp, freq)
            return bytes(out)

        # Oodle-compressed (0x8c) and uncompressed payloads
        b_global = make_block([(b"\x8c" + b"A" * 31, 64, 0), (b"\xcc" + b"B" * 23, 48, 3)])
        b_niagara = make_block([(b"\x8c" + b"C" * 39, 80, 5)])
        b_mat1 = make_block([(b"\x8c" + b"D" * 27, 64, 0)])
        b_mat2 = make_block([(b"\x8c" + b"E" * 27, 64, 3)])

        # 1. GlobalShaderCache layout
        d_global = b"HDR" + uepak.SAGE_MARKER + b"\x11" * 20 + b_global + b"TAIL"
        got_g = list(uepak.sage_shader_blocks(d_global))
        self.assertEqual([len(e) for _, e in got_g], [2])

        # 2. Niagara chunk (SP_GLSL_SAGE in NameMap, NO SAGE_MARKER)
        d_niag = b"er_Func_SP_GLSL_SAGESpawnBurst" + b"\x55" * 100 + b_niagara + b"\x99" * 32
        got_n = list(uepak.sage_shader_blocks(d_niag))
        self.assertEqual([len(e) for _, e in got_n], [1])

        # 3. Multi-quality-level Material chunk with non-matching +0x43 field and 2 blocks >256KB apart
        bad_hdr = uepak.SAGE_MARKER + b"\x00" * 0x43 + struct.pack("<I", 0x1ffff) + b"\x22" * 64
        d_mat = bad_hdr + b_mat1 + b"\x33" * 0x50000 + b_mat2 + b"END"
        got_m = list(uepak.sage_shader_blocks(d_mat))
        self.assertEqual([len(e) for _, e in got_m], [1, 1])

if __name__ == "__main__":
    unittest.main()
