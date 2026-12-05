import hashlib
import struct
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from porter import pipeline, toolchain, unencrypted  # noqa: E402
from porter.upstream import BuildError  # noqa: E402

try:
    from compression import zstd
except ImportError:
    from backports import zstd  # type: ignore


def _make_npdm(program_id: int) -> bytes:
    """Build a minimal valid 64-bit META/ACI0 main.npdm carrying program_id."""
    buf = bytearray(0x100)
    buf[0:4] = b"META"
    buf[0xC] = 1  # Is64BitInstruction
    struct.pack_into("<II", buf, 0x70, 0x80, 0x40)  # aci0 offset, size
    buf[0x80:0x84] = b"ACI0"
    struct.pack_into("<Q", buf, 0x90, program_id)
    return bytes(buf)


def _write_nup(path: Path, packages_spec: list[dict]):
    """Build a minimal valid NUP v1 container matching nxnative/scripts/pack_nup.py."""
    import pack_nup

    dirs = []       # list of [name_bytes, child_dir_indices, child_file_indices]
    files = []      # list of (name_bytes, raw_size, sha256, comp_bytes, codec)
    pkg_specs = []  # list of (tid, root, exefs, romfs, ver, kind, flags, meta_bytes)

    def add_dir(parent: int | None, name: str) -> int:
        idx = len(dirs)
        dirs.append([name.encode("utf-8"), [], []])
        if parent is not None:
            dirs[parent][1].append(idx)
        return idx

    def add_file(parent: int, name: str, raw: bytes, compress: bool = False):
        idx = len(files)
        comp_bytes = zstd.compress(raw) if (compress and raw) else raw
        sha = hashlib.sha256(raw).digest()
        files.append((name.encode("utf-8"), len(raw), sha, comp_bytes, 1 if (compress and raw) else 0))
        dirs[parent][2].append(idx)

    for ps in packages_spec:
        root_idx = add_dir(None, ps.get("root_name", "pkg"))
        exefs_idx = pack_nup.NO_DIR
        romfs_idx = pack_nup.NO_DIR
        if ps.get("exefs"):
            exefs_idx = add_dir(root_idx, "exefs")
            for fn, raw in ps["exefs"].items():
                add_file(exefs_idx, fn, raw, compress=ps.get("compress", False))
        if ps.get("romfs"):
            romfs_idx = add_dir(root_idx, "romfs")
            sub_cache: dict[tuple[int, str], int] = {}
            for rel, raw in ps["romfs"].items():
                parts = rel.split("/")
                cur = romfs_idx
                for dname in parts[:-1]:
                    if (cur, dname) not in sub_cache:
                        sub_cache[(cur, dname)] = add_dir(cur, dname)
                    cur = sub_cache[(cur, dname)]
                add_file(cur, parts[-1], raw, compress=ps.get("compress", False))
        mblob = bytearray()
        for tag, val in ps.get("meta", []):
            mblob.extend(pack_nup.TLV.pack(tag, 0, len(val)))
            mblob.extend(val)
        pkg_specs.append((
            ps["title_id"], root_idx, exefs_idx, romfs_idx,
            ps.get("version", 0), ps.get("kind", pack_nup.BASE), ps.get("flags", 0), bytes(mblob),
        ))

    ndirs = len(dirs)
    nfiles = len(files)
    names = bytearray()

    def intern(b: bytes) -> tuple[int, int]:
        off = len(names)
        names.extend(b)
        return off, len(b)

    slots = []
    dir_bytes = bytearray()
    for dname, cdirs, cfiles in dirs:
        noff, nlen = intern(dname)
        first = len(slots)
        slots.extend(cdirs)
        slots.extend(ndirs + fi for fi in cfiles)
        dir_bytes.extend(pack_nup.DIR.pack(noff, nlen, first, len(cdirs) + len(cfiles), 0))

    file_meta = []
    for fname, rsz, sha, cbytes, codec in files:
        noff, nlen = intern(fname)
        file_meta.append((noff, nlen, rsz, sha, cbytes, codec))

    # Layout: SUPER (0x80) | TOC | padding to 16B | blob (16B-aligned file extents + meta blocks)
    toc_off = pack_nup.SUPER.size
    need = pack_nup.TOC.size + len(pkg_specs) * pack_nup.PKG.size + ndirs * pack_nup.DIR.size + nfiles * pack_nup.FILE.size
    pool_off = need + len(slots) * 4
    toc_size = pool_off + len(names)
    blob_off = (toc_off + toc_size + 15) & ~15

    blob = bytearray()
    file_bytes = bytearray()
    for noff, nlen, rsz, sha, cbytes, codec in file_meta:
        if rsz:
            while (blob_off + len(blob)) % 16:
                blob.append(0)
            eoff = blob_off + len(blob)
            blob.extend(cbytes)
            esz = len(cbytes)
        else:
            eoff, esz = 0, 0
        file_bytes.extend(pack_nup.FILE.pack(noff, nlen, rsz, eoff, esz, sha, codec, 0, 0))

    pkg_bytes = bytearray()
    for tid, r, ex, rm, ver, kind, flags, mblob in pkg_specs:
        if mblob:
            moff = blob_off + len(blob)
            blob.extend(mblob)
            msize = len(mblob)
        else:
            moff, msize = 0, 0
        pkg_bytes.extend(pack_nup.PKG.pack(tid, r, ex, rm, ver, kind, flags, 0, 0, moff, msize))

    slot_bytes = struct.pack(f"<{len(slots)}I", *slots) if slots else b""
    toc_hdr = pack_nup.TOC.pack(b"TOC\x01", len(pkg_specs), ndirs, nfiles, pool_off, len(names), 0)
    toc_full = toc_hdr + bytes(pkg_bytes) + bytes(dir_bytes) + bytes(file_bytes) + slot_bytes + bytes(names)
    assert len(toc_full) == toc_size
    toc_sha = hashlib.sha256(toc_full).digest()
    pad = b"\x00" * (blob_off - (toc_off + toc_size))
    fsize = blob_off + len(blob)
    super_hdr = pack_nup.SUPER.pack(
        b"NUP\x01", pack_nup.SUPER.size, 0, toc_off, toc_size, toc_sha,
        blob_off, fsize, len(pkg_specs), 0, b"\x00" * 16, b"\x00" * 32,
    )
    path.write_bytes(super_hdr + toc_full + pad + bytes(blob))


