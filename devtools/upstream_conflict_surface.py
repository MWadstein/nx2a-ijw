#!/usr/bin/env python3
"""What an upstream sync would touch, before it touches anything.

The upstream (shirai91/nx2android) is merged into this line whole, but only part of it is
ours to take: the engine's core (the host's system calls, the graphics replay, the shader
and NSO tools, the game profiles) is shared, while the porter's pipeline and the front
(the glue between the engine and an app) are two different worlds (2026-11-25). The merge
puts ours back on those paths, and what the upstream did there reaches this line as a
picked commit or a named adaptation, listed in the merge commit and covered by its test
(2026-11-30). This script says which files a sync would touch and which of them need a
human's eye, so the merge starts with a list instead of a surprise.

    python3 devtools/upstream_conflict_surface.py                  # upstream/main vs main
    python3 devtools/upstream_conflict_surface.py --upstream upstream/main --ours main
    python3 devtools/upstream_conflict_surface.py --json
    python3 devtools/upstream_conflict_surface.py --skip-paths     # the paths we keep as ours
    python3 devtools/upstream_conflict_surface.py --apply-skip      # in a staged merge: keep ours
    python3 devtools/upstream_conflict_surface.py --pick-list docs/UPSTREAM_SYNC.md  # the porter

The classes:

    sync   the engine's core: taken by the merge, no decision to make
    skip   the two worlds: kept as ours, the merge never sees them
    ours   files of ours that the merge would overwrite (we changed them, upstream did not)
    theirs files of upstream the merge would bring that we do not have

    attention  the sync files both sides changed since the merge base: the only ones that
               can conflict, and the ones to look at after the merge

The porter's pick list: the merge keeps our porter whole, so every porter commit the
upstream made since the merge base is taken by hand or left out on purpose, and the verdict
is settled before the merge commit. --pick-list reads one verdict per commit out of a file
(`<sha>: <verdict>`), and fails while a commit has none; --porter-only prints just that list.
"""
import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent

# The paths the sync takes: the engine's core. Everything else is two worlds.
SYNC_PREFIXES = (
    'nxnative/dm/host/',
    'nxnative/dm/gfx/',
    'nxnative/dm/tools/',
    'nxnative/dm/games/',
    'nxnative/dm/third_party/',
    'nxnative/dm/android/',
    'tests/',
)
SYNC_FILES = (
    'nxnative/dm/settings.tsv',
)

# The paths the merge keeps as ours: the porter's pipeline (this line runs the port on the
# phone; the upstream's porter commits come by the pick list, one verdict each), the
# upstream's own front (this line has its own), its APK packaging, its iOS line, and this
# line's app, tools and docs.
SKIP_PREFIXES = (
    'porter/',
    'nxnative/dm/ios/',
    'nxnative/dm/android/apk/',
    'android/',
    'phone_tools/',
    'devtools/',
    'gui/',
    'packaging/',
    'docs/',
    'probes/',
)
SKIP_FILES = (
    'nxnative/dm/android/front_android.c',
    'README.md',
    'README.zh.md',
    'AGENTS.md',
    'CLAUDE.md',
)

# Build junk nobody needs on either line.
SKIP_SUFFIXES = ('.pdb',)

# The upstream documents every profile in its own README; this line documents the profiles
# in docs/PORT_CHECKLIST.md, so the upstream's ones stay upstream's.
GAME_README = re.compile(r'^nxnative/dm/games/[^/]+/README\.md$')

# The front's own tests, read out of the files themselves: a test that names the front
# belongs to the front, and the front is ours alone. The same for the porter's pipeline
# tests, and for a test that needs a module of the porter we do not have.
FRONT_MARKERS = ('front_android', 'front_player')
PORTER_MODULE = re.compile(r'(?:from|import)\s+porter\.([A-Za-z0-9_.]+)')

