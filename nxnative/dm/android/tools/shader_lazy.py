#!/usr/bin/env python3
"""Background / on-demand shader translation and lazy-overlay bundle merger.

Works alongside the Vulkan host's lazy shader overlay (gfx_vk_shader.c,
DM_VK_LAZY_SHADERS=1):

  1. Watch or drain captured_shaders/<key>.bin ("DMSC" files written by
     vk_shader_missing) and translate each missing shader into an atomic
     single-entry DMSV file under lazy_shaders/<key>.dmsv so the running
     host picks it up live without re-porting.
  2. Merge accumulated lazy_shaders/*.dmsv files back into shaders.dmsv
     atomically (version 2 zstd-compressed) between sessions.

Usage:
  DM_GAME=<id> shader_lazy.py translate --capture <dir> --lazy-out <dir>
      [--bundle <shaders.dmsv>] [--xlate <dmsh_xlate.dll>] [--dotnet <path>]
      [--jobs N] [--watch] [--poll 0.5]
  shader_lazy.py merge --lazy-dir <dir> --bundle <shaders.dmsv>
      [--level 3] [--jobs N] [--prune]
"""
import argparse, hashlib, json, os, re, struct, subprocess, sys, tempfile, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
TOOLS = HERE.parent.parent / 'gfx/tools'
if str(TOOLS) not in sys.path: sys.path.insert(0, str(TOOLS))
if str(HERE) not in sys.path: sys.path.insert(0, str(HERE))

import dmsh_ampere  # noqa: E402
import dmsv  # noqa: E402
from shader_stage import glslc_stage, sph_stage  # noqa: E402

CTL_MAGIC = bytes.fromhex('34127698')
DMSC_MAGIC = b'DMSC'
CAPTURE_RE = re.compile(r'^[0-9a-f]{16}\.bin$')
LAZY_RE = re.compile(r'^[0-9a-f]{16}\.dmsv$')


def bundle_keys(bundle_path):
    """Return the set of 16-char lowercase hex keys present in an existing DMSV bundle."""
    p = Path(bundle_path) if bundle_path else None
    if not p or not p.is_file():
        return set()
    with dmsv.Bundle(str(p)) as b:
        return {f'{e[0]:016x}' for e in b.entries}


def lazy_keys(lazy_dir):
    """Return the set of 16-char lowercase hex keys already present in lazy_shaders/."""
    d = Path(lazy_dir)
    if not d.is_dir():
        return set()
    return {nm[:-5] for nm in os.listdir(d) if LAZY_RE.fullmatch(nm)}


def pending_captures(capture_dir, lazy_dir, existing_keys=()):
    """Scan capture_dir for valid DMSC captures not yet in lazy_dir or existing_keys.

    Returns {key_hex: (stage, pkg_record_bytes)}.
    """
    cdir = Path(capture_dir)
    if not cdir.is_dir():
        return {}
    have = set(existing_keys) | lazy_keys(lazy_dir)
    out = {}
    for nm in sorted(os.listdir(cdir)):
        if not CAPTURE_RE.fullmatch(nm):
            continue
        key = nm[:16]
        if key in have:
            continue
        b = (cdir / nm).read_bytes()
        if len(b) < 12 or b[:4] != DMSC_MAGIC:
            continue
        nctl, ncode = struct.unpack_from('<2I', b, 4)
        ctl = b[12:12 + nctl]
        code = b[12 + nctl:12 + nctl + ncode]
        if len(ctl) != nctl or len(code) != ncode or ctl[:4] != CTL_MAGIC:
            continue
        if dmsh_ampere.is_nvn2(ctl):
            kctl = ctl[:0x30] + bytes(4) + ctl[0x34:0x48]
            if hashlib.sha256(kctl + code).hexdigest()[:16] != key:
                continue
            st = {0: 'vs', 1: 'ps', 2: 'gs', 3: 'hs', 4: 'ds', 5: 'cs', 6: 'ts', 7: 'ms', 8: 'rt'}.get(ctl[0x56]) if len(ctl) > 0x56 else None
            if not st and len(code) >= 4:
                st = sph_stage(bytes(0x30) + code[:4])
        else:
            if hashlib.sha256(ctl + code).hexdigest()[:16] != key:
                continue
            st = glslc_stage(ctl, code)
        if st not in ('vs', 'ps', 'gs', 'hs', 'ds', 'cs', 'ts', 'ms'):
            continue
        rec = bytearray(b'BTCDBTCD' + bytes(0x30))
        struct.pack_into('<2I', rec, 0x28, len(ctl), len(code))
        rec += code + ctl
        if rec.find(CTL_MAGIC) != 0x38 + len(code):
            continue
        out[key] = (st, bytes(rec))
    return out


