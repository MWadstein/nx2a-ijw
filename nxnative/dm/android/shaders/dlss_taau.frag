#version 450
// Single-pass Adreno-friendly temporal upscaler (TAAU / SGSR 2-style) for NVN2 DLSS.
// Takes the exact NVN2 DLSS inputs (color, depth, motion vectors, jitter, reactive bias mask, reset)
// and writes the upscaled frame to location 0 and clean unsharpened temporal history to location 1.

layout(push_constant) uniform P {
    vec2 in_size;  vec2 in_rcp;
    vec2 out_size; vec2 out_rcp;
    vec4 col_uv;   // xy = base / tex_size, zw = content / tex_size
    vec4 dep_uv;
    vec4 mot_uv;
    vec2 mv_scale; vec2 jitter;
    float sharp;
    uint flags;    // bit 0: reset, bit 1: depth_reversed, bit 2: has_bias
} p;

layout(set = 0, binding = 0) uniform sampler2D tColor;
layout(set = 0, binding = 1) uniform sampler2D tDepth;
layout(set = 0, binding = 2) uniform sampler2D tMotion;
layout(set = 0, binding = 3) uniform sampler2D tHistory;
layout(set = 0, binding = 4) uniform sampler2D tBias;

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outHistory;

vec2 mapUv(vec4 r, vec2 uv) {
    vec2 halfTex = 0.5 * r.zw * p.in_rcp;
    vec2 lo = r.xy + halfTex;
    vec2 hi = max(r.xy + r.zw - halfTex, lo);
    return clamp(r.xy + uv * r.zw, lo, hi);
}

vec3 sanitize(vec3 c) {
    return vec3(
        isnan(c.r) || isinf(c.r) ? 0.0 : max(c.r, 0.0),
        isnan(c.g) || isinf(c.g) ? 0.0 : max(c.g, 0.0),
        isnan(c.b) || isinf(c.b) ? 0.0 : max(c.b, 0.0)
    );
}

float luma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

vec3 rgbToYcocg(vec3 c) {
    float co = c.r - c.b;
    float t  = c.b + 0.5 * co;
    float cg = c.g - t;
    float y  = t + 0.5 * cg;
    return vec3(y, co, cg);
}

vec3 ycocgToRgb(vec3 c) {
    float t = c.x - 0.5 * c.z;
    float g = c.z + t;
    float b = t - 0.5 * c.y;
    float r = b + c.y;
    return max(vec3(r, g, b), vec3(0.0));
}

vec3 tonemap(vec3 c) {
    return c / (1.0 + luma(c));
}

vec3 untonemap(vec3 c) {
    return c / max(1.0 - luma(c), 1e-4);
}

// Clip history color toward box center m1 in YCoCg space (anti-ghosting).
vec3 clipAabb(vec3 aabbMin, vec3 aabbMax, vec3 m1, vec3 hist) {
    vec3 center = 0.5 * (aabbMax + aabbMin);
    vec3 extents = 0.5 * (aabbMax - aabbMin) + vec3(1e-5);
    vec3 offset = hist - center;
    vec3 ts = abs(offset / extents);
    float maxT = max(ts.x, max(ts.y, ts.z));
    if (maxT > 1.0) {
        return center + offset / maxT;
    }
    return hist;
}

// 5-tap optimized Catmull-Rom bicubic history lookup (preserves sharpness across frames).
vec3 sampleHistoryCatmullRom(vec2 uv) {
    vec2 pos = uv * p.out_size;
    vec2 center = floor(pos - 0.5) + 0.5;
    vec2 f = pos - center;
    vec2 f2 = f * f;
    vec2 f3 = f2 * f;

    vec2 w0 = f2 - 0.5 * (f3 + f);
    vec2 w1 = 1.5 * f3 - 2.5 * f2 + 1.0;
    vec2 w3 = 0.5 * (f3 - f2);
    vec2 w2 = 1.0 - w0 - w1 - w3;

    vec2 w12 = w1 + w2;
    vec2 tc0  = clamp((center - 1.0) * p.out_rcp, 0.5 * p.out_rcp, 1.0 - 0.5 * p.out_rcp);
    vec2 tc12 = clamp((center + w2 / max(w12, vec2(1e-5))) * p.out_rcp, 0.5 * p.out_rcp, 1.0 - 0.5 * p.out_rcp);
    vec2 tc3  = clamp((center + 2.0) * p.out_rcp, 0.5 * p.out_rcp, 1.0 - 0.5 * p.out_rcp);

    vec3 c0 = sanitize(textureLod(tHistory, vec2(tc12.x, tc0.y),  0.0).rgb) * (w12.x * w0.y);
    vec3 c1 = sanitize(textureLod(tHistory, vec2(tc0.x,  tc12.y), 0.0).rgb) * (w0.x  * w12.y);
    vec3 c2 = sanitize(textureLod(tHistory, vec2(tc12.x, tc12.y), 0.0).rgb) * (w12.x * w12.y);
    vec3 c3 = sanitize(textureLod(tHistory, vec2(tc3.x,  tc12.y), 0.0).rgb) * (w3.x  * w12.y);
    vec3 c4 = sanitize(textureLod(tHistory, vec2(tc12.x, tc3.y),  0.0).rgb) * (w12.x * w3.y);
    float wsum = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
    return max((c0 + c1 + c2 + c3 + c4) / max(wsum, 1e-5), vec3(0.0));
}

