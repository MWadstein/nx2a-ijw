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




def _make_romfs(files_map: dict[str, bytes]) -> bytes:
    """Build a minimal valid Switch RomFS image from {rel_path: data_bytes}."""
    SENTINEL = 0xFFFFFFFF

    # Build directory tree
    # node = {'name': str, 'parent': int, 'children_dirs': [int], 'children_files': [int]}
    dirs = [{"name": "", "parent": 0, "cdirs": [], "cfiles": []}]
    dir_lookup = {"": 0}
    files = []  # {'name': str, 'parent': int, 'data': bytes}

    for rel, data in sorted(files_map.items()):
        parts = rel.split("/")
        cur = 0
        acc = ""
        for dname in parts[:-1]:
            acc = f"{acc}/{dname}" if acc else dname
            if acc not in dir_lookup:
                idx = len(dirs)
                dir_lookup[acc] = idx
                dirs.append({"name": dname, "parent": cur, "cdirs": [], "cfiles": []})
                dirs[cur]["cdirs"].append(idx)
            cur = dir_lookup[acc]
        fidx = len(files)
        files.append({"name": parts[-1], "parent": cur, "data": data})
        dirs[cur]["cfiles"].append(fidx)

    # Compute directory offsets
    dir_offs = []
    cur_off = 0
    for d in dirs:
        dir_offs.append(cur_off)
        nb = d["name"].encode("utf-8")
        cur_off += 24 + ((len(nb) + 3) & ~3)

    # Compute file offsets and data offsets
    file_offs = []
    cur_foff = 0
    data_buf = bytearray()
    file_data_offs = []
    for fi in files:
        file_offs.append(cur_foff)
        nb = fi["name"].encode("utf-8")
        cur_foff += 32 + ((len(nb) + 3) & ~3)
        while len(data_buf) % 16:
            data_buf.append(0)
        file_data_offs.append(len(data_buf))
        data_buf.extend(fi["data"])

    dir_meta = bytearray()
    for i, d in enumerate(dirs):
        p_idx = d["parent"]
        sibs = dirs[p_idx]["cdirs"]
        if i == 0:
            sib_off = SENTINEL
        else:
            pos = sibs.index(i)
            sib_off = dir_offs[sibs[pos + 1]] if pos + 1 < len(sibs) else SENTINEL
        cdir_off = dir_offs[d["cdirs"][0]] if d["cdirs"] else SENTINEL
        cfile_off = file_offs[d["cfiles"][0]] if d["cfiles"] else SENTINEL
        nb = d["name"].encode("utf-8")
        dir_meta.extend(struct.pack("<IIIIII", dir_offs[p_idx], sib_off, cdir_off, cfile_off, SENTINEL, len(nb)))
        dir_meta.extend(nb)
        while len(dir_meta) % 4:
            dir_meta.append(0)

    file_meta = bytearray()
    for i, fi in enumerate(files):
        p_idx = fi["parent"]
        sibs = dirs[p_idx]["cfiles"]
        pos = sibs.index(i)
        sib_off = file_offs[sibs[pos + 1]] if pos + 1 < len(sibs) else SENTINEL
        nb = fi["name"].encode("utf-8")
        file_meta.extend(struct.pack("<IIQQII", dir_offs[p_idx], sib_off, file_data_offs[i], len(fi["data"]), SENTINEL, len(nb)))
        file_meta.extend(nb)
        while len(file_meta) % 4:
            file_meta.append(0)

    dir_hash = struct.pack("<I", SENTINEL)
    file_hash = struct.pack("<I", SENTINEL)
    hdr_sz = 0x50
    dh_off = hdr_sz
    dm_off = dh_off + len(dir_hash)
    fh_off = dm_off + len(dir_meta)
    fm_off = fh_off + len(file_hash)
    data_off = (fm_off + len(file_meta) + 15) & ~15
    pad = b"\x00" * (data_off - (fm_off + len(file_meta)))
    hdr = struct.pack(
        "<10Q",
        hdr_sz, dh_off, len(dir_hash), dm_off, len(dir_meta),
        fh_off, len(file_hash), fm_off, len(file_meta), data_off,
    )
    return hdr + dir_hash + bytes(dir_meta) + file_hash + bytes(file_meta) + pad + bytes(data_buf)