def translate_pending(pending, lazy_dir, dotnet='dotnet', xlate=None, jobs=4):
    """Translate pending {key: (stage, rec)} into single-entry v1 DMSV files in lazy_dir.

    Returns (translated_keys, failed_dict).
    """
    if not pending:
        return [], {}
    import shader_vk  # noqa: E402 (imports DM_GAME lazily only when translating)
    import shader_products  # noqa: E402

    xlate_dll = xlate or str(TOOLS / 'dmsh_xlate_bin/dmsh_xlate.dll')
    ldir = Path(lazy_dir)
    ldir.mkdir(parents=True, exist_ok=True)
    translated, failed = [], {}
    with tempfile.TemporaryDirectory(prefix='shlazy_') as w:
        job_list, c1s, stages = [], {}, {}
        for k in sorted(pending):
            st, rec = pending[k]
            j, c1 = shader_vk.job_for(k, st, rec, w)
            job_list.append(j)
            c1s[k] = c1
            stages[k] = st
        jp = os.path.join(w, 'lazy_batch.json')
        Path(jp).write_text(json.dumps(job_list), encoding='utf-8')
        result = subprocess.run([dotnet, xlate_dll, jp, w], capture_output=True, text=True, errors='replace')
        batch_err = None
        try:
            shader_products.check_batch(result, len(job_list))
        except Exception as e:
            batch_err = str(e)
        shader_vk._final_init(w, shader_vk.spirv_patches(), None)
        for j in job_list:
            k = j['key']
            st = stages[k]
            key16 = int(k, 16)
            _, got, err = shader_vk._final_one((k, st, c1s[k], key16, None, j.get('local'), None, batch_err))
            if err is not None:
                failed[k] = err
                continue
            st_out, _, _, refl, spv_path = got
            out_path = ldir / f'{k}.dmsv'
            dmsv.write(str(out_path), [(key16, shader_vk.STAGES[st_out], Path(spv_path), refl)], level=0, jobs=1)
            translated.append(k)
    return translated, failed


def merge_lazy_into_bundle(lazy_dir, bundle_path, level=dmsv.LEVEL, jobs=None, prune=False):
    """Atomically fold all valid lazy_shaders/*.dmsv files into bundle_path.

    Existing entries in bundle_path are preserved; lazy entries add any missing
    keys without overwriting existing ones. Returns (added_count, total_count).
    """
    ldir = Path(lazy_dir)
    bpath = Path(bundle_path)
    entries_by_key = {}
    if bpath.is_file():
        with dmsv.Bundle(str(bpath)) as b:
            for e in b.entries:
                entries_by_key[e[0]] = (e[0], e[1], bytes(b.spv(e)), bytes(b.refl(e)))
    added, merged_files = 0, []
    if ldir.is_dir():
        for nm in sorted(os.listdir(ldir)):
            if not LAZY_RE.fullmatch(nm):
                continue
            fp = ldir / nm
            try:
                with dmsv.Bundle(str(fp)) as lb:
                    if len(lb.entries) != 1:
                        continue
                    e = lb.entries[0]
                    if f'{e[0]:016x}.dmsv' != nm:
                        continue
                    if e[0] not in entries_by_key:
                        entries_by_key[e[0]] = (e[0], e[1], bytes(lb.spv(e)), bytes(lb.refl(e)))
                        added += 1
                    merged_files.append(fp)
            except Exception:
                continue
    if added or (entries_by_key and not bpath.is_file()):
        bpath.parent.mkdir(parents=True, exist_ok=True)
        dmsv.write(str(bpath), list(entries_by_key.values()), level=level, jobs=jobs)
    if prune:
        for fp in merged_files:
            try:
                fp.unlink()
            except OSError:
                pass
    return added, len(entries_by_key)


def main(argv=None):
    ap = argparse.ArgumentParser(description='Background/on-demand lazy shader translation and bundle merging')
    sub = ap.add_subparsers(dest='cmd', required=True)

    tr = sub.add_parser('translate', help='translate captured_shaders/*.bin into lazy_shaders/<key>.dmsv')
    tr.add_argument('--capture', required=True, help='captured_shaders directory')
    tr.add_argument('--lazy-out', required=True, help='lazy_shaders output directory')
    tr.add_argument('--bundle', help='existing shaders.dmsv (skip keys already present)')
    tr.add_argument('--dotnet', default=os.environ.get('DOTNET', 'dotnet'))
    tr.add_argument('--xlate', help='path to dmsh_xlate.dll')
    tr.add_argument('--jobs', type=int, default=max(1, min(4, os.cpu_count() or 2)))
    tr.add_argument('--watch', action='store_true', help='keep polling capture directory until interrupted')
    tr.add_argument('--poll', type=float, default=0.5, help='poll interval in seconds with --watch')

    mg = sub.add_parser('merge', help='fold lazy_shaders/*.dmsv into shaders.dmsv atomically')
    mg.add_argument('--lazy-dir', required=True)
    mg.add_argument('--bundle', required=True)
    mg.add_argument('--level', type=int, default=dmsv.LEVEL)
    mg.add_argument('--jobs', type=int)
    mg.add_argument('--prune', action='store_true', help='remove merged .dmsv files after successful write')

    a = ap.parse_args(argv)
    if a.cmd == 'merge':
        added, total = merge_lazy_into_bundle(a.lazy_dir, a.bundle, level=a.level, jobs=a.jobs, prune=a.prune)
        print(f'merged {added} lazy shader(s) into {a.bundle} ({total} total)', flush=True)
        return 0

    existing = bundle_keys(a.bundle)
    while True:
        pend = pending_captures(a.capture, a.lazy_out, existing)
        if pend:
            ok, bad = translate_pending(pend, a.lazy_out, dotnet=a.dotnet, xlate=a.xlate, jobs=a.jobs)
            if ok:
                print(f'lazy_shaders: translated {len(ok)} shader(s): {" ".join(ok[:8])}{" ..." if len(ok) > 8 else ""}', flush=True)
            for k, err in bad.items():
                print(f'[RED] lazy_shaders: {k}: {err}', flush=True)
        if not a.watch:
            return 0
        time.sleep(max(0.1, a.poll))


if __name__ == '__main__':
    sys.exit(main())