void main() {
    bool reset = (p.flags & 1u) != 0u;
    bool depthRev = (p.flags & 2u) != 0u;
    bool hasBias = (p.flags & 4u) != 0u;

    // 1. 3x3 closest-depth velocity dilation (prevents silhouette ghosting).
    vec2 bestOff = vec2(0.0);
    float bestDepth = depthRev ? -1.0 : 2.0;
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            vec2 off = vec2(float(dx), float(dy)) * p.in_rcp;
            float d = textureLod(tDepth, mapUv(p.dep_uv, vUv + off), 0.0).r;
            if (depthRev ? (d > bestDepth) : (d < bestDepth)) {
                bestDepth = d;
                bestOff = off;
            }
        }
    }

    vec2 mvRaw = textureLod(tMotion, mapUv(p.mot_uv, vUv + bestOff), 0.0).rg;
    if (isnan(mvRaw.x) || isinf(mvRaw.x)) mvRaw.x = 0.0;
    if (isnan(mvRaw.y) || isinf(mvRaw.y)) mvRaw.y = 0.0;
    vec2 mvPx = mvRaw * p.mv_scale;
    vec2 prevUv = vUv + mvPx * p.in_rcp;

    // 2. Unjittered current sample + 3x3 neighborhood stats in luma-weighted YCoCg space.
    vec2 curUv = vUv + p.jitter * p.in_rcp;
    vec4 curRaw = textureLod(tColor, mapUv(p.col_uv, curUv), 0.0);
    vec3 curRgb = sanitize(curRaw.rgb);
    vec3 curTm = rgbToYcocg(tonemap(curRgb));

    vec3 m1 = vec3(0.0);
    vec3 m2 = vec3(0.0);
    vec3 nbMin = vec3(1e6);
    vec3 nbMax = vec3(-1e6);
    vec3 crossSum = vec3(0.0);
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            vec2 off = vec2(float(dx), float(dy)) * p.in_rcp;
            vec3 s = sanitize(textureLod(tColor, mapUv(p.col_uv, curUv + off), 0.0).rgb);
            if ((dx == 0) != (dy == 0)) crossSum += s;
            vec3 sy = rgbToYcocg(tonemap(s));
            m1 += sy;
            m2 += sy * sy;
            nbMin = min(nbMin, sy);
            nbMax = max(nbMax, sy);
        }
    }
    m1 /= 9.0;
    m2 /= 9.0;
    vec3 sigma = sqrt(max(m2 - m1 * m1, vec3(0.0)));

    // 3. Temporal accumulation with variance clipping.
    bool outOfBounds = any(lessThan(prevUv, vec2(0.0))) || any(greaterThan(prevUv, vec2(1.0)));
    vec3 resolvedRgb;
    if (reset || outOfBounds) {
        resolvedRgb = curRgb;
    } else {
        vec3 histRgb = sampleHistoryCatmullRom(prevUv);
        vec3 histY = rgbToYcocg(tonemap(histRgb));

        float mvLen = length(mvPx);
        float gamma = mix(1.25, 0.85, clamp(mvLen * 0.25, 0.0, 1.0));
        vec3 aabbMin = max(nbMin, m1 - gamma * sigma);
        vec3 aabbMax = min(nbMax, m1 + gamma * sigma);
        vec3 clippedY = clipAabb(aabbMin, aabbMax, m1, histY);

        // Sub-pixel proximity boost: when the current frame's jittered input texel lands close
        // to this output pixel, weight it higher to reconstruct sub-pixel detail.
        vec2 inPx = vUv * p.in_size;
        vec2 nearestCenter = floor(inPx) + 0.5 - p.jitter;
        float dist = length(inPx - nearestCenter);
        float subpixBoost = clamp(1.0 - dist, 0.0, 1.0) * 0.08;

        float alpha = 0.08 + subpixBoost + clamp(mvLen * 0.02, 0.0, 0.14);
        if (hasBias) {
            float bias = clamp(textureLod(tBias, mapUv(p.col_uv, vUv), 0.0).r, 0.0, 1.0);
            alpha = mix(alpha, 0.85, bias);
        }
        alpha = clamp(alpha, 0.06, 0.95);

        vec3 blendedY = mix(clippedY, curTm, alpha);
        resolvedRgb = untonemap(ycocgToRgb(blendedY));
    }

    // Store clean unsharpened temporal result into history (prevents sharpening feedback).
    outHistory = vec4(resolvedRgb, 1.0);

    // 4. Optional subtle contrast-adaptive sharpening on output only.
    vec3 finalRgb = resolvedRgb;
    if (p.sharp > 0.001) {
        vec3 blur = crossSum * 0.25;
        vec3 detail = resolvedRgb - blur;
        float k = p.sharp * 0.65;
        finalRgb = max(resolvedRgb + detail * k, vec3(0.0));
    }
    outColor = vec4(finalRgb, curRaw.a);
}
