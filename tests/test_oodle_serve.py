"""The game's own Oodle decoder on the phone app: it answers the shader split as it scans, with no job file and no decoded copy (pipeline.py oodle_serve, shader_split.py oodle),
and the split's workers follow the device's free memory, since each one may run a decoder beside it. On a desktop the job-file path is unchanged, and the page cache the port has
finished reading is given back where the system has posix_fadvise (memory.drop_cache)."""
import importlib.util, os, struct, sys, tempfile, unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / 'nxnative/dm/gfx/tools'
sys.path.insert(0, str(ROOT))
from porter import memory, pipeline


def tools_module(name):
    spec = importlib.util.spec_from_file_location(name, TOOLS / f'{name}.py')
    mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod)
    return mod


class Serve(unittest.TestCase):
    """device_oodle on the phone: the host and the modules, no job file"""
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix='nx2a-oodle-serve-')
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.port = object.__new__(pipeline.Port)
        self.port.work = self.root / 'work'
        self.port.versions = ['v0']
        self.port.dirs = {'v0': self.root / 'v0'}
        (self.port.dirs['v0'] / 'RomFS').mkdir(parents=True)
        self.port.oodle_local, self.port.oodle_where, self.port.oodle_why = True, 'here', 'a Trinity pack'
        self.port.patched = self.root / 'patched'
        self.dmhost = self.root / 'host/dmhost'; self.dmhost.parent.mkdir(); self.dmhost.write_bytes(b'\x7fELF')
        self.port.oodle_host = lambda: self.dmhost   # the build is the host stage's own step

    def test_the_split_gets_the_host_and_the_modules_and_no_job_file(self):
        with patch.object(pipeline, 'PROG'), patch.object(pipeline, 'say') as say, patch.object(pipeline, 'oodle_job') as job:
            env = self.port.device_oodle()
        self.assertEqual(env, {'DM_OODLE_HOST': str(self.dmhost), 'DM_OODLE_MODULES': str(self.port.patched)})
        self.assertNotIn('DM_GFPAK_DECODED', env)
        self.assertFalse((self.port.work / 'tmp/oodle').exists(), 'the job file and its decoded folder are what the phone has no room for')
        job.assert_not_called()
        self.assertIn('no job file', say.call_args[0][0])

    def test_the_host_is_made_executable(self):
        with patch.object(pipeline, 'PROG'), patch.object(pipeline, 'say'):
            self.port.device_oodle()
        self.assertTrue(os.access(self.dmhost, os.X_OK))

    def test_the_desktop_path_still_writes_the_job_file(self):
        self.port.oodle_local = False
        (self.root / 'job.bin').write_bytes(b'DMOJ' + bytes(4))
        self.port.device_oodle_job = lambda job, out, bnsh=False: None   # the device's part: its own test
        with patch.object(pipeline, 'PROG'), patch.object(pipeline, 'say'), \
             patch.object(pipeline, 'oodle_job', return_value=([], self.root / 'job.bin')) as job, \
             patch.object(pipeline, 'oodle_result', return_value=self.root / 'decoded') as result:
            env = self.port.device_oodle()
        job.assert_called_once()
        self.assertEqual(env, {'DM_GFPAK_DECODED': str(self.root / 'decoded')})


class Host(unittest.TestCase):
    """shader_split.py oodle: the host is a native executable, so the porter's library path is not passed to it"""
    @unittest.skipUnless(importlib.util.find_spec('lz4'), 'no lz4')
    def test_the_porter_library_path_is_not_passed_on(self):
        with patch.dict(os.environ, {'DM_GAME': '0100F43008C44000'}):   # the profile the split loads its rules from
            ss = tools_module('shader_split')
        ss._OODLE = None
        class In:
            def write(self, b): pass
            def flush(self): pass
        class Out:
            def read(self, k=None): return struct.pack('<Q', 1) if k == 8 else b'x'
        class Fake:
            def __init__(self, argv, **kw): self.argv, self.kw = argv, kw; self.stdin, self.stdout = In(), Out()
        env = dict(os.environ, DM_OODLE_HOST='/h/dmhost', DM_OODLE_MODULES='/h/mods', LD_LIBRARY_PATH='/rootfs/usr/lib', LD_PRELOAD='/rootfs/pre.so')
        with patch.dict(os.environ, env), patch.object(ss.subprocess, 'Popen', Fake):
            ss.oodle(b'x', 1)
        host, mods = ss._OODLE[0].argv
        child = ss._OODLE[0].kw['env']
        self.assertEqual((host, mods), ('/h/dmhost', '/h/mods'))
        self.assertEqual(child.get('DM_OODLE_SERVE'), '1')
        self.assertNotIn('LD_LIBRARY_PATH', child)
        self.assertNotIn('LD_PRELOAD', child)
        ss._OODLE[1].close()   # the stderr file the host would write to
        ss._OODLE = None


