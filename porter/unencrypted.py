"""Unencrypted game ingestion for porter: .nup containers and loose folder dumps.

Supports Switch 1 and Switch 2 unencrypted sources without requiring prod.keys:
  - Single-file .nup containers (https://github.com/a55uka/nup v1, parsed via
    nxnative/scripts/pack_nup.py with per-file SHA-256 verification), plus sibling
    DLC / update files next to the .nup or in subfolders (plaintext Switch 2
    NCA3 .nsp, sibling .nup, loose dlc/ folder, or encrypted .nsp/.xci/.nsz/.xcz).
  - Loose folder dumps:
      * flat: exefs/main.npdm + optional romfs/
      * structured: base/exefs/ (+ base/romfs/), updates/<ver>/exefs/ (+ romfs/),
        and optional dlc/<hex_tid>/<n>/romfs/
"""
import os
import shutil
import struct
import sys
from pathlib import Path

from porter import dumps, profiles
from porter.paths import DM, NXNATIVE
from porter.upstream import BuildError, PROG, nacp, nsp, profile_guess

for _p in (NXNATIVE / 'scripts', DM / 'tools'):
    if str(_p) not in sys.path:
        sys.path.insert(0, str(_p))

import npdm as _npdm  # noqa: E402
import pack_nup  # noqa: E402

_SENTINEL = 0xFFFFFFFF
_COPY_CHUNK = 4 << 20
_SKIP_SCAN_DIRS = frozenset({
    'base', 'exefs', 'romfs', 'updates', 'dlc', 'aoc', 'extract', 'sysdata',
    'logs', 'tmp', 'android', 'shader',
})


def _has_exefs(d: Path) -> bool:
    return (d / 'exefs' / 'main.npdm').is_file() or (d / 'ExeFS' / 'main.npdm').is_file()


def _exefs_dir(d: Path) -> Path:
    return d / 'exefs' if (d / 'exefs' / 'main.npdm').is_file() else d / 'ExeFS'


def _romfs_dir(d: Path) -> Path | None:
    for name in ('romfs', 'RomFS'):
        p = d / name
        if p.is_dir():
            return p
    return None


def _dump_updates(root: Path) -> dict[int, Path]:
    out = {}
    udir = root / 'updates'
    if not udir.is_dir():
        return out
    for child in sorted(udir.iterdir()):
        if child.is_dir() and child.name.isdigit() and _has_exefs(child):
            out[int(child.name)] = child
    return out


def _dump_dlc(root: Path) -> dict[int, Path]:
    out = {}
    ddir = root / 'dlc'
    if not ddir.is_dir():
        return out
    for tid_dir in sorted(ddir.iterdir()):
        if not tid_dir.is_dir():
            continue
        try:
            tid = int(tid_dir.name, 16)
        except ValueError:
            continue
        rom = _romfs_dir(tid_dir)
        if rom is None:
            for sub in sorted(tid_dir.iterdir()):
                if sub.is_dir() and (r := _romfs_dir(sub)) is not None:
                    rom = r
                    break
        if rom is not None:
            out[tid] = rom
    return out


# ---- Plaintext NCA3 (Switch 2 unencrypted .nsp) helpers ----

def _pfs0_entries(f) -> tuple[int, list[tuple[str, int, int]]] | None:
    """Parse a PFS0 header and return (data_base, [(name, offset, size), ...]) or None."""
    f.seek(0)
    hdr = f.read(16)
    if len(hdr) < 16 or hdr[:4] != b'PFS0':
        return None
    count, strtab_sz, _ = struct.unpack_from('<III', hdr, 4)
    if count <= 0 or count > 4096 or strtab_sz > (16 << 20):
        return None
    ent_bytes = f.read(count * 24)
    if len(ent_bytes) < count * 24:
        return None
    strtab = f.read(strtab_sz)
    if len(strtab) < strtab_sz:
        return None
    data_base = 16 + count * 24 + strtab_sz
    out = []
    for i in range(count):
        off, sz, soff, _ = struct.unpack_from('<QQII', ent_bytes, i * 24)
        if soff >= len(strtab):
            continue
        end = strtab.find(b'\x00', soff)
        name_b = strtab[soff:] if end < 0 else strtab[soff:end]
        out.append((name_b.decode('utf-8', errors='replace'), off, sz))
    return data_base, out


def _plaintext_nca_titles(path: Path) -> list[int]:
    """Read title IDs from plaintext NCA3/NCA2 entries inside a PFS0 (.nsp), without prod.keys."""
    try:
        with open(path, 'rb') as f:
            parsed = _pfs0_entries(f)
            if parsed is None:
                return []
            data_base, entries = parsed
            tids = []
            for name, off, sz in entries:
                if not name.lower().endswith('.nca') or sz < 0x400:
                    continue
                f.seek(data_base + off + 0x200)
                hdr = f.read(0x20)
                if len(hdr) == 0x20 and hdr[:4] in (b'NCA3', b'NCA2'):
                    tid = struct.unpack_from('<Q', hdr, 0x10)[0]
                    if tid:
                        tids.append(tid)
            return sorted(set(tids))
    except OSError:
        return []


