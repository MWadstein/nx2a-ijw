import hashlib
import os
import struct
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "nxnative" / "dm" / "gfx" / "tools"))
os.environ.setdefault("DM_GAME", "0400486024DEC000")

import shader_split


def _make_nvn2_ctl(code_len: int, stage_byte: int, own: int = 0) -> bytes:
    ctl = bytearray(0xD8)
    ctl[0:4] = shader_split.CTL_MAGIC
    struct.pack_into("<I", ctl, 0x04, 0xC9)
    struct.pack_into("<I", ctl, 0x30, own)
    struct.pack_into("<I", ctl, 0x44, code_len)
    ctl[0x56] = stage_byte
    return bytes(ctl)


def _make_nvn2_code(code_len: int, sph_stage_val: int, fill: int) -> bytes:
    code = bytearray(code_len)
    # SPH word 0 bits 10..13 encode graphics stage (1=vs, 5=ps)
    struct.pack_into("<I", code, 0, (sph_stage_val & 0xF) << 10)
    for i in range(0x80, code_len):
        code[i] = fill
    return bytes(code)


def _build_bahs_nvn2(entries):
    """Build a minimal BAHS v11 archive with NVN2 control + code entries."""
    region = 0x1000
    hdr_and_ctl = bytearray(region)
    code_region = bytearray()

    cursor = 0x100
    for ctl, code in entries:
        code_off = len(code_region)
        assert code_off % 0x100 == 0
        code_region.extend(code)
        if len(code_region) % 0x100:
            code_region.extend(bytes(0x100 - (len(code_region) % 0x100)))

        # Descriptor: (code_off, zero, ctl_size, rel_to_ctl)
        rel = 0x68
        ctl_at = cursor + rel
        struct.pack_into("<IIIi", hdr_and_ctl, cursor, code_off, 0, len(ctl), rel)
        hdr_and_ctl[ctl_at:ctl_at + len(ctl)] = ctl
        cursor = (ctl_at + len(ctl) + 0xF) & ~0xF

    total = region + len(code_region)
    hdr_and_ctl[0:4] = b"BAHS"
    struct.pack_into("<I", hdr_and_ctl, 0x04, 11)
    struct.pack_into("<I", hdr_and_ctl, 0x08, total)
    struct.pack_into("<I", hdr_and_ctl, 0x18, len(code_region))
    struct.pack_into("<I", hdr_and_ctl, 0x1C, region)
    return bytes(hdr_and_ctl + code_region)


class BahsNvn2Test(unittest.TestCase):
    def test_extracts_nvn2_vs_ps_cs_from_bahs_v11(self):
        vs_code = _make_nvn2_code(0x400, 1, 0x11)
        vs_ctl = _make_nvn2_ctl(len(vs_code), 0)
        ps_code = _make_nvn2_code(0x200, 5, 0x22)
        ps_ctl = _make_nvn2_ctl(len(ps_code), 1)
        cs_code = _make_nvn2_code(0x300, 0, 0x33)
        cs_ctl = _make_nvn2_ctl(len(cs_code), 5)

        blob = _build_bahs_nvn2([(vs_ctl, vs_code), (ps_ctl, ps_code), (cs_ctl, cs_code)])
        found = shader_split.bahs_shaders(blob, "test.sharcb")
        self.assertEqual(len(found), 3)
        self.assertEqual([st for _, st, _, _ in found], ["vs", "ps", "cs"])

        expected_keys = [
            hashlib.sha256(shader_split.nvn2_key(c) + k).hexdigest()[:16]
            for c, k in ((vs_ctl, vs_code), (ps_ctl, ps_code), (cs_ctl, cs_code))
        ]
        got_keys = [
            hashlib.sha256(shader_split.nvn2_key(ctl) + code).hexdigest()[:16]
            for _, _, ctl, code in found
        ]
        self.assertEqual(got_keys, expected_keys)


    def test_extracts_nvn2_smaa_from_ndsr_pck(self):
        vs_code = _make_nvn2_code(0x300, 1, 0x44)
        vs_ctl = _make_nvn2_ctl(len(vs_code), 0, own=0xD8)
        ps_code = _make_nvn2_code(0x500, 5, 0x55)
        ps_ctl = _make_nvn2_ctl(len(ps_code), 1, own=0xD8)

        buf = bytearray(0x2000)
        buf[0:4] = b"NDSR"
        struct.pack_into("<I", buf, 4, 0x300)
        # Place code at 0x200 and 0x500, ctls at 0x1000 and 0x10D8
        buf[0x200:0x500] = vs_code
        buf[0x500:0xA00] = ps_code
        buf[0x1000:0x10D8] = vs_ctl
        buf[0x10D8:0x11B0] = ps_ctl
        struct.pack_into("<4I", buf, 0x10, 0x1000, (len(vs_ctl) << 4) | 0, 0x200, (len(vs_code) << 4) | 1)
        struct.pack_into("<4I", buf, 0x20, 0x10D8, (len(ps_ctl) << 4) | 3, 0x500, (len(ps_code) << 4) | 4)

        found = shader_split.ndsr_shaders(bytes(buf), "agl_ndsr.pck")
        self.assertEqual(len(found), 2)
        self.assertEqual([st for _, st, _, _ in found], ["vs", "ps"])

if __name__ == "__main__":
    unittest.main()
