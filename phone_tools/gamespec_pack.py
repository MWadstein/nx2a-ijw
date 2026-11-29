#!/usr/bin/env python3
"""Export a game's walkthrough notes as a zip for upstream.

    python3 $NX2A_REPO/tools/gamespec_pack.py --game <title ID>            # Package that game's notes
    python3 $NX2A_REPO/tools/gamespec_pack.py --game <title ID> --out <zip>

The package contains the game's walkthrough documentation (spec.md), modified files (files/, using their relative paths in the tool tree), and a manifest (fix.md).
If the originals before modification (orig/, with the same relative paths) are included, the package also contains diff.patch: a
unified diff from the originals to the modified files that upstream can apply directly with `git apply`. The export is a snapshot: the notes themselves are unchanged, and more can still be added after export.

One hard rule governs this package: game files and keys are not included. If the manifest lists game files, keys, or paths outside the tool tree,
the package is not created—and the rejected item is identified.
"""
import argparse
import difflib
import os
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from nx2a_common import add_json, emit, fail, home, size_text  # noqa: E402

SPEC = 'spec.md'
MANIFEST = 'fix.md'
FILES = 'files'
# Originals before modification: the diff comes from these (without originals, include only the full files and let upstream compare them)
ORIG = 'orig'
# The diff in the package: original → modified file
PATCH = 'diff.patch'

# Game files and keys: nothing with these names goes into the package (repository red line: game files and prod.keys go into neither the package nor chat)
FORBIDDEN_NAMES = ('prod.keys', '.keys')
FORBIDDEN_SUFFIXES = ('.nsp', '.nsz', '.xci', '.xcz', '.nca', '.nso')


def gamespec_dir(game):
    """That game's notes folder: gamespec/<title ID>/ under the player's nx2android folder."""
    return home() / 'gamespec' / game


def refuse_reason(path):
    """Why this item cannot go into the package; None means it is valid."""
    if not path or path.strip() == '':
        return '清单里有一行是空的'
    if path.startswith('/') or (len(path) > 1 and path[1] == ':'):
        return f'{path}：不是相对路径'
    parts = Path(path).parts
    if '..' in parts:
        return f'{path}：路径里往上走了'
    name = parts[-1] if parts else path
    lower = name.lower()
    for bad in FORBIDDEN_NAMES:
        if bad in lower:
            return f'{path}：密钥不进包'
    for bad in FORBIDDEN_SUFFIXES:
        if lower.endswith(bad):
            return f'{path}：游戏文件不进包'
    return None


def read_manifest(manifest):
    """Relative paths listed in the manifest (excluding blank lines and comments)."""
    if not manifest.is_file():
        fail(f'这局没有 {MANIFEST}：没有改过文件就没有清单')
    out = []
    for line in manifest.read_text(encoding='utf-8').splitlines():
        text = line.strip()
        if not text or text.startswith('#'):
            continue
        out.append(text)
    return out


def collect(case, paths):
    """Files to include in the package (relative path -> the copy in the notes folder); reject immediately if the manifest and files/ do not match."""
    files = {}
    for path in paths:
        bad = refuse_reason(path)
        if bad:
            fail(bad)
        source = case / FILES / path
        if not source.is_file():
            fail(f'清单里列了 {path}，但 files/ 里没有它')
        files[path] = source
    return files


def collect_originals(case, paths):
    """Originals before modification (relative path -> the copy in the notes folder): only files with originals get a diff."""
    out = {}
    for path in paths:
        source = case / ORIG / path
        if source.is_file():
            out[path] = source
    return out


def diff_text(path, before, after):
    """Unified diff from the original to the modified file (a/ b/ prefixes, directly usable by upstream `git apply`)."""
    old = before.read_text(encoding='utf-8', errors='replace').splitlines(keepends=True)
    new = after.read_text(encoding='utf-8', errors='replace').splitlines(keepends=True)
    return ''.join(difflib.unified_diff(old, new, fromfile=f'a/{path}', tofile=f'b/{path}'))


def patch_text(originals, files):
    """Body of the patch in the package: one section per file with an original; only changed files have content."""
    chunks = []
    diffed = []
    for path in sorted(originals):
        chunk = diff_text(path, originals[path], files[path])
        if chunk:
            chunks.append(chunk)
            diffed.append(path)
    return ''.join(chunks), diffed


def pack(case, out, paths, files, originals, patch):
    """Build the zip: walkthrough documentation, manifest, and modified files (preserving their relative paths in the tool tree), plus diffs for files with originals."""
    out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as zf:
        for name in (SPEC, MANIFEST):
            source = case / name
            if source.is_file():
                zf.write(source, name)
        for path, source in sorted(files.items()):
            zf.write(source, f'{FILES}/{path}')
        # Include the originals too: the diff is derived from them, and they are available if upstream wants to inspect the raw files
        for path, source in sorted(originals.items()):
            zf.write(source, f'{ORIG}/{path}')
        if patch:
            zf.writestr(PATCH, patch)
    return out


def main():
    parser = argparse.ArgumentParser(description="把一局的攻关档案导成交上游的 zip")
    parser.add_argument('--game', required=True, help='那局的 title ID')
    parser.add_argument('--out', default='', help='zip 放在哪儿（默认：档案旁边）')
    add_json(parser)
    args = parser.parse_args()

    case = gamespec_dir(args.game)
    if not case.is_dir():
        fail(f'这局没有攻关档案：{case}')
    spec = case / SPEC
    if not spec.is_file():
        fail(f'这局的档案里没有 {SPEC}：攻关还没写文档')

    paths = read_manifest(case / MANIFEST)
    files = collect(case, paths)
    originals = collect_originals(case, paths)
    patch, diffed = patch_text(originals, files)
    out = Path(args.out) if args.out else case.parent / f'{args.game}-gamespec.zip'
    pack(case, out, paths, files, originals, patch)

    payload = {
        'game': args.game,
        'zip': str(out),
        'bytes': out.stat().st_size,
        'files': sorted(files),
        'originals': sorted(originals),
        'diffed': diffed,
    }
    text = '\n'.join([
        f'packed {out} ({size_text(payload["bytes"])})',
        f'  {SPEC}: the case file',
        f'  {MANIFEST}: {len(paths)} file(s) listed',
        f'  {PATCH}: {len(diffed)} file(s) diffed' if diffed else '  no originals: whole files only',
    ] + [f'  {path}' for path in payload['files']])
    emit(args, payload, text)


if __name__ == '__main__':
    main()