def _plaintext_nca_romfs_info(f, nca_off: int, nca_size: int) -> tuple[int, int, int] | None:
    """Return (title_id, romfs_file_offset, romfs_size) if the NCA at nca_off has an unencrypted IVFC RomFS."""
    if nca_size < 0xC00:
        return None
    f.seek(nca_off + 0x200)
    hdr = f.read(0x200)
    if len(hdr) < 0x200 or hdr[:4] not in (b'NCA3', b'NCA2'):
        return None
    tid = struct.unpack_from('<Q', hdr, 0x10)[0]
    for sec in range(4):
        s_start, s_end = struct.unpack_from('<II', hdr, 0x40 + sec * 16)
        if s_end <= s_start:
            continue
        f.seek(nca_off + 0x400 + sec * 0x200)
        fsh = f.read(0x200)
        if len(fsh) < 0x200:
            continue
        fs_type, hash_type, crypt_type = fsh[2], fsh[3], fsh[4]
        # fs_type 0 = RomFS, hash_type 3 = HierarchicalIntegrity (IVFC), crypt_type 1 = None (plaintext)
        if fs_type != 0 or hash_type != 3 or crypt_type != 1 or fsh[8:12] != b'IVFC':
            continue
        num_levels = struct.unpack_from('<I', fsh, 0x14)[0]
        if num_levels < 2 or num_levels > 7:
            continue
        lvl_idx = num_levels - 2
        lvl_off, lvl_sz, _ = struct.unpack_from('<QQI', fsh, 0x20 + lvl_idx * 24)
        if lvl_sz < 0x50:
            continue
        romfs_off = nca_off + s_start * 0x200 + lvl_off
        if romfs_off + lvl_sz > nca_off + nca_size:
            continue
        return tid, romfs_off, lvl_sz
    return None


def _is_plaintext_nca_dlc(path: Path, tid: int) -> bool:
    """True when path is a PFS0 (.nsp) containing a plaintext NCA3/NCA2 RomFS for tid."""
    try:
        with open(path, 'rb') as f:
            parsed = _pfs0_entries(f)
            if parsed is None:
                return False
            data_base, entries = parsed
            for name, off, sz in entries:
                if not name.lower().endswith('.nca') or name.lower().endswith('.cnmt.nca'):
                    continue
                info = _plaintext_nca_romfs_info(f, data_base + off, sz)
                if info is not None and info[0] == tid:
                    return True
            return False
    except OSError:
        return False


def _extract_plaintext_nca_dlc(path: Path, tid: int, dst: Path):
    """Extract an unencrypted NCA3/NCA2 DLC RomFS from a PFS0 (.nsp) into dst."""
    with open(path, 'rb') as f:
        parsed = _pfs0_entries(f)
        if parsed is None:
            raise BuildError(f'{path.name}: not a PFS0 (.nsp) container')
        data_base, entries = parsed
        found = None
        for name, off, sz in entries:
            if not name.lower().endswith('.nca') or name.lower().endswith('.cnmt.nca'):
                continue
            info = _plaintext_nca_romfs_info(f, data_base + off, sz)
            if info is not None and info[0] == tid:
                found = info
                break
        if found is None:
            raise BuildError(f'{path.name}: no unencrypted RomFS NCA for {tid:016X}')
        _, romfs_base, romfs_sz = found
        f.seek(romfs_base)
        rh = f.read(0x50)
        if len(rh) < 0x50:
            raise BuildError(f'{path.name}: truncated RomFS header')
        (hdr_sz, _dh_off, _dh_sz, dm_off, dm_sz, _fh_off, _fh_sz, fm_off, fm_sz, data_off) = struct.unpack_from('<10Q', rh, 0)
        if hdr_sz != 0x50 or dm_off + dm_sz > romfs_sz or fm_off + fm_sz > romfs_sz or data_off > romfs_sz:
            raise BuildError(f'{path.name}: malformed RomFS header')
        f.seek(romfs_base + dm_off)
        dir_meta = f.read(dm_sz)
        f.seek(romfs_base + fm_off)
        file_meta = f.read(fm_sz)
        if len(dir_meta) < dm_sz or len(file_meta) < fm_sz:
            raise BuildError(f'{path.name}: truncated RomFS metadata')

        tmp = dst.with_name(dst.name + '.partial')
        nsp.rmtree(tmp)
        tmp.mkdir(parents=True, exist_ok=True)
        try:
            seen_dirs: set[int] = set()
            stack = [(0, tmp)]
            while stack:
                doff, cur_dir = stack.pop()
                if doff in seen_dirs or doff + 24 > len(dir_meta):
                    raise BuildError(f'{path.name}: corrupt RomFS directory table')
                seen_dirs.add(doff)
                _, _, child_dir, child_file, _, _ = struct.unpack_from('<IIIIII', dir_meta, doff)

                foff = child_file
                seen_files: set[int] = set()
                while foff != _SENTINEL:
                    if foff in seen_files or foff + 32 > len(file_meta):
                        raise BuildError(f'{path.name}: corrupt RomFS file table')
                    seen_files.add(foff)
                    _, fsib, fdata_off, fdata_sz, _, fname_len = struct.unpack_from('<IIQQII', file_meta, foff)
                    if foff + 32 + fname_len > len(file_meta) or data_off + fdata_off + fdata_sz > romfs_sz:
                        raise BuildError(f'{path.name}: RomFS file entry out of bounds')
                    fname_b = file_meta[foff + 32:foff + 32 + fname_len]
                    if not pack_nup._valid_child_name(fname_b):
                        raise BuildError(f'{path.name}: invalid RomFS file name {fname_b!r}')
                    target = cur_dir / os.fsdecode(fname_b)
                    f.seek(romfs_base + data_off + fdata_off)
                    with open(target, 'wb') as out_f:
                        left = fdata_sz
                        while left > 0:
                            chunk = f.read(min(left, _COPY_CHUNK))
                            if not chunk:
                                raise BuildError(f'{path.name}: truncated RomFS file {target.name}')
                            out_f.write(chunk)
                            left -= len(chunk)
                    foff = fsib

                cdoff = child_dir
                while cdoff != _SENTINEL:
                    if cdoff + 24 > len(dir_meta):
                        raise BuildError(f'{path.name}: corrupt RomFS directory entry')
                    _, csib, _, _, _, cname_len = struct.unpack_from('<IIIIII', dir_meta, cdoff)
                    if cdoff + 24 + cname_len > len(dir_meta):
                        raise BuildError(f'{path.name}: RomFS directory name out of bounds')
                    cname_b = dir_meta[cdoff + 24:cdoff + 24 + cname_len]
                    if not pack_nup._valid_child_name(cname_b):
                        raise BuildError(f'{path.name}: invalid RomFS folder name {cname_b!r}')
                    sub_dir = cur_dir / os.fsdecode(cname_b)
                    sub_dir.mkdir(parents=True, exist_ok=True)
                    stack.append((cdoff, sub_dir))
                    cdoff = csib
        except BaseException:
            nsp.rmtree(tmp)
            raise
        nsp.swap_in(tmp, dst)


