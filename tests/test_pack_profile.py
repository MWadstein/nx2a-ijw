"""Embedded profiles in data packages: candidate order (in-package first; dm/games no longer participates) and write-back after a successful rebuild.

Pure logic from porter.runtime_update only (candidate generation, embedding write-back, skipping on fingerprint fallback),
without running a real compilation."""
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


class PackProfileTest(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix='nx2a-pack-profile-'))
        self.pack = self.tmp / 'Game-data'
        self.tid = '01001300232F4000'
        self._env = {}
        for key, value in (('NX2A_WORK', str(self.tmp / 'work')),
                           ('NX2A_HOME', str(self.tmp / 'home'))):
            self._env[key] = os.environ.get(key)
            os.environ[key] = value

    def tearDown(self):
        for key, value in self._env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value

    def test_candidates_put_the_pack_first_and_drop_dm_games(self):
        from porter.runtime_update import profile_candidates
        cands = list(profile_candidates(self.pack, self.tid))
        # In-package first.
        self.assertEqual(cands[0], self.pack / 'profile' / self.tid)
        # The three workspace copies come last.
        build = self.tmp / 'work' / f'{self.tid}_build'
        self.assertEqual(cands[1:4], [build / name / self.tid
                                      for name in ('profile-mem', 'profile-derived', 'profile')])
        # Import-layer fallback.
        self.assertEqual(str(cands[4]), str(os.environ['NX2A_HOME'] and
                                            Path(os.environ['NX2A_HOME']) / 'profiles' / self.tid))
        # dm/games no longer participates.
        self.assertTrue(all('dm' not in c.parts and 'games' not in c.parts for c in cands))

    def test_embed_copies_the_whole_profile_directory(self):
        from porter.runtime_update import embed_profile
        used = self.tmp / 'used' / self.tid
        used.mkdir(parents=True)
        (used / 'game.tsv').write_text('game rows', encoding='utf-8')
        (used / 'android.tsv').write_text('android rows', encoding='utf-8')
        (used / 'shader_map.tsv').write_text('shader map rows', encoding='utf-8')
        self.assertTrue(embed_profile(self.pack, self.tid, used))
        target = self.pack / 'profile' / self.tid
        self.assertEqual((target / 'game.tsv').read_text(encoding='utf-8'), 'game rows')
        self.assertEqual((target / 'android.tsv').read_text(encoding='utf-8'), 'android rows')
        # The profile's other data tables (mappings, etc.) are included in the package too—the fingerprint covers the whole directory, so a missing file would cause a rebuild to misdetect drift.
        self.assertEqual((target / 'shader_map.tsv').read_text(encoding='utf-8'), 'shader map rows')
        # Copy semantics: the source workspace profile stays in place (it is not moved).
        self.assertTrue((used / 'game.tsv').is_file())
        self.assertTrue((used / 'android.tsv').is_file())
        self.assertTrue((used / 'shader_map.tsv').is_file())

    def test_embed_is_a_noop_when_the_profile_is_already_the_packs(self):
        from porter.runtime_update import embed_profile
        same = self.pack / 'profile' / self.tid
        same.mkdir(parents=True)
        (same / 'game.tsv').write_text('original', encoding='utf-8')
        self.assertFalse(embed_profile(self.pack, self.tid, same))
        self.assertEqual((same / 'game.tsv').read_text(encoding='utf-8'), 'original')

    def test_embed_failure_is_reported_not_raised(self):
        from porter.runtime_update import embed_profile
        used = self.tmp / 'used2' / self.tid
        used.mkdir(parents=True)
        (used / 'game.tsv').write_text('x', encoding='utf-8')
        # pack/profile is already occupied by a file with the same name: both mkdir and writes will fail.
        self.pack.mkdir(parents=True)
        (self.pack / 'profile').write_text('blocked', encoding='utf-8')
        self.assertFalse(embed_profile(self.pack, self.tid, used))

    def test_an_unreadable_pack_copy_falls_through_to_the_next_candidate(self):
        from porter import runtime_update as ru
        pack_copy = self.pack / 'profile' / self.tid
        pack_copy.mkdir(parents=True)
        (pack_copy / 'game.tsv').write_text('broken', encoding='utf-8')
        layer = Path(os.environ['NX2A_HOME']) / 'profiles' / self.tid
        layer.mkdir(parents=True)
        # Order: in-package (unreadable → None), three workspace copies (missing → None), import layer (readable → fingerprint).
        fingerprints = [None, None, None, None, 'abc123']
        with patch.object(ru, 'profile_fingerprint', side_effect=fingerprints):
            candidate, fingerprint, found = ru.find_profile(self.pack, self.tid, expected='abc123')
        self.assertEqual(candidate, layer)
        self.assertEqual(fingerprint, 'abc123')
        self.assertTrue(found)

    def test_the_drift_path_uses_the_imported_profile_the_re_port_would_use(self):
        """When the profile drifts, rebuild from the import layer's copy: full re-porting uses it too (it copies the imported profile into dm/games).

        The in-package copy is a snapshot from the previous rebuild and may be stale: if the profile changes but the in-package copy does not,
        the rebuilt runtime will lack that change (OCTOPATH TRAVELER II's regional-limit game_args is in game.tsv;
        without it, the game requests a 62 GB engine region during nninitStartup, which the phone's alias region cannot provide)."""
        from porter import runtime_update as ru
        pack_copy = self.pack / 'profile' / self.tid
        pack_copy.mkdir(parents=True)
        (pack_copy / 'game.tsv').write_text('stale', encoding='utf-8')
        layer = Path(os.environ['NX2A_HOME']) / 'profiles' / self.tid
        layer.mkdir(parents=True)
        # Readable profiles exist in the package, all three workspace locations, and the import layer; none matches the fingerprint recorded in the package.
        def fingerprint(directory):
            if Path(directory) == layer: return 'layer'
            if Path(directory) == pack_copy: return 'pack'
            return 'workspace'
        with patch.object(ru, 'profile_fingerprint', side_effect=fingerprint):
            candidate, fingerprint_found, found = ru.find_profile(self.pack, self.tid, expected='other',
                                                                   allow_drift=True)
        self.assertEqual(candidate, layer)
        self.assertEqual(fingerprint_found, 'layer')
        self.assertTrue(found)

    def test_the_drift_path_falls_back_to_the_first_candidate_without_an_imported_profile(self):
        from porter import runtime_update as ru
        pack_copy = self.pack / 'profile' / self.tid
        pack_copy.mkdir(parents=True)
        (pack_copy / 'game.tsv').write_text('stale', encoding='utf-8')
        layer = Path(os.environ['NX2A_HOME']) / 'profiles' / self.tid
        # The import layer does not have this profile (the player has not imported it): the in-package copy is now the only one available.
        def fingerprint(directory):
            if Path(directory) == layer: return None
            if Path(directory) == pack_copy: return 'pack'
            return 'workspace'
        with patch.object(ru, 'profile_fingerprint', side_effect=fingerprint):
            candidate, fingerprint_found, found = ru.find_profile(self.pack, self.tid, expected='other',
                                                                   allow_drift=True)
        self.assertEqual(candidate, pack_copy)
        self.assertEqual(fingerprint_found, 'pack')
        self.assertTrue(found)


if __name__ == '__main__':
    unittest.main()