class Workers(unittest.TestCase):
    """split_workers: the free memory, one decoder process per worker, --jobs still a cap, never 0"""
    def port(self, avail, cpus=8, jobs=0, low_mem=False):
        p = object.__new__(pipeline.Port)
        p.o = SimpleNamespace(jobs=jobs, low_mem=low_mem)
        with patch.object(memory, 'available_mb', return_value=avail), patch.object(pipeline.os, 'cpu_count', return_value=cpus):
            return p.split_workers()

    def test_a_phone_with_room_runs_one_per_core(self):
        self.assertEqual(self.port(13200), 8)
        self.assertEqual(self.port(None), 8, 'a desktop reports no memory: one per core, as before')

    def test_each_decoder_process_is_paid_for(self):
        self.assertEqual(self.port(3200), 2)    # (3200 - 800) // 900
        self.assertEqual(self.port(2000), 1)

    def test_jobs_caps_and_low_mem_ceils_it(self):
        self.assertEqual(self.port(13200, jobs=3), 3)
        self.assertEqual(self.port(13200, low_mem=True), 2)

    def test_never_zero(self):
        self.assertEqual(self.port(900), 1, 'below the floor the split itself reports no room (check_room); it still runs with one worker')


class Cache(unittest.TestCase):
    """memory.drop_fd / drop_cache: whole pages, and only the files big enough to matter"""
    def advise(self):
        calls = []
        def fake(fd, start, length, advice): calls.append((start, length, advice))
        return calls, fake

    def test_a_range_is_widened_to_whole_pages(self):
        calls, fake = self.advise()
        with patch.object(memory.os, 'posix_fadvise', fake, create=True), patch.object(memory.os, 'POSIX_FADV_DONTNEED', 4, create=True):
            self.assertTrue(memory.drop_fd(1, 100, 50))
        self.assertEqual(calls, [(0, 4096, 4)])

    def test_the_whole_file_keeps_its_range(self):
        calls, fake = self.advise()
        with patch.object(memory.os, 'posix_fadvise', fake, create=True), patch.object(memory.os, 'POSIX_FADV_DONTNEED', 4, create=True):
            memory.drop_fd(1)
        self.assertEqual(calls, [(0, 0, 4)])

    def test_only_big_files_are_advised(self):
        tmp = tempfile.TemporaryDirectory(prefix='nx2a-drop-')
        self.addCleanup(tmp.cleanup)
        d = Path(tmp.name)
        with (d / 'small.bin').open('wb') as f: f.write(b'x' * 4096)
        with (d / 'big.bin').open('wb') as f: f.truncate(4 << 20)
        calls, fake = self.advise()
        with patch.object(memory.os, 'posix_fadvise', fake, create=True), patch.object(memory.os, 'POSIX_FADV_DONTNEED', 4, create=True):
            n = memory.drop_cache(d, min_mb=1)
        self.assertEqual(n, 1)
        self.assertEqual(len(calls), 1)

    def test_a_system_without_the_call_gives_nothing_back(self):
        missing = getattr(memory.os, 'posix_fadvise', None)
        if missing is None:
            self.assertFalse(memory.drop_fd(1))
            self.assertEqual(memory.drop_cache(ROOT), 0)
        else:   # Linux: the call is there, so this test says nothing about a desktop
            self.skipTest('posix_fadvise exists on this system')