def _dlc_index(tid: int, application: int, aoc_base: int) -> int | None:
    """Return the 1-based DLC index if tid is a DLC of (application, aoc_base), else None."""
    if 0 < tid - aoc_base <= 2000:
        return tid - aoc_base
    if application >> 56 == 0x04:
        s1_aoc_base = ((application & ~(0xFF << 56)) | (0x01 << 56)) + 0x1000
        if 0 < tid - s1_aoc_base <= 2000:
            return tid - s1_aoc_base
    return None


def _rel_folder(file_path: Path, root: Path) -> str:
    if file_path.parent == root:
        return ''
    try:
        return file_path.parent.relative_to(root).as_posix()
    except ValueError:
        return file_path.parent.name


def _iter_sibling_files(search_dir: Path, src: Path, max_depth: int = 2, skip_dirs: frozenset[str] = frozenset()):
    """Yield candidate sibling files in search_dir and subfolders up to max_depth."""
    if not search_dir.is_dir():
        return
    src_resolved = src.resolve()
    stack: list[tuple[Path, int]] = [(search_dir, 0)]
    while stack:
        cur, depth = stack.pop()
        try:
            entries = sorted(cur.iterdir())
        except OSError:
            continue
        subdirs = []
        for entry in entries:
            if entry.name.startswith('.'):
                continue
            if entry.is_file():
                try:
                    if entry.resolve() == src_resolved:
                        continue
                except OSError:
                    pass
                yield entry
            elif entry.is_dir() and depth < max_depth:
                low = entry.name.lower()
                if low.endswith('_build') or low in skip_dirs:
                    continue
                if depth > 0 and low in _SKIP_SCAN_DIRS:
                    continue
                subdirs.append((entry, depth + 1))
        for sd in reversed(subdirs):
            stack.append(sd)


def _scan_external_siblings(
    search_dir: Path,
    src: Path,
    app: int,
    application: int,
    aoc_base: int,
    keys=None,
    *,
    skip_dirs: frozenset[str] = frozenset(),
    include_loose_dlc: bool = False,
) -> tuple[dict[int, dict], dict[int, tuple[Path, str]]]:
    """Scan search_dir and subfolders for sibling DLCs (.nsp/.xci/.nsz/.xcz/.nup/dlc/) and update .nups.

    Returns:
      - ext_dlc: {tid: {'title_id': tid, 'idx': idx, 'version': int|None, 'path': Path, 'folder': str, 'source': str}}
      - ext_updates: {version_int: (Path, folder_str)}
    """
    hk = nsp.header_key(keys) if keys else None
    ext_dlc: dict[int, dict] = {}
    ext_updates: dict[int, tuple[Path, str]] = {}

    def record_dlc(tid: int, idx: int, ver: int | None, path: Path, folder: str, source: str, size: int):
        rank = (ver or 0, size)
        prev = ext_dlc.get(tid)
        if prev is None or rank > prev['_rank']:
            ext_dlc[tid] = {
                'title_id': tid,
                'idx': idx,
                'version': ver,
                'path': path,
                'folder': folder,
                'source': source,
                '_rank': rank,
            }

    for p in _iter_sibling_files(search_dir, src, max_depth=2, skip_dirs=skip_dirs):
        try:
            st_size = p.stat().st_size
        except OSError:
            continue
        if st_size == 0:
            continue
        ext = p.suffix.lower().lstrip('.')
        folder = _rel_folder(p, search_dir)

        if ext in dumps.EXTS:
            tids = _plaintext_nca_titles(p)
            if not tids:
                try:
                    tids = nsp.titles_of(p, hk)
                except Exception:
                    tids = []
            if not tids:
                try:
                    t = nsp.title_of(p, hk)
                    tids = [t] if t is not None else []
                except Exception:
                    tids = []
            ver = nsp.version_of(p) if len(tids) == 1 else None
            for tid in tids:
                idx = _dlc_index(tid, application, aoc_base)
                if idx is None:
                    continue
                source = 'plaintext_nsp' if (ext == 'nsp' and _is_plaintext_nca_dlc(p, tid)) else 'encrypted_dump'
                record_dlc(tid, idx, ver, p, folder, source, st_size)
        elif ext == 'nup':
            try:
                with pack_nup.Nup(p) as n2:
                    for k in n2.packages:
                        if k.kind == pack_nup.ADDON and k.romfs != pack_nup.NO_DIR:
                            idx = _dlc_index(k.title_id, application, aoc_base)
                            if idx is not None:
                                record_dlc(k.title_id, idx, k.version, p, folder, 'nup', st_size)
                        elif k.kind == pack_nup.UPDATE and k.version > 0 and k.exefs != pack_nup.NO_DIR and k.romfs != pack_nup.NO_DIR:
                            mi = n2.child(k.exefs, b'main.npdm')
                            if mi is not None:
                                try:
                                    pid = pack_nup.program_id(n2.read(mi), f'{p.name} exefs/main.npdm')
                                except pack_nup.Error:
                                    continue
                                if pid == app and k.version not in ext_updates:
                                    ext_updates[k.version] = (p, folder)
            except pack_nup.Error:
                continue

    if include_loose_dlc:
        for tid, rdir in _dump_dlc(search_dir).items():
            idx = _dlc_index(tid, application, aoc_base)
            if idx is not None:
                size = sum(f.stat().st_size for f in rdir.rglob('*') if f.is_file())
                record_dlc(tid, idx, None, rdir, 'dlc', 'dir', size)

    for item in ext_dlc.values():
        item.pop('_rank', None)
    return ext_dlc, ext_updates