# The porter's pick list: a verdict for every porter commit of the upstream's since the merge
# base, written down before the merge commit (2026-11-30). The verdict starts with one of
# these; the rest of the line says why.
PICK_VERDICTS = ('picked', 'already ours', 'not applicable', 'declined')


def _is_skip_test(path: str, bodies: dict, ours_modules: set) -> bool:
    name = Path(path).name
    if 'porter' in name:
        return True
    body = bodies.get(path, '')
    if any(m in body for m in FRONT_MARKERS):
        return True
    if path.endswith('.c'):
        # a C fixture of the front's activity (the front is ours alone)
        return 'game_mode' in name or 'front' in body
    # a test that needs a module of the porter this line does not have: it is the
    # upstream's world (the pipeline is ours alone)
    needed = {m.split('.')[0] for m in PORTER_MODULE.findall(body)}
    return bool(needed - ours_modules)


def classify(path: str, bodies: dict, ours_modules: set) -> str:
    """Which class a path belongs to: 'sync' (the engine's core) or 'skip' (two worlds)."""
    if path in SKIP_FILES or path.endswith(SKIP_SUFFIXES):
        return 'skip'
    if GAME_README.match(path):
        return 'skip'
    if any(path.startswith(p) for p in SKIP_PREFIXES):
        return 'skip'
    if path.startswith('tests/') and _is_skip_test(path, bodies, ours_modules):
        return 'skip'
    if path in SYNC_FILES:
        return 'sync'
    if any(path.startswith(p) for p in SYNC_PREFIXES):
        return 'sync'
    return 'skip'


def git(repo: Path, *args: str) -> str:
    r = subprocess.run(['git', '-C', str(repo), *args], capture_output=True, text=True,
                       encoding='utf-8', errors='replace')
    if r.returncode != 0:
        raise SystemExit(f'error: git {" ".join(args)} failed:\n{r.stderr.strip()}')
    return r.stdout


def git_ok(repo: Path, *args: str) -> bool:
    return subprocess.run(['git', '-C', str(repo), *args], capture_output=True, text=True,
                          encoding='utf-8', errors='replace').returncode == 0


def files(repo: Path, ref: str, *paths: str) -> list[str]:
    out = git(repo, 'ls-tree', '-r', '--name-only', ref, '--', *paths)
    return [line for line in out.split('\n') if line]


def changed(repo: Path, base: str, ref: str, *paths: str) -> list[str]:
    out = git(repo, 'diff', '--name-only', base, ref, '--', *paths)
    return sorted(line for line in out.split('\n') if line)


def bodies(repo: Path, ref: str, paths: list[str]) -> dict:
    """The files' text, for the rules that read what a file says."""
    out = {}
    for path in paths:
        if not path.startswith('tests/'):
            continue
        r = subprocess.run(['git', '-C', str(repo), 'show', f'{ref}:{path}'], capture_output=True, text=True,
                           encoding='utf-8', errors='replace')
        if r.returncode == 0:
            out[path] = r.stdout
    return out


def porter_modules(repo: Path, ref: str) -> set:
    """The porter's module names, as a path: the ones this line has."""
    out = set()
    for path in files(repo, ref, 'porter'):
        name = Path(path)
        if name.suffix == '.py':
            out.add(name.stem)
        elif name.is_dir():
            pass
    for path in files(repo, ref, 'porter'):
        parts = Path(path).parts
        if len(parts) > 1 and parts[1].endswith('.py'):
            out.add(parts[1][:-3])
    return out


def porter_commits(repo: Path, base: str, upstream: str) -> list[dict]:
    """The porter commits the upstream made since the base: the pick list's rows."""
    out = git(repo, 'log', '--no-merges', '--date=short', '--format=%h%x09%ad%x09%an%x09%s',
              f'{base}..{upstream}', '--', 'porter/')
    rows = []
    for line in out.splitlines():
        parts = line.split('\t')
        if len(parts) == 4:
            rows.append(dict(commit=parts[0], date=parts[1], author=parts[2], subject=parts[3]))
    return rows


