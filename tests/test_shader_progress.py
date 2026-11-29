# shader_progress(): the translator's lines the pipeline turns into a stage count.
# python -m unittest discover tests.
import sys, unittest
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO))

from porter.pipeline import shader_progress   # noqa: E402


class ShaderProgress(unittest.TestCase):

    def test_the_start_line_gives_the_total(self):
        self.assertEqual(shader_progress('translating 73,512 shaders in 8 batches ...'), ('translating', 0, 73512))

    def test_a_batch_gives_the_attempted_count(self):
        self.assertEqual(shader_progress('shader progress 12,000/73,512'), ('translating', 12000, 73512))

    def test_retries_and_geometry_are_finishing_without_a_count(self):
        self.assertEqual(shader_progress('translating 24 vertex shaders again with their integer inputs ...'), ('finishing', None, None))
        self.assertEqual(shader_progress('translating 8 geometry shaders with fragment input mask 0x3f ...'), ('finishing', None, None))

    def test_compression_is_its_own_step_without_a_count(self):
        self.assertEqual(shader_progress('compressing 73,000 shaders (zstd level 3, 8 threads) ...'), ('compressing', None, None))

    def test_compression_and_verification_counts_are_kept(self):
        self.assertEqual(shader_progress('shader compress progress 12,000/73,512'), ('compressing', 12000, 73512))
        self.assertEqual(shader_progress('shader verify progress 12,000/73,512'), ('verifying', 12000, 73512))

    def test_finishing_scan_and_retry_counts_are_kept(self):
        self.assertEqual(shader_progress('shader finish vertex progress 512/36,000'), ('finishing', 512, 36000))
        self.assertEqual(shader_progress('shader finish fragment progress 512/36,000'), ('finishing', 512, 36000))
        self.assertEqual(shader_progress('shader finish retry progress 512/1,523'), ('finishing', 512, 1523))
        self.assertEqual(shader_progress('shader finish bundle progress 512/73,512'), ('finishing', 512, 73512))

    def test_other_lines_are_not_progress(self):
        self.assertIsNone(shader_progress('[RED] 0000000000000000: no output'))
        self.assertIsNone(shader_progress('73,000 of 73,512 shaders -> shaders.dmsv'))


if __name__ == '__main__':
    unittest.main()
