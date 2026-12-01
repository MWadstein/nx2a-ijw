"""The player's own game profiles: the package they import, the layer it lands in, and the profiles the tools find there."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import zipfile

from porter import profiles_layer


def package(entries: dict, manifest=None) -> Path:
    """A profiles package: the given entries (path in the zip -> bytes) and, when given, a manifest."""
    path = Path(tempfile.mkdtemp()) / 'profiles.zip'
    with zipfile.ZipFile(path, 'w') as zf:
        if manifest is not None: zf.writestr('manifest.json', json.dumps(manifest))
        for name, data in entries.items(): zf.writestr(name, data)
    return path


class ProfilesLayerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.home = Path(self.temp.name)
        self.env = dict(os.environ, NX2A_HOME=str(self.home))
        self.patch = mock.patch.dict(os.environ, self.env, clear=False)
        self.patch.start()
        self.addCleanup(self.patch.stop)
        os.environ.pop('DM_GAMES_DIR', None)

    def a_package(self, title='0100000000010000', **extra) -> Path:
        entries = {f'{title}/game.tsv': b'title_id\t0100000000010000\n', f'{title}/README.md': b'notes\n'}
        entries.update(extra)
        return package(entries, manifest={'revision': 3, 'commit': 'abc123', 'date': '2026-01-02'})

    def test_the_import_writes_the_profiles_and_a_receipt(self):
        rec = profiles_layer.import_zip(self.a_package())
        self.assertEqual(rec['count'], 1)
        self.assertEqual(rec['revision'], 3)          # the package's own revision, not ours
        self.assertEqual(rec['commit'], 'abc123')
        self.assertEqual(profiles_layer.imported(), ['0100000000010000'])
        self.assertTrue((profiles_layer.layer_dir() / '0100000000010000' / 'game.tsv').is_file())

    def test_the_layer_stays_out_of_the_search_path(self):
        """The layer is not part of DM_GAMES_DIR (that variable keeps upstream's meaning: the provisional and derived profiles of a port);
        the games the tool knows are the tree's own plus the layer's (porter.profiles)."""
        self.assertFalse(hasattr(profiles_layer, 'activate'))
        os.environ.pop('DM_GAMES_DIR', None)
        self.a_package()  # a package the layer can hold
        profiles_layer.import_zip(self.a_package())
        self.assertNotIn(str(profiles_layer.layer_dir()), os.environ.get('DM_GAMES_DIR', ''))

    def test_a_package_that_leaves_the_layer_is_refused(self):
        path = package({'../../etc/passwd': b'x', '0100000000010000/game.tsv': b'title_id\t0100000000010000\n'})
        with self.assertRaises(profiles_layer.LayerError) as e:
            profiles_layer.import_zip(path)
        self.assertIn('passwd', str(e.exception))
        self.assertEqual(profiles_layer.imported(), [])   # nothing was written

    def test_a_folder_without_a_game_tsv_is_refused(self):
        path = package({'0100000000010000/README.md': b'notes\n'})
        with self.assertRaises(profiles_layer.LayerError) as e:
            profiles_layer.import_zip(path)
        self.assertIn('game.tsv', str(e.exception))
        self.assertEqual(profiles_layer.imported(), [])

    def test_a_file_outside_a_profile_folder_is_refused(self):
        path = package({'README.md': b'x', '0100000000010000/game.tsv': b'title_id\t0100000000010000\n'})
        with self.assertRaises(profiles_layer.LayerError):
            profiles_layer.import_zip(path)

    def test_a_package_that_is_not_a_package_is_refused(self):
        with self.assertRaises(profiles_layer.LayerError):
            profiles_layer.import_zip(package({'0100000000010000/notes.txt': b'x'}))

    def test_the_repository_layout_is_accepted(self):
        path = package({'dm/games/0100000000010000/game.tsv': b'title_id\t0100000000010000\n'})
        rec = profiles_layer.import_zip(path)
        self.assertEqual(rec['ids'], ['0100000000010000'])
        self.assertTrue((profiles_layer.layer_dir() / '0100000000010000' / 'game.tsv').is_file())

    def test_a_missing_file_is_refused(self):
        with self.assertRaises(profiles_layer.LayerError):
            profiles_layer.import_zip(self.home / 'nothing.zip')

    def test_the_receipt_carries_the_package_digest(self):
        # The app carries the digest of the package its build made; the receipt carries the digest of the package the
        # player imported. The two are compared, so the player can be told whether they are the same one.
        path = self.a_package()
        rec = profiles_layer.import_zip(path)
        self.assertEqual(rec['sha256'], hashlib.sha256(path.read_bytes()).hexdigest())
        self.assertEqual(rec['package'], path.name)
        self.assertEqual(profiles_layer.receipt()['sha256'], rec['sha256'])

    def test_the_package_is_cut_with_the_digest_the_app_carries(self):
        # The app's build cuts the package and writes its manifest (the name, the digest); the importer reads the same
        # digest out of the package it was given.
        spec = importlib.util.spec_from_file_location('profiles_zip', Path(__file__).resolve().parents[1] / 'devtools/profiles_zip.py')
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        games = self.home / 'games'
        (games / '0100000000010000').mkdir(parents=True)
        (games / '0100000000010000' / 'game.tsv').write_text('title_id\t0100000000010000\n')
        manifest, path = mod.cut(games, self.home / 'pkg.zip')
        self.assertEqual(manifest['count'], 1)
        self.assertEqual(manifest['sha256'], hashlib.sha256(path.read_bytes()).hexdigest())
        rec = profiles_layer.import_zip(path)
        self.assertEqual(rec['sha256'], manifest['sha256'])
        self.assertEqual(rec['revision'], manifest['revision'])


    def test_a_package_older_than_the_layer_keeps_the_layer_profiles(self):
        # A package cut before the layer's newest one (a release from before a profile fix, a build ahead of the releases) does not
        # replace the profiles it carries: only the games the layer lacks come in. It used to put the old game.tsv and patches.py over
        # the player's newer ones, and Xenoblade X 1.0.2 then crashed at nninitStartup (60 GB AllocateAddressRegion, 0x1803).
        newer = package({'0100000000010000/game.tsv': b'new\n'},
                        manifest={'revision': 4, 'commit': 'def456', 'date': '2026-03-01'})
        profiles_layer.import_zip(newer)
        older = package({'0100000000010000/game.tsv': b'old\n', '0200000000020000/game.tsv': b'other\n'},
                        manifest={'revision': 3, 'commit': 'abc123', 'date': '2026-01-02'})
        rec = profiles_layer.import_zip(older)
        layer = profiles_layer.layer_dir()
        self.assertEqual((layer / '0100000000010000' / 'game.tsv').read_bytes(), b'new\n')
        self.assertEqual((layer / '0200000000020000' / 'game.tsv').read_bytes(), b'other\n')
        self.assertEqual(rec['kept'], ['0100000000010000'])
        self.assertEqual(rec['written'], 1)
        # the receipt remembers the newest date the layer holds, so the next older package is compared against it too
        self.assertEqual(profiles_layer.receipt()['newest'], '2026-03-01')

    def test_a_newer_package_replaces_the_layer_profiles(self):
        older = package({'0100000000010000/game.tsv': b'old\n'},
                        manifest={'revision': 3, 'commit': 'abc123', 'date': '2026-01-02'})
        profiles_layer.import_zip(older)
        newer = package({'0100000000010000/game.tsv': b'new\n'},
                        manifest={'revision': 4, 'commit': 'def456', 'date': '2026-03-01'})
        rec = profiles_layer.import_zip(newer)
        self.assertEqual((profiles_layer.layer_dir() / '0100000000010000' / 'game.tsv').read_bytes(), b'new\n')
        self.assertEqual(rec['kept'], [])

    def test_packages_of_one_revision_are_told_apart_by_their_date(self):
        # A local profile fix bumps the revision, but two cuts of one revision can still be days apart: the later one wins
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'new\n'},
                                          manifest={'revision': 2, 'date': '2026-03-01'}))
        rec = profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'old\n'},
                                               manifest={'revision': 2, 'date': '2026-01-02'}))
        self.assertEqual((profiles_layer.layer_dir() / '0100000000010000' / 'game.tsv').read_bytes(), b'new\n')
        self.assertEqual(rec['kept'], ['0100000000010000'])

    def test_a_package_without_a_revision_is_not_older_when_the_layer_has_none(self):
        # Nothing says which one is newer: the import keeps its old behaviour rather than keep a profile for ever
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'old\n'}))
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'new\n'}))
        self.assertEqual((profiles_layer.layer_dir() / '0100000000010000' / 'game.tsv').read_bytes(), b'new\n')

    def test_an_import_that_kept_profiles_does_not_lower_the_layer_revision(self):
        # The layer still holds the r2 profile it kept, so the receipt has to say r2: otherwise the next r1 package would land
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'new\n'},
                                          manifest={'revision': 2, 'commit': 'def456'}))
        rec = profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'old\n', '0200000000020000/game.tsv': b'added\n'},
                                                manifest={'revision': 1, 'commit': 'abc123'}))
        self.assertEqual(rec['revision'], 2)
        self.assertEqual(rec['commit'], 'def456')
        self.assertEqual(rec['written'], 1)

    def test_an_import_that_kept_profiles_does_not_claim_the_package_digest(self):
        # The layer is a merge of two packages after a kept import: it is not this package, so the receipt must not say it is
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'new\n'},
                                          manifest={'revision': 2, 'commit': 'def456'}))
        rec = profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'old\n', '0200000000020000/game.tsv': b'added\n'},
                                                manifest={'revision': 1, 'commit': 'abc123'}))
        self.assertEqual(rec['kept'], ['0100000000010000'])
        self.assertEqual(rec['sha256'], '')

    def test_a_package_without_a_manifest_replaces_the_layer_profiles(self):
        # A package the import cannot place (no manifest, no date) is not called older: the import keeps its old behaviour
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'new\n'}, manifest={'revision': 2}))
        profiles_layer.import_zip(package({'0100000000010000/game.tsv': b'old\n'}))
        self.assertEqual((profiles_layer.layer_dir() / '0100000000010000' / 'game.tsv').read_bytes(), b'old\n')


if __name__ == '__main__':
    unittest.main()
