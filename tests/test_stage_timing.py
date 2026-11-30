import sys, unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'nxnative/dm/android/tools'))
import stage_timing as st   # noqa: E402


class StageTiming(unittest.TestCase):

    def setUp(self): st.RECORDS.clear()

    def test_line(self):
        self.assertEqual(st.text('stage', 'Vulkan shaders', 61.0, 430.2, 8), f'stage timing: Vulkan shaders: wall 61.0 s, cpu 430.2 s, 7.1 of {st.CORES} cores busy, 8 workers')
        self.assertEqual(st.text('shader', 'bundle', 20.0, 20.0), f'shader timing: bundle: wall 20.0 s, cpu 20.0 s, 1.0 of {st.CORES} cores busy')

    def test_no_time_is_no_error(self):
        self.assertEqual(st.text('stage', 'x', 0.0, 0.0, 1), f'stage timing: x: wall 0.0 s, cpu 0.0 s, 0.0 of {st.CORES} cores busy, 1 workers')

    def test_a_stage_is_recorded_also_when_it_raises(self):
        out = []
        with self.assertRaises(ValueError):
            with st.Stage('split', out.append, 4): raise ValueError('boom')
        self.assertEqual([r[1] for r in st.RECORDS], ['split']); self.assertTrue(out[0].startswith('stage timing: split: wall'))

    def test_summary(self):
        st.RECORDS.extend([('stage', 'extract', 5.2, 5.0, None), ('stage', 'Vulkan shaders', 61.04, 430.2, 8), 'shader timing: bundle: wall 20.0 s, cpu 20.0 s, 1.0 of 8 cores busy'])
        head, *rest = st.summary()
        self.assertRegex(head, r'^port timing: total \d+\.\d s: extract 5\.2 s; Vulkan shaders 61\.0 s$')
        self.assertEqual(rest, [f'stage timing: extract: wall 5.2 s, cpu 5.0 s, 1.0 of {st.CORES} cores busy',
                                f'stage timing: Vulkan shaders: wall 61.0 s, cpu 430.2 s, 7.0 of {st.CORES} cores busy, 8 workers',   # 430.2 / 61.04
                                'shader timing: bundle: wall 20.0 s, cpu 20.0 s, 1.0 of 8 cores busy'])

    def test_nothing_measured(self): self.assertEqual(st.summary(), [])


if __name__ == '__main__':
    unittest.main()
