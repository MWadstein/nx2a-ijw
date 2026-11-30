# devtools/upstream_loss_audit.py reads a merge the other way round: the lines our line added since the merge base, and whether the merge
# result still has them. These tests run it on a throwaway repository: a dropped line and a dropped file are reported, a named removal passes,
# a line too short to be a feature is not one, and a merge commit alone is enough to find the three commits.
import subprocess, sys, tempfile, unittest
from pathlib import Path

TOOL = Path(__file__).resolve().parent.parent / 'devtools/upstream_loss_audit.py'


class LossAudit(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.repo = Path(self.tmp.name)
        self.git('init', '-q', '-b', 'main')
        self.git('config', 'user.email', 'test@example.com')
        self.git('config', 'user.name', 'Test')
        self.write('a.txt', 'the base line of the file\nkept by both lines\n')
        self.write('c.txt', 'a file neither line touches\n')
        self.base = self.commit('base')
        self.write('a.txt', 'the base line of the file\nkept by both lines\nour own feature line, first\nour own feature line, second\nx=1\n')
        self.write('b.txt', 'a file our line added, its only line\n')
        self.ours = self.commit('ours')

    def tearDown(self):
        self.tmp.cleanup()

    def git(self, *args):
        r = subprocess.run(['git', '-C', str(self.repo), *args], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def write(self, name, text):
        (self.repo / name).write_text(text, encoding='utf-8')

    def commit(self, message):
        self.git('add', '-A'); self.git('commit', '-q', '-m', message)
        return self.git('rev-parse', 'HEAD')

    def result(self, a_text, keep_b=True):
        self.write('a.txt', a_text)
        if not keep_b:
            (self.repo / 'b.txt').unlink()
        return self.commit('result')

    def run_tool(self, *args):
        return subprocess.run([sys.executable, str(TOOL), '--repo', str(self.repo), *args],
                              capture_output=True, text=True)

    def test_a_dropped_line_is_reported(self):
        result = self.result('the base line of the file\nkept by both lines\nour own feature line, first\nx=1\n')
        r = self.run_tool('--base', self.base, '--ours', self.ours, '--result', result)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn('a.txt', r.stdout)
        self.assertIn('1 line(s)', r.stdout)
        self.assertNotIn('b.txt', r.stdout)

    def test_a_dropped_file_is_reported(self):
        result = self.result('the base line of the file\nkept by both lines\nour own feature line, first\n'
                             'our own feature line, second\nx=1\n', keep_b=False)
        r = self.run_tool('--base', self.base, '--ours', self.ours, '--result', result)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn('b.txt', r.stdout)
        self.assertNotIn('a.txt', r.stdout)

    def test_naming_the_removals_passes(self):
        result = self.result('the base line of the file\nkept by both lines\nour own feature line, first\nx=1\n', keep_b=False)
        named = self.repo / 'named.txt'
        named.write_text('# the merge body\'s removals\n- `a.txt`: upstream built the same feature\n'
                         'b.txt: the same file under another name\n', encoding='utf-8')
        r = self.run_tool('--base', self.base, '--ours', self.ours, '--result', result, '--named', str(named))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn('named in the merge body: 2 of 2', r.stdout)

    def test_an_unnamed_file_keeps_the_exit_status(self):
        result = self.result('the base line of the file\nkept by both lines\nour own feature line, first\nx=1\n', keep_b=False)
        named = self.repo / 'named.txt'
        named.write_text('a.txt: upstream built the same feature\n', encoding='utf-8')
        r = self.run_tool('--base', self.base, '--ours', self.ours, '--result', result, '--named', str(named))
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn('named in the merge body: 1 of 2', r.stdout)
        self.assertIn('[RED]  b.txt', r.stdout)

    def test_a_short_line_is_not_a_feature(self):
        result = self.result('the base line of the file\nkept by both lines\nour own feature line, first\n'
                             'our own feature line, second\n')
        r = self.run_tool('--base', self.base, '--ours', self.ours, '--result', result)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn('nothing dropped', r.stdout)

    def test_the_merge_commit_alone_finds_the_three(self):
        self.git('checkout', '-q', '-b', 'theirs', self.base)
        self.write('c.txt', 'a file the upstream changed\n')
        self.commit('theirs')
        self.git('checkout', '-q', 'main')
        self.git('merge', '-q', '--no-ff', 'theirs', '-m', 'the merge')
        r = self.run_tool('--result', 'HEAD')
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn(f'base {self.base[:9]}', r.stdout)
        self.assertIn(f'ours {self.ours[:9]}', r.stdout)


if __name__ == '__main__':
    unittest.main()
