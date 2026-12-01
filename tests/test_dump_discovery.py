"""Dump discovery accepts the supported extensions in any case, only on files."""
import struct
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from porter import dumps
from porter import pipeline
from porter.upstream import nsp


class DumpDiscovery(unittest.TestCase):
    BASE = 0x0100000000AAA000

    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix='nx2a_dump_discovery_')
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)

    def dump(self, folder, name, tid, extra=()):
        """A synthetic dump: the ticket that names its title, then `extra` ((entry name, bytes), ...) — the program NCA a port reads, or a content meta it never reads."""
        def fs(magic, rows):
            names, records, body, off = b'', b'', b'', 0
            for entry, payload in rows:
                records += struct.pack('<QQII', off, len(payload), len(names), 0) + (bytes(0x28) if magic == b'HFS0' else b'')
                names += entry.encode() + b'\0'
                body += payload
                off += len(payload)
            return struct.pack('<4sII4x', magic, len(rows), len(names)) + records + names + body
        rows = [(f'{tid:016x}{0:016x}.tik', bytes(16))] + [(entry, b'\xA5' * size) for entry, size in extra]
        if Path(name).suffix.lower() in ('.xci', '.xcz'):
            header = bytearray(0x200); header[0x100:0x104] = b'HEAD'; struct.pack_into('<Q', header, 0x130, 0x200)
            data = header + fs(b'HFS0', [('secure', fs(b'HFS0', rows))])
        else: data = fs(b'PFS0', rows)
        path = folder / name; path.write_bytes(data)
        return path

    def test_all_extensions_preserve_family_and_order_in_any_case(self):
        for ext in dumps.EXTS:
            for suffix in (ext, ext.upper(), ext[0].upper() + ext[1:]):
                with self.subTest(suffix=suffix), tempfile.TemporaryDirectory(dir=self.root) as folder:
                    folder = Path(folder)
                    # Create in reverse filename order: discovery sorts names, while the version remains the filename's value.
                    old = self.dump(folder, 'z-update [v65536].' + suffix, self.BASE + 0x800)
                    dlc = self.dump(folder, 'dlc [v0].' + suffix, self.BASE + 0x1001)
                    base = self.dump(folder, 'base.' + suffix, self.BASE)
                    new = self.dump(folder, 'a-update [v131072].' + suffix, self.BASE + 0x800)
                    app, fam = nsp.scan_nsps(folder, dumps.EXTS)
                    self.assertEqual(app, self.BASE)
                    self.assertEqual(fam, {'base': base, 'updates': [(131072, new), (65536, old)], 'dlc': [(self.BASE + 0x1001, 0, dlc)]})

    def test_selecting_one_dump_scans_only_it(self):
        base = self.dump(self.root, 'base.nsp', self.BASE)
        self.dump(self.root, 'update [v65536].nsp', self.BASE + 0x800)   # in the folder, but not selected
        app, fam = nsp.scan_nsps(self.root, dumps.EXTS, only=base)
        self.assertEqual(app, self.BASE)
        self.assertEqual(fam, {'base': base, 'updates': [], 'dlc': []})   # a merged dump carries everything; the other dumps are left out

    def test_selecting_a_non_dump_is_refused(self):
        self.dump(self.root, 'base.nsp', self.BASE)
        notes = self.root / 'notes.txt'; notes.write_text('x')
        with self.assertRaises(nsp.BuildError) as e:
            nsp.scan_nsps(self.root, dumps.EXTS, only=notes)
        self.assertIn('notes.txt', str(e.exception))

    def test_a_dump_cut_short_is_refused_with_what_is_missing(self):
        base = self.dump(self.root, 'base.nsp', self.BASE, [(f'{self.BASE:016x}{0x800:016x}.nca', 0x100)])
        base.write_bytes(base.read_bytes()[:-8])   # a copy or download that stopped 8 bytes short: its own table names data past the end
        # reading the folder still says what is there (the page shows the file, and refuses the port)
        _, fam = nsp.scan_nsps(self.root, dumps.EXTS)
        self.assertEqual(fam['base'], base)
        self.assertEqual(nsp.truncation(base), (f'{self.BASE:016x}{0x800:016x}.nca', 8))
        # the port refuses it, and the same words are what the app shows before one is started
        with self.assertRaises(nsp.BuildError) as e:
            nsp.check_dump(base)
        self.assertIn('base.nsp is truncated', str(e.exception))
        self.assertIn('8 bytes past the end', str(e.exception))
        self.assertEqual(nsp.broken_dump(base), str(e.exception))

    def test_a_dump_cut_short_in_the_content_meta_still_ports(self):
        # a port reads the NCAs' program, control and data; the content meta, the ticket and the certificate never reach it, so a download that stopped in those still ports
        base = self.dump(self.root, 'base.nsp', self.BASE, [(f'{self.BASE:016x}{0x2000:016x}.cnmt.nca', 0x100)])
        base.write_bytes(base.read_bytes()[:-8])
        self.assertEqual(len(nsp.breaks(base)), 1)   # the table does name bytes past the end...
        self.assertIsNone(nsp.truncation(base))      # ...but not of anything the port needs
        nsp.check_dump(base)                          # so it is not refused
        self.assertEqual(pipeline.inspect(base)['broken'], [])

    def test_a_dump_cut_short_in_its_ticket_still_ports(self):
        base = self.dump(self.root, 'base.nsp', self.BASE)
        base.write_bytes(base.read_bytes()[:-8])   # only the ticket at the end of the table: the title is read from its name, not its body
        self.assertIsNone(nsp.truncation(base))
        nsp.check_dump(base)

    def test_a_complete_dump_is_not_truncated(self):
        self.assertIsNone(nsp.truncation(self.dump(self.root, 'base.nsp', self.BASE)))
        self.assertEqual(pipeline.inspect(self.root / 'base.nsp')['broken'], [])

    def test_the_game_card_names_the_file_that_is_cut_short(self):
        base = self.dump(self.root, 'base.nsp', self.BASE, [(f'{self.BASE:016x}{0x800:016x}.nca', 0x100)])
        base.write_bytes(base.read_bytes()[:-8])
        info = pipeline.inspect(base)   # the app's card still shows what the folder holds...
        self.assertEqual(info['base'], 'base.nsp')
        self.assertEqual(info['updates'], [])
        self.assertEqual(info['broken'], [nsp.broken_dump(base)])   # ...and names what is missing, so the port is refused on the page

    def test_the_picked_file_stays_the_base_beside_a_later_sibling(self):
        picked = self.dump(self.root, 'base.nsp', self.BASE)
        self.dump(self.root, 'z copy.nsp', self.BASE)   # the same title under a name that sorts after the picked one
        _, fam = nsp.scan_nsps(self.root, dumps.EXTS, base=picked)
        self.assertEqual(fam['base'], picked)   # a second copy used to replace the picked file, and the build read the wrong one
        _, fam = nsp.scan_nsps(self.root, dumps.EXTS)   # with no pick, the last one still wins
        self.assertEqual(fam['base'].name, 'z copy.nsp')

    def test_directories_and_unrequested_extensions_are_ignored(self):
        base = self.dump(self.root, 'base.nsp', self.BASE)
        for name in ('folder.nsp', 'folder.XCI', 'folder.NsZ', 'folder.xcz'):
            (self.root / name).mkdir()
            self.dump(self.root / name, 'nested.nsp', self.BASE + 0x2000)
        self.dump(self.root, 'other.xci', self.BASE + 0x2000)
        self.dump(self.root, 'notes.txt', self.BASE + 0x2000)
        app, fam = nsp.scan_nsps(self.root, ('nsp',))
        self.assertEqual(app, self.BASE)
        self.assertEqual(fam, {'base': base, 'updates': [], 'dlc': []})


if __name__ == '__main__': unittest.main()
