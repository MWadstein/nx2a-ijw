"""The game profiles package's name: it carries the revision, the commit and the digest of the content."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('profiles_zip', REPO / 'devtools/profiles_zip.py')
zipmod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(zipmod)


def games(root: Path) -> Path:
    d = root / 'games'
    a = d / '0100000000010000'
    a.mkdir(parents=True, exist_ok=True)
    (a / 'game.tsv').write_text('title_id\t0100000000010000\n')
    (a / 'android.tsv').write_text('name\tTest\n')
    return d


class ProfilesZipTest(unittest.TestCase):
    def test_the_name_carries_the_revision_the_commit_and_the_digest(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest, path = zipmod.cut_named(games(root), root / 'out')
            stem = f'nx2a-profiles-r{zipmod.PROFILES_REVISION}-{zipmod.PROFILES_COMMIT[:8]}'
            self.assertEqual(path.name, f'{stem}-{manifest["sha256"][:8]}.zip')
            self.assertEqual(manifest['name'], path.name)
            self.assertTrue(path.is_file())
            self.assertFalse((root / 'out' / f'{stem}.part').exists())

    def test_the_same_profiles_give_the_same_name_and_the_same_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            one, first = zipmod.cut_named(games(root), root / 'one')
            two, second = zipmod.cut_named(games(root), root / 'two')
            self.assertEqual(first.name, second.name)
            self.assertEqual(one['sha256'], two['sha256'])
            self.assertEqual(first.read_bytes(), second.read_bytes())

    def test_the_package_holds_the_manifest_and_the_profiles(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest, path = zipmod.cut_named(games(root), root / 'out')
            import zipfile
            with zipfile.ZipFile(path) as zf:
                names = zf.namelist()
                inside = zipmod.json.loads(zf.read('manifest.json'))
            self.assertIn('manifest.json', names)
            self.assertIn('0100000000010000/android.tsv', names)
            self.assertEqual(inside['revision'], manifest['revision'])
            self.assertEqual(inside['count'], 1)


if __name__ == '__main__':
    unittest.main()
