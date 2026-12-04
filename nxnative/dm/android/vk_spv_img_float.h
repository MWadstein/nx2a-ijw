// Rewrite integer storage images bound to floating-point textures into float Unknown storage images.
// Without format facts, Ryujinx declares raw surface accesses (SULD.B/SUST.B) as R32Uint/R32G32Uint/R32G32B32A32Uint
// by size and formatted ones as R32G32B32A32Uint. Viewing an RGBA16F texture as R16G16B16A16_UINT breaks both raw
// 64-bit reads (returns four zero-extended halves instead of two packed words) and formatted reads (returns raw
// integers instead of converted floats). Keeping the texture's float view and rewriting the SPIR-V fixes both:
//   mode 1 (32-bit float texture): bitcast between vec4<f32> and uvec/ivec.
//   mode 2 (8-byte half-float RGBA16F): Rg32ui/Rg32i uses PackHalf2x16/UnpackHalf2x16 (2 pairs); other formats bitcast.
//   mode 3 (4/2-byte half-float RG16F/R16F): R32ui/R32i/R16ui/R16i uses PackHalf2x16/UnpackHalf2x16 (1 pair); others bitcast.
// Follows: igawa6/peanuts-native#489 (fa0c033f).
#pragma once
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    const uint32_t *w;
    uint32_t fn, bound, *at, *nt, nnt, capnt;
    struct { uint32_t old, id; } map[64];
    int nmap;
    uint32_t f32, v2f, v4f, u32, v2u, v4u, cu0, cf0, cv2f0;
    int ok;
} spvf_ctx;

static uint32_t spvf_find(const uint32_t *a, uint32_t lo, uint32_t hi, uint32_t op, const uint32_t *ops, uint32_t nops) {
    for (uint32_t j = lo; j < hi;) {
        uint32_t m = a[j] >> 16;
        if (!m || j + m > hi) break;
        if ((a[j] & 0xffff) == op && m == nops + 2 && !memcmp(&a[j + 2], ops, (size_t)nops * 4)) return a[j + 1];
        j += m;
    }
    return 0;
}

static uint32_t spvf_decl(spvf_ctx *c, uint32_t op, const uint32_t *ops, uint32_t nops, int reuse) {
    uint32_t id = reuse ? spvf_find(c->w, 5, c->fn, op, ops, nops) : 0;
    if (!id && reuse) id = spvf_find(c->nt, 0, c->nnt, op, ops, nops);
    if (id) return id;
    if (c->nnt + nops + 2 > c->capnt) {
        uint32_t ncap = c->capnt ? c->capnt * 2 : 1024;
        while (ncap < c->nnt + nops + 2) ncap *= 2;
        uint32_t *p = realloc(c->nt, (size_t)ncap * 4);
        if (!p) { c->ok = 0; return 0; }
        c->nt = p; c->capnt = ncap;
    }
    id = c->bound++;
    c->nt[c->nnt++] = (nops + 2) << 16 | op;
    c->nt[c->nnt++] = id;
    memcpy(&c->nt[c->nnt], ops, (size_t)nops * 4);
    c->nnt += nops;
    return id;
}

