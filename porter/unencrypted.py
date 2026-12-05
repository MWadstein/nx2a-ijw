"""Unencrypted game ingestion for porter: .nup containers and loose folder dumps.

Supports Switch 1 and Switch 2 unencrypted sources without requiring prod.keys:
  - Single-file .nup containers (https://github.com/a55uka/nup v1, parsed via
    nxnative/scripts/pack_nup.py with per-file SHA-256 verification).
  - Loose folder dumps:
      * flat: exefs/main.npdm + optional romfs/
      * structured: base/exefs/ (+ base/romfs/), updates/<ver>/exefs/ (+ romfs/),
        and optional dlc/<hex_tid>/<n>/romfs/
"""
import os
import shutil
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
    if nups and not enc:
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


def scan_source(kind: str, src: Path) -> dict:
    """Read title ID, available versions, DLC, and byte size from a .nup or folder dump."""
    if kind == 'nup':
        try:
            with pack_nup.Nup(src) as n:
                app, base, vers, dlc = pack_nup.scan(n)
                all_vers = ({0: base} if base is not None else {}) | vers
                ver_keys = sorted((f'v{v}' for v in all_vers), key=nsp.vnum)
                updates = [{'version': f'v{v}', 'file': src.name, 'folder': ''}
                           for v in sorted(vers)]
                dlc_list = [{'title_id': f'{t:016X}', 'version': f'v{k.version}', 'file': src.name, 'folder': ''}
                            for t, k in sorted(dlc.items())]
                total_bytes = src.stat().st_size
                return dict(kind='nup', src=src, title_id=app, base=src.name,
                            versions=ver_keys, updates=updates, dlc=dlc_list,
                            total_bytes=total_bytes)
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
        ver_keys = sorted((f'v{v}' for v in versions_map), key=nsp.vnum)
        updates = [{'version': f'v{v}', 'file': d.name, 'folder': 'updates'}
                   for v, d in sorted(versions_map.items()) if v != 0]
        dlc_map = _dump_dlc(src)
        dlc_list = [{'title_id': f'{t:016X}', 'version': None, 'file': r.parent.name, 'folder': 'dlc'}
                    for t, r in sorted(dlc_map.items())]
        total_bytes = sum(f.stat().st_size for f in src.rglob('*') if f.is_file())
        return dict(kind='dump', src=src, title_id=app, base=src.name,
                    versions=ver_keys, updates=updates, dlc=dlc_list,
                    total_bytes=total_bytes)

    raise BuildError(f'unknown unencrypted source kind: {kind}')


def inspect(path) -> dict:
    """Inspect a .nup file or loose folder dump without requiring prod.keys."""
    det = detect(path)
    if det is None:
        raise BuildError(f'{path}: not a .nup container or folder dump')
    kind, src = det
    meta = scan_source(kind, src)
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
        compressed=[],
        broken=[],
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


def extract_version(kind: str, src: Path, work_dir: Path, version: str, *, say=print) -> tuple[Path, Path | None]:
    """Extract version (e.g. 'v0' or 'v65536') from a .nup or folder dump into work_dir/extract/<version>.

    Returns (version_dir, aoc_dir_or_None).
    """
    vnum = nsp.vnum(version)
    out = work_dir / 'extract' / version
    exefs_out = out / 'ExeFS'
    romfs_out = out / 'RomFS'
    stamp_file = out / '.unencrypted.stamp'

    if kind == 'nup':
        st = src.stat()
        want_stamp = f'nup:{src.name}:{st.st_size}:{st.st_mtime_ns}:{version}\n'
        try:
            with pack_nup.Nup(src) as n:
                app, base, vers, dlc = pack_nup.scan(n)
                all_vers = ({0: base} if base is not None else {}) | vers
                if vnum not in all_vers:
                    raise BuildError(f'{src.name}: version {version} not found (has {", ".join(f"v{v}" for v in sorted(all_vers))})')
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
                aoc_out = None
                if dlc:
                    aoc_base = n.aoc_base if n.aoc_base is not None else app + 0x1000
                    aoc_out = work_dir / 'aoc'
                    aoc_out.mkdir(parents=True, exist_ok=True)
                    for tid, dk in sorted(dlc.items()):
                        if dk.romfs != pack_nup.NO_DIR:
                            idx = tid - aoc_base
                            _extract_nup_tree(n, dk.romfs, aoc_out / str(idx))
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