def detect(path) -> tuple[str, Path] | None:
    """Return ('nup', file_path) or ('dump', dir_path) when path is an unencrypted source, else None."""
    p = Path(path).expanduser()
    if p.is_file():
        if p.suffix.lower() == '.nup' or pack_nup.is_nup(p):
            return ('nup', p)
        return None
    if not p.is_dir():
        return None
    nups = sorted(f for f in p.iterdir() if f.is_file() and f.suffix.lower() == '.nup')
    enc = [f for f in p.iterdir() if f.is_file() and f.suffix.lower().lstrip('.') in dumps.EXTS]
    if nups:
        has_enc_base = False
        for f in enc:
            tids = _plaintext_nca_titles(f)
            if not tids:
                try:
                    t = nsp.title_of(f)
                    tids = [t] if t is not None else []
                except Exception:
                    tids = []
            if any((t & 0xFFF) == 0 for t in tids):
                has_enc_base = True
                break
        if not has_enc_base:
            if len(nups) > 1:
                raise BuildError(f'{p}: found multiple .nup files ({", ".join(f.name for f in nups)}); pick one file directly')
            return ('nup', nups[0])
    if _has_exefs(p) or _has_exefs(p / 'base') or _dump_updates(p):
        return ('dump', p)
    return None


def _program_id(npdm_path: Path) -> int:
    try:
        return _npdm.program_id(npdm_path.read_bytes())
    except _npdm.Error as e:
        raise BuildError(f'{npdm_path}: {e}') from None


def scan_source(kind: str, src: Path, keys=None) -> dict:
    """Read title ID, available versions, DLC, and byte size from a .nup or folder dump."""
    if kind == 'nup':
        try:
            with pack_nup.Nup(src) as n:
                app, base, vers, dlc = pack_nup.scan(n)
                application = n.application if n.application is not None else app
                aoc_base = n.aoc_base if n.aoc_base is not None else application + 0x1000
                ext_dlc_map, ext_upd_map = _scan_external_siblings(
                    src.parent, src, app, application, aoc_base, keys=keys, include_loose_dlc=True,
                )
                all_vers: dict[int, object] = ({0: base} if base is not None else {}) | vers
                for v in ext_upd_map:
                    all_vers.setdefault(v, ext_upd_map[v][0])
                ver_keys = sorted((f'v{v}' for v in all_vers), key=nsp.vnum)
                updates = []
                for v in sorted(v for v in all_vers if v != 0):
                    if v in vers:
                        updates.append({'version': f'v{v}', 'file': src.name, 'folder': ''})
                    else:
                        up_path, up_folder = ext_upd_map[v]
                        updates.append({'version': f'v{v}', 'file': up_path.name, 'folder': up_folder})

                dlc_entries: dict[int, dict] = {}
                for t, k in sorted(dlc.items()):
                    dlc_entries[t] = {'title_id': f'{t:016X}', 'version': f'v{k.version}', 'file': src.name, 'folder': ''}
                external_dlc: list[dict] = []
                compressed: list[str] = []
                broken: list[str] = []
                dlc_bytes = 0
                for t, ed in sorted(ext_dlc_map.items()):
                    if t in dlc_entries:
                        continue
                    p = ed['path']
                    fname = p.parent.name if ed['source'] == 'dir' else p.name
                    dlc_entries[t] = {
                        'title_id': f'{t:016X}',
                        'version': f'v{ed["version"]}' if ed['version'] is not None else None,
                        'file': fname,
                        'folder': ed['folder'],
                    }
                    external_dlc.append(ed)
                    if ed['source'] in ('plaintext_nsp', 'encrypted_dump'):
                        if dumps.compressed(p):
                            compressed.append(p.name)
                        if (why := nsp.broken_dump(p)) is not None:
                            broken.append(why)
                        dlc_bytes += dumps.size(p)
                    elif ed['source'] == 'nup':
                        dlc_bytes += p.stat().st_size
                    elif ed['source'] == 'dir':
                        dlc_bytes += sum(f.stat().st_size for f in p.rglob('*') if f.is_file())

                dlc_list = [dlc_entries[t] for t in sorted(dlc_entries)]
                total_bytes = src.stat().st_size + dlc_bytes + sum(
                    up_path.stat().st_size for v, (up_path, _) in ext_upd_map.items() if v not in vers
                )
                return dict(
                    kind='nup', src=src, title_id=app, application=application, aoc_base=aoc_base,
                    base=src.name, versions=ver_keys, updates=updates, dlc=dlc_list,
                    external_dlc=external_dlc,
                    external_updates={v: up_path for v, (up_path, _) in ext_upd_map.items() if v not in vers},
                    compressed=compressed, broken=broken,
                    total_bytes=total_bytes, dlc_bytes=dlc_bytes,
                )
        except pack_nup.Error as e:
            raise BuildError(str(e)) from None

    if kind == 'dump':
        versions_map: dict[int, Path] = {}
        base_dir = src / 'base' if _has_exefs(src / 'base') else (src if _has_exefs(src) else None)
        if base_dir is not None:
            versions_map[0] = base_dir
        versions_map.update(_dump_updates(src))
        if not versions_map:
            raise BuildError(f'{src}: no exefs/main.npdm found in base/ or updates/')
        first_src = versions_map[0] if 0 in versions_map else versions_map[min(versions_map)]
        app = _program_id(_exefs_dir(first_src) / 'main.npdm')
        aoc_base = app + 0x1000
        ver_keys = sorted((f'v{v}' for v in versions_map), key=nsp.vnum)
        updates = [{'version': f'v{v}', 'file': d.name, 'folder': 'updates'}
                   for v, d in sorted(versions_map.items()) if v != 0]
        dlc_map = _dump_dlc(src)
        dlc_entries = {
            t: {'title_id': f'{t:016X}', 'version': None, 'file': r.parent.name, 'folder': 'dlc'}
            for t, r in sorted(dlc_map.items())
        }
        ext_dlc_map, _ = _scan_external_siblings(
            src, src, app, app, aoc_base, keys=keys,
            skip_dirs=frozenset({'base', 'exefs', 'romfs', 'updates', 'dlc'}),
        )
        external_dlc = []
        compressed = []
        broken = []
        dlc_bytes = 0
        for t, ed in sorted(ext_dlc_map.items()):
            if t in dlc_entries:
                continue
            p = ed['path']
            dlc_entries[t] = {
                'title_id': f'{t:016X}',
                'version': f'v{ed["version"]}' if ed['version'] is not None else None,
                'file': p.name,
                'folder': ed['folder'],
            }
            external_dlc.append(ed)
            if ed['source'] in ('plaintext_nsp', 'encrypted_dump'):
                if dumps.compressed(p):
                    compressed.append(p.name)
                if (why := nsp.broken_dump(p)) is not None:
                    broken.append(why)
                dlc_bytes += dumps.size(p)
            elif ed['source'] == 'nup':
                dlc_bytes += p.stat().st_size
        dlc_list = [dlc_entries[t] for t in sorted(dlc_entries)]
        total_bytes = sum(f.stat().st_size for f in src.rglob('*') if f.is_file())
        return dict(
            kind='dump', src=src, title_id=app, application=app, aoc_base=aoc_base,
            base=src.name, versions=ver_keys, updates=updates, dlc=dlc_list,
            external_dlc=external_dlc, external_updates={},
            compressed=compressed, broken=broken,
            total_bytes=total_bytes, dlc_bytes=dlc_bytes,
        )

    raise BuildError(f'unknown unencrypted source kind: {kind}')