static uint32_t spvf_f32(spvf_ctx *c) {
    if (!c->f32) { uint32_t o[1] = {32}; c->f32 = spvf_decl(c, 22, o, 1, 1); }
    return c->f32;
}
static uint32_t spvf_v2f(spvf_ctx *c) {
    if (!c->v2f) { uint32_t o[2] = {spvf_f32(c), 2}; c->v2f = spvf_decl(c, 23, o, 2, 1); }
    return c->v2f;
}
static uint32_t spvf_v4f(spvf_ctx *c) {
    if (!c->v4f) { uint32_t o[2] = {spvf_f32(c), 4}; c->v4f = spvf_decl(c, 23, o, 2, 1); }
    return c->v4f;
}
static uint32_t spvf_u32(spvf_ctx *c) {
    if (!c->u32) { uint32_t o[2] = {32, 0}; c->u32 = spvf_decl(c, 21, o, 2, 1); }
    return c->u32;
}
static uint32_t spvf_v2u(spvf_ctx *c) {
    if (!c->v2u) { uint32_t o[2] = {spvf_u32(c), 2}; c->v2u = spvf_decl(c, 23, o, 2, 1); }
    return c->v2u;
}
static uint32_t spvf_v4u(spvf_ctx *c) {
    if (!c->v4u) { uint32_t o[2] = {spvf_u32(c), 4}; c->v4u = spvf_decl(c, 23, o, 2, 1); }
    return c->v4u;
}
static uint32_t spvf_const_u0(spvf_ctx *c) {
    if (!c->cu0) {
        uint32_t u = spvf_u32(c);
        for (uint32_t i = 5; i < c->fn;) {
            uint32_t n = c->w[i] >> 16; if (!n) break;
            if ((c->w[i] & 0xffff) == 43 && n == 4 && c->w[i + 1] == u && c->w[i + 3] == 0) { c->cu0 = c->w[i + 2]; break; }
            i += n;
        }
        if (!c->cu0) {
            if (c->nnt + 4 > c->capnt) {
                uint32_t ncap = c->capnt ? c->capnt * 2 : 1024;
                uint32_t *p = realloc(c->nt, (size_t)ncap * 4);
                if (!p) { c->ok = 0; return 0; }
                c->nt = p; c->capnt = ncap;
            }
            c->cu0 = c->bound++;
            c->nt[c->nnt++] = 4u << 16 | 43; c->nt[c->nnt++] = u; c->nt[c->nnt++] = c->cu0; c->nt[c->nnt++] = 0;
        }
    }
    return c->cu0;
}
static uint32_t spvf_const_f0(spvf_ctx *c) {
    if (!c->cf0) {
        uint32_t f = spvf_f32(c);
        for (uint32_t i = 5; i < c->fn;) {
            uint32_t n = c->w[i] >> 16; if (!n) break;
            if ((c->w[i] & 0xffff) == 43 && n == 4 && c->w[i + 1] == f && c->w[i + 3] == 0) { c->cf0 = c->w[i + 2]; break; }
            i += n;
        }
        if (!c->cf0) {
            if (c->nnt + 4 > c->capnt) {
                uint32_t ncap = c->capnt ? c->capnt * 2 : 1024;
                uint32_t *p = realloc(c->nt, (size_t)ncap * 4);
                if (!p) { c->ok = 0; return 0; }
                c->nt = p; c->capnt = ncap;
            }
            c->cf0 = c->bound++;
            c->nt[c->nnt++] = 4u << 16 | 43; c->nt[c->nnt++] = f; c->nt[c->nnt++] = c->cf0; c->nt[c->nnt++] = 0;
        }
    }
    return c->cf0;
}
static uint32_t spvf_const_v2f0(spvf_ctx *c) {
    if (!c->cv2f0) {
        uint32_t v2 = spvf_v2f(c), f0 = spvf_const_f0(c);
        if (c->nnt + 5 > c->capnt) {
            uint32_t ncap = c->capnt ? c->capnt * 2 : 1024;
            uint32_t *p = realloc(c->nt, (size_t)ncap * 4);
            if (!p) { c->ok = 0; return 0; }
            c->nt = p; c->capnt = ncap;
        }
        c->cv2f0 = c->bound++;
        c->nt[c->nnt++] = 5u << 16 | 44; c->nt[c->nnt++] = v2; c->nt[c->nnt++] = c->cv2f0; c->nt[c->nnt++] = f0; c->nt[c->nnt++] = f0;
    }
    return c->cv2f0;
}

// Rewrite an integer storage image type (or pointer/array of it) into a float Unknown image type.
// Identical resulting OpTypeImage and OpTypePointer declarations are deduplicated so two integer
// image formats (e.g. Rg32ui and Rgba32ui of the same Dim) share one float OpTypeImage and pointer.
static uint32_t spvf_type(spvf_ctx *c, uint32_t old, uint32_t base) {
    for (int j = 0; j < c->nmap; j++) if (c->map[j].old == old) return c->map[j].id;
    uint32_t i = old < base ? c->at[old] : 0; if (!i) return 0;
    uint32_t n = c->w[i] >> 16, op = c->w[i] & 0xffff, d[12];
    if (n > 12 || n < 3) return 0;
    memcpy(d, &c->w[i + 2], (size_t)(n - 2) * 4);
    if (op == 25) {
        if (n < 9) return 0;
        d[0] = spvf_f32(c);   // Sampled Type -> float32
        d[6] = 0;             // Image Format -> Unknown
    } else if (op == 28 || op == 29) {
        if (!(d[0] = spvf_type(c, d[0], base))) return 0;
    } else if (op == 32 && n == 4) {
        if (!(d[1] = spvf_type(c, d[1], base))) return 0;
    } else return 0;
    uint32_t id = spvf_decl(c, op, d, n - 2, op != 28 && op != 29);
    if (!id) return 0;
    if (c->nmap < 64) { c->map[c->nmap].old = old; c->map[c->nmap++].id = id; }
    return id;
}