class TestNupAndFolderIngestion(unittest.TestCase):
    def test_flat_folder_dump_inspect_and_extract_no_keys(self):
        tid = 0x0400123456780000
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            dump = td / "game_dump"
            (dump / "exefs").mkdir(parents=True)
            (dump / "romfs" / "sub").mkdir(parents=True)
            (dump / "exefs" / "main.npdm").write_bytes(_make_npdm(tid))
            (dump / "exefs" / "main").write_bytes(b"NSO0_FAKE_MAIN")
            (dump / "romfs" / "sub" / "hello.txt").write_bytes(b"world")

            self.assertEqual(unencrypted.detect(dump), ("dump", dump))
            info = pipeline.inspect(dump, keys=None)
            self.assertEqual(info["title_id"], f"{tid:016X}")
            self.assertEqual(info["versions"], ["v0"])
            self.assertEqual(info["pack"], "v0")
            self.assertEqual(info["source_kind"], "dump")
            self.assertFalse(info["needs_keys"])

            work = td / "work"
            vdir, aoc = unencrypted.extract_version("dump", dump, work, "v0")
            self.assertIsNone(aoc)
            self.assertEqual((vdir / "ExeFS" / "main").read_bytes(), b"NSO0_FAKE_MAIN")
            self.assertEqual((vdir / "RomFS" / "sub" / "hello.txt").read_bytes(), b"world")

    def test_structured_folder_dump_updates_and_dlc(self):
        tid = 0x0400AAAA00000000
        dlc_tid = tid + 0x1001
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            dump = td / "struct_dump"
            (dump / "base" / "exefs").mkdir(parents=True)
            (dump / "base" / "romfs").mkdir(parents=True)
            (dump / "base" / "exefs" / "main.npdm").write_bytes(_make_npdm(tid))
            (dump / "base" / "exefs" / "main").write_bytes(b"V0")
            (dump / "base" / "romfs" / "base.bin").write_bytes(b"B0")

            (dump / "updates" / "65536" / "exefs").mkdir(parents=True)
            (dump / "updates" / "65536" / "romfs").mkdir(parents=True)
            (dump / "updates" / "65536" / "exefs" / "main.npdm").write_bytes(_make_npdm(tid))
            (dump / "updates" / "65536" / "exefs" / "main").write_bytes(b"V1")
            (dump / "updates" / "65536" / "romfs" / "upd.bin").write_bytes(b"U1")

            (dump / "dlc" / f"{dlc_tid:016X}" / "0" / "romfs").mkdir(parents=True)
            (dump / "dlc" / f"{dlc_tid:016X}" / "0" / "romfs" / "dlc.bin").write_bytes(b"D1")

            info = pipeline.inspect(dump, keys=None)
            self.assertEqual(info["versions"], ["v0", "v65536"])
            self.assertEqual(info["pack"], "v65536")
            self.assertEqual(len(info["dlc"]), 1)

            work = td / "work"
            vdir, aoc = unencrypted.extract_version("dump", dump, work, "v65536")
            self.assertEqual((vdir / "ExeFS" / "main").read_bytes(), b"V1")
            self.assertEqual((vdir / "RomFS" / "upd.bin").read_bytes(), b"U1")
            self.assertIsNotNone(aoc)
            self.assertEqual((aoc / "1" / "dlc.bin").read_bytes(), b"D1")

    def test_nup_container_inspect_extract_and_corrupt_rejection(self):
        tid = 0x0400BBBB11110000
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            nup_path = td / "sample.nup"
            _write_nup(
                nup_path,
                [
                    {
                        "title_id": tid,
                        "version": 0,
                        "compress": True,
                        "exefs": {
                            "main.npdm": _make_npdm(tid),
                            "main": b"MAIN_ZSTD_PAYLOAD" * 32,
                        },
                        "romfs": {
                            "data/level.bin": b"LEVEL_DATA" * 64,
                        },
                    }
                ],
            )
            self.assertEqual(unencrypted.detect(nup_path), ("nup", nup_path))
            self.assertEqual(unencrypted.detect(td), ("nup", nup_path))

            info = pipeline.inspect(nup_path, keys=None)
            self.assertEqual(info["title_id"], f"{tid:016X}")
            self.assertEqual(info["source_kind"], "nup")
            self.assertFalse(info["needs_keys"])
            self.assertEqual(info["versions"], ["v0"])

            work = td / "work"
            vdir, aoc = unencrypted.extract_version("nup", nup_path, work, "v0")
            self.assertIsNone(aoc)
            self.assertEqual((vdir / "ExeFS" / "main").read_bytes(), b"MAIN_ZSTD_PAYLOAD" * 32)
            self.assertEqual((vdir / "RomFS" / "data" / "level.bin").read_bytes(), b"LEVEL_DATA" * 64)

            # Corrupt a byte in the payload area -> SHA-256 verification must raise BuildError
            raw = bytearray(nup_path.read_bytes())
            raw[0x85] ^= 0xFF
            bad_nup = td / "corrupt.nup"
            bad_nup.write_bytes(bytes(raw))
            with self.assertRaises(BuildError):
                unencrypted.extract_version("nup", bad_nup, td / "work_bad", "v0")

    def test_toolchain_require_allows_missing_keys_when_unencrypted(self):
        # Even with keys=None, need_keys=False must not complain about prod.keys
        try:
            toolchain.require(cfg={}, keys=None, adb=False, need_keys=False)
        except toolchain.ToolError as e:
            self.assertNotIn("prod.keys", str(e))

    def test_nup_survey_builds_manifest_without_nx_extract(self):
        import os
        from porter.paths import NXNATIVE

        tid = 0x040074A01BF12000
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            nup_path = td / "dk_bananza.nup"
            _write_nup(
                nup_path,
                [
                    {
                        "title_id": tid,
                        "version": 0,
                        "compress": True,
                        "exefs": {
                            "main.npdm": _make_npdm(tid),
                            "main": b"NOT_AN_NSO_STUB",
                        },
                        "romfs": {
                            "Shader/world.bnsh": b"BNSH" + b"\x00" * 60,
                            "Data/pack.szs": b"Yaz0" + b"\x11" * 40,
                        },
                    }
                ],
            )
            work = td / "work"
            facts = unencrypted.survey(
                "nup", nup_path, tid, NXNATIVE, sys.executable, dict(os.environ), work_root=work, say=lambda *_: None
            )
            self.assertEqual(facts["version"], "v0")
            self.assertEqual(facts["F"]["program"], tid)
            self.assertEqual(facts["F"]["romfs"]["n"], 2)
            self.assertEqual(facts["F"]["romfs"]["mags"]["BNSH"], 1)
            self.assertEqual(facts["F"]["romfs"]["mags"]["Yaz0"], 1)
            manifest = work / f"{tid:016X}_survey" / "extract" / "romfs_manifest.tsv"
            self.assertTrue(manifest.is_file())
            self.assertTrue((work / f"{tid:016X}_survey" / "survey.md").is_file())


if __name__ == "__main__":
    unittest.main()
