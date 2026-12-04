"""Validate spv_img_floatize (DM_VK_IMG_FLOAT) with host C compilation and spirv-val."""
import os, shutil, subprocess, tempfile, unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NDK_TOOLS = Path("/Users/matt/Library/Application Support/nx2android/toolchains/android-ndk-r27c/shader-tools/darwin-x86_64")

def find_tool(name):
    p = shutil.which(name)
    if p:
        return p
    cand = NDK_TOOLS / name
    return str(cand) if cand.exists() else None

GLSL_FFR_PATTERN = r"""#version 450
layout(local_size_x = 4, local_size_y = 4, local_size_z = 4) in;
layout(set = 0, binding = 0, rg32ui) uniform uimage3D raw_vol;
layout(set = 0, binding = 1, rgba32ui) uniform uimage3D fmt_vol;
layout(set = 0, binding = 2, r32ui) uniform uimage2D rg16_raw;
layout(set = 0, binding = 3, r32ui) uniform uimage2D r32_raw;
layout(set = 0, binding = 4, rg32i) uniform iimage3D raw_vol_s;
layout(set = 0, binding = 5, rgba16f) uniform image3D already_float;
void main() {
    ivec3 c = ivec3(gl_GlobalInvocationID);
    uvec4 a = imageLoad(raw_vol, c);
    uvec4 b = imageLoad(fmt_vol, c);
    imageStore(raw_vol, c, a ^ b);
    imageStore(fmt_vol, c, b);
    uvec4 g = imageLoad(rg16_raw, c.xy);
    imageStore(rg16_raw, c.xy, g);
    uvec4 r = imageLoad(r32_raw, c.xy);
    imageStore(r32_raw, c.xy, r);
    ivec4 s = imageLoad(raw_vol_s, c);
    imageStore(raw_vol_s, c, s);
    vec4 f = imageLoad(already_float, c);
    imageStore(already_float, c, f);
}
"""

HARNESS = r"""
#include <assert.h>
#include <stdio.h>
#include "vk_spv_img_float.h"

static uint32_t *read_spv(const char *path, uint32_t *nw_out) {
    FILE *f = fopen(path, "rb"); assert(f);
    fseek(f, 0, SEEK_END); long sz = ftell(f); fseek(f, 0, SEEK_SET);
    assert(sz >= 20 && (sz % 4) == 0);
    uint32_t *w = malloc((size_t)sz); assert(w);
    assert(fread(w, 1, (size_t)sz, f) == (size_t)sz);
    fclose(f);
    *nw_out = (uint32_t)(sz / 4);
    return w;
}

static void write_spv(const char *path, const uint32_t *w, uint32_t nw) {
    FILE *f = fopen(path, "wb"); assert(f);
    assert(fwrite(w, 4, nw, f) == nw);
    fclose(f);
}

int main(int argc, char **argv) {
    assert(argc == 3);
    uint32_t nw = 0;
    uint32_t *w = read_spv(argv[1], &nw);

    // 1. Rewrite bindings 0 (rg32ui, RGBA16F mode 2), 1 (rgba32ui, RGBA16F mode 2),
    //    2 (r32ui, RG16F mode 3), 3 (r32ui, R32F mode 1), 4 (rg32i, RGBA16F mode 2).
    //    Binding 5 (already rgba16f) must be ignored.
    uint16_t binds[] = {0, 1, 2, 3, 4, 5};
    uint8_t  modes[] = {2, 2, 3, 1, 2, 2};
    uint32_t onw = 0;
    uint32_t *out = spv_img_floatize(w, nw, binds, modes, 6, &onw);
    assert(out && onw > nw);

    // Verify:
    // - StorageImageReadWithoutFormat (55) and StorageImageWriteWithoutFormat (56) capabilities present
    // - No duplicate OpTypeImage declarations
    // - PackHalf2x16 (58) and UnpackHalf2x16 (60) emitted for raw half-float bindings (0, 2, 4)
    int cap55 = 0, cap56 = 0, pack_n = 0, unpack_n = 0, bitcast_n = 0;
    uint32_t glsl_id = 0;
    uint32_t img_types[32][12]; int nimg = 0;
    for (uint32_t i = 5; i < onw;) {
        uint32_t n = out[i] >> 16, op = out[i] & 0xffff;
        assert(n && i + n <= onw);
        if (op == 17 && n == 2) { if (out[i + 1] == 55) cap55++; if (out[i + 1] == 56) cap56++; }
        if (op == 11 && n >= 6 && !memcmp(&out[i + 2], "GLSL.std.450", 12)) glsl_id = out[i + 1];
        if (op == 25 && n >= 9 && n <= 12) {
            // Check no duplicate OpTypeImage operands
            for (int j = 0; j < nimg; j++) {
                if (img_types[j][0] == n && !memcmp(&img_types[j][1], &out[i + 2], (size_t)(n - 2) * 4)) {
                    fprintf(stderr, "duplicate OpTypeImage detected!\n");
                    return 2;
                }
            }
            img_types[nimg][0] = n;
            memcpy(&img_types[nimg][1], &out[i + 2], (size_t)(n - 2) * 4);
            nimg++;
        }
        if (op == 12 && n >= 6 && glsl_id && out[i + 3] == glsl_id) {
            if (out[i + 4] == 58) pack_n++;
            if (out[i + 4] == 60) unpack_n++;
        }
        if (op == 124) bitcast_n++;
        i += n;
    }
    assert(cap55 >= 1 && cap56 >= 1);
    // Binding 0 (2 pack + 2 unpack), binding 2 (1 pack + 1 unpack), binding 4 (2 pack + 2 unpack) -> 5 pack, 5 unpack
    assert(pack_n == 5 && unpack_n == 5);
    assert(bitcast_n >= 4);

    write_spv(argv[2], out, onw);
    free(out);

    // 2. Asking to floatize only an already-float image (binding 5) must return NULL (no-op).
    uint16_t b5[] = {5}; uint8_t m5[] = {2};
    uint32_t nw5 = 0;
    assert(spv_img_floatize(w, nw, b5, m5, 1, &nw5) == NULL);

    free(w);
    return 0;
}
"""

class ImgFloatTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("cc") and find_tool("glslc") and find_tool("spirv-val"),
                         "requires cc, glslc, and spirv-val")
    def test_ffr_dual_view_and_spirv_val(self):
        glslc = find_tool("glslc")
        spirv_val = find_tool("spirv-val")
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            comp = p / "ffr_vol.comp"
            in_spv = p / "in.spv"
            out_spv = p / "out.spv"
            c_src = p / "test.c"
            exe = p / "test"
            comp.write_text(GLSL_FFR_PATTERN, encoding="utf-8")
            c_src.write_text(HARNESS, encoding="utf-8")
            subprocess.run([glslc, "--target-env=vulkan1.1", str(comp), "-o", str(in_spv)], check=True)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror",
                            "-I" + str(ROOT / "nxnative/dm/android"),
                            str(c_src), "-o", str(exe)], check=True)
            subprocess.run([str(exe), str(in_spv), str(out_spv)], check=True)
            subprocess.run([spirv_val, "--target-env", "vulkan1.1", str(out_spv)], check=True)

if __name__ == "__main__":
    unittest.main()