// Inspect an OpVariable's underlying OpTypeImage. Returns 1 if it is a 32-bit integer storage image
// (Sampled == 2) and writes its SPIR-V ImageFormat to *fmt_out.
static int spvf_img_info(const uint32_t *w, const uint32_t *at, uint32_t base, uint32_t ty, uint32_t *fmt_out) {
    for (int depth = 0; depth < 4 && ty < base; depth++) {
        uint32_t i = at[ty]; if (!i) return 0;
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (op == 32 && n == 4) { ty = w[i + 3]; continue; }          // OpTypePointer
        if ((op == 28 || op == 29) && n >= 3) { ty = w[i + 2]; continue; }   // OpTypeArray / RuntimeArray
        if (op == 25 && n >= 9 && w[i + 7] == 2) {                    // OpTypeImage, Sampled == 2 (storage)
            uint32_t st = w[i + 2], si = st < base ? at[st] : 0;
            if (si && (w[si] & 0xffff) == 21 && (w[si] >> 16) == 4 && w[si + 2] == 32) {
                *fmt_out = w[i + 8];
                return 1;
            }
        }
        return 0;
    }
    return 0;
}

// Inspect a scalar or vector 32-bit integer type: returns component count (1, 2, or 4), 0 otherwise.
static int spvf_int_shape(const uint32_t *w, const uint32_t *at, uint32_t base, uint32_t ty, int *is_sint) {
    if (!ty || ty >= base || !at[ty]) return 0;
    uint32_t i = at[ty], n = w[i] >> 16, op = w[i] & 0xffff, ncomp = 1, sc = ty;
    if (op == 23 && n == 4) { ncomp = w[i + 3]; sc = w[i + 2]; }
    if ((ncomp != 1 && ncomp != 2 && ncomp != 4) || sc >= base || !at[sc]) return 0;
    uint32_t si = at[sc];
    if ((w[si] & 0xffff) != 21 || (w[si] >> 16) != 4 || w[si + 2] != 32) return 0;
    *is_sint = w[si + 3] != 0;
    return (int)ncomp;
}

static int spvf_fb_grow(uint32_t **fb, uint32_t *cap, uint32_t need) {
    if (need <= *cap) return 1;
    uint32_t ncap = *cap ? *cap * 2 : 1024;
    while (ncap < need) ncap *= 2;
    uint32_t *p = realloc(*fb, (size_t)ncap * 4);
    if (!p) return 0;
    *fb = p; *cap = ncap;
    return 1;
}

