# devtools/upstream_conflict_surface.py's porter pick list: every porter commit the upstream made since the merge base carries one
# verdict before the merge commit. These tests run it on a throwaway repository: the list holds the porter commits and no others, a
# verdict's wrapped lines belong to it, and the tool fails while a commit has no verdict or one of no class.
import subprocess, sys, tempfile, unittest
from pathlib import Path

TOOL = Path(__file__).resolve().parent.parent / 'devtools/upstream_conflict_surface.py'


class PickList(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.repo = Path(self.tmp.name)
        self.git('init', '-q', '-b', 'main')
        self.git('config', 'user.email', 'test@example.com')
        self.git('config', 'user.name', 'Test')
        self.write('porter/pipeline.py', 'the porter\n')
        self.write('nxnative/dm/host/x.c', 'the host\n')
        self.commit('base')
        self.git('checkout', '-q', '-b', 'up')
        self.write('porter/pipeline.py', 'the porter, with the upstream change\n')
        self.porter_sha = self.commit('fix(porter): the upstream change')
        self.write('nxnative/dm/host/x.c', 'the host, with the upstream change\n')
        self.host_sha = self.commit('fix(host): not a porter commit')
        self.git('checkout', '-q', 'main')

    def tearDown(self):
        self.tmp.cleanup()

    def git(self, *args):
        r = subprocess.run(['git', '-C', str(self.repo), *args], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def write(self, name, text):
        path = self.repo / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8')

    def commit(self, message):
        self.git('add', '-A'); self.git('commit', '-q', '-m', message)
        return self.git('rev-parse', '--short', 'HEAD')

    def run_tool(self, *args):
        return subprocess.run([sys.executable, str(TOOL), '--repo', str(self.repo), '--ours', 'main',
                               '--upstream', 'up', '--porter-only', *args],
                              capture_output=True, text=True)

    def test_only_the_porter_commits_are_listed(self):
        r = self.run_tool()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn(self.porter_sha, r.stdout)
        self.assertNotIn(self.host_sha, r.stdout)
        self.assertIn('1 commit(s) of the upstream', r.stdout)

    def test_a_verdict_passes_and_its_wrapped_lines_belong_to_it(self):
        self.write('pick.md', f'- `{self.porter_sha}`: picked — the whole reason,\n'
                              '  which runs onto a second line.\n')
        r = self.run_tool('--pick-list', str(self.repo / 'pick.md'))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn('1 of 1 commit(s) settled', r.stdout)
        self.assertIn('picked — the whole reason, which runs onto a second line.', r.stdout)

    def test_a_commit_without_a_verdict_fails(self):
        self.write('pick.md', '- `deadbee`: picked — a commit that is not in the range\n')
        r = self.run_tool('--pick-list', str(self.repo / 'pick.md'))
        self.assertEqual(r.returncode, 1)
        self.assertIn('[RED] no verdict', r.stdout)
        self.assertIn('0 of 1 commit(s) settled', r.stdout)

    def test_a_verdict_of_no_class_fails(self):
        self.write('pick.md', f'- `{self.porter_sha}`: maybe later\n')
        r = self.run_tool('--pick-list', str(self.repo / 'pick.md'))
        self.assertEqual(r.returncode, 1)
        self.assertIn('maybe later', r.stdout)
        self.assertIn('[RED]', r.stdout)

    def test_without_a_list_the_report_does_not_fail(self):
        r = self.run_tool()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn('--pick-list <file>', r.stdout)
