"""shader_split.py: the split runs over a RomFS that has files in it. The pool's work has to be picklable — a local function is not, and the split died with a PicklingError on
every desktop (the phone takes the forked path, where the child inherits the parent's memory and nothing is pickled)"""
import importlib.util, os, shutil, subprocess, sys, tempfile, unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / 'nxnative/dm/gfx/tools'


class SerialPool:
    """The pool's own interface, with the work run here: the test asks which path pool_map took, not how a real
    pool grows children (whose pickling would need the module importable by name)"""

    def __init__(self, workers=1, initializer=None, initargs=()):
        if initializer: initializer(*initargs)   # the pool calls it in each child; here, in this process
    def __enter__(self): return self
    def __exit__(self, *exc): return False
    def map(self, fn, items, chunksize=1): return [fn(i) for i in items]


@unittest.skipUnless(importlib.util.find_spec('lz4'), 'no lz4')
class Pool(unittest.TestCase):
    """The split of a RomFS with a file in it"""

    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix='nx2a-pool-'))
        (cls.tmp / 'romfs').mkdir()
        (cls.tmp / 'romfs' / 'plain.txt').write_bytes(b'no shaders here')
        (cls.tmp / 'main.nso').write_bytes(b'NSO0' + bytes(0xFC))   # an empty NSO: no shaders in main

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def test_the_split_runs_over_a_romfs_with_files(self):
        out = self.tmp / 'out'
        out.mkdir()
        env = dict(os.environ, DM_GAME='0100000000010000')
        r = subprocess.run([sys.executable, str(TOOLS / 'shader_split.py'), str(self.tmp / 'romfs'), str(self.tmp / 'main.nso'),
                            str(out / 'pkg'), str(out / 'map.tsv'), str(out / 'facts.tsv'), str(out / 'pairs.tsv')],
                           env=env, capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue((out / 'map.tsv').is_file())


@unittest.skipUnless(importlib.util.find_spec('lz4'), 'no lz4')
class NoSemaphores(unittest.TestCase):
    """A host without /dev/shm (Android) cannot make a pool: the fork children do the work, and the pool is not even
    tried, so the phone's log does not carry a failed pool's traceback on every pass"""

    def load(self):
        os.environ.setdefault('DM_GAME', '0100000000010000')
        sys.path.insert(0, str(TOOLS))
        spec = importlib.util.spec_from_file_location('shader_split_semaphores', TOOLS / 'shader_split.py')
        m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
        return m

    def setUp(self):
        self.s = self.load()
        self.old = self.s._SEMAPHORES

    def tearDown(self):
        self.s._SEMAPHORES = self.old

    def test_the_room_is_asked_by_making_a_lock(self):
        self.s._SEMAPHORES = None
        with mock.patch('multiprocessing.Lock', side_effect=FileNotFoundError(2, 'No such file or directory')) as lock:
            self.assertFalse(self.s.semaphores())
        lock.assert_called_once()

    def test_without_room_the_children_are_forked(self):
        self.s._SEMAPHORES = False
        with mock.patch.object(self.s, 'fork_map', return_value=['forked']) as fork, \
             mock.patch.object(self.s.cf, 'ProcessPoolExecutor') as pool:
            self.assertEqual(self.s.pool_map(int, ['1'], 2, ()), ['forked'])
        fork.assert_called_once()
        pool.assert_not_called()

    def test_with_room_the_pool_runs(self):
        self.s._SEMAPHORES = True
        with mock.patch.object(self.s, 'fork_map') as fork, \
             mock.patch.object(self.s.cf, 'ProcessPoolExecutor', SerialPool):
            self.assertEqual(self.s.pool_map(_pool_item, ['1', '2'], 2, (None, None, {})), [1, 2])
        fork.assert_not_called()


def _pool_item(x):
    """What the fake pool runs (_pool_run, in the real pool)"""
    return int(x)