static uint32_t *spv_img_floatize(const uint32_t *w, uint32_t nw, const uint16_t *bind, const uint8_t *mode, int nb, uint32_t *onw) {
    if (!w || nw < 5 || w[0] != 0x07230203 || !nb || !w[3]) return NULL;
    uint32_t base = w[3];
    spvf_ctx c = {.w = w, .fn = nw, .bound = base, .ok = 1};
    int has_cap_rd = 0, has_cap_wr = 0;
    uint32_t glsl_id = 0, mem_model = 0;
    c.at = calloc(base, sizeof *c.at);
    uint8_t *vmode = calloc(base, 1), *taint = calloc(base, 1);
    uint32_t *val_ty = calloc(base, sizeof *val_ty);
    if (!c.at || !vmode || !taint || !val_ty) goto fail;

    for (uint32_t i = 5; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (!n || i + n > nw) goto fail;
        if (op == 54) { c.fn = i; break; }
        if (op == 17 && n == 2) { if (w[i + 1] == 55) has_cap_rd = 1; else if (w[i + 1] == 56) has_cap_wr = 1; }
        if (op == 11 && n >= 6 && !memcmp(&w[i + 2], "GLSL.std.450", 12)) glsl_id = w[i + 1];
        if (op == 14 && !mem_model) mem_model = i;
        if (op >= 19 && op <= 39 && n >= 2 && w[i + 1] < base) c.at[w[i + 1]] = i;
        if (op == 71 && n >= 4 && w[i + 2] == 33 && w[i + 1] < base)
            for (int k = 0; k < nb; k++) if (w[i + 3] == bind[k]) vmode[w[i + 1]] = mode[k];
        i += n;
    }
    if (c.fn == nw || !mem_model) goto fail;

    // Record result types of value-producing instructions across the module (for OpImageWrite texel typing).
    for (uint32_t i = 5; i < nw;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (!n || i + n > nw) goto fail;
        if (n >= 3 && op != 5 && op != 6 && op != 11 && op != 15 && op != 16 && op != 62 && op != 71 && op != 72 && op != 99 &&
            !(op >= 19 && op <= 39) && w[i + 1] < base && c.at[w[i + 1]] && w[i + 2] < base)
            val_ty[w[i + 2]] = w[i + 1];
        i += n;
    }

    // Rewrite affected storage image OpVariables.
    uint32_t *mv = NULL, nmv = 0, capmv = 0;
    int any_var = 0;
    for (uint32_t i = 5; i < c.fn && c.ok;) {
        uint32_t n = w[i] >> 16;
        if ((w[i] & 0xffff) == 59 && n >= 4 && w[i + 2] < base && vmode[w[i + 2]]) {
            uint32_t img_fmt = 0;
            if (spvf_img_info(w, c.at, base, w[i + 1], &img_fmt)) {
                uint8_t m = vmode[w[i + 2]];
                uint8_t kind = 1;   // bitcast
                // SPIR-V ImageFormat enum: Rg32ui=35, Rg32i=25, R32ui=33, R32i=24, R16ui=38, R16i=28
                if (m == 2 && (img_fmt == 35 || img_fmt == 25)) kind = 2;   // Rg32ui / Rg32i over RGBA16F
                else if (m == 3 && (img_fmt == 33 || img_fmt == 24 || img_fmt == 38 || img_fmt == 28)) kind = 3;   // R32ui/R32i/R16ui/R16i over RG16F/R16F
                uint32_t nt = spvf_type(&c, w[i + 1], base);
                if (!nt || !spvf_fb_grow(&mv, &capmv, nmv + n)) { c.ok = 0; break; }
                memcpy(&mv[nmv], &w[i], (size_t)n * 4);
                mv[nmv + 1] = nt;
                nmv += n;
                taint[w[i + 2]] = kind;
                any_var = 1;
            }
        }
        i += n;
    }
    if (!any_var || !c.ok) { free(mv); goto fail; }

    int glsl_added = 0;
    uint32_t glsl_use = glsl_id;
    int used_rd = 0, used_wr = 0, used_glsl = 0;
    uint32_t capfb = (nw - c.fn) * 2 + 64, nf = 0;
    uint32_t *fb = malloc((size_t)capfb * 4);
    if (!fb) { free(mv); goto fail; }

    for (uint32_t i = c.fn; i < nw && c.ok;) {
        uint32_t n = w[i] >> 16, op = w[i] & 0xffff;
        if (!n || i + n > nw) { c.ok = 0; break; }
        if (!spvf_fb_grow(&fb, &capfb, nf + n + 64)) { c.ok = 0; break; }

        uint32_t src = n >= 4 ? w[i + 3] : 0;
        uint8_t k = src && src < base ? taint[src] : 0;

        if (k && (op == 61 || op == 65 || op == 66 || op == 83 || op == 100)) {
            // OpLoad, OpAccessChain, OpInBoundsAccessChain, OpCopyObject, OpImage
            uint32_t nt = spvf_type(&c, w[i + 1], base);
            if (!nt) { c.ok = 0; break; }
            memcpy(&fb[nf], &w[i], (size_t)n * 4);
            fb[nf + 1] = nt;
            nf += n;
            if (w[i + 2] < base) taint[w[i + 2]] = k;
        } else if (op == 98 && n >= 5 && w[i + 3] < base && taint[w[i + 3]]) {
            // OpImageRead: read vec4<f32> from float Unknown image, then pack halves or bitcast.
            uint8_t rk = taint[w[i + 3]];
            uint32_t orig_rt = w[i + 1], orig_id = w[i + 2];
            int is_sint = 0, ncomp = spvf_int_shape(w, c.at, base, orig_rt, &is_sint);
            if (!ncomp) { c.ok = 0; break; }
            used_rd = 1;
            uint32_t v4f = spvf_v4f(&c), f4 = c.bound++;
            memcpy(&fb[nf], &w[i], (size_t)n * 4);
            fb[nf + 1] = v4f; fb[nf + 2] = f4;
            nf += n;
            if (rk == 1) {
                if (ncomp == 4) {
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = f4;
                } else if (ncomp == 2) {
                    uint32_t f2 = c.bound++;
                    fb[nf++] = 7u << 16 | 79; fb[nf++] = spvf_v2f(&c); fb[nf++] = f2; fb[nf++] = f4; fb[nf++] = f4; fb[nf++] = 0; fb[nf++] = 1;
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = f2;
                } else {
                    uint32_t f0 = c.bound++;
                    fb[nf++] = 5u << 16 | 81; fb[nf++] = spvf_f32(&c); fb[nf++] = f0; fb[nf++] = f4; fb[nf++] = 0;
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = f0;
                }
            } else {
                used_glsl = 1;
                if (!glsl_use) { glsl_use = c.bound++; glsl_added = 1; }
                uint32_t v2f = spvf_v2f(&c), u32 = spvf_u32(&c);
                uint32_t rg = c.bound++, w0 = c.bound++;
                fb[nf++] = 7u << 16 | 79; fb[nf++] = v2f; fb[nf++] = rg; fb[nf++] = f4; fb[nf++] = f4; fb[nf++] = 0; fb[nf++] = 1;   // OpVectorShuffle .xy
                fb[nf++] = 6u << 16 | 12; fb[nf++] = u32; fb[nf++] = w0; fb[nf++] = glsl_use; fb[nf++] = 58; fb[nf++] = rg;           // PackHalf2x16
                uint32_t w1 = 0;
                if (rk == 2 && ncomp >= 2) {
                    uint32_t ba = c.bound++; w1 = c.bound++;
                    fb[nf++] = 7u << 16 | 79; fb[nf++] = v2f; fb[nf++] = ba; fb[nf++] = f4; fb[nf++] = f4; fb[nf++] = 2; fb[nf++] = 3;   // OpVectorShuffle .zw
                    fb[nf++] = 6u << 16 | 12; fb[nf++] = u32; fb[nf++] = w1; fb[nf++] = glsl_use; fb[nf++] = 58; fb[nf++] = ba;           // PackHalf2x16
                } else if (ncomp >= 2) {
                    w1 = spvf_const_u0(&c);
                }
                if (ncomp == 4) {
                    uint32_t u0 = spvf_const_u0(&c), ut = spvf_v4u(&c), dst = is_sint ? c.bound++ : orig_id;
                    fb[nf++] = 7u << 16 | 80; fb[nf++] = ut; fb[nf++] = dst; fb[nf++] = w0; fb[nf++] = w1; fb[nf++] = u0; fb[nf++] = u0;
                    if (is_sint) { fb[nf++] = 4u << 16 | 124; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = dst; }
                } else if (ncomp == 2) {
                    uint32_t ut = spvf_v2u(&c), dst = is_sint ? c.bound++ : orig_id;
                    fb[nf++] = 5u << 16 | 80; fb[nf++] = ut; fb[nf++] = dst; fb[nf++] = w0; fb[nf++] = w1;
                    if (is_sint) { fb[nf++] = 4u << 16 | 124; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = dst; }
                } else {
                    if (is_sint) { fb[nf++] = 4u << 16 | 124; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = w0; }
                    else { fb[nf++] = 4u << 16 | 83; fb[nf++] = orig_rt; fb[nf++] = orig_id; fb[nf++] = w0; }
                }
            }
        } else if (op == 99 && n >= 4 && w[i + 1] < base && taint[w[i + 1]]) {
            // OpImageWrite: unpack halves or bitcast integer texel to vec4<f32>, then write.
            uint8_t wk = taint[w[i + 1]];
            uint32_t tx = w[i + 3], tt = tx < base ? val_ty[tx] : 0;
            int is_sint = 0, ncomp = spvf_int_shape(w, c.at, base, tt, &is_sint);
            if (!ncomp) { c.ok = 0; break; }
            used_wr = 1;
            uint32_t v4f = spvf_v4f(&c), f4 = c.bound++;
            if (wk == 1) {
                if (ncomp == 4) {
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = v4f; fb[nf++] = f4; fb[nf++] = tx;
                } else if (ncomp == 2) {
                    uint32_t f2 = c.bound++, z2 = spvf_const_v2f0(&c);
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = spvf_v2f(&c); fb[nf++] = f2; fb[nf++] = tx;
                    fb[nf++] = 9u << 16 | 79; fb[nf++] = v4f; fb[nf++] = f4; fb[nf++] = f2; fb[nf++] = z2; fb[nf++] = 0; fb[nf++] = 1; fb[nf++] = 2; fb[nf++] = 3;
                } else {
                    uint32_t f0 = c.bound++, z0 = spvf_const_f0(&c);
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = spvf_f32(&c); fb[nf++] = f0; fb[nf++] = tx;
                    fb[nf++] = 7u << 16 | 80; fb[nf++] = v4f; fb[nf++] = f4; fb[nf++] = f0; fb[nf++] = z0; fb[nf++] = z0; fb[nf++] = z0;
                }
            } else {
                used_glsl = 1;
                if (!glsl_use) { glsl_use = c.bound++; glsl_added = 1; }
                uint32_t u32 = spvf_u32(&c), v2f = spvf_v2f(&c), ut = tx;
                if (is_sint) {
                    uint32_t uty = ncomp == 4 ? spvf_v4u(&c) : ncomp == 2 ? spvf_v2u(&c) : u32;
                    ut = c.bound++;
                    fb[nf++] = 4u << 16 | 124; fb[nf++] = uty; fb[nf++] = ut; fb[nf++] = tx;
                }
                uint32_t w0 = ut;
                if (ncomp > 1) {
                    w0 = c.bound++;
                    fb[nf++] = 5u << 16 | 81; fb[nf++] = u32; fb[nf++] = w0; fb[nf++] = ut; fb[nf++] = 0;
                }
                uint32_t rg = c.bound++;
                fb[nf++] = 6u << 16 | 12; fb[nf++] = v2f; fb[nf++] = rg; fb[nf++] = glsl_use; fb[nf++] = 60; fb[nf++] = w0;   // UnpackHalf2x16
                uint32_t ba;
                if (wk == 2 && ncomp >= 2) {
                    uint32_t w1 = c.bound++; ba = c.bound++;
                    fb[nf++] = 5u << 16 | 81; fb[nf++] = u32; fb[nf++] = w1; fb[nf++] = ut; fb[nf++] = 1;
                    fb[nf++] = 6u << 16 | 12; fb[nf++] = v2f; fb[nf++] = ba; fb[nf++] = glsl_use; fb[nf++] = 60; fb[nf++] = w1;   // UnpackHalf2x16
                } else {
                    ba = spvf_const_v2f0(&c);
                }
                fb[nf++] = 9u << 16 | 79; fb[nf++] = v4f; fb[nf++] = f4; fb[nf++] = rg; fb[nf++] = ba; fb[nf++] = 0; fb[nf++] = 1; fb[nf++] = 2; fb[nf++] = 3;
            }
            memcpy(&fb[nf], &w[i], (size_t)n * 4);
            fb[nf + 3] = f4;
            nf += n;
        } else {
            memcpy(&fb[nf], &w[i], (size_t)n * 4);
            nf += n;
        }
        i += n;
    }

    uint32_t *o = NULL;
    if (c.ok) {
        int add_rd = used_rd && !has_cap_rd, add_wr = used_wr && !has_cap_wr;
        size_t cap_o = (size_t)c.fn + c.nnt + nmv + nf + 16;
        o = malloc(cap_o * 4);
        if (o) {
            uint32_t no = 5;
            memcpy(o, w, 20);
            o[3] = c.bound;
            if (add_rd) { o[no++] = 2u << 16 | 17; o[no++] = 55; }   // OpCapability StorageImageReadWithoutFormat
            if (add_wr) { o[no++] = 2u << 16 | 17; o[no++] = 56; }   // OpCapability StorageImageWriteWithoutFormat
            for (uint32_t i = 5; i < c.fn;) {
                uint32_t n = w[i] >> 16;
                if (i == mem_model && used_glsl && glsl_added) {
                    o[no++] = 6u << 16 | 11; o[no++] = glsl_use;
                    o[no++] = 0x4c534c47u; o[no++] = 0x6474732eu; o[no++] = 0x3035342eu; o[no++] = 0x00000000u;   // "GLSL.std.450\0"
                }
                if (!((w[i] & 0xffff) == 59 && n >= 4 && w[i + 2] < base && taint[w[i + 2]])) {
                    memcpy(&o[no], &w[i], (size_t)n * 4);
                    no += n;
                }
                i += n;
            }
            memcpy(&o[no], c.nt, (size_t)c.nnt * 4); no += c.nnt;
            memcpy(&o[no], mv, (size_t)nmv * 4); no += nmv;
            memcpy(&o[no], fb, (size_t)nf * 4); no += nf;
            *onw = no;
        }
    }
    free(fb); free(mv); free(c.at); free(c.nt); free(vmode); free(taint); free(val_ty);
    return o;
fail:
    free(c.at); free(c.nt); free(vmode); free(taint); free(val_ty);
    return NULL;
}
