import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HOST = ROOT / "nxnative" / "dm" / "host"


class TestSwitch2Host(unittest.TestCase):
    def test_switch2_proto_c_suite(self):
        with tempfile.TemporaryDirectory() as td:
            out = Path(td) / "t_switch2"
            cc = subprocess.run(
                ["cc", "-Wall", "-Werror", "-Wno-misleading-indentation", f"-I{HOST}", str(HOST / "tests" / "t_switch2.c"), "-lm", "-o", str(out)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(cc.returncode, 0, cc.stderr)
            run = subprocess.run([str(out)], capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)

    def test_sdk_ounce_and_core_mask_wired(self):
        dm_h = (HOST / "dm.h").read_text(encoding="utf-8")
        loader_c = (HOST / "loader.c").read_text(encoding="utf-8")
        svc_c = (HOST / "hle_svc.c").read_text(encoding="utf-8")
        self.assertIn("int dm_sdk_ounce(void);", dm_h)
        self.assertIn('memmem(b, (size_t)(e - b), "spec: Ounce", 11)', loader_c)
        self.assertIn("case I_CoreMask: v = dm_sdk_ounce() ? 0x3f : 0x7; break;", svc_c)


if __name__ == "__main__":
    unittest.main()
