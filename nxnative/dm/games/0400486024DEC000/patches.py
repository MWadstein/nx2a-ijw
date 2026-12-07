# The Legend of Zelda: Ocarina of Time (0400486024DEC000): the rewriter's patches of this game's own code (update v131072).
# Adapted from upstream-nxnative/main:dm/games/0400486024DEC000/patches.py for build-ID keyed FRAME_STEP / CUTS in dm/tools/patch_nso.py.
from nso_asm import ADRP, B

BUILD_V131072 = 'e0f3ccfaf50065ae4ea01eb5aeb13b1a'

# Frame ratio from the host's step (main+0x6e6be0 + 0xe4 = 0x6e6cc4: fdiv s8, s1, s0).
# Uses host step at state +0x20 and unit at state +0x38 (0 -> 60 vsyncs/s).
frame_ratio = (
    0xb9400211,   # ldr w17,[x16]          target fps (0 = off)
    0x340001f1,   # cbz w17,orig (+15)
    0xb9402211,   # ldr w17,[x16,#0x20]    step
    0x340001b1,   # cbz w17,orig (+13)     not decided yet
    0x1e230220,   # ucvtf s0,w17
    0xf9401a10,   # ldr x16,[x16,#0x30]
    0x8b110210,   # add x16,x16,x17
    0xf9001a30,   # str x16,[x17,#0x30]    units stepped
    0x1e210808,   # fmul s8,s0,s1          step x base rate
    0xb9403a30,   # ldr w16,[x17,#0x38]    the step's ticks a second (0 = 60)
    0x35000050,   # cbnz w16,+2
    0x52800790,   # mov w16,#60
    0x1e230200,   # ucvtf s0,w16
    0x1e201908,   # fdiv s8,s8,s0          / the unit
    0x1e201828,   # orig: fdiv s8,s1,s0
)

# Dynamic resolution controller stub (main+0x8065e0): returns level 0 (full resolution) when state +0x40 == 0 or render scale < 1.0.
drs_render_scale_guard = (
    0xb9401211,   # ldr w17, [x16, #0x10]
    0x340000d1,   # cbz w17, +6
    0x52a7f002,   # mov w2, #0x3f800000
    0x6b02023f,   # cmp w17, w2
    0x54000062,   # b.hs +3
    0x2a1f03e0,   # mov w0, wzr
    0xd65f03c0,   # ret
)

drs_controller = (
    0xb9404211, 0x35000071, 0x2a1f03e0, 0xd65f03c0,
    0xbd401001, 0xbd400202, 0x1e202048, 0x540000ed, 0x52a84e0a, 0x1e270140, 0x1e202040, 0x5400006a,
    0x1e200821, 0x1e221821,
    0xbd400800, 0xb9417402, 0xb941a003, 0x7100005f, 0x1a9fa042, 0x528001e9, 0x6b09005f, 0x1a89d042,
    0xb9420204, 0x11000484, 0xb9020204, 0xb9420605, 0xb9420a06, 0x6b0200bf, 0x1a8617e6, 0xb9020602,
    0xb9020a06,
    0x35000046, 0xb9020e1f, 0x91084207, 0x91094208, 0x710020df, 0x540003cb,
    0x1e212000, 0x540001ad, 0xb9420e0b, 0x1100056b, 0xb9020e0b, 0x7100217f, 0x540002eb,
    0xbc2258e0, 0xb8225904, 0x51000469, 0x1100044a, 0x6b09015f, 0x1a89d140, 0xd65f03c0,
    0xb9020e1f, 0xbc2258e0, 0xb8225904, 0x34000182, 0x51000449, 0xb869590a, 0x340000ea, 0x4b0a008a,
    0x7109615f, 0x54000088, 0xbc6958e2, 0x1e212040, 0x5400006a, 0x2a0903e0, 0xd65f03c0,
    0x2a0203e0, 0xd65f03c0,
)


def _bcond(frm, to, cond): return 0x54000000 | (((to - frm) >> 2) & 0x7ffff) << 5 | cond
def _cbz_w(frm, to, rt): return 0x34000000 | (((to - frm) >> 2) & 0x7ffff) << 5 | rt