def inspect(path, keys=None) -> dict:
    """Inspect a .nup file or loose folder dump without requiring prod.keys."""
    det = detect(path)
    if det is None:
        raise BuildError(f'{path}: not a .nup container or folder dump')
    kind, src = det
    meta = scan_source(kind, src, keys=keys)
    app = meta['title_id']
    g, ap = profiles.by_title(app)
    have = meta['versions']
    pack = max(have, key=nsp.vnum)
    info = dict(
        title_id=f'{app:016X}',
        base=meta['base'],
        updates=meta['updates'],
        dlc=meta['dlc'],
        profile=None,
        android=None,
        versions=have,
        pack=pack,
        supported=False,
        reason='',
        compressed=meta.get('compressed', []),
        broken=meta.get('broken', []),
        experimental=not (g and ap),
        source_kind=kind,
        needs_keys=False,
    )
    if not g:
        info['reason'] = f'no game profile for {app:016X}: this game is not supported yet (an experimental port surveys it and guesses a profile; it may not start)'
        return info
    builds = g.builds()
    info.update(
        profile=g.id,
        name=g.get('name', g.id),
        registered={v: b.get('display', '') for v, b in builds.items()},
        derived=pack not in builds,
    )
    if not ap:
        info['reason'] = f'{g.get("name", g.id)} has a game profile (iOS) but is not ported to Android yet (an experimental port tries it with that profile)'
        return info
    info.update(android=profiles.entry(g, ap).as_dict(), supported=True)
    if ap.status == 'wip':
        info['reason'] = f'{g.get("name", g.id)} is a work in progress: it plays, but parts of it are missing (its row in docs/PORT_CHECKLIST.md says which)'
    if pack not in builds:
        info['reason'] = (info['reason'] + '; ' if info['reason'] else '') + (
            f'{pack} is not a version the profile was brought up on ({", ".join(builds)}): '
            "it is packed from a derived profile, without that version's fixes"
        )
    return info


def _copy_or_link(src: Path, dst: Path):
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists():
        dst.unlink()
    try:
        os.link(src, dst)
    except OSError:
        shutil.copy2(src, dst)


def _extract_nup_tree(n: pack_nup.Nup, dir_idx: int, dst: Path):
    """Extract a NUP directory tree into loose files under dst, verifying every file's SHA-256."""
    dst.mkdir(parents=True, exist_ok=True)
    stack = [(dir_idx, dst)]
    while stack:
        d, out_dir = stack.pop()
        for name, is_dir, idx in n.children(d):
            target = out_dir / os.fsdecode(name)
            if is_dir:
                target.mkdir(parents=True, exist_ok=True)
                stack.append((idx, target))
            else:
                tmp = target.with_name(target.name + '.part')
                try:
                    with open(tmp, 'wb') as out:
                        n.copy(idx, out)
                    os.replace(tmp, target)
                except BaseException:
                    tmp.unlink(missing_ok=True)
                    raise