def surface(repo: Path, upstream: str, ours: str) -> dict:
    base = git(repo, 'merge-base', ours, upstream).strip()
    if not base:
        raise SystemExit(f'error: {ours} and {upstream} have no common ancestor')
    upstream_files = set(files(repo, upstream))
    ours_files = set(files(repo, ours))
    ours_changed = changed(repo, base, ours)
    theirs_changed = changed(repo, base, upstream)
    both = sorted(set(ours_changed) & set(theirs_changed))

    texts = bodies(repo, upstream, list(upstream_files))
    texts.update(bodies(repo, ours, list(ours_files)))
    ours_modules = porter_modules(repo, ours)

    attention = {'sync': [], 'skip': []}
    for path in both:
        attention[classify(path, texts, ours_modules)].append(path)

    return {
        'merge_base': base,
        'upstream': upstream,
        'ours': ours,
        'behind': len(changed(repo, base, upstream)),
        'ahead': len(changed(repo, base, ours)),
        'attention': attention,
        'theirs_only': sorted(upstream_files - ours_files),
        'ours_only': sorted(ours_files - upstream_files),
        'porter': porter_commits(repo, base, upstream),
    }


def pick_verdicts(path: Path) -> dict:
    """`<sha>: <verdict>` lines out of the pick list: markdown bullets and backticks allowed,
    and a bullet's wrapped continuation lines belong to its verdict."""
    verdicts = {}
    last = ''
    for raw in Path(path).read_text(encoding='utf-8').splitlines():
        indented = raw[:1].isspace()
        line = re.sub(r'^[-*>]\s+', '', raw.replace('`', '').strip())
        m = re.match(r'([0-9a-f]{7,40})\s*:\s*(.+)$', line)
        if m:
            last = m.group(1)
            verdicts[last] = m.group(2).strip()
        elif last and indented and line:
            verdicts[last] += ' ' + line
        else:
            last = ''
    return verdicts


def verdict_of(verdicts: dict, sha: str) -> str:
    """The verdict for a commit: the list may hold a shorter or a longer form of the sha."""
    for key, verdict in verdicts.items():
        if sha.startswith(key) or key.startswith(sha):
            return verdict
    return ''


def porter_report(commits: list, verdicts) -> int:
    """Print the pick list; 1 while a commit has no verdict (or a verdict of no class)."""
    print()
    print(f'porter: {len(commits)} commit(s) of the upstream\'s since the base, one verdict each '
          f'before the merge commit')
    for row in commits:
        print(f'  {row["commit"]} {row["date"]} {row["subject"]}')
        if verdicts is not None:
            text = row['verdict'] or '[RED] no verdict'
            print('      ' + (text if len(text) <= 110 else text[:107] + '...'))
    if verdicts is None:
        if commits:
            print('  (settle each one with --pick-list <file>: a line `<sha>: <verdict>`, the '
                  f'verdict starting with {", ".join(PICK_VERDICTS)})')
        return 0
    unsettled = [row['commit'] for row in commits if not row['verdict'].startswith(PICK_VERDICTS)]
    print(f'porter pick list: {len(commits) - len(unsettled)} of {len(commits)} commit(s) settled')
    if unsettled:
        print(f'[RED]  {len(unsettled)} porter commit(s) without a verdict: name each one (picked, '
              'already ours, not applicable or declined, and why) before the merge commit')
        return 1
    return 0


def skip_paths(repo: Path, ref: str, ours: str) -> list[str]:
    """Every path of the ref that belongs to a world of its own (never synced)."""
    every = files(repo, ref)
    texts = bodies(repo, ref, every)
    ours_modules = porter_modules(repo, ours)
    return [p for p in every if classify(p, texts, ours_modules) == 'skip']