def render_scale_status_body(state_adrp):
    at = lambda k: 4 * k
    return (
        0xd3609c08,
        0xa9be47f0,
        0xd53b4210,
        0xf9000bf0,
        state_adrp,
        0xb9401211,
        _cbz_w(at(6), at(16), 17),
        0x53177e31,
        0x7101fe3f,
        _bcond(at(9), at(16), 0x2),
        0xb9429210,
        0xb94e5e91,
        0x6b11021f,
        _bcond(at(13), at(16), 0x0),
        0x7100051f,
        0x1a9f0108,
        0xf9400bf0,
        0xd51b4210,
        0xa8c247f0,
    )


def render_scale_store_body(state_adrp):
    at = lambda k: 4 * k
    return (
        0xadbf7ffe,
        0xa9bf47f0,
        state_adrp,
        0xd53b4211,
        0xbd40121e,
        0x1e2023c8,
        _bcond(at(6), at(12), 0xd),
        0x1e2e101f,
        0x1e3f23c0,
        _bcond(at(9), at(12), 0xa),
        0x1e3e0800,
        0xbd029200,
        0xbd0e5e80,
        0xd51b4211,
        0xa8c147f0,
        0xacc17ffe,
    )


def frame_step(ctx):
    here, emit, fs_site, fs_put, FS_STATE_OFF = ctx.here, ctx.emit, ctx.site, ctx.put, ctx.state
    # 1. Frame ratio (main+0x6e6be0 + 0xe4 = 0x6e6cc4)
    site = 0x6e6cc4
    fs_site(site, '2818201e')
    start = here(); emit(ADRP(16, here(), FS_STATE_OFF))
    for w in frame_ratio[:7]: emit(w)
    emit(ADRP(17, here(), FS_STATE_OFF))
    for w in frame_ratio[7:14]: emit(w)
    emit(B(here(), site + 4))
    emit(frame_ratio[14]); emit(B(here(), site + 4))
    fs_put(site, [B(site, start)], "frame ratio: host step x base rate / unit (state +0x38: 0 = 60)")

    # 2. Dynamic resolution level function (main+0x8065e0)
    drs_site = 0x8065e0
    fs_site(drs_site, '017c40bd')
    start = here(); emit(ADRP(16, here(), FS_STATE_OFF))
    for w in drs_render_scale_guard: emit(w)
    for w in drs_controller: emit(w)
    fs_put(drs_site, [B(drs_site, start)], 'dynamic resolution level: 0 (full resolution) or host-measured climb')

    # 3. Render scale (main+0x31d3200: status +0xce4, store +0xd48)
    status, store = 0x31d3200 + 0xce4, 0x31d3200 + 0xd48
    fs_site(status, '089c60d3')
    s = here()
    for w in render_scale_status_body(ADRP(16, s + 4 * 4, FS_STATE_OFF)): emit(w)
    emit(B(here(), status + 4))
    fs_put(status, [B(status, s)], 'dynamic-resolution status: host render scale triggers 3D view resize (state +0x10)')
    fs_site(store, '805e0ebd')
    s = here()
    for w in render_scale_store_body(ADRP(16, s + 4 * 2, FS_STATE_OFF)): emit(w)
    emit(B(here(), store + 4))
    fs_put(store, [B(store, s)], 'final 3D view scale x host render scale below 1.0')
    ctx.render_scale = 1


FRAME_STEP = {BUILD_V131072: frame_step}

CUTS = {
    BUILD_V131072: [
        (0x3b5d084, '88b79c1a', '48008052', 'movie pictures a frame: up to 2 (cinc w8, w28, ge -> mov w8, #2)'),
        (0x3b5cb20, '092040b9', '69008052', 'movie update cap: 3 pictures a frame (ldr w9, [x0, #0x20] -> mov w9, #3)'),
        (0x3b5c7c4, '88fa42b908050011', '880a40f9080d40b9', 'movie frame: pictures taken by player (draw)'),
        (0x3b5c908, '88fa42b908050011', '880a40f9080d40b9', 'movie frame: pictures taken by player (first draw)'),
    ],
}