def _write_plaintext_nca_dlc_nsp(path: Path, dlc_tid: int, romfs_files: dict[str, bytes]):
    """Build a minimal Switch 2 unencrypted plaintext NCA3 DLC .nsp (PFS0 -> NCA3 -> IVFC -> RomFS)."""
    romfs = _make_romfs(romfs_files)
    # Section 0 starts at block 6 (offset 0xC00); put RomFS at IVFC level 5 offset 0x200 inside section 0
    sec0_start_block = 6
    lvl5_off = 0x200
    sec0_payload = b"\x00" * lvl5_off + romfs
    pad_sec = (-len(sec0_payload)) & 0x1FF
    sec0_payload += b"\x00" * pad_sec
    sec0_end_block = sec0_start_block + (len(sec0_payload) // 0x200)

    nca_hdr = bytearray(0xC00)
    nca_hdr[0x200:0x204] = b"NCA3"
    nca_hdr[0x205] = 4  # PublicData / Data
    struct.pack_into("<Q", nca_hdr, 0x208, 0xC00 + len(sec0_payload))
    struct.pack_into("<Q", nca_hdr, 0x210, dlc_tid)
    struct.pack_into("<II", nca_hdr, 0x240, sec0_start_block, sec0_end_block)

    # FsHeader 0 at 0x400: version=2, fsType=0 (RomFS), hashType=3 (IVFC), cryptType=1 (None)
    struct.pack_into("<HBBB", nca_hdr, 0x400, 2, 0, 3, 1)
    nca_hdr[0x408:0x40C] = b"IVFC"
    struct.pack_into("<III", nca_hdr, 0x40C, 0x20000, 0x20, 7)
    # Level 5 (index 5) at 0x400 + 0x20 + 5*24
    struct.pack_into("<QQI", nca_hdr, 0x420 + 5 * 24, lvl5_off, len(romfs), 14)

    nca = bytes(nca_hdr) + sec0_payload
    nca_name = b"a0ac79471a25f423972ce95300fc0e31.nca\x00"
    strtab = nca_name + b"\x00" * ((-len(nca_name)) & 0xF)
    pfs0_hdr = struct.pack("<4sIII", b"PFS0", 1, len(strtab), 0)
    pfs0_ent = struct.pack("<QQII", 0, len(nca), 0, 0)
    path.write_bytes(pfs0_hdr + pfs0_ent + strtab + nca)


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



    def test_switch2_nup_discovers_and_extracts_subfolder_plaintext_dlc_nsp(self):
        tid = 0x040074A01BF12000
        dlc_tid = tid + 0x1001
        other_dlc_tid = 0x0400999988881001
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            game_dir = td / "Donkey Kong Bananza"
            dlc_dir = game_dir / "DLC"
            dlc_dir.mkdir(parents=True)
            nup_path = game_dir / "Donky Kong Bananza.nup"
            _write_nup(
                nup_path,
                [
                    {
                        "title_id": tid,
                        "version": 0,
                        "exefs": {
                            "main.npdm": _make_npdm(tid),
                            "main": b"DK_MAIN_STUB",
                        },
                        "romfs": {"base.bin": b"BASE"},
                    }
                ],
            )
            dlc_nsp = dlc_dir / f"Game DLC [{dlc_tid:016X}].nsp"
            _write_plaintext_nca_dlc_nsp(
                dlc_nsp,
                dlc_tid,
                {
                    "EmeraldRush/level.bin": b"EMERALD_DATA",
                    "manifest.txt": b"dlc-ok",
                },
            )
            # Unrelated game's DLC in the same subfolder must be ignored
            _write_plaintext_nca_dlc_nsp(
                dlc_dir / f"Other Game DLC [{other_dlc_tid:016X}].nsp",
                other_dlc_tid,
                {"other.bin": b"NOPE"},
            )

            info = pipeline.inspect(nup_path, keys=None)
            self.assertEqual(info["title_id"], f"{tid:016X}")
            self.assertEqual(info["source_kind"], "nup")
            self.assertFalse(info["needs_keys"])
            self.assertEqual(len(info["dlc"]), 1)
            self.assertEqual(info["dlc"][0]["title_id"], f"{dlc_tid:016X}")
            self.assertEqual(info["dlc"][0]["file"], dlc_nsp.name)
            self.assertEqual(info["dlc"][0]["folder"], "DLC")

            meta = unencrypted.scan_source("nup", nup_path, keys=None)
            self.assertEqual(len(meta["external_dlc"]), 1)
            self.assertEqual(meta["external_dlc"][0]["source"], "plaintext_nsp")
            self.assertEqual(meta["external_dlc"][0]["idx"], 1)

            work = td / "work"
            vdir, aoc = unencrypted.extract_version(
                "nup", nup_path, work, "v0", external_dlc=meta["external_dlc"], say=lambda *_: None,
            )
            self.assertEqual((vdir / "RomFS" / "base.bin").read_bytes(), b"BASE")
            self.assertIsNotNone(aoc)
            self.assertEqual((aoc / "1" / "EmeraldRush" / "level.bin").read_bytes(), b"EMERALD_DATA")
            self.assertEqual((aoc / "1" / "manifest.txt").read_bytes(), b"dlc-ok")

    def test_switch2_nup_discovers_untagged_plaintext_dlc_nsp_and_folder_detect(self):
        tid = 0x040074A01BF12000
        dlc_tid = tid + 0x1002
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            nup_path = td / "bananza.nup"
            _write_nup(
                nup_path,
                [
                    {
                        "title_id": tid,
                        "version": 0,
                        "exefs": {"main.npdm": _make_npdm(tid), "main": b"MAIN"},
                        "romfs": {"a.bin": b"A"},
                    }
                ],
            )
            # No [title_id] tag in filename, sitting directly next to the .nup
            dlc_nsp = td / "untagged_dlc.nsp"
            _write_plaintext_nca_dlc_nsp(dlc_nsp, dlc_tid, {"pack/item.bin": b"ITEM2"})

            # Folder-level detect must still pick the .nup when only DLC .nsp sits beside it
            self.assertEqual(unencrypted.detect(td), ("nup", nup_path))
            info = pipeline.inspect(td, keys=None)
            self.assertEqual(len(info["dlc"]), 1)
            self.assertEqual(info["dlc"][0]["title_id"], f"{dlc_tid:016X}")
            self.assertEqual(info["dlc"][0]["folder"], "")

    def test_switch2_nup_discovers_sibling_nup_dlc_and_update(self):
        import pack_nup

        tid = 0x0400555511110000
        dlc_tid = tid + 0x1001
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            base_nup = td / "game.nup"
            _write_nup(
                base_nup,
                [
                    {
                        "title_id": tid,
                        "version": 0,
                        "exefs": {"main.npdm": _make_npdm(tid), "main": b"V0"},
                        "romfs": {"ver.txt": b"0"},
                    }
                ],
            )
            (td / "Updates").mkdir()
            upd_nup = td / "Updates" / "update_v65536.nup"
            _write_nup(
                upd_nup,
                [
                    {
                        "title_id": tid | 0x800,
                        "version": 65536,
                        "kind": pack_nup.UPDATE,
                        "flags": pack_nup.STANDALONE,
                        "exefs": {"main.npdm": _make_npdm(tid), "main": b"V1"},
                        "romfs": {"ver.txt": b"1"},
                    }
                ],
            )
            (td / "DLC").mkdir()
            dlc_nup = td / "DLC" / "addon.nup"
            _write_nup(
                dlc_nup,
                [
                    {
                        "title_id": dlc_tid,
                        "version": 0,
                        "kind": pack_nup.ADDON,
                        "romfs": {"extra.bin": b"EXTRA"},
                    }
                ],
            )

            info = pipeline.inspect(base_nup, keys=None)
            self.assertEqual(info["versions"], ["v0", "v65536"])
            self.assertEqual(info["pack"], "v65536")
            self.assertEqual(len(info["updates"]), 1)
            self.assertEqual(info["updates"][0]["folder"], "Updates")
            self.assertEqual(len(info["dlc"]), 1)
            self.assertEqual(info["dlc"][0]["folder"], "DLC")

            meta = unencrypted.scan_source("nup", base_nup, keys=None)
            work = td / "work"
            vdir, aoc = unencrypted.extract_version(
                "nup", base_nup, work, "v65536",
                external_dlc=meta["external_dlc"],
                external_updates=meta["external_updates"],
                say=lambda *_: None,
            )
            self.assertEqual((vdir / "ExeFS" / "main").read_bytes(), b"V1")
            self.assertEqual((vdir / "RomFS" / "ver.txt").read_bytes(), b"1")
            self.assertIsNotNone(aoc)
            self.assertEqual((aoc / "1" / "extra.bin").read_bytes(), b"EXTRA")


if __name__ == "__main__":
    unittest.main()