def apply_skip(repo: Path, ref: str) -> int:
    """In a staged merge: keep ours on the paths of a world of its own.

    A path we have goes back to our version; a path the upstream added (we have none) goes
    away with the merge. The rules are the ones the report uses, so the two never disagree.
    """
    ours = git(repo, 'rev-parse', '--abbrev-ref', 'HEAD').strip()
    skip = set(skip_paths(repo, ref, ours))
    restored = removed = 0
    for path in sorted(skip):
        if git_ok(repo, 'cat-file', '-e', f'{ours}:{path}'):
            if git_ok(repo, 'checkout', ours, '--', path):
                restored += 1
        elif git_ok(repo, 'cat-file', '-e', f'{ref}:{path}'):
            # the upstream added it: it goes away with the merge (-f: the merge staged it)
            if git_ok(repo, 'rm', '-q', '-f', '--', path):
                removed += 1
    print(f'   kept ours on {restored} path(s), removed {removed} path(s) the upstream added')
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--upstream', default='upstream/main', help='the upstream ref (default: upstream/main)')
    ap.add_argument('--ours', default='main', help='this line\'s ref (default: main)')
    ap.add_argument('--repo', default=str(REPO), help='the checkout to look at')
    ap.add_argument('--json', action='store_true', help='the report as JSON')
    ap.add_argument('--skip-paths', action='store_true', help='print the paths we keep as ours, one per line')
    ap.add_argument('--apply-skip', action='store_true', help='in a staged merge: keep ours on those paths')
    ap.add_argument('--pick-list', metavar='FILE',
                    help='the porter pick list: one `<sha>: <verdict>` per porter commit the upstream '
                         'made since the base; fails while a commit has none')
    ap.add_argument('--porter-only', action='store_true',
                    help='only the porter pick list, not the file surface')
    args = ap.parse_args()

    repo = Path(args.repo)

    if args.skip_paths:
        for path in skip_paths(repo, args.upstream, args.ours):
            print(path)
        return 0
    if args.apply_skip:
        return apply_skip(repo, args.upstream)

    if args.porter_only:
        base = git(repo, 'merge-base', args.ours, args.upstream).strip()
        if not base:
            raise SystemExit(f'error: {args.ours} and {args.upstream} have no common ancestor')
        report = {'porter': porter_commits(repo, base, args.upstream)}
    else:
        report = surface(repo, args.upstream, args.ours)
    verdicts = pick_verdicts(Path(args.pick_list)) if args.pick_list else None
    for row in report['porter']:
        row['verdict'] = verdict_of(verdicts, row['commit']) if verdicts is not None else ''

    if args.json:
        print(json.dumps(report, indent=2))
        if verdicts is None:
            return 0
        return 1 if any(not row['verdict'].startswith(PICK_VERDICTS) for row in report['porter']) else 0

    if args.porter_only:
        return porter_report(report['porter'], verdicts)

    print(f'upstream: {report["upstream"]}   ours: {report["ours"]}   merge base: {report["merge_base"][:9]}')
    print(f'upstream is {report["behind"]} file(s) ahead of the base, we are {report["ahead"]} ahead')
    print()
    print(f'attention: {len(report["attention"]["sync"])} sync file(s) both sides changed')
    for path in report["attention"]["sync"]:
        print(f'  {path}')
    if report['attention']['skip']:
        print(f'  ({len(report["attention"]["skip"])} file(s) of ours the upstream also changed, kept as ours: '
              f'{", ".join(report["attention"]["skip"][:6])}{" ..." if len(report["attention"]["skip"]) > 6 else ""})')
    print()
    print(f'upstream only: {len(report["theirs_only"])} file(s) we do not have (a merge leaves them deleted: '
          f'we removed them and the upstream did not touch them)')
    for path in report['theirs_only'][:10]:
        print(f'  {path}')
    if len(report['theirs_only']) > 10:
        print(f'  ... {len(report["theirs_only"]) - 10} more')
    return porter_report(report['porter'], verdicts)


if __name__ == '__main__':
    sys.exit(main())
