"""Verify DM_VK_BLEND_COPY normalizes ONE, ZERO + ADD blending to unblended."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

class BlendCopyTest(unittest.TestCase):
    def test_blend_copy_wiring(self):
        draws = (ROOT / "nxnative/dm/android/gfx_vk_exec_draws.inc").read_text(encoding="utf-8")
        state = (ROOT / "nxnative/dm/android/gfx_vk_exec_state.inc").read_text(encoding="utf-8")
        settings = (ROOT / "nxnative/dm/settings.tsv").read_text(encoding="utf-8")
        self.assertIn("g_blend_copy", state)
        self.assertIn('getenv("DM_VK_BLEND_COPY")', state)
        self.assertIn("VK_BLEND_FACTOR_ONE", draws)
        self.assertIn("VK_BLEND_FACTOR_ZERO", draws)
        self.assertIn("VK_BLEND_OP_ADD", draws)
        self.assertIn("DM_VK_BLEND_COPY\tbool\t1\t", settings)
        self.assertIn("DM_VK_IMG_FLOAT\tbool\t0\tprofile\tlive\t", settings)

if __name__ == "__main__":
    unittest.main()
