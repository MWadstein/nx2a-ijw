#version 450
// Fullscreen quad for NVN2 DLSS temporal upscaling (dlss_taau.frag).
layout(location = 0) out vec2 vUv;
void main() {
    const vec2 corner[6] = vec2[6](
        vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0),
        vec2(1.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 1.0)
    );
    vec2 q = corner[gl_VertexIndex];
    gl_Position = vec4(q * 2.0 - 1.0, 0.0, 1.0);
    vUv = q;
}
