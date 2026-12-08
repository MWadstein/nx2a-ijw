"""Minimal profiles without pre-built shader_*.tsv tables (e.g. 0400FF500E34A001, 0400486024DEC000)."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from porter import pipeline
from porter.upstream import game, nsp


class _FakeGame:
    def __init__(self, d: Path, gid: str = '0400FF500E34A001'):
        self.dir = d
        self.id = gid

    def table(self, name: str) -> Path:
        return self.dir / name


class UnseededShaderTablesTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix='nx2a_unseeded_tables_')
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def _make_fake_split(self, table_rows):
        def fake_run(cmd, log_path, env=None):
            pkg_dir = Path(cmd[4])
            pkg_dir.mkdir(parents=True, exist_ok=True)
            (pkg_dir / '0000.bin').write_bytes(b'bin')
            for out_path in cmd[5:]:
                p = Path(out_path)
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_bytes(table_rows[p.name])
            Path(log_path).write_text('shaders: 3 (compute 1, pixel 1, vertex 1)\n', encoding='utf-8')
        return fake_run

    def test_split_shaders_populates_missing_tables_without_crashing(self):
        gdir = self.root / 'profile'
        gdir.mkdir()
        (gdir / 'game.tsv').write_text('title_id\t0400FF500E34A001\n', encoding='utf-8')
        g = _FakeGame(gdir)
        romfs = self.root / 'RomFS'; romfs.mkdir()
        main_bin = self.root / 'main'; main_bin.write_bytes(b'main')
        pkg = self.root / 'shader' / 'pkg'
        logs = self.root / 'logs'; logs.mkdir()
        rows = {
            'shader_map.tsv': b'# hdr\n0000.bin\t0\tvs\tabcd\tromfs\n',
            'shader_facts.tsv': b'# hdr\nabcd\t{}\n',
            'shader_pairs.tsv': b'# hdr\nabcd\t1234\n',
        }
        with mock.patch.object(nsp, 'run', side_effect=self._make_fake_split(rows)), \
             mock.patch.object(nsp, 'tool_files', return_value=[]):
            nsp.split_shaders('python3', ROOT / 'nxnative', [romfs], [main_bin], pkg, {}, logs, g, provisional=False)
        for name, expected in rows.items():
            self.assertEqual((gdir / name).read_bytes(), expected)

    def test_split_shaders_still_errors_when_existing_table_differs(self):
        gdir = self.root / 'profile'
        gdir.mkdir()
        (gdir / 'game.tsv').write_text('title_id\t0400FF500E34A001\n', encoding='utf-8')
        (gdir / 'shader_map.tsv').write_bytes(b'# hdr\n0000.bin\t0\tvs\told\tromfs\n')
        g = _FakeGame(gdir)
        romfs = self.root / 'RomFS'; romfs.mkdir()
        main_bin = self.root / 'main'; main_bin.write_bytes(b'main')
        pkg = self.root / 'shader' / 'pkg'
        logs = self.root / 'logs'; logs.mkdir()
        rows = {
            'shader_map.tsv': b'# hdr\n0000.bin\t0\tvs\tnew\tromfs\n',
            'shader_facts.tsv': b'# hdr\nnew\t{}\n',
            'shader_pairs.tsv': b'# hdr\nnew\t1234\n',
        }
        with mock.patch.object(nsp, 'run', side_effect=self._make_fake_split(rows)), \
             mock.patch.object(nsp, 'tool_files', return_value=[]):
            with self.assertRaises(nsp.BuildError) as ctx:
                nsp.split_shaders('python3', ROOT / 'nxnative', [romfs], [main_bin], pkg, {}, logs, g, provisional=False)
        self.assertIn('shader_map.tsv', str(ctx.exception))

    def test_tables_profile_stages_overlay_only_when_tables_missing(self):
        tid = '0400FF500E34A001'
        src_games = self.root / 'src_games'
        src_dir = src_games / tid
        src_dir.mkdir(parents=True)
        (src_dir / 'game.tsv').write_text(f'title_id\t{tid}\nprogram_id\t{tid}\nname\tTest\n', encoding='utf-8')
        (src_dir / 'android.tsv').write_text('status\texperimental\npackage\torg.nx2a.t0400ff500e34a001\n', encoding='utf-8')
        (src_dir / 'patches.py').write_text('# stays in dm/games\n', encoding='utf-8')

        old_env = os.environ.get('DM_GAMES_DIR')
        old_first = os.environ.get('DM_GAMES_FIRST')
        try:
            os.environ['DM_GAMES_DIR'] = str(src_games)
            os.environ['DM_GAMES_FIRST'] = '1'
            p = pipeline.Port.__new__(pipeline.Port)
            p.work = self.root / 'work'; p.work.mkdir()
            p.env = {'DM_GAMES_DIR': str(src_games), 'DM_GAMES_FIRST': '1'}
            p.provisional = False
            p.derived = ''
            p.unseeded_shaders = False
            p.g = game.load(tid)

            p.tables_profile()

            self.assertTrue(p.unseeded_shaders)
            expected_dir = p.work / 'profile-tables' / tid
            self.assertEqual(p.g.dir.resolve(), expected_dir.resolve())
            self.assertTrue((expected_dir / 'game.tsv').is_file())
            self.assertTrue((expected_dir / 'android.tsv').is_file())
            self.assertFalse((expected_dir / 'patches.py').exists())
        finally:
            if old_env is None: os.environ.pop('DM_GAMES_DIR', None)
            else: os.environ['DM_GAMES_DIR'] = old_env
            if old_first is None: os.environ.pop('DM_GAMES_FIRST', None)
            else: os.environ['DM_GAMES_FIRST'] = old_first

    def test_tables_profile_noop_when_all_tables_present(self):
        tid = '0400FF500E34A001'
        src_games = self.root / 'src_games2'
        src_dir = src_games / tid
        src_dir.mkdir(parents=True)
        (src_dir / 'game.tsv').write_text(f'title_id\t{tid}\nprogram_id\t{tid}\nname\tTest\n', encoding='utf-8')
        for n in ('shader_map.tsv', 'shader_facts.tsv', 'shader_pairs.tsv'):
            (src_dir / n).write_text('# ok\n', encoding='utf-8')

        p = pipeline.Port.__new__(pipeline.Port)
        p.work = self.root / 'work2'; p.work.mkdir()
        p.env = {}
        p.provisional = False
        p.derived = ''
        p.unseeded_shaders = False
        p.g = _FakeGame(src_dir, tid)

        p.tables_profile()

        self.assertFalse(p.unseeded_shaders)
        self.assertFalse((p.work / 'profile-tables').exists())
        self.assertEqual(p.g.dir, src_dir)


if __name__ == '__main__':
    unittest.main()