def _copy_tree(src: Path, dst: Path):
    dst.mkdir(parents=True, exist_ok=True)
    for f in sorted(src.rglob('*')):
        rel = f.relative_to(src)
        if f.is_dir():
            (dst / rel).mkdir(parents=True, exist_ok=True)
        elif f.is_file():
            _copy_or_link(f, dst / rel)


def _extract_external_dlc(external_dlc: list[dict], work_dir: Path, *, say=print) -> Path | None:
    """Extract unencrypted external DLCs (plaintext NCA3 .nsp, sibling .nup, loose dlc/) into work_dir/aoc/<idx>/."""
    unenc_items = [d for d in external_dlc if d['source'] in ('plaintext_nsp', 'nup', 'dir')]
    if not unenc_items:
        return None
    aoc_out = work_dir / 'aoc'
    aoc_out.mkdir(parents=True, exist_ok=True)
    for item in unenc_items:
        tid = item['title_id']
        idx = item['idx']
        p = item['path']
        source = item['source']
        dst = aoc_out / str(idx)
        stamp_file = aoc_out / f'.dlc_{idx}.stamp'
        if source in ('plaintext_nsp', 'nup'):
            st = p.stat()
            want_stamp = f'{source}:{tid:016X}:{p.name}:{st.st_size}:{st.st_mtime_ns}\n'
            if dst.is_dir() and stamp_file.is_file() and stamp_file.read_text(encoding='utf-8') == want_stamp:
                say(f'DLC index {idx}: {p.name} (reused)')
                continue
            say(f'DLC index {idx}: {p.name}')
            if source == 'plaintext_nsp':
                _extract_plaintext_nca_dlc(p, tid, dst)
            else:
                try:
                    with pack_nup.Nup(p) as n2:
                        dk = next((k for k in n2.packages if k.kind == pack_nup.ADDON and k.title_id == tid and k.romfs != pack_nup.NO_DIR), None)
                        if dk is None:
                            raise BuildError(f'{p.name}: DLC {tid:016X} not found')
                        tmp = dst.with_name(dst.name + '.partial')
                        nsp.rmtree(tmp)
                        _extract_nup_tree(n2, dk.romfs, tmp)
                        nsp.swap_in(tmp, dst)
                except pack_nup.Error as e:
                    raise BuildError(str(e)) from None
            stamp_file.write_text(want_stamp, encoding='utf-8')
        elif source == 'dir':
            say(f'DLC index {idx}: {p}')
            tmp = dst.with_name(dst.name + '.partial')
            nsp.rmtree(tmp)
            _copy_tree(p, tmp)
            nsp.swap_in(tmp, dst)
    return aoc_out


def extract_version(
    kind: str,
    src: Path,
    work_dir: Path,
    version: str,
    *,
    say=print,
    external_dlc: list[dict] | None = None,
    external_updates: dict[int, Path] | None = None,
) -> tuple[Path, Path | None]:
    """Extract version (e.g. 'v0' or 'v65536') from a .nup or folder dump into work_dir/extract/<version>.

    Returns (version_dir, aoc_dir_or_None).
    """
    vnum = nsp.vnum(version)
    out = work_dir / 'extract' / version
    exefs_out = out / 'ExeFS'
    romfs_out = out / 'RomFS'
    stamp_file = out / '.unencrypted.stamp'

    if kind == 'nup':
        use_src = (external_updates or {}).get(vnum, src)
        st = use_src.stat()
        want_stamp = f'nup:{use_src.name}:{st.st_size}:{st.st_mtime_ns}:{version}\n'
        try:
            with pack_nup.Nup(src) as n:
                app, base, vers, dlc = pack_nup.scan(n)
                all_vers = ({0: base} if base is not None else {}) | vers
                if vnum in all_vers:
                    k = all_vers[vnum]
                    if not (stamp_file.is_file() and stamp_file.read_text(encoding='utf-8') == want_stamp
                            and (exefs_out / 'main').is_file()):
                        out.mkdir(parents=True, exist_ok=True)
                        pack_nup.exefs(n, k, exefs_out)
                        rdir = pack_nup.romfs_of(k, base)
                        if rdir != pack_nup.NO_DIR:
                            nsp.rmtree(romfs_out)
                            _extract_nup_tree(n, rdir, romfs_out)
                        else:
                            romfs_out.mkdir(parents=True, exist_ok=True)
                        pack_nup.control(k, out, fallback=pack_nup.app_package(n), base=base, say=say)
                        stamp_file.write_text(want_stamp, encoding='utf-8')
                elif external_updates and vnum in external_updates:
                    with pack_nup.Nup(use_src) as n2:
                        uk = next(
                            (pk for pk in n2.packages if pk.kind == pack_nup.UPDATE and pk.version == vnum
                             and pk.exefs != pack_nup.NO_DIR and pk.romfs != pack_nup.NO_DIR),
                            None,
                        )
                        if uk is None:
                            raise BuildError(f'{use_src.name}: version {version} not found')
                        if not (stamp_file.is_file() and stamp_file.read_text(encoding='utf-8') == want_stamp
                                and (exefs_out / 'main').is_file()):
                            out.mkdir(parents=True, exist_ok=True)
                            pack_nup.exefs(n2, uk, exefs_out)
                            nsp.rmtree(romfs_out)
                            _extract_nup_tree(n2, uk.romfs, romfs_out)
                            pack_nup.control(uk, out, fallback=pack_nup.app_package(n), base=base, say=say)
                            stamp_file.write_text(want_stamp, encoding='utf-8')
                else:
                    raise BuildError(f'{src.name}: version {version} not found (has {", ".join(f"v{v}" for v in sorted(all_vers))})')
                aoc_out = None
                if dlc:
                    aoc_base = n.aoc_base if n.aoc_base is not None else app + 0x1000
                    aoc_out = work_dir / 'aoc'
                    aoc_out.mkdir(parents=True, exist_ok=True)
                    for tid, dk in sorted(dlc.items()):
                        if dk.romfs != pack_nup.NO_DIR:
                            idx = tid - aoc_base
                            _extract_nup_tree(n, dk.romfs, aoc_out / str(idx))
                if external_dlc:
                    ext_aoc = _extract_external_dlc(external_dlc, work_dir, say=say)
                    if ext_aoc is not None:
                        aoc_out = ext_aoc
                return out, aoc_out
        except pack_nup.Error as e:
            raise BuildError(str(e)) from None

    if kind == 'dump':
        base_dir = src / 'base' if _has_exefs(src / 'base') else (src if _has_exefs(src) else None)
        updates = _dump_updates(src)
        ver_dir = base_dir if vnum == 0 else updates.get(vnum)
        if ver_dir is None:
            raise BuildError(f'{src}: version {version} not found in folder dump')
        out.mkdir(parents=True, exist_ok=True)
        nsp.rmtree(exefs_out)
        _copy_tree(_exefs_dir(ver_dir), exefs_out)
        rom_src = _romfs_dir(ver_dir) or (_romfs_dir(base_dir) if base_dir is not None else None)
        nsp.rmtree(romfs_out)
        if rom_src is not None:
            _copy_tree(rom_src, romfs_out)
        else:
            romfs_out.mkdir(parents=True, exist_ok=True)
        for cand in (ver_dir / 'control' / 'control.nacp', ver_dir / 'control.nacp',
                     (base_dir / 'control' / 'control.nacp') if base_dir else None,
                     (base_dir / 'control.nacp') if base_dir else None):
            if cand and cand.is_file():
                _copy_or_link(cand, out / 'control.nacp')
                break
        for cand in (ver_dir / 'icon.jpg', (base_dir / 'icon.jpg') if base_dir else None):
            if cand and cand.is_file():
                _copy_or_link(cand, out / 'icon.jpg')
                break
        dlc_map = _dump_dlc(src)
        aoc_out = None
        if dlc_map:
            app = _program_id(_exefs_dir(ver_dir) / 'main.npdm')
            aoc_out = work_dir / 'aoc'
            aoc_out.mkdir(parents=True, exist_ok=True)
            for tid, rdir in sorted(dlc_map.items()):
                idx = tid - (app + 0x1000)
                _copy_tree(rdir, aoc_out / str(idx))
        if external_dlc:
            ext_aoc = _extract_external_dlc(external_dlc, work_dir, say=say)
            if ext_aoc is not None:
                aoc_out = ext_aoc
        return out, aoc_out

    raise BuildError(f'unknown unencrypted source kind: {kind}')


def survey(kind: str, src: Path, app: int, repo: Path, py: str, env: dict, work_root: Path, *, say=print) -> dict:
    """Survey an unencrypted .nup or folder dump without invoking nx_extract or requiring prod.keys.

    Extracts only ExeFS/ and control.nacp, streams a romfs_manifest.tsv (path, size, first 32 bytes)
    directly from the .nup container (via pack_nup.Nup.head) or loose romfs/ folder, runs
    profile_guess.facts_of + insn_census + nso_syms, writes survey.md, and returns the facts dict
    expected by nsp.write_profile().
    """
    work = work_root / f'{app:016X}_survey'
    logs, ex, tmp = work / 'logs', work / 'extract', work / 'extract.partial'
    say(f'no game profile for {app:016X}: surveying unencrypted {kind} source first (no prod.keys needed)')
    PROG.plan(3)   # manifest + ExeFS, code modules, imports vs host hooks
    PROG.stage('survey: RomFS manifest')
    nsp.rmtree(tmp)
    tmp.mkdir(parents=True, exist_ok=True)
    logs.mkdir(parents=True, exist_ok=True)

    vnum = 0
    display_ver = '?'
    if kind == 'nup':
        try:
            with pack_nup.Nup(src) as n:
                _, base, vers, _ = pack_nup.scan(n)
                all_vers = ({0: base} if base is not None else {}) | vers
                if not all_vers:
                    raise BuildError(f'{src.name}: no packages found for survey')
                vnum = max(all_vers)
                k = all_vers[vnum]
                pack_nup.exefs(n, k, tmp / 'ExeFS')
                pack_nup.control(k, tmp, fallback=pack_nup.app_package(n) if base is None else None, base=base, say=say)
                display_ver = nacp.version(tmp / 'control.nacp') or pack_nup.display_label(k) or '?'
                rdir = k.romfs if k.romfs != pack_nup.NO_DIR else (base.romfs if base is not None else pack_nup.NO_DIR)
                with open(tmp / 'romfs_manifest.tsv', 'w', encoding='utf-8') as mf:
                    mf.write('# path\tsize\thead32\n')
                    if rdir != pack_nup.NO_DIR:
                        stack = [(rdir, '')]
                        count = 0
                        while stack:
                            d, prefix = stack.pop()
                            for name_b, is_dir, idx in n.children(d):
                                name = os.fsdecode(name_b)
                                rel = f'{prefix}/{name}' if prefix else f'/{name}'
                                if is_dir:
                                    stack.append((idx, rel))
                                else:
                                    fsize = n.files[idx][1]
                                    head = n.head(idx, 32).hex()
                                    mf.write(f'{rel}\t{fsize}\t{head}\n')
                                    count += 1
                                    if count % 1000 == 0:
                                        PROG.set(done=count, unit='files')
        except pack_nup.Error as e:
            raise BuildError(str(e)) from None
    elif kind == 'dump':
        base_dir = src / 'base' if _has_exefs(src / 'base') else (src if _has_exefs(src) else None)
        updates = _dump_updates(src)
        all_vers = ({0: base_dir} if base_dir is not None else {}) | updates
        if not all_vers:
            raise BuildError(f'{src}: no exefs/main.npdm found in base/ or updates/')
        vnum = max(all_vers)
        ver_dir = all_vers[vnum]
        _copy_tree(_exefs_dir(ver_dir), tmp / 'ExeFS')
        for cand in (ver_dir / 'control' / 'control.nacp', ver_dir / 'control.nacp',
                     (base_dir / 'control' / 'control.nacp') if base_dir else None,
                     (base_dir / 'control.nacp') if base_dir else None):
            if cand and cand.is_file():
                _copy_or_link(cand, tmp / 'control.nacp')
                break
        display_ver = nacp.version(tmp / 'control.nacp') or '?'
        rom_src = _romfs_dir(ver_dir) or (_romfs_dir(base_dir) if base_dir is not None else None)
        with open(tmp / 'romfs_manifest.tsv', 'w', encoding='utf-8') as mf:
            mf.write('# path\tsize\thead32\n')
            if rom_src is not None:
                count = 0
                for dpath, _, names in os.walk(rom_src):
                    for fn in sorted(names):
                        p = Path(dpath) / fn
                        rel = '/' + p.relative_to(rom_src).as_posix()
                        with open(p, 'rb') as rf:
                            head = rf.read(32).hex()
                        mf.write(f'{rel}\t{p.stat().st_size}\t{head}\n')
                        count += 1
                        if count % 1000 == 0:
                            PROG.set(done=count, unit='files')
    else:
        raise BuildError(f'unknown unencrypted source kind: {kind}')

    nsp.swap_in(tmp, ex)
    nsp.require_64bit(ex / 'ExeFS', f'{nacp.name(ex / "control.nacp") or "the game"} ({app:016X})')
    PROG.stage('survey: code modules', step='reading')
    F = profile_guess.facts_of(ex / 'ExeFS', ex / 'romfs_manifest.tsv')
    mods, rom = F['mods'], F['romfs']
    title_name = nacp.name(ex / 'control.nacp') or '?'
    R = [
        f'# Survey: {title_name} ({app:016X})',
        '',
        f'- display version: {display_ver}',
        f'- source ({kind}): `{src.name}`',
        '',
        '## Code modules',
        '',
        '| module | what | build ID | text / ro / data (MB) | bss (MB) |',
        '|---|---|---|---|---|',
    ]
    R += [
        f'| {n} | {m["kind"]} | `{m["bid"]}` | '
        + ' / '.join(f'{z / 2**20:.1f}' for z in m['sizes'])
        + f' | {m["bss"] / 2**20:.1f} |'
        for n, m in mods.items()
    ]
    if F['program'] is not None:
        R.append(f'\n- main.npdm program ID: `{F["program"]:016X}`')
    if (ex / 'ExeFS/main.npdm').exists():
        R.append(f'- system resource: {F["sysres"] / 2**20:.0f} MB')
    R.append(f'- SDK: {", ".join(sorted(F["sdkver"])) or "?"}')
    R.append('- SDK components: ' + (', '.join(sorted(F['comps'])) or '—'))
    if F['unity']:
        R.append('- Unity: ' + ', '.join(sorted(F['unity'])))
    R.append('- engine and API markers: ' + ('; '.join(f'{k} ({", ".join(v)})' for k, v in F['markers'].items()) or '—'))

    R += [
        '',
        f'## RomFS: {rom["n"]} files, {rom["bytes"] / 2**30:.2f} GB',
        '',
        '| top level | files | GB |',
        '|---|---|---|',
    ]
    R += [f'| {t} | {n} | {rom["topb"][t] / 2**30:.2f} |' for t, n in rom['tops'].most_common(20)]
    R += ['', '| header magic | files | GB |', '|---|---|---|']
    R += [f'| {m} | {n} | {rom["magb"][m] / 2**30:.2f} |' for m, n in rom['mags'].most_common()]
    R += ['', 'extensions: ' + ', '.join(f'`{e}` {n}' for e, n in rom['exts'].most_common(20))]

    census = [ex / 'ExeFS' / n for n in mods if n != 'rtld']
    if census:
        R += ['', '## Rewrite-site census (insn_census.py)', '', '```']
        for i, m in enumerate(census):
            PROG.set(step=f'rewrite sites in {m.name}', done=i, total=len(census), unit='modules')
            nsp.run([py, repo / 'dm/tools/insn_census.py', m], logs / f'census_{m.name}.log', env=env)
            R += (logs / f'census_{m.name}.log').read_text(errors='replace').rstrip().splitlines()
        R += ['```']

    PROG.stage('survey: imports vs host hooks')
    if mods:
        R += ['', '## Imports vs host hooks (nso_syms.py)', '', '```']
        nsp.run([py, repo / 'dm/tools/nso_syms.py', repo / 'dm/host', '-', ex / 'ExeFS'], logs / 'nso_syms.log', env=env)
        R += (logs / 'nso_syms.log').read_text(errors='replace').rstrip().splitlines() + ['```']
    PROG.end()

    if 'main' in mods:
        G = profile_guess.guess(F)
        R += ['', '## Provisional profile keys (dm/games/profile_guess.py)', '', '```']
        R += [f'{k}\t{v}' + (f'\t# {why}' if why else '') for k, (v, why) in G.items()] + ['```']

    (work / 'survey.md').write_text('\n'.join(R) + '\n', encoding='utf-8')
    say(f'survey report: {work / "survey.md"}')
    return {
        'F': F,
        'name': nacp.name(ex / 'control.nacp') or '',
        'display': display_ver,
        'version': f'v{vnum}',
    }
